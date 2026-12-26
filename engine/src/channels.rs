//! Channels are read straight from the server and never stored, so there is nothing to sync.
use crate::{Client, Jid};
use base64::{Engine, prelude::BASE64_STANDARD};
use serde_json::{Value, json};
use whatsapp_rust::features::{NewsletterMessage, NewsletterMetadata, NewsletterRole};
use whatsapp_rust::prelude::MessageBuilderExt;
use whatsapp_rust::proto_helpers::MessageExt;
use whatsapp_rust::wacore_binary::JidExt;
use whatsapp_rust::waproto::whatsapp::Message;

const PAGE: u32 = 30;

pub(crate) fn target(raw: &str) -> Option<Jid> {
    raw.parse::<Jid>().ok().filter(JidExt::is_newsletter)
}

fn about(channel: &NewsletterMetadata) -> Value {
    json!({
        "id": channel.jid.to_string(),
        "name": channel.name,
        "about": channel.description.as_deref().unwrap_or_default(),
        "followers": channel.subscriber_count,
        "invite": channel.invite_code.as_deref().unwrap_or_default(),
        "role": match channel.role {
            Some(NewsletterRole::Owner | NewsletterRole::Admin) => "admin",
            Some(NewsletterRole::Subscriber) => "follower",
            _ => "guest",
        },
        "muted": channel.muted == Some(true),
    })
}

fn post(m: &NewsletterMessage) -> Option<Value> {
    // A deleted post keeps its envelope and loses its content.
    let base = m.message.as_ref()?.get_base_message();
    let media = crate::media::attachment(base, true).map(|a| {
        json!({
            "mime": a.mime, "name": a.name, "caption": a.caption, "seconds": a.seconds,
            "ticket": BASE64_STANDARD.encode(&a.ticket), "preview": BASE64_STANDARD.encode(a.preview),
        })
    });
    let text = base.text_content().unwrap_or_default();
    let note = if text.is_empty() {
        crate::incoming::describe(base).unwrap_or_default()
    } else {
        String::new()
    };
    if text.is_empty() && note.is_empty() && media.is_none() {
        return None;
    }
    Some(json!({
        "id": m.message_id.as_ref().map(ToString::to_string).unwrap_or_default(),
        "server": m.server_id,
        "at": m.timestamp.saturating_mul(1000),
        "text": text, "note": note, "media": media,
        "views": m.views_count.unwrap_or_default(),
        "reactions": m.reactions.iter().map(|r| json!([r.code, r.count])).collect::<Vec<_>>(),
    }))
}

pub(crate) async fn list(client: &Client) -> Option<Value> {
    let all = client.newsletter().list_subscribed().await.ok()?;
    Some(all.iter().map(about).collect())
}

/// The code in an invite link, in a link to one post, or by itself.
pub(crate) fn invite(raw: &str) -> Option<&str> {
    let link = raw.trim().split(['?', '#']).next()?;
    let code = match link.split_once("/channel/") {
        Some((_, rest)) => rest.split('/').next()?,
        None => link,
    };
    let plain = |b: u8| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_');
    ((1..=64).contains(&code.len()) && code.bytes().all(plain)).then_some(code)
}

pub(crate) async fn find(client: &Client, raw: &str) -> Option<Value> {
    let found = client
        .newsletter()
        .get_metadata_by_invite(invite(raw)?)
        .await;
    found.ok().as_ref().map(about)
}

pub(crate) async fn posts(client: &Client, channel: &Jid, before: Option<u64>) -> Option<Value> {
    let found = client
        .newsletter()
        .get_messages(channel, PAGE, before)
        .await
        .ok()?;
    let oldest = found.iter().map(|m| m.server_id).min();
    Some(json!({
        "posts": found.iter().filter_map(post).collect::<Vec<_>>(),
        "before": oldest.filter(|_| found.len() >= PAGE as usize),
    }))
}

pub(crate) async fn follow(client: &Client, channel: &Jid, on: bool) -> Option<Value> {
    if on {
        client.newsletter().join(channel).await.ok()?;
    } else {
        client.newsletter().leave(channel).await.ok()?;
    }
    Some(json!(true))
}

/// `false` when the outcome is unknown: the post may be out.
pub(crate) async fn publish(client: &Client, channel: &Jid, text: &str) -> Option<Value> {
    if text.trim().is_empty() || text.len() > 65536 {
        return None;
    }
    let sent = client.send_message(channel.clone(), Message::text(text));
    Some(json!(sent.await.is_ok()))
}

pub(crate) async fn create(client: &Client, name: &str, about_it: &str) -> Option<Value> {
    if name.trim().is_empty() || name.chars().count() > 100 || about_it.chars().count() > 2048 {
        return None;
    }
    let description = (!about_it.trim().is_empty()).then_some(about_it);
    let made = client.newsletter().create(name.trim(), description).await;
    made.ok().as_ref().map(about)
}
