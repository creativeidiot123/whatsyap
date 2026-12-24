//! Records that are not plain messages: notices, chat settings and group receipts.
use super::*;
use whatsapp_rust::types::events::GroupUpdate;
use whatsapp_rust::wacore::stanza::groups::{
    GroupNotificationAction as Action, GroupParticipantInfo,
};
use whatsapp_rust::wacore::types::message::EditAttribute;

pub(super) const LOCK: u8 = 64;
pub(super) const TIMER: u8 = 65;
/// Deleted only for this account, from another device.
pub(super) const HIDE: u8 = 66;
/// Read on another device, up to this message.
pub(super) const READ_SELF: u8 = 67;
const MEMBER_RECEIPT: u8 = 68;

const GROUP: u8 = 1;
/// The body is `code\nvalue...` and Kotlin picks the words.
const NOTICE: u8 = 2;
/// On a revoke or an edit: sent by this account.
const MINE: u8 = 2;
/// On a revoke: the server vouched for a group admin.
const ADMIN: u8 = 4;
/// Bits 3 to 7 of a message hold how often it was forwarded.
const FORWARD_SHIFT: u8 = 3;

/// WhatsApp's own default. Used when a disappearing message does not state its
/// timer, so it is neither kept forever nor able to block the whole batch.
pub(super) const FALLBACK_TIMER: u32 = 604_800;

/// Ten years. The number comes from the sender, and Kotlin does arithmetic with it.
const MAX_TIMER: u32 = 315_360_000;

pub(super) fn timer(seconds: u32) -> String {
    seconds.min(MAX_TIMER).to_string()
}

fn bit(on: bool, flag: u8) -> u8 {
    if on { flag } else { 0 }
}

pub(super) fn message_flags(info: &MessageInfo, base: &Message, kind: u8, notice: bool) -> u8 {
    let group = bit(info.source.chat.is_group(), GROUP);
    match kind {
        0 | 1 => {
            let score = base.context_info().map_or(0, |c| {
                let score = c.forwarding_score.unwrap_or_default().min(31);
                score.max(u32::from(c.is_forwarded == Some(true)))
            });
            group | bit(notice, NOTICE) | ((score as u8) << FORWARD_SHIFT)
        }
        2 | 14 => {
            let admin = info.edit == EditAttribute::AdminRevoke && info.source.chat.is_group();
            group | bit(info.source.is_from_me, MINE) | bit(kind == 2 && admin, ADMIN)
        }
        _ => group,
    }
}

fn notice(code: &str, values: &[&str]) -> String {
    let mut out = code.to_owned();
    for value in values {
        out.push('\n');
        out.push_str(&trim_bounded(value, 1024).replace(['\n', '\r'], " "));
    }
    out
}

/// What to show when a message has no text of its own. `None` is protocol traffic.
pub(super) fn describe(m: &Message) -> Option<String> {
    let plain = |code| Some(notice(code, &[]));
    if m.image_message.is_set() {
        plain("photo")
    } else if m.video_message.is_set() || m.ptv_message.is_set() {
        plain("video")
    } else if m.audio_message.is_set() {
        plain("audio")
    } else if m.document_message.is_set() {
        plain("document")
    } else if m.sticker_message.is_set() || m.lottie_sticker_message.is_set() {
        plain("sticker")
    } else if let Some(l) = m.location_message.as_option() {
        let name = l
            .name
            .as_deref()
            .or(l.address.as_deref())
            .unwrap_or_default();
        match (l.degrees_latitude, l.degrees_longitude) {
            (Some(lat), Some(lng)) if lat.is_finite() && lng.is_finite() => {
                Some(notice("location", &[&format!("{lat:.6},{lng:.6}"), name]))
            }
            _ => Some(notice("location", &["", name])),
        }
    } else if m.live_location_message.is_set() {
        plain("live_location")
    } else if let Some(c) = m.contact_message.as_option() {
        Some(notice(
            "contact",
            &[c.display_name.as_deref().unwrap_or_default()],
        ))
    } else if let Some(c) = m.contacts_array_message.as_option() {
        Some(notice(
            "contact",
            &[c.display_name.as_deref().unwrap_or_default()],
        ))
    } else if let Some(poll) = [
        &m.poll_creation_message,
        &m.poll_creation_message_v2,
        &m.poll_creation_message_v3,
        &m.poll_creation_message_v5,
    ]
    .into_iter()
    .find_map(|p| p.as_option())
    {
        let mut values = vec![poll.name.as_deref().unwrap_or_default()];
        values.extend(
            poll.options
                .iter()
                .take(12)
                .filter_map(|o| o.option_name.as_deref()),
        );
        Some(notice("poll", &values))
    } else if m.poll_creation_message_v4.is_set() || m.poll_creation_message_v6.is_set() {
        plain("poll")
    } else if let Some(e) = m.event_message.as_option() {
        let start = e.start_time.unwrap_or_default().to_string();
        Some(notice(
            "event",
            &[e.name.as_deref().unwrap_or_default(), &start],
        ))
    } else if let Some(g) = m.group_invite_message.as_option() {
        Some(notice(
            "invite",
            &[g.group_name.as_deref().unwrap_or_default()],
        ))
    } else if m.call_log_messsage.is_set() || m.scheduled_call_creation_message.is_set() {
        plain("call")
    } else if m.send_payment_message.is_set()
        || m.request_payment_message.is_set()
        || m.payment_invite_message.is_set()
        || m.invoice_message.is_set()
    {
        plain("payment")
    } else if m.template_message.is_set()
        || m.interactive_message.is_set()
        || m.buttons_message.is_set()
        || m.list_message.is_set()
        || m.product_message.is_set()
        || m.order_message.is_set()
        || m.sticker_pack_message.is_set()
        || m.newsletter_admin_invite_message.is_set()
        || m.highly_structured_message.is_set()
        || m.rich_response_message.is_set()
        || m.music_message.is_set()
        || m.audio_sticker_message.is_set()
        || m.request_location_message.is_set()
    {
        plain("unsupported")
    } else {
        None
    }
}

