//! Posting updates. The phone decides who may see them, and this follows its choice.
use crate::{Client, Jid};
use std::collections::HashSet;
use whatsapp_rust::features::{StatusPrivacySetting, StatusSendOptions};
use whatsapp_rust::wacore::types::message_ref::MessageId;
use whatsapp_rust::waproto::whatsapp::message::extended_text_message::FontType;
use whatsapp_rust::waproto::whatsapp::sync_action_value::status_privacy_action::StatusDistributionMode as Mode;

/// More people than this never fits one update, and no honest address book is larger.
const MAX_AUDIENCE: usize = 5000;

fn people<'a>(names: impl IntoIterator<Item = &'a String>) -> Vec<Jid> {
    let mut seen = HashSet::new();
    names
        .into_iter()
        .filter_map(|n| n.parse::<Jid>().ok())
        .filter(|j| j.is_pn() || j.is_lid())
        .map(|j| j.to_non_ad())
        .filter(|j| seen.insert(j.to_string()))
        .take(MAX_AUDIENCE)
        .collect()
}

/// The rule by itself: `mode` is `None` until the phone has sent its choice.
fn choose(
    mode: Option<Mode>,
    listed: &[String],
    contacts: &[String],
) -> Option<(Vec<Jid>, StatusPrivacySetting)> {
    let listed = people(listed);
    let (people, privacy) = match mode {
        None | Some(Mode::CONTACTS) => (people(contacts), StatusPrivacySetting::Contacts),
        Some(Mode::ALLOW_LIST) => (listed, StatusPrivacySetting::AllowList),
        Some(Mode::DENY_LIST) => (
            people(contacts)
                .into_iter()
                .filter(|j| !listed.contains(j))
                .collect(),
            StatusPrivacySetting::DenyList,
        ),
        // Lists this app can't read. Guessing would show the update to the wrong people.
        _ => return None,
    };
    (!people.is_empty()).then_some((people, privacy))
}

pub(crate) fn audience(
    client: &Client,
    contacts: &[String],
) -> Option<(Vec<Jid>, StatusPrivacySetting)> {
    let saved = client.status().audience();
    let listed = saved.as_ref().map(|s| s.user_jid.as_slice());
    let mode = match &saved {
        // A mode this version has no name for is as unreadable as a custom list.
        Some(s) => Some(s.mode.as_ref()?.as_known()?),
        None => None,
    };
    choose(mode, listed.unwrap_or_default(), contacts)
}

/// What the composer shows before posting: how many people, and whether the phone told us so.
pub(crate) fn summary(client: &Client, contacts: &[String]) -> (usize, &'static str) {
    let known = client.status().audience().is_some();
    match audience(client, contacts) {
        Some((people, StatusPrivacySetting::AllowList)) => (people.len(), "only"),
        Some((people, StatusPrivacySetting::DenyList)) => (people.len(), "except"),
        Some((people, _)) if known => (people.len(), "contacts"),
        Some((people, _)) => (people.len(), "unknown"),
        None if known => (0, "unsupported"),
        None => (0, "nobody"),
    }
}

pub(crate) struct TextPost<'a> {
    pub id: &'a str,
    pub text: &'a str,
    pub background: u32,
    pub font: i32,
}

/// `Some(false)` when the outcome is unknown: the update may be out.
pub(crate) async fn post_text(
    client: &Client,
    post: TextPost<'_>,
    contacts: &[String],
) -> Option<bool> {
    if post.text.trim().is_empty() || post.text.chars().count() > 700 {
        return None;
    }
    let font = match post.font {
        1 => FontType::SYSTEM_BOLD,
        2 => FontType::FB_SCRIPT,
        3 => FontType::COURIERPRIME_BOLD,
        _ => FontType::SYSTEM,
    };
    let (people, privacy) = audience(client, contacts)?;
    let options = StatusSendOptions::default()
        .with_message_id(MessageId::new(post.id).ok()?)
        .with_privacy(privacy);
    let sent = client
        .status()
        .send_text(post.text, post.background, font, &people, options)
        .await;
    Some(sent.is_ok())
}

pub(crate) async fn delete(client: &Client, id: &str, contacts: &[String]) -> Option<bool> {
    let (people, privacy) = audience(client, contacts)?;
    let options = StatusSendOptions::default().with_privacy(privacy);
    let id = MessageId::new(id).ok()?;
    client.status().revoke(id, &people, options).await.ok()?;
    Some(true)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_update_only_reaches_the_people_the_phone_allows() {
        let list = |names: &[&str]| {
            names
                .iter()
                .map(|n| format!("{n}@s.whatsapp.net"))
                .collect()
        };
        let contacts: Vec<String> = list(&["111", "222", "333", "111"]);
        let listed: Vec<String> = list(&["222"]);
        let sees = |mode| {
            choose(mode, &listed, &contacts)
                .map(|(p, _)| p.iter().map(|j| j.user.to_string()).collect::<Vec<_>>())
        };
        assert_eq!(sees(Some(Mode::CONTACTS)).unwrap(), ["111", "222", "333"]);
        assert_eq!(sees(Some(Mode::ALLOW_LIST)).unwrap(), ["222"]);
        assert_eq!(sees(Some(Mode::DENY_LIST)).unwrap(), ["111", "333"]);
        assert!(sees(Some(Mode::CLOSE_FRIENDS)).is_none());
        assert!(sees(Some(Mode::CUSTOM_LIST)).is_none());
        assert!(choose(Some(Mode::CONTACTS), &[], &[]).is_none());
        assert!(choose(Some(Mode::CONTACTS), &[], &["1@g.us".into()]).is_none());
    }
}
