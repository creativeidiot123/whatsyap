use jni::objects::{GlobalRef, JObject, JString, JValue};
use jni::{JNIEnv, JavaVM};
use std::path::Path;
use std::sync::{Arc, LazyLock};
use tokio::runtime::{Builder, Runtime};

use crate::Driver;
use crate::compose::Body;
use crate::{Sink, blocked_for_good, open, retire, slot};
use whatsapp_rust::features::PresenceStatus;

// JNI cannot unwind into the VM. Never reuse the call frame after a panic.
// For sends, -1 means unknown: returning zero would authorize another dispatch.
pub(crate) fn guard<T>(index: i32, handle: Option<i64>, failed: T, call: impl FnOnce() -> T) -> T {
    use std::panic::{AssertUnwindSafe, catch_unwind};
    match catch_unwind(AssertUnwindSafe(call)) {
        Ok(value) => value,
        Err(_) => {
            // A stale call must never stop a replacement session. Do not wait on shutdown.
            let _ = catch_unwind(|| {
                let Some(handle) = handle else { return };
                let Ok(slot) = slot(index) else { return };
                let Ok(guard) = slot.try_lock() else { return };
                if let Ok(session) = guard.active(handle) {
                    let policy = session.policy.clone();
                    drop(guard);
                    policy.failed();
                }
            });
            failed
        }
    }
}

pub(crate) static RUNTIME: LazyLock<std::io::Result<Runtime>> = LazyLock::new(|| {
    Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .build()
});

struct Android {
    vm: JavaVM,
    target: GlobalRef,
}

impl Android {
    fn call(
        &self,
        action: impl FnOnce(&mut JNIEnv, &JObject) -> jni::errors::Result<bool>,
    ) -> bool {
        let Ok(mut env) = self.vm.attach_current_thread() else {
            return false;
        };
        let result = env.with_local_frame(4, |env| action(env, self.target.as_obj()));
        if result.is_err() && env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
        }
        matches!(result, Ok(true))
    }
}

impl Sink for Android {
    fn state(&self, code: i32, deadline: i64, data: &str) {
        self.call(|env, target| {
            let data = env.new_string(data)?;
            env.call_method(
                target,
                "update",
                "(IJLjava/lang/String;)V",
                &[
                    JValue::Int(code),
                    JValue::Long(deadline),
                    JValue::Object(&data),
                ],
            )?;
            Ok(true)
        });
    }

    fn commit(&self, batch: &[u8]) -> bool {
        self.call(|env, target| {
            let data = env.byte_array_from_slice(batch)?;
            env.call_method(target, "commit", "([B)Z", &[JValue::Object(&data)])?
                .z()
        })
    }
}

pub(crate) fn string(env: &mut JNIEnv, value: &JString) -> Option<String> {
    env.get_string(value).ok().map(Into::into)
}

fn parse_flag(raw: &str) -> Option<bool> {
    match raw {
        "1" => Some(true),
        "0" => Some(false),
        _ => None,
    }
}

/// Of the actions on one message, those about a message this account wrote.
pub(crate) fn names_own_message(action: i32) -> bool {
    matches!(action, 18 | 20 | 21 | 23)
}

pub(crate) fn message_target<'a>(
    chat: &'a whatsapp_rust::wacore_binary::Jid,
    sender: Option<&'a whatsapp_rust::wacore_binary::Jid>,
    id: &str,
    from_me: bool,
) -> Option<whatsapp_rust::MessageRef<'a>> {
    use whatsapp_rust::wacore_binary::JidExt;
    let msg_id = whatsapp_rust::wacore::types::message_ref::MessageId::new(id).ok()?;
    let part = if !from_me && chat.is_group() {
        sender
    } else {
        None
    };
    whatsapp_rust::MessageRef::new(chat, msg_id, part, from_me).ok()
}

