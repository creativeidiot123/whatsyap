//! One entry point for requests that need an answer and have no place in the message queue.
use crate::jni_api::{RUNTIME, guard, string};
use crate::profile::Profile;
use crate::{Client, Jid, channels, slot, status};
use jni::JNIEnv;
use jni::objects::{JObject, JString};
use serde::Deserialize;
use serde_json::{Value, json};
use std::sync::Arc;
use std::time::Duration;
use whatsapp_rust::ErrorChainExt;
use whatsapp_rust::features::{CommunityError, CommunitySubgroup, GroupOverview, SubgroupKind};
use whatsapp_rust::wacore::iq::groups::JoinGroupResult;
use whatsapp_rust::wacore::types::message_ref::MessageId;
use whatsapp_rust::wacore_binary::JidExt;

#[derive(Deserialize)]
#[serde(tag = "do", rename_all = "snake_case")]
enum Ask {
    /// Asks the phone. The messages arrive later, as history.
    Older {
        chat: String,
        id: String,
        mine: bool,
        at: i64,
    },
    Vote {
        chat: String,
        id: String,
        creator: String,
        options: Vec<String>,
    },
    Audience {
        contacts: Vec<String>,
    },
    PostStatus {
        id: String,
        text: String,
        background: u32,
        font: i32,
        contacts: Vec<String>,
    },
    DeleteStatus {
        id: String,
        contacts: Vec<String>,
    },
    LikeStatus {
        id: String,
        author: String,
        emoji: String,
    },
    /// The communities this account is in, and which of its groups belong to them.
    Communities,
    /// Every group of one community, also those this account hasn't joined.
    Subgroups {
        community: String,
    },
    /// Joins a group of a community this account is in.
    JoinSubgroup {
        community: String,
        group: String,
        announcements: bool,
    },
    Channels,
    FindChannel {
        link: String,
    },
    Posts {
        channel: String,
        before: Option<u64>,
    },
    Follow {
        channel: String,
        on: bool,
    },
    Publish {
        channel: String,
        text: String,
    },
    React {
        channel: String,
        post: u64,
        emoji: String,
    },
    CreateChannel {
        name: String,
        about: String,
    },
}

const OLDER_COUNT: i32 = 50;

fn person(raw: &str) -> Option<Jid> {
    raw.parse::<Jid>().ok().filter(|j| j.is_pn() || j.is_lid())
}

fn chat(raw: &str) -> Option<Jid> {
    raw.parse::<Jid>()
        .ok()
        .filter(|j| j.is_pn() || j.is_lid() || j.is_group())
}

fn emoji(raw: &str) -> bool {
    raw.len() <= 64 && !raw.contains('\n')
}

async fn answer(client: &Arc<Client>, ask: Ask) -> Option<Value> {
    match ask {
        Ask::Older {
            chat: c,
            id,
            mine,
            at,
        } => {
            client
                .fetch_message_history(&chat(&c)?, &id, mine, at, OLDER_COUNT)
                .await
                .ok()?;
            Some(json!(true))
        }
        Ask::Vote {
            chat: c,
            id,
            creator,
            options,
        } => vote(client, &chat(&c)?, &id, &creator, &options).await,
        Ask::Audience { contacts } => {
            let (count, mode) = status::summary(client, &contacts);
            Some(json!({ "count": count, "mode": mode }))
        }
        Ask::PostStatus {
            id,
            text,
            background,
            font,
            contacts,
        } => {
            let post = status::TextPost {
                id: &id,
                text: &text,
                background,
                font,
            };
            let posted = status::post_text(client, post, &contacts).await;
            Some(posted.map_or(json!("refused"), |sure| json!(sure)))
        }
        Ask::DeleteStatus { id, contacts } => {
            Some(json!(status::delete(client, &id, &contacts).await?))
        }
        Ask::LikeStatus {
            id,
            author,
            emoji: e,
        } if emoji(&e) => {
            let (all, author) = (Jid::status_broadcast(), person(&author)?);
            let id = MessageId::new(id).ok()?;
            let target = whatsapp_rust::MessageRef::new(&all, id, Some(&author), false).ok()?;
            client.send_reaction(&target, &e).await.ok()?;
            Some(json!(true))
        }
        Ask::Communities => {
            // One request, however many groups there are. It leaves members out.
            match client.groups().list_participating().await {
                Ok(groups) => Some(groups.iter().filter_map(community).collect()),
                Err(error) => wait(&error),
            }
        }
        Ask::Subgroups { community } => {
            let id = chat(&community).filter(|j| j.is_group())?;
            let groups = match client.community().get_subgroups(&id).await {
                Ok(groups) => groups,
                Err(error) => return wait(&error),
            };
            // A hidden group is not meant to be seen by people outside it.
            let shown = groups.iter().filter(|g| !g.is_hidden_group);
            Some(shown.map(subgroup).collect())
        }
        Ask::JoinSubgroup {
            community,
            group,
            announcements,
        } => {
            let parent = chat(&community).filter(|j| j.is_group())?;
            let group = chat(&group).filter(|j| j.is_group())?;
            let kind = if announcements {
                SubgroupKind::Announcement
            } else {
                SubgroupKind::Regular
            };
            let result = client
                .community()
                .join_subgroup_with_kind(&parent, &group, kind)
                .await;
            joined(result)
        }
        other => channel(client, other).await,
    }
}