/// Menus and buttons can't be used here, but their text can be read.
pub(super) fn business_text(m: &Message) -> Option<&str> {
    let list = m.list_message.as_option();
    m.buttons_message
        .as_option()
        .and_then(|b| b.content_text.as_deref())
        .or_else(|| list.and_then(|l| l.description.as_deref().or(l.title.as_deref())))
        .or_else(|| {
            m.interactive_message
                .as_option()?
                .body
                .as_option()?
                .text
                .as_deref()
        })
        .filter(|t| !t.trim().is_empty())
}

fn names(people: &[GroupParticipantInfo]) -> String {
    // A mass change still fits one line. The count tells Kotlin how many more there are.
    people
        .iter()
        .take(20)
        .map(|p| p.jid.to_non_ad_string())
        .collect::<Vec<_>>()
        .join(",")
}

/// The timeline line for a group change, or `None` when WhatsApp shows nothing.
fn group_notice(update: &GroupUpdate) -> Option<String> {
    let people = |code, list: &[GroupParticipantInfo]| {
        (!list.is_empty()).then(|| notice(code, &[&names(list), &list.len().to_string()]))
    };
    let actor = update.participant.as_ref().map(Jid::to_non_ad);
    match &*update.action {
        Action::Add { participants, .. } => {
            let joined = participants.len() == 1
                && (actor.is_none() || actor == Some(participants[0].jid.to_non_ad()));
            people(
                if joined { "group_join" } else { "group_add" },
                participants,
            )
        }
        Action::Remove { participants, .. } => {
            let left = participants.len() == 1
                && (actor.is_none() || actor == Some(participants[0].jid.to_non_ad()));
            people(
                if left { "group_leave" } else { "group_remove" },
                participants,
            )
        }
        Action::Promote { participants, .. } => people("group_promote", participants),
        Action::Demote { participants, .. } => people("group_demote", participants),
        Action::Subject { subject, .. } => Some(notice("group_subject", &[subject])),
        Action::Description { .. } => Some(notice("group_description", &[])),
        Action::Announce => Some(notice("group_admins_send", &[])),
        Action::NotAnnounce => Some(notice("group_all_send", &[])),
        Action::Locked { .. } => Some(notice("group_admins_edit", &[])),
        Action::Unlocked => Some(notice("group_all_edit", &[])),
        Action::Ephemeral { expiration, .. } => Some(notice("group_timer", &[&timer(*expiration)])),
        _ => None,
    }
}