// SAFETY: matches WebNative.network(int, long, int). Never wait on IO under the slot lock.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_network(
    _: JNIEnv,
    _: JObject,
    index: i32,
    handle: i64,
    action: i32,
) -> i32 {
    crate::jni_api::guard(index, Some(handle), 0, || {
        let (Ok(rt), Ok(slot)) = (RUNTIME.as_ref(), slot(index)) else {
            return 0;
        };
        rt.block_on(async {
            match action {
                0 | 1 => {
                    let Some(client) = slot.lock().await.online(handle) else {
                        return 0;
                    };
                    let presence = if action == 1 {
                        PresenceStatus::Available
                    } else {
                        PresenceStatus::Unavailable
                    };
                    i32::from(matches!(
                        tokio::time::timeout(
                            std::time::Duration::from_secs(10),
                            client.presence().set(presence)
                        )
                        .await,
                        Ok(Ok(_))
                    ))
                }
                2 => {
                    let client = {
                        let guard = slot.lock().await;
                        let Ok(session) = guard.active(handle) else {
                            return 0;
                        };
                        let Driver::Running(client, _) = &session.driver else {
                            return 0;
                        };
                        if session.policy.blocked() {
                            return 0;
                        }
                        client.clone()
                    };
                    client.reconnect_immediately().await;
                    1
                }
                _ => 0,
            }
        })
    })
}

// SAFETY: matches WebNative.alias(int, long, String). Only consult local SDK storage.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_alias(
    mut env: JNIEnv,
    _: JObject,
    index: i32,
    handle: i64,
    chat: JString,
) -> jni::sys::jstring {
    crate::jni_api::guard(index, Some(handle), std::ptr::null_mut(), || {
        let none = std::ptr::null_mut();
        let (Ok(rt), Ok(slot), Some(chat)) =
            (RUNTIME.as_ref(), slot(index), string(&mut env, &chat))
        else {
            return none;
        };
        let mapped = rt.block_on(async {
            let client = {
                let guard = slot.lock().await;
                let Driver::Running(client, _) = &guard.active(handle).ok()?.driver else {
                    return None;
                };
                client.clone()
            };
            crate::incoming::alias(&client, &chat.parse().ok()?).await
        });
        mapped
            .and_then(|s| env.new_string(s).ok())
            .map_or(none, |s| s.into_raw())
    })
}

// SAFETY: the exported names and JVM descriptors match WebNative in the debug APK.
// JNI references stay in their call frame except the per-session GlobalRef.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_open(
    mut env: JNIEnv,
    _: JObject,
    index: i32,
    root: JString,
    callback: JObject,
) -> i64 {
    crate::jni_api::guard(index, None, 0, || {
        let (Ok(rt), Some(root)) = (RUNTIME.as_ref(), string(&mut env, &root)) else {
            return 0;
        };
        if callback.is_null() {
            return 0;
        }
        let (Ok(vm), Ok(target)) = (env.get_java_vm(), env.new_global_ref(callback)) else {
            return 0;
        };
        let root = Path::new(&root);
        match rt.block_on(open(index, root, Arc::new(Android { vm, target }))) {
            Ok(handle) => handle,
            // Distinct from a failure: the store must be retired before the slot is reused.
            Err(()) if blocked_for_good(index, root) => -1,
            Err(()) => 0,
        }
    })
}

// SAFETY: matches WebNative.retire(int, String). Only renames a blocked store.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_retire(
    mut env: JNIEnv,
    _: JObject,
    index: i32,
    root: JString,
) -> i32 {
    crate::jni_api::guard(index, None, 0, || {
        let (Ok(rt), Some(root)) = (RUNTIME.as_ref(), string(&mut env, &root)) else {
            return 0;
        };
        i32::from(rt.block_on(retire(index, Path::new(&root))).is_ok())
    })
}

// SAFETY: matches WebNative.start(int, long).
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_start(
    _: JNIEnv,
    _: JObject,
    index: i32,
    handle: i64,
) -> i32 {
    crate::jni_api::guard(index, Some(handle), 0, || {
        let (Ok(rt), Ok(slot)) = (RUNTIME.as_ref(), slot(index)) else {
            return 0;
        };
        rt.block_on(async { i32::from(slot.lock().await.start(handle).is_ok()) })
    })
}

