use crate::jni_api::{RUNTIME, guard, string};
use crate::{Client, Jid, slot};
use jni::JNIEnv;
use jni::objects::{JByteArray, JObject, JString};
use whatsapp_rust::wacore::iq::privacy::{PrivacyCategory, PrivacyValue};
use whatsapp_rust::{PushNameOutcome, TextStatusExpiry};

// The pinned SDK cannot reconcile read-receipt changes across reconnects.
// Keep both reads and writes out of this settings bridge until it can.
fn supported(category: &PrivacyCategory) -> bool {
    !matches!(
        category,
        PrivacyCategory::Other(_) | PrivacyCategory::ReadReceipts
    )
}

fn choice(key: &str, value: &str) -> Option<(PrivacyCategory, PrivacyValue)> {
    let category = PrivacyCategory::from(key);
    let value = PrivacyValue::from(value);
    if !supported(&category)
        || value == PrivacyValue::ContactBlacklist
        || !category.is_valid_value(&value)
    {
        return None;
    }
    Some((category, value))
}

async fn execute(client: &Client, key: &str, value: &str, photo: Vec<u8>) -> Option<String> {
    match key {
        "identity" => {
            let number = client
                .pn()
                .map(|jid| jid.user.to_string())
                .unwrap_or_default();
            return Some(format!("{number}\n{}", client.push_name()));
        }
        "privacy" => {
            let response = client.fetch_privacy_settings().await.ok()?;
            return Some(
                response
                    .settings
                    .iter()
                    .filter(|s| supported(&s.category) && s.category.is_valid_value(&s.value))
                    .map(|s| format!("{}={}", s.category.as_str(), s.value.as_str()))
                    .collect::<Vec<_>>()
                    .join("\n"),
            );
        }
        "blocked" => {
            let list = client.blocking().get_blocklist().await.ok()?;
            return Some(
                list.iter()
                    .filter(|e| e.jid.is_pn() || e.jid.is_lid())
                    .map(|e| e.jid.to_string())
                    .collect::<Vec<_>>()
                    .join("\n"),
            );
        }
        "block" | "unblock" => {
            let jid: Jid = value.parse().ok()?;
            if !(jid.is_pn() || jid.is_lid()) || jid.user.is_empty() || jid.device != 0 {
                return None;
            }
            if key == "block" {
                client.blocking().block(&jid).await.ok()?;
            } else {
                client.blocking().unblock(&jid).await.ok()?;
            }
        }
        "timer" if matches!(value, "0" | "86400" | "604800" | "7776000") => {
            client
                .set_default_disappearing_mode(value.parse().ok()?)
                .await
                .ok()?;
        }
        "previews" if matches!(value, "off" | "on") => {
            client
                .app_state_settings()
                .set_link_previews_disabled(value == "on")
                .await
                .ok()?;
        }
        "name" if !value.trim().is_empty() && value.chars().count() <= 25 => {
            if !matches!(
                client.profile().set_push_name(value).await.ok()?,
                PushNameOutcome::Synced
            ) {
                return None;
            }
        }
        "about" if !value.trim().is_empty() && value.chars().count() <= 139 => {
            client
                .profile()
                .set_text_status(value, None, TextStatusExpiry::Never)
                .await
                .ok()?;
        }
        "photo" if photo.starts_with(&[0xff, 0xd8]) => {
            client.profile().set_profile_picture(photo).await.ok()?;
        }
        "remove_photo" if value.is_empty() && photo.is_empty() => {
            client.profile().remove_profile_picture().await.ok()?;
        }
        _ => {
            let (category, value) = choice(key, value)?;
            client.set_privacy_setting(category, value).await.ok()?;
        }
    }
    Some("ok".into())
}

// SAFETY: WebNative.setting(int, long, String, String, byte[]) returns a local String or null.
// Copy inputs before entering Tokio. Never hold the slot lock over a server request.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_setting(
    mut env: JNIEnv,
    _: JObject,
    index: i32,
    handle: i64,
    key: JString,
    value: JString,
    photo: JByteArray,
) -> jni::sys::jstring {
    let none = std::ptr::null_mut();
    guard(index, Some(handle), none, || {
        let mut run = || {
            let key = string(&mut env, &key)?;
            let value = string(&mut env, &value)?;
            if env.get_array_length(&photo).ok()? > 1_048_576 {
                return None;
            }
            let bytes = env.convert_byte_array(&photo).ok()?;
            let result = RUNTIME.as_ref().ok()?.block_on(async {
                let client = slot(index).ok()?.lock().await.online(handle)?;
                execute(&client, &key, &value, bytes).await
            })?;
            env.new_string(result).ok().map(|s| s.into_raw())
        };
        run().unwrap_or(none)
    })
}

#[test]
fn rejects_unknown_categories_invalid_modes_and_incomplete_exception_lists() {
    assert!(choice("last", "contacts").is_some());
    assert!(choice("readreceipts", "all").is_none());
    assert!(choice("readreceipts", "none").is_none());
    assert!(choice("other", "all").is_none());
    assert!(choice("profile", "contact_blacklist").is_none());
    assert!(choice("defense", "on_standard").is_some());
}