impl Batch {
    /// A message record whose body names what happened instead of quoting text.
    pub(super) fn push_notice(
        &mut self,
        info: &MessageInfo,
        alias: &str,
        body: &str,
    ) -> HookResult {
        let source = &info.source;
        let time = info.timestamp.as_millis();
        if !(source.chat.is_group() || source.chat.is_pn() || source.chat.is_lid())
            || blank(&info.id)
            || time <= 0
        {
            return Ok(());
        }
        if self.count >= MAX_RECORDS {
            return Err("batch record limit reached".into());
        }
        let group = bit(source.chat.is_group(), GROUP);
        self.bytes
            .extend([u8::from(source.is_from_me), group | NOTICE]);
        self.bytes.extend(time.to_be_bytes());
        self.bytes.extend(0_i64.to_be_bytes());
        self.field(&source.chat.to_non_ad_string())?;
        self.field(alias)?;
        self.field(&info.id)?;
        self.field(&source.sender.to_non_ad_string())?;
        self.field(body)?;
        self.count += 1;
        Ok(())
    }

    fn member_receipt(
        &mut self,
        chat: &str,
        id: &str,
        member: &str,
        read: bool,
        at: i64,
        others: i64,
    ) -> HookResult {
        self.bytes.extend([MEMBER_RECEIPT, GROUP | bit(read, 2)]);
        self.bytes.extend(at.max(1).to_be_bytes());
        self.bytes.extend(others.to_be_bytes());
        for value in [chat, "", id, member, ""] {
            self.field(value)?;
        }
        self.count += 1;
        Ok(())
    }
}

impl Incoming {
    /// One member's receipt says nothing about the others, so Kotlin counts them.
    pub(super) async fn member_receipts(
        &self,
        client: &Client,
        source: &whatsapp_rust::types::message::MessageSource,
        ids: &[String],
        read: bool,
        at: i64,
    ) -> HookResult {
        if !(source.sender.is_pn() || source.sender.is_lid()) {
            return Ok(());
        }
        // Sending to the group already cached its members, so this normally stays local.
        let others = client
            .groups()
            .routing_info(&source.chat)
            .await
            .map_or(0, |info| info.participants.len().saturating_sub(1));
        let others = i64::try_from(others).unwrap_or(0);
        let chat = source.chat.to_non_ad_string();
        let member = source.sender.to_non_ad_string();
        for chunk in ids.chunks(MAX_RECORDS as usize) {
            let mut batch = Batch::default();
            for id in chunk.iter().filter(|id| !blank(id)) {
                batch.member_receipt(&chat, id, &member, read, at, others)?;
            }
            self.commit(batch).await?;
        }
        Ok(())
    }

    pub(super) async fn group_update(&self, update: &GroupUpdate) -> HookResult {
        let chat = &update.group_jid;
        let at = update.timestamp.as_millis();
        if !chat.is_group() || at <= 0 {
            return Ok(());
        }
        let mut batch = Batch::default();
        match &*update.action {
            Action::Subject { subject, .. } => {
                batch.meta(chat, "", 9, at, subject)?;
            }
            Action::Ephemeral { expiration, .. } => {
                batch.meta(chat, "", TIMER, at, &timer(*expiration))?;
            }
            _ => {}
        }
        if let Some(body) = group_notice(update) {
            let mut info = MessageInfo {
                // Stable across a redelivery, so the same change is stored once.
                id: match &update.notification_id {
                    Some(id) => format!("notice-{id}-{}", update.action_index),
                    None => format!("notice-{at}-{}", update.action_index),
                }
                .into(),
                timestamp: update.timestamp,
                ..Default::default()
            };
            info.source.chat = chat.clone();
            info.source.sender = update.participant.clone().unwrap_or_else(|| chat.clone());
            batch.push_notice(&info, "", &body)?;
        }
        self.commit(batch).await
    }

    /// Shown until a resend arrives. The resend has the same ID and replaces it.
    pub(super) async fn undecryptable(
        &self,
        client: &Client,
        event: &whatsapp_rust::types::events::UndecryptableMessage,
    ) -> HookResult {
        use whatsapp_rust::types::events::{DecryptFailMode, UnavailableType};
        if event.decrypt_fail_mode == DecryptFailMode::Hide || event.info.source.is_from_me {
            return Ok(());
        }
        let code = match event.unavailable_type {
            UnavailableType::ViewOnce => "view_once",
            _ => "waiting",
        };
        let alternate = alias(client, &event.info.source.chat)
            .await
            .unwrap_or_default();
        let mut batch = Batch::default();
        batch.push_notice(&event.info, &alternate, code)?;
        self.commit(batch).await
    }
}

#[cfg(test)]
#[path = "records_tests.rs"]
mod tests;