// SAFETY: matches WebNative.pairCode(int, long, String). Never logs the phone number.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_pairCode(
    mut env: JNIEnv,
    _: JObject,
    index: i32,
    handle: i64,
    phone: JString,
) -> i32 {
    crate::jni_api::guard(index, Some(handle), 0, || {
        let (Ok(rt), Ok(slot), Some(phone)) =
            (RUNTIME.as_ref(), slot(index), string(&mut env, &phone))
        else {
            return 0;
        };
        rt.block_on(async { i32::from(slot.lock().await.request_pair_code(handle, phone).is_ok()) })
    })
}

// SAFETY: matches WebNative.cancelPairCode(int, long).
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_cancelPairCode(
    _: JNIEnv,
    _: JObject,
    index: i32,
    handle: i64,
) -> i32 {
    crate::jni_api::guard(index, Some(handle), 0, || {
        let (Ok(rt), Ok(slot)) = (RUNTIME.as_ref(), slot(index)) else {
            return 0;
        };
        rt.block_on(async { i32::from(crate::cancel_pair_code(slot, handle).await.is_ok()) })
    })
}

// SAFETY: matches WebNative.close(int, long, boolean).
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_close(
    _: JNIEnv,
    _: JObject,
    index: i32,
    handle: i64,
    unlink: jni::sys::jboolean,
) -> i32 {
    crate::jni_api::guard(index, Some(handle), 0, || {
        let (Ok(rt), Ok(slot)) = (RUNTIME.as_ref(), slot(index)) else {
            return 0;
        };
        rt.block_on(async {
            slot.lock()
                .await
                .close(handle, unlink != 0)
                .await
                .unwrap_or(0)
        })
    })
}

