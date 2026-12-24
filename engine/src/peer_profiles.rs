use crate::jni_api::{RUNTIME, guard, string};
use crate::profile::{Profile, picture};
use crate::{Client, Jid, JidExt, slot};
use jni::JNIEnv;
use jni::objects::{JObject, JString};
use std::fmt::Write;
use whatsapp_rust::{ProfilePictureRequest, ProfilePictureTarget, ProfilePictureType};

pub(crate) fn target(raw: &str) -> Option<Jid> {
    let jid: Jid = raw.parse().ok()?;
    (jid.device == 0
        && !jid.user.is_empty()
        && jid.user != "0"
        && (jid.is_group() || jid.is_pn() || jid.is_lid())
        && jid.to_string() == raw
        && jid
            .user
            .bytes()
            .all(|b| b.is_ascii_digit() || (jid.is_group() && b == b'-')))
    .then_some(jid)
}

async fn read(client: &Client, jid: Jid, kind: i32, common_group: Option<Jid>) -> Option<Profile> {
    if kind == 0 {
        if !jid.is_group() {
            let mut result = Profile::default();
            let users = match client
                .contacts()
                .get_user_info(std::slice::from_ref(&jid))
                .await
            {
                Ok(users) => users,
                Err(e) => return result.rejected(&e).then_some(result),
            };
            let user = users.get(&jid).or_else(|| {
                users
                    .values()
                    .find(|u| u.lid.as_ref() == Some(&jid) || u.pn_jid.as_ref() == Some(&jid))
            })?;
            for error in [user.status_error.as_ref(), user.picture_error.as_ref()]
                .into_iter()
                .flatten()
            {
                result.observe_limit(error.code, error.backoff);
            }
            if user.status_error.is_none() {
                result.about =
                    Some(user.status.clone().unwrap_or_default()).filter(|s| s.len() <= 4096);
            }
            return Some(result);
        }
        let mut result = Profile::default();
        let group = match client.groups().fetch_metadata(&jid).await {
            Ok(group) => group,
            Err(e) => return result.rejected(&e).then_some(result),
        };
        if group.id != jid {
            return None;
        }
        // Only server identifiers and flags precede the blank line. Free text follows it.
        let mut out = String::new();
        let flags = u8::from(group.is_announcement)
            | (u8::from(group.is_locked) << 1)
            | (u8::from(group.membership_approval) << 2)
            | (u8::from(group.has_missing_participant_identification) << 3);
        writeln!(
            out,
            "info\t{}\t{}",
            group.participant_count.unwrap_or_default(),
            flags
        )
        .ok()?;
        let own_lid = client.lid().map(|j| j.to_non_ad());
        let own_pn = client.pn().map(|j| j.to_non_ad());
        for p in group.participants {
            let mine = [Some(&p.jid), p.lid.as_ref(), p.phone_number.as_ref()]
                .into_iter()
                .flatten()
                .any(|id| Some(id) == own_lid.as_ref() || Some(id) == own_pn.as_ref());
            let member = p.lid.as_ref().filter(|v| v.is_lid()).unwrap_or(&p.jid);
            if !(member.is_pn() || member.is_lid()) || target(&member.to_string()).is_none() {
                return None;
            }
            let phone = if p.jid.is_pn() {
                Some(&p.jid)
            } else {
                p.phone_number.as_ref()
            }
            .filter(|v| v.is_pn() && target(&v.to_string()).is_some())
            .map(ToString::to_string)
            .unwrap_or_default();
            writeln!(
                out,
                "{}\t{}\t{}{}",
                member,
                phone,
                u8::from(p.is_admin() || p.is_super_admin()),
                if mine { "\tself" } else { "" }
            )
            .ok()?;
        }
        writeln!(out).ok()?;
        writeln!(
            out,
            "{}",
            group.subject.unwrap_or_default().replace(['\r', '\n'], " ")
        )
        .ok()?;
        out.push_str(&group.description.unwrap_or_default());
        result.about = Some(out);
        return Some(result);
    }
    let route = match kind {
        1 | 2 if jid.is_group() => ProfilePictureTarget::Group(&jid),
        1 | 2 => ProfilePictureTarget::Contact(&jid),
        3 | 4 if jid.is_group() => ProfilePictureTarget::Community(&jid),
        _ => return None,
    };
    let size = if matches!(kind, 2 | 4) {
        ProfilePictureType::Full
    } else {
        ProfilePictureType::Preview
    };
    picture(
        client,
        ProfilePictureRequest::new(route, size).common_gid(common_group.as_ref()),
        "",
        Profile::default(),
    )
    .await
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_profile(
    mut env: JNIEnv,
    _: JObject,
    index: i32,
    handle: i64,
    raw: JString,
    kind: i32,
    group: JString,
) -> jni::sys::jobject {
    let none = std::ptr::null_mut();
    guard(index, Some(handle), none, || {
        let mut run = || {
            let jid = target(&string(&mut env, &raw)?)?;
            let group = string(&mut env, &group)?;
            let common_group = if group.is_empty() {
                None
            } else if !jid.is_group() && matches!(kind, 1 | 2) {
                Some(target(&group).filter(|id| id.is_group())?)
            } else {
                return None;
            };
            let result = RUNTIME.as_ref().ok()?.block_on(async {
                let client = slot(index).ok()?.lock().await.online(handle)?;
                tokio::time::timeout(
                    std::time::Duration::from_secs(12),
                    read(&client, jid, kind, common_group),
                )
                .await
                .ok()?
            })?;
            result.into_java(&mut env).ok()
        };
        run().unwrap_or(none)
    })
}

#[test]
fn rejects_device_system_and_broadcast_profile_requests() {
    for id in [
        "0@s.whatsapp.net",
        "status@broadcast",
        "123:2@s.whatsapp.net",
        "",
        "name@lid",
    ] {
        assert!(target(id).is_none());
    }
    for id in ["123@lid", "123@s.whatsapp.net", "123-456@g.us"] {
        assert!(target(id).is_some());
    }
}