/// How long the server wants to be left alone, when that is why it refused.
fn wait(error: &impl ErrorChainExt) -> Option<Value> {
    let mut limit = Profile::default();
    limit
        .rejected(error)
        .then(|| json!({ "wait": limit.backoff }))
}

/// `None` when nobody knows whether the join went through.
fn joined(result: Result<JoinGroupResult, CommunityError>) -> Option<Value> {
    match result {
        Ok(JoinGroupResult::Joined(_)) => Some(json!("joined")),
        Ok(JoinGroupResult::PendingApproval(_)) => Some(json!("pending")),
        Err(error) => wait(&error).or_else(|| {
            let code = error.server_rejection()?.code;
            (400..500).contains(&code).then(|| json!("refused"))
        }),
    }
}

fn subgroup(group: &CommunitySubgroup) -> Value {
    json!({
        "id": group.id.to_non_ad_string(),
        "title": group.subject,
        "announcements": group.is_default_sub_group,
        "members": group.participant_count.unwrap_or_default(),
    })
}

/// A community or one of its groups. `None` for a group that stands alone.
fn community(group: &GroupOverview) -> Option<Value> {
    let parent = group.parent_group_jid().map(Jid::to_non_ad_string);
    (group.is_parent_group() || parent.is_some()).then(|| {
        json!({
            "id": group.id.to_non_ad_string(),
            "title": group.subject.as_deref().unwrap_or_default(),
            "parent": parent.unwrap_or_default(),
            "announcements": group.is_default_sub_group(),
            "members": group.participant_count.unwrap_or_default(),
        })
    })
}

async fn channel(client: &Client, ask: Ask) -> Option<Value> {
    match ask {
        Ask::Channels => channels::list(client).await,
        Ask::FindChannel { link } => channels::find(client, &link).await,
        Ask::Posts { channel, before } => {
            channels::posts(client, &channels::target(&channel)?, before).await
        }
        Ask::Follow { channel, on } => {
            channels::follow(client, &channels::target(&channel)?, on).await
        }
        Ask::Publish { channel, text } => {
            channels::publish(client, &channels::target(&channel)?, &text).await
        }
        Ask::React {
            channel,
            post,
            emoji: e,
        } if emoji(&e) => {
            client
                .newsletter()
                .send_reaction_raw(&channels::target(&channel)?, post, &e)
                .await
                .ok()?;
            Some(json!(true))
        }
        Ask::CreateChannel { name, about } => channels::create(client, &name, &about).await,
        _ => None,
    }
}

async fn vote(
    client: &Client,
    chat: &Jid,
    id: &str,
    creator: &str,
    options: &[String],
) -> Option<Value> {
    let creator = match creator {
        "" => client.lid().or_else(|| client.pn())?.to_non_ad(),
        other => person(other)?,
    };
    if options.len() > 12 {
        return None;
    }
    let secret = crate::incoming::poll_secret(client, chat, &creator, id).await?;
    client
        .polls()
        .vote_raw(chat, id, &creator, &secret, options)
        .await
        .ok()?;
    Some(json!(true))
}