// SAFETY: matches WebNative.signal(int, long, String, String, String, int).
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_signal(
    mut env: JNIEnv,
    _: JObject,
    index: i32,
    handle: i64,
    chat: JString,
    sender: JString,
    ids: JString,
    action: i32,
) -> i32 {
    crate::jni_api::guard(index, Some(handle), 0, || {
        use whatsapp_rust::wacore_binary::{Jid, JidExt};
        let (Ok(rt), Ok(slot)) = (RUNTIME.as_ref(), slot(index)) else {
            return 0;
        };
        let Some(chat) = string(&mut env, &chat).and_then(|s| {
            if action == 28 {
                crate::peer_profiles::target(&s).filter(|id| id.is_group())
            } else {
                s.parse::<Jid>().ok()
            }
        }) else {
            return 0;
        };
        if !(chat.is_group()
            || chat.is_lid()
            || chat.is_pn()
            || (chat.is_status_broadcast() && action == 0))
        {
            return 0;
        }
        let sender = string(&mut env, &sender)
            .and_then(|s| s.parse::<Jid>().ok())
            .filter(|s| s.is_lid() || s.is_pn());
        let Some(ids) = string(&mut env, &ids) else {
            return 0;
        };
        rt.block_on(async {
            let Some(client) = slot.lock().await.online(handle) else {
                return 0;
            };
            let request = async {
                match action {
                    0 => {
                        let ids: Vec<_> = ids.lines().collect();
                        if ids.is_empty()
                            || ids.len() > 100
                            || ids.iter().any(|id| id.is_empty())
                            || ((chat.is_group() || chat.is_status_broadcast()) && sender.is_none())
                        {
                            return false;
                        }
                        client
                            .mark_as_read(
                                &chat,
                                if chat.is_group() || chat.is_status_broadcast() {
                                    sender.as_ref()
                                } else {
                                    None
                                },
                                &ids,
                            )
                            .await
                            .is_ok()
                    }
                    6 if !ids.is_empty() && (!chat.is_group() || sender.is_some()) => client
                        .mark_as_played(
                            &chat,
                            if chat.is_group() {
                                sender.as_ref()
                            } else {
                                None
                            },
                            &[&ids],
                        )
                        .await
                        .is_ok(),
                    7 => client.chatstate().send_recording(&chat).await.is_ok(),
                    1 => client.chatstate().send_composing(&chat).await.is_ok(),
                    2 => client.chatstate().send_paused(&chat).await.is_ok(),
                    3 => client.chat_actions().pin_chat(&chat).await.is_ok(),
                    4 => client.chat_actions().unpin_chat(&chat).await.is_ok(),
                    5 => client.presence().subscribe(chat).await.is_ok(),
                    30 => client.presence().unsubscribe(&chat).await.is_ok(),
                    8 => client
                        .chat_actions()
                        .archive_chat(&chat, None)
                        .await
                        .is_ok(),
                    9 => client
                        .chat_actions()
                        .unarchive_chat(&chat, None)
                        .await
                        .is_ok(),
                    10 => {
                        if ids.is_empty() || ids == "-1" {
                            client.chat_actions().mute_chat(&chat).await.is_ok()
                        } else if let Ok(until) = ids.parse::<i64>() {
                            client
                                .chat_actions()
                                .mute_chat_until(&chat, until)
                                .await
                                .is_ok()
                        } else {
                            false
                        }
                    }
                    11 => client.chat_actions().unmute_chat(&chat).await.is_ok(),
                    12 => client
                        .chat_actions()
                        .mark_chat_as_read(&chat, true, None)
                        .await
                        .is_ok(),
                    13 => client
                        .chat_actions()
                        .mark_chat_as_read(&chat, false, None)
                        .await
                        .is_ok(),
                    14 => client
                        .chat_actions()
                        .clear_chat_with_options(
                            &chat,
                            whatsapp_rust::ClearChatOptions::default(),
                            None,
                        )
                        .await
                        .is_ok(),
                    15 => client
                        .chat_actions()
                        .delete_chat(&chat, false, None)
                        .await
                        .is_ok(),
                    16 if !chat.is_group() => client
                        .chat_actions()
                        .set_user_status_mute(&chat, true)
                        .await
                        .is_ok(),
                    17 if !chat.is_group() => client
                        .chat_actions()
                        .set_user_status_mute(&chat, false)
                        .await
                        .is_ok(),
                    18..=24 | 31 if !ids.is_empty() => {
                        let from_me = names_own_message(action);
                        let Some(target) = message_target(&chat, sender.as_ref(), &ids, from_me)
                        else {
                            return false;
                        };
                        match action {
                            // 31 is someone else's message in a group. The server checks that we are an admin.
                            20 | 31 => crate::revoke::revoke(&client, &target)
                                .await
                                .unwrap_or(false),
                            21 | 22 => client.chat_actions().star_message(&target).await.is_ok(),
                            23 | 24 => client.chat_actions().unstar_message(&target).await.is_ok(),
                            _ => client
                                .chat_actions()
                                .delete_message_for_me(&target, false, None)
                                .await
                                .is_ok(),
                        }
                    }
                    25 => {
                        let mut parts = ids.splitn(3, '\n');
                        let (Some(msg_id), Some(mine), Some(secs)) =
                            (parts.next(), parts.next(), parts.next())
                        else {
                            return false;
                        };
                        let Some(from_me) = parse_flag(mine) else {
                            return false;
                        };
                        let duration = match secs {
                            "86400" => whatsapp_rust::PinDuration::Hours24,
                            "604800" => whatsapp_rust::PinDuration::Days7,
                            "2592000" => whatsapp_rust::PinDuration::Days30,
                            _ => return false,
                        };
                        let Some(target) = message_target(&chat, sender.as_ref(), msg_id, from_me)
                        else {
                            return false;
                        };
                        client.pin_message(&target, duration).await.is_ok()
                    }
                    26 => {
                        let mut parts = ids.splitn(2, '\n');
                        let (Some(msg_id), Some(mine)) = (parts.next(), parts.next()) else {
                            return false;
                        };
                        let Some(from_me) = parse_flag(mine) else {
                            return false;
                        };
                        let Some(target) = message_target(&chat, sender.as_ref(), msg_id, from_me)
                        else {
                            return false;
                        };
                        client.unpin_message(&target).await.is_ok()
                    }
                    27 => {
                        let mut parts = ids.splitn(3, '\n');
                        let (Some(msg_id), Some(mine), Some(emoji)) =
                            (parts.next(), parts.next(), parts.next())
                        else {
                            return false;
                        };
                        if emoji.len() > 64 || emoji.contains('\n') {
                            return false;
                        }
                        let Some(from_me) = parse_flag(mine) else {
                            return false;
                        };
                        let Some(target) = message_target(&chat, sender.as_ref(), msg_id, from_me)
                        else {
                            return false;
                        };
                        client.send_reaction(&target, emoji).await.is_ok()
                    }
                    28 if chat.is_group() && ids.is_empty() && sender.is_none() => {
                        client.groups().leave(chat).await.is_ok()
                    }
                    29 => {
                        let Some(seconds) = ids
                            .parse::<u32>()
                            .ok()
                            .filter(|s| matches!(s, 0 | 86_400 | 604_800 | 7_776_000))
                        else {
                            return false;
                        };
                        if chat.is_group() {
                            client.groups().set_ephemeral(chat, seconds).await.is_ok()
                        } else {
                            client
                                .set_chat_disappearing_timer(chat, seconds)
                                .await
                                .is_ok()
                        }
                    }
                    _ => false,
                }
            };
            // A delete for everyone also waits for the server's answer.
            let limit = if matches!(action, 20 | 31) { 20 } else { 8 };
            i32::from(
                tokio::time::timeout(std::time::Duration::from_secs(limit), request)
                    .await
                    .unwrap_or(false),
            )
        })
    })
}

