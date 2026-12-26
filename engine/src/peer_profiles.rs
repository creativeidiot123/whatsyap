use crate::incoming::{alias, trim_bounded};
use crate::jni_api::{RUNTIME, guard, string};
use crate::profile::{Profile, picture, subgroup_picture};
use crate::{Client, Jid, JidExt, slot};
use jni::JNIEnv;
use jni::objects::{JObject, JString};
use std::collections::HashSet;
use std::fmt::Write;
use whatsapp_rust::features::{GroupMetadata, GroupParticipant, PictureType};
use whatsapp_rust::wacore::iq::usync::UserInfo;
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

/// Text that fits in one column of a line.
fn column(raw: &str) -> String {
    trim_bounded(raw, 256).replace(['\t', '\r', '\n'], " ")
}

/// What to call a member nobody here has a name for: a username, or the number with its middle hidden.
fn label(member: &GroupParticipant) -> String {
    if let Some(name) = member.username.as_deref().filter(|n| !n.trim().is_empty()) {
        return format!("@{}", column(name));
    }
    let details = member.details.as_deref();
    column(
        details
            .and_then(|d| d.display_name.as_deref())
            .unwrap_or_default(),
    )
}

/// One line about who this is, then the about text, which is empty when it is private.
fn person(asked: &Jid, user: &UserInfo) -> String {
    let pick = |fits: fn(&Jid) -> bool| {
        [
            Some(asked),
            Some(&user.jid),
            user.pn_jid.as_ref(),
            user.lid.as_ref(),
        ]
        .into_iter()
        .flatten()
        .find(|id| fits(id))
        .map(Jid::to_non_ad_string)
        .unwrap_or_default()
    };
    let business = user.verified_name.as_ref().and_then(|v| v.name.as_deref());
    let about = match &user.status_error {
        None => user.status.as_deref().filter(|s| s.len() <= 4096),
        Some(_) => None,
    };
    format!(
        "user\t{}\t{}\t{}\t{}\n{}",
        pick(Jid::is_pn),
        pick(Jid::is_lid),
        column(business.unwrap_or_default()),
        column(user.username.as_deref().unwrap_or_default()),
        about.unwrap_or_default()
    )
}

/// The server often names members of a group only by their hidden address. The engine may still
/// know their number. A stale match must not name the wrong person, so it counts only when both
/// directions agree and no other member has that number.
async fn add_known_phones(client: &Client, group: &mut GroupMetadata) {
    let mut taken: HashSet<Jid> = HashSet::new();
    let mut open = Vec::new();
    for (index, member) in group.participants.iter().enumerate() {
        match &member.phone_number {
            Some(phone) => {
                taken.insert(phone.to_non_ad());
            }
            None if member.jid.is_pn() => {
                taken.insert(member.jid.to_non_ad());
            }
            None => open.push(index),
        }
    }
    client.groups().resolve_participant_addresses(group).await;
    for index in open {
        let member = &mut group.participants[index];
        let Some(phone) = member.phone_number.take() else {
            continue;
        };
        let phone = phone.to_non_ad();
        let agreed = alias(client, &member.jid).await == Some(phone.to_string());
        if agreed && taken.insert(phone.clone()) {
            member.phone_number = Some(phone);
        }
    }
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
            result.about = Some(person(&jid, user));
            return Some(result);
        }
        let mut result = Profile::default();
        let mut group = match client.groups().fetch_metadata(&jid).await {
            Ok(group) => group,
            Err(e) => return result.rejected(&e).then_some(result),
        };
        if group.id != jid {
            return None;
        }
        add_known_phones(client, &mut group).await;
        // Only server identifiers, flags and one-line labels precede the blank line. Free text follows it.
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
                "{}\t{}\t{}\t{}\t{}",
                member,
                phone,
                u8::from(p.is_admin() || p.is_super_admin()),
                if mine { "self" } else { "" },
                label(&p)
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
    if let Some(community) = common_group.as_ref().filter(|_| jid.is_group()) {
        let size = if kind == 2 {
            PictureType::Image
        } else {
            PictureType::Preview
        };
        return subgroup_picture(client, community, &jid, size).await;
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
            } else if matches!(kind, 1 | 2) {
                // For a group this is its community, for a person a group we share.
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

#[test]
fn a_label_stays_on_one_line_and_prefers_the_username() {
    let mut member = GroupParticipant::new("7@lid".parse().unwrap());
    assert_eq!(label(&member), "");
    member.username = Some("ana\tb\nc".into());
    assert_eq!(label(&member), "@ana b c");
}

#[tokio::test]
async fn only_a_match_that_works_both_ways_names_a_member() {
    use whatsapp_rust::bot::Bot;
    use whatsapp_rust::lid_pn_cache::LearningSource;
    use whatsapp_rust::store::{SqliteDatabase, SqliteDatabaseConfig};
    let dir = std::env::temp_dir().join(format!("roster-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir(&dir).unwrap();
    let path = dir.join("roster.db");
    let config = SqliteDatabaseConfig::default().with_read_pool_size(1);
    let db = SqliteDatabase::open(path.to_str().unwrap(), config)
        .await
        .unwrap();
    let bot = Bot::builder()
        .with_backend(db.store(1))
        .build()
        .await
        .unwrap();
    let client = bot.client();
    // The second address took over the number of the first one.
    for (lid, pn) in [("11", "491"), ("12", "491"), ("13", "493"), ("14", "494")] {
        client
            .add_lid_pn_mapping(lid, pn, LearningSource::Usync)
            .await
            .unwrap();
    }
    let mut group = GroupMetadata::new("1@g.us".parse().unwrap());
    group.addressing_mode = whatsapp_rust::types::message::AddressingMode::Lid;
    group.participants = [
        "11@lid",
        "12@lid",
        "13@lid",
        "14@lid",
        "15@lid",
        "494@s.whatsapp.net",
    ]
    .map(|id| GroupParticipant::new(id.parse().unwrap()))
    .into();
    add_known_phones(&client, &mut group).await;
    let phones: Vec<_> = group
        .participants
        .iter()
        .map(|m| m.phone_number.as_ref().map(|p| p.user.to_string()))
        .collect();
    let known = |n: &str| Some(n.to_owned());
    assert_eq!(phones, [None, known("491"), known("493"), None, None, None]);
    drop(bot);
    drop(db);
    std::fs::remove_dir_all(dir).unwrap();
}