// SAFETY: WebNative.ask(int, long, String) returns a local String or null.
// Never hold the slot lock over a server request.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_ask(
    mut env: JNIEnv,
    _: JObject,
    index: i32,
    handle: i64,
    request: JString,
) -> jni::sys::jstring {
    let none = std::ptr::null_mut();
    guard(index, Some(handle), none, || {
        let mut run = || {
            let ask = serde_json::from_str(&string(&mut env, &request)?).ok()?;
            let reply = RUNTIME.as_ref().ok()?.block_on(async {
                let client = slot(index).ok()?.lock().await.online(handle)?;
                tokio::time::timeout(Duration::from_secs(30), answer(&client, ask))
                    .await
                    .ok()?
            })?;
            env.new_string(reply.to_string()).ok().map(|s| s.into_raw())
        };
        run().unwrap_or(none)
    })
}

#[test]
fn requests_are_read_strictly() {
    let read = |raw| serde_json::from_str::<Ask>(raw).is_ok();
    assert!(read(r#"{"do":"channels"}"#));
    assert!(read(
        r#"{"do":"posts","channel":"1@newsletter","before":null}"#
    ));
    assert!(read(
        r#"{"do":"older","chat":"1@g.us","id":"x","mine":false,"at":5}"#
    ));
    assert!(read(r#"{"do":"subgroups","community":"1@g.us"}"#));
    assert!(!read(r#"{"do":"subgroups"}"#));
    assert!(read(
        r#"{"do":"join_subgroup","community":"1@g.us","group":"2@g.us","announcements":false}"#
    ));
    assert!(!read(r#"{"do":"join_subgroup","group":"2@g.us"}"#));
    assert!(!read(r#"{"do":"older","chat":"1@g.us"}"#));
    assert!(!read(r#"{"do":"delete_account"}"#));
    assert!(chat("1@newsletter").is_none() && person("1@g.us").is_none());
    assert!(channels::target("1@g.us").is_none());
    for link in [
        "https://whatsapp.com/channel/0029Va/",
        "https://whatsapp.com/channel/0029Va/123?x=1",
        " 0029Va ",
    ] {
        assert_eq!(channels::invite(link), Some("0029Va"), "{link}");
    }
    for link in [
        "https://example.org/0029Va",
        "",
        "https://whatsapp.com/channel/",
    ] {
        assert_eq!(channels::invite(link), None, "{link}");
    }
}

#[test]
fn a_join_says_whether_we_are_in_or_waiting() {
    use whatsapp_rust::IqError;
    use whatsapp_rust::wacore::request::IqError::ServerError;
    let group: Jid = "2@g.us".parse().unwrap();
    assert_eq!(
        joined(Ok(JoinGroupResult::Joined(group.clone()))),
        Some(json!("joined"))
    );
    assert_eq!(
        joined(Ok(JoinGroupResult::PendingApproval(group))),
        Some(json!("pending"))
    );
    let rejected = |code, backoff| {
        joined(Err(CommunityError::Iq(IqError::Unclassified(
            ServerError {
                code,
                text: String::new(),
                error_type: None,
                backoff,
            },
        ))))
    };
    assert_eq!(rejected(403, None), Some(json!("refused")));
    assert_eq!(rejected(429, None), Some(json!({ "wait": 900 })));
    assert_eq!(rejected(503, Some(120)), Some(json!({ "wait": 120 })));
    assert_eq!(rejected(500, None), None);
    // The request never reached a server that could refuse it, so the outcome is open.
    assert_eq!(
        joined(Err(CommunityError::InvalidRequest("x".into()))),
        None
    );
}

#[test]
fn only_groups_of_a_community_are_listed() {
    use whatsapp_rust::features::GroupMetadata;
    let group = |id: &str, change: fn(&mut GroupMetadata)| {
        let mut meta = GroupMetadata::new(id.parse().unwrap());
        change(&mut meta);
        community(&GroupOverview::from(&meta))
    };
    assert_eq!(group("1@g.us", |_| {}), None);
    let parent = group("2@g.us", |m| {
        m.is_parent_group = true;
        m.subject = Some("Town".into());
        m.participant_count = Some(40);
    });
    assert_eq!(
        parent,
        Some(
            json!({"id": "2@g.us", "title": "Town", "parent": "", "announcements": false, "members": 40})
        )
    );
    let child = group("3@g.us", |m| {
        m.parent_group_jid = Some("2@g.us".parse().unwrap());
        m.is_default_sub_group = true;
    })
    .unwrap();
    assert_eq!(
        (&child["parent"], &child["announcements"]),
        (&json!("2@g.us"), &json!(true))
    );
}