// SAFETY: matches WebNative.send(int, long, eight Strings, int, int, boolean). An empty quote ID
// means none. A noted text is a `code\nvalue...` note, and a link is its preview.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_send(
    mut env: JNIEnv,
    _: JObject,
    index: i32,
    handle: i64,
    chat: JString,
    id: JString,
    text: JString,
    quote: JString,
    author: JString,
    body: JString,
    mentions: JString,
    link: JString,
    timer: i32,
    forwarded: i32,
    noted: jni::sys::jboolean,
) -> i32 {
    crate::jni_api::guard(index, Some(handle), -1, || {
        let (Ok(rt), Ok(slot)) = (RUNTIME.as_ref(), slot(index)) else {
            return 0;
        };
        let [
            Some(chat),
            Some(id),
            Some(text),
            Some(quote),
            Some(author),
            Some(body),
            Some(mentions),
            Some(link),
        ] = [chat, id, text, quote, author, body, mentions, link].map(|s| string(&mut env, &s))
        else {
            return 0;
        };
        let quote = (!quote.is_empty()).then_some((quote, author, body));
        let extras = extras(timer, forwarded, &mentions);
        let content = match (noted != 0, link.is_empty()) {
            (true, _) => Body::Note(text),
            (false, true) => Body::Text(text),
            (false, false) => Body::Linked(text, link),
        };
        rt.block_on(async {
            crate::send(slot, handle, &chat, &id, content, quote, extras)
                .await
                .unwrap_or(0)
        })
    })
}

pub(crate) fn extras(timer: i32, forwarded: i32, mentions: &str) -> crate::Extras {
    use whatsapp_rust::wacore_binary::Jid;
    crate::Extras {
        timer: timer.max(0) as u32,
        forwarded: forwarded.max(0) as u32,
        everyone: mentions.lines().any(|m| m == "everyone"),
        mentions: mentions
            .lines()
            .filter_map(|m| m.parse::<Jid>().ok())
            .filter(|j| j.is_pn() || j.is_lid())
            .map(|j| j.to_non_ad_string())
            .take(256)
            .collect(),
    }
}

// SAFETY: matches WebNative.edit(int, long, String, String, String).
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_edit(
    mut env: JNIEnv,
    _: JObject,
    index: i32,
    handle: i64,
    chat: JString,
    id: JString,
    text: JString,
) -> i32 {
    crate::jni_api::guard(index, Some(handle), 0, || {
        let (Ok(rt), Ok(slot)) = (RUNTIME.as_ref(), slot(index)) else {
            return 0;
        };
        let [Some(chat), Some(id), Some(text)] = [chat, id, text].map(|s| string(&mut env, &s))
        else {
            return 0;
        };
        rt.block_on(async {
            crate::edit_text(slot, handle, &chat, &id, &text)
                .await
                .unwrap_or(0)
        })
    })
}
