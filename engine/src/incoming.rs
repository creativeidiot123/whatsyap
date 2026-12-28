use crate::Sink;
use std::sync::Arc;
use std::time::Duration;
use tokio::sync::{mpsc, oneshot};
use whatsapp_rust::client::Client;
use whatsapp_rust::prelude::InboundMessage;
use whatsapp_rust::proto_helpers::MessageExt;
use whatsapp_rust::types::events::Event;
use whatsapp_rust::types::message::MessageInfo;
use whatsapp_rust::wacore::types::presence::ReceiptType;
use whatsapp_rust::wacore_binary::{Jid, JidExt};
use whatsapp_rust::waproto::whatsapp::{Message, message::protocol_message::Type};
use whatsapp_rust::{HookResult, InboundDurabilityHook};

#[path = "records.rs"]
mod records;
#[path = "sync.rs"]
mod sync;
#[path = "votes.rs"]
mod votes;

pub(crate) use records::describe;
pub(crate) use votes::poll_secret;

const MAX_BYTES: usize = 1 << 20;
const MAX_RECORDS: u32 = 256;
pub(super) const CONTACT_HAS_SAVED: u8 = 1;
pub(super) const CONTACT_IS_SAVED: u8 = 2;
pub(super) const CONTACT_HAS_PUSH: u8 = 4;
pub(super) const CONTACT_HAS_VERIFIED: u8 = 8;

pub(super) struct ReactionFrame<'a> {
    pub chat: &'a Jid,
    pub alias: &'a str,
    pub target_id: &'a str,
    pub reactor: &'a str,
    pub emoji: &'a str,
    pub from_me: bool,
    pub at: i64,
}

pub(super) struct ContactFrame<'a> {
    pub jid: &'a Jid,
    pub alias: &'a str,
    pub flags: u8,
    pub at: i64,
    pub saved_name: &'a str,
    pub push_name: &'a str,
    pub verified_name: &'a str,
}

pub(crate) fn trim_bounded(raw: &str, max_bytes: usize) -> &str {
    let trimmed = raw.trim();
    if trimmed.len() <= max_bytes {
        return trimmed;
    }
    let mut end = max_bytes;
    while end > 0 && !trimmed.is_char_boundary(end) {
        end -= 1;
    }
    trimmed[..end].trim_end()
}

/// Kotlin refuses a whole batch over one blank address or ID, and a refused batch comes back
/// forever. Senders choose some of these values, so this covers all that `isBlank` does there.
pub(super) fn blank(text: &str) -> bool {
    text.chars()
        .all(|c| c.is_whitespace() || c.is_control() || c == '\u{180e}')
}

pub(super) fn clean_push_name(raw: &str) -> &str {
    let name = trim_bounded(raw, 256);
    if name == "-" { "" } else { name }
}

pub(super) fn opposite_jid(jid: &Jid, raw: Option<&str>) -> Option<String> {
    let parsed: Jid = raw?.trim().parse().ok()?;
    let valid = ((jid.is_pn() && parsed.is_lid()) || (jid.is_lid() && parsed.is_pn()))
        && parsed.user_base().bytes().all(|b| b.is_ascii_digit());
    valid.then(|| parsed.to_non_ad_string())
}

#[derive(Default)]
struct Batch {
    count: u32,
    bytes: Vec<u8>,
}

impl Batch {
    fn field(&mut self, text: &str) -> HookResult {
        let len = u32::try_from(text.len())?;
        if self.bytes.len() + 4 + text.len() > MAX_BYTES {
            return Err("batch too large".into());
        }
        self.bytes.extend(len.to_be_bytes());
        self.bytes.extend(text.as_bytes());
        Ok(())
    }

    fn push(
        &mut self,
        info: &MessageInfo,
        msg: &Message,
        timer: Option<u32>,
        alias: &str,
    ) -> HookResult {
        let source = &info.source;
        let chat = &source.chat;
        let status = info.is_status_stanza || chat.is_status_broadcast();
        if (status && !(source.sender.is_lid() || source.sender.is_pn()))
            || !(status || chat.is_group() || chat.is_pn() || chat.is_lid())
            || (status && msg.is_view_once())
        {
            return Ok(());
        }
        // Say that it exists. Its content stays on the phone.
        if msg.is_view_once() {
            return self.push_notice(info, alias, "view_once");
        }
        if whatsapp_rust::ScheduledMessage::from_message(msg).is_some() {
            return self.push_notice(info, alias, "scheduled");
        }
        let base = msg.get_base_message();
        let time = info.timestamp.as_millis();
        if status && let Some(r) = base.reaction_message.as_option() {
            // A like. It only matters on an update of our own, which Kotlin checks.
            let id = r.key.as_option().and_then(|k| k.id.as_deref());
            return match (source.is_from_me, id) {
                (false, Some(id)) => {
                    let emoji = r.text.as_deref().unwrap_or_default();
                    self.status_seen(id, &source.sender, emoji, time)
                }
                _ => Ok(()),
            };
        }
        if !status {
            if let Some(r) = base.reaction_message.as_option() {
                let target_id = r
                    .key
                    .as_option()
                    .and_then(|k| k.id.as_deref())
                    .unwrap_or_default();
                let emoji = r.text.as_deref().unwrap_or_default();
                let ts = r.sender_timestamp_ms.filter(|&t| t > 0).unwrap_or(time);
                if emoji.len() <= 64 && !emoji.contains('\n') && ts > 0 {
                    let reactor = if source.is_from_me {
                        String::new()
                    } else {
                        source.sender.to_non_ad_string()
                    };
                    self.reaction(ReactionFrame {
                        chat,
                        alias,
                        target_id,
                        reactor: &reactor,
                        emoji,
                        from_me: source.is_from_me,
                        at: ts,
                    })?;
                }
                return Ok(());
            }
            if let Some(p) = base.pin_in_chat_message.as_option() {
                use whatsapp_rust::waproto::whatsapp::message::pin_in_chat_message::Type as PinType;
                let target_id = p
                    .key
                    .as_option()
                    .and_then(|k| k.id.as_deref())
                    .unwrap_or_default();
                let ts = p.sender_timestamp_ms.filter(|&t| t > 0).unwrap_or(time);
                if ts > 0 {
                    match p.r#type {
                        Some(PinType::PinForAll) => {
                            let dur_secs = msg
                                .message_context_info
                                .as_option()
                                .and_then(|c| c.message_add_on_duration_in_secs)
                                .or_else(|| {
                                    base.message_context_info
                                        .as_option()
                                        .and_then(|c| c.message_add_on_duration_in_secs)
                                })
                                .filter(|&s| s > 0)
                                .unwrap_or(604_800);
                            let until = ts.saturating_add(i64::from(dur_secs).saturating_mul(1000));
                            self.pin_in_chat(chat, alias, target_id, true, ts, until)?;
                        }
                        Some(PinType::UnpinForAll) => {
                            self.pin_in_chat(chat, alias, target_id, false, ts, 0)?;
                        }
                        _ => {}
                    }
                }
                return Ok(());
            }
        }
        if let Some(p) = base
            .protocol_message
            .as_option()
            .filter(|p| p.r#type == Some(Type::EPHEMERAL_SETTING) && !status)
        {
            let seconds = records::timer(p.ephemeral_expiration.unwrap_or_default());
            return self.meta(chat, alias, records::TIMER, time, &seconds);
        }
        let revoked = base
            .protocol_message
            .as_option()
            .filter(|m| m.r#type == Some(Type::REVOKE))
            .and_then(|m| m.key.as_option()?.id.as_deref());
        let expiry = timer
            .or_else(|| base.context_info()?.expiration)
            .filter(|t| *t > 0)
            .unwrap_or(if msg.is_ephemeral() && revoked.is_none() {
                records::FALLBACK_TIMER
            } else {
                0
            });
        let expires_at = match expiry {
            0 => 0,
            seconds => time
                .checked_add(i64::from(seconds) * 1000)
                .ok_or("invalid expiry")?,
        };
        let edit = base
            .protocol_message
            .as_option()
            .filter(|p| p.r#type == Some(Type::MESSAGE_EDIT))
            .and_then(|p| {
                Some((
                    p.key.as_option()?.id.as_deref()?,
                    // Empty when a caption was removed. Kotlin ignores it for anything else.
                    p.edited_message
                        .as_option()
                        .map(|m| m.text_content().or_else(|| m.get_caption()))?
                        .unwrap_or_default(),
                ))
            });
        let plain = base
            .text_content()
            .filter(|t| !t.is_empty())
            .or_else(|| records::business_text(base));
        let notice = if plain.is_some() {
            None
        } else {
            records::describe(base)
        };
        let (kind, id, body) = if status {
            if let Some(id) = revoked {
                (19, id.to_owned(), "")
            } else if let Some(text) = base.text_content().filter(|s| !s.is_empty()) {
                (18, info.id.to_string(), text)
            } else if base.image_message.is_set() || base.video_message.is_set() {
                (
                    18,
                    info.id.to_string(),
                    base.get_caption().unwrap_or_default(),
                )
            } else {
                return Ok(());
            }
        } else if let Some((id, text)) = edit {
            (14, id.to_owned(), text)
        } else if let Some(id) = revoked {
            (2, id.to_owned(), "")
        } else if let Some(text) = plain.or(notice.as_deref()) {
            (u8::from(source.is_from_me), info.id.to_string(), text)
        } else {
            return Ok(());
        };
        if blank(&id) {
            return Ok(());
        }
        if time <= 0 || self.count >= MAX_RECORDS {
            return Err("invalid inbound record".into());
        }
        let quoted = base
            .context_info()
            .and_then(|ctx| ctx.stanza_id.as_deref())
            .filter(|s| !blank(s) && kind <= 1);
        let media = if kind <= 1 || kind == 18 {
            crate::media::attachment(base, false)
        } else {
            None
        };
        if kind == 18 && body.is_empty() && media.is_none() {
            return Ok(());
        }
        let code = if quoted.is_some() { kind + 20 } else { kind };
        self.bytes
            .push(if media.is_some() { code | 32 } else { code });
        self.bytes
            .push(records::message_flags(info, base, kind, notice.is_some()));
        self.bytes.extend(time.to_be_bytes());
        self.bytes.extend(expires_at.to_be_bytes());
        self.field(&chat.to_non_ad_string())?;
        // Every status shares one address, so its color travels where a chat has its alias.
        let color = base.extended_text_message.background_argb;
        let color = color.map(|c| c.to_string()).unwrap_or_default();
        self.field(if kind == 18 { &color } else { alias })?;
        self.field(&id)?;
        self.field(&source.sender.to_non_ad_string())?;
        self.field(body)?;
        if let Some(id) = quoted {
            self.field(id)?;
        }
        if let Some(media) = media {
            self.field(media.mime)?;
            self.field(media.name)?;
            self.field(media.caption)?;
            self.field(&crate::media::traits(msg, base))?;
            self.bytes.extend(media.seconds.to_be_bytes());
            self.bytes
                .extend(u32::try_from(media.preview.len())?.to_be_bytes());
            self.bytes.extend(media.preview);
            self.bytes
                .extend(u32::try_from(media.ticket.len())?.to_be_bytes());
            self.bytes.extend(media.ticket);
            if self.bytes.len() > MAX_BYTES {
                return Err("batch too large".into());
            }
        }
        self.count += 1;
        if kind <= 1 {
            self.link(info, alias, base)?;
        }
        Ok(())
    }

    pub(super) fn contact(&mut self, frame: ContactFrame<'_>) -> HookResult {
        if !(frame.jid.is_pn() || frame.jid.is_lid()) || frame.jid.user.is_empty() {
            return Ok(());
        }
        let saved = trim_bounded(frame.saved_name, 256);
        let push = clean_push_name(frame.push_name);
        let verified = trim_bounded(frame.verified_name, 256);
        let mut flags = frame.flags
            & (CONTACT_HAS_SAVED | CONTACT_IS_SAVED | CONTACT_HAS_PUSH | CONTACT_HAS_VERIFIED);
        if (flags & CONTACT_HAS_PUSH) != 0 && push.is_empty() {
            flags &= !CONTACT_HAS_PUSH;
        }
        if (flags & CONTACT_HAS_VERIFIED) != 0 && verified.is_empty() {
            flags &= !CONTACT_HAS_VERIFIED;
        }
        let valid_alias = opposite_jid(frame.jid, Some(frame.alias)).unwrap_or_default();
        // Without a name, knowing which number belongs to a hidden address is still worth keeping.
        if flags == 0 && valid_alias.is_empty() {
            return Ok(());
        }
        if self.count >= MAX_RECORDS {
            return Err("batch record limit reached".into());
        }
        self.bytes.extend([25, flags]);
        self.bytes.extend(frame.at.max(0).to_be_bytes());
        self.bytes.extend(0_i64.to_be_bytes());
        self.field(&frame.jid.to_non_ad_string())?;
        self.field(&valid_alias)?;
        self.field(saved)?;
        self.field(push)?;
        self.field(verified)?;
        self.count += 1;
        Ok(())
    }

    pub(super) fn star(
        &mut self,
        chat: &Jid,
        alias: &str,
        id: &str,
        starred: bool,
        at: i64,
    ) -> HookResult {
        if !(chat.is_group() || chat.is_pn() || chat.is_lid()) || blank(id) {
            return Ok(());
        }
        if self.count >= MAX_RECORDS {
            return Err("batch record limit reached".into());
        }
        self.bytes.extend([26, u8::from(starred)]);
        self.bytes.extend(at.max(0).to_be_bytes());
        self.bytes.extend(0_i64.to_be_bytes());
        self.field(&chat.to_non_ad_string())?;
        self.field(alias)?;
        self.field(id)?;
        self.field("")?;
        self.field("")?;
        self.count += 1;
        Ok(())
    }

    pub(super) fn reaction(&mut self, frame: ReactionFrame<'_>) -> HookResult {
        if !(frame.chat.is_group() || frame.chat.is_pn() || frame.chat.is_lid())
            || blank(frame.target_id)
            || (!frame.from_me && blank(frame.reactor))
            || frame.emoji.len() > 64
            || frame.emoji.contains('\n')
            || frame.at <= 0
        {
            return Ok(());
        }
        if self.count >= MAX_RECORDS {
            return Err("batch record limit reached".into());
        }
        let flags = u8::from(frame.chat.is_group()) | (u8::from(frame.from_me) << 1);
        self.bytes.extend([27, flags]);
        self.bytes.extend(frame.at.to_be_bytes());
        self.bytes.extend(0_i64.to_be_bytes());
        self.field(&frame.chat.to_non_ad_string())?;
        self.field(frame.alias)?;
        self.field(frame.target_id)?;
        self.field(frame.reactor)?;
        self.field(frame.emoji)?;
        self.count += 1;
        Ok(())
    }

    pub(super) fn pin_in_chat(
        &mut self,
        chat: &Jid,
        alias: &str,
        target_id: &str,
        pinned: bool,
        at: i64,
        until: i64,
    ) -> HookResult {
        if !(chat.is_group() || chat.is_pn() || chat.is_lid()) || blank(target_id) || at <= 0 {
            return Ok(());
        }
        if self.count >= MAX_RECORDS {
            return Err("batch record limit reached".into());
        }
        self.bytes.extend([28, u8::from(pinned)]);
        self.bytes.extend(at.to_be_bytes());
        self.bytes
            .extend(if pinned { until.max(at) } else { 0 }.to_be_bytes());
        self.field(&chat.to_non_ad_string())?;
        self.field(alias)?;
        self.field(target_id)?;
        self.field("")?;
        self.field("")?;
        self.count += 1;
        Ok(())
    }

    /// How far one of our messages got: 3 sent, 4 delivered, 5 read, 6 failed.
    pub(super) fn level(&mut self, chat: &Jid, alias: &str, id: &str, kind: u8) -> HookResult {
        self.outcome(chat, alias, id, kind, 0)
    }

    /// A level, and for a failed one the number WhatsApp refused it with, or 0.
    fn outcome(&mut self, chat: &Jid, alias: &str, id: &str, kind: u8, code: u16) -> HookResult {
        self.bytes.extend([kind, u8::from(chat.is_group())]);
        self.bytes.extend([0; 8]);
        self.bytes.extend(i64::from(code).to_be_bytes());
        self.field(&chat.to_non_ad_string())?;
        self.field(alias)?;
        self.field(id)?;
        self.field("")?;
        self.field("")?;
        self.count += 1;
        Ok(())
    }

    fn encode(self) -> Vec<u8> {
        let mut bytes = Vec::with_capacity(self.bytes.len() + 8);
        bytes.extend(2u32.to_be_bytes());
        bytes.extend(self.count.to_be_bytes());
        bytes.extend(self.bytes);
        bytes
    }
}

struct Pending {
    batch: Batch,
    done: oneshot::Sender<bool>,
}

// Use only the account's own current, bidirectional SDK mapping. Never query the network.
pub(crate) async fn alias(client: &Client, jid: &Jid) -> Option<String> {
    if !jid.is_lid() && !jid.is_pn() {
        return None;
    }
    let jid = jid.to_non_ad();
    let entry = client.get_lid_pn_entry(&jid).await.ok()??;
    if entry.lid.is_empty() || entry.phone_number.is_empty() {
        return None;
    }
    let pn = format!("{}@s.whatsapp.net", entry.phone_number);
    let lid = format!("{}@lid", entry.lid);
    let address = jid.to_string();
    let other = if address == pn {
        lid
    } else if address == lid {
        pn
    } else {
        return None;
    };
    let reverse = client.get_lid_pn_entry(&other.parse().ok()?).await.ok()??;
    (reverse.phone_number == entry.phone_number && reverse.lid == entry.lid).then_some(other)
}

pub(super) async fn resolve_alias(client: &Client, jid: &Jid, known: Option<String>) -> String {
    match known {
        Some(alt) if !alt.is_empty() => alt,
        _ => alias(client, jid).await.unwrap_or_default(),
    }
}

#[derive(Clone)]
pub struct Incoming(mpsc::Sender<Pending>);

impl Incoming {
    pub fn start(sink: Arc<dyn Sink>) -> (Self, tokio::task::JoinHandle<()>) {
        let (tx, rx) = mpsc::channel(8);
        (Self(tx), tokio::spawn(drain(rx, sink)))
    }

    pub async fn progress(&self, client: &Client, event: &Event) {
        let mut code = 0;
        let (chat, kind, ids) = match event {
            Event::ServerAck(a) if a.class.as_deref() == Some("message") => {
                let Some(chat) = &a.from else { return };
                let refused = crate::new_chats::refusal(a);
                code = refused.unwrap_or(0);
                (
                    chat,
                    if refused.is_some() { 6 } else { 3 },
                    vec![a.id.clone()],
                )
            }
            Event::Receipt(r) => {
                let ids: Vec<String> = r.message_ids.iter().map(ToString::to_string).collect();
                let level = match r.r#type {
                    ReceiptType::ReadSelf if r.source.is_from_me => {
                        // Receipts name every message read. The last one covers the rest.
                        let alternate = alias(client, &r.source.chat).await.unwrap_or_default();
                        let mut batch = Batch::default();
                        for id in ids.iter().take(MAX_RECORDS as usize) {
                            let at = r.timestamp.as_millis();
                            let _ =
                                batch.meta(&r.source.chat, &alternate, records::READ_SELF, at, id);
                        }
                        let _ = self.commit(batch).await;
                        return;
                    }
                    _ if r.source.is_from_me => return,
                    ReceiptType::Delivered => 4,
                    ReceiptType::Read | ReceiptType::Played => 5,
                    _ => return,
                };
                if r.source.chat.is_status_broadcast() {
                    let mut batch = Batch::default();
                    for id in ids.iter().filter(|_| level == 5).take(MAX_RECORDS as usize) {
                        let at = r.timestamp.as_millis();
                        let _ = batch.status_seen(id, &r.source.sender, "", at);
                    }
                    let _ = self.commit(batch).await;
                    return;
                }
                if r.source.chat.is_group() {
                    let at = r.timestamp.as_millis();
                    let _ = self
                        .member_receipts(client, &r.source, &ids, level == 5, at)
                        .await;
                    return;
                }
                (&r.source.chat, level, ids)
            }
            _ => {
                let _ = self.update(client, event).await;
                return;
            }
        };
        if !(chat.is_group() || chat.is_lid() || chat.is_pn()) {
            return;
        }
        let alternate = alias(client, chat).await.unwrap_or_default();
        for chunk in ids.chunks(MAX_RECORDS as usize) {
            let mut batch = Batch::default();
            for id in chunk {
                if blank(id) {
                    continue;
                }
                if batch.outcome(chat, &alternate, id, kind, code).is_err() {
                    return;
                }
            }
            if self.commit(batch).await.is_err() {
                return;
            }
        }
    }

    async fn commit(&self, batch: Batch) -> HookResult {
        if batch.count == 0 {
            return Ok(());
        }
        let (done, result) = oneshot::channel();
        self.0
            .send(Pending { batch, done })
            .await
            .map_err(|_| "session closed")?;
        if result.await? {
            Ok(())
        } else {
            Err("commit failed".into())
        }
    }
}

#[async_trait::async_trait]
impl InboundDurabilityHook for Incoming {
    async fn on_messages(&self, client: Arc<Client>, messages: &[InboundMessage]) -> HookResult {
        let mut batch = Batch::default();
        let mut seen_push: std::collections::HashSet<(String, String)> =
            std::collections::HashSet::new();
        for item in messages {
            let alternate = alias(&client, &item.info.source.chat)
                .await
                .unwrap_or_default();
            let vote = votes::vote(&client, item, &alternate).await;
            let is_vote = vote.is_some();
            let mut row = vote.unwrap_or_default();
            if !is_vote
                && row
                    .push(
                        &item.info,
                        &item.message,
                        item.ephemeral_expiration,
                        &alternate,
                    )
                    .is_err()
            {
                // One record that can't be encoded must not hold back its neighbours forever.
                row = Batch::default();
                row.push_notice(&item.info, &alternate, "unsupported")?;
            }
            if row.count > 0 {
                if batch.count + row.count > MAX_RECORDS
                    || batch.bytes.len() + row.bytes.len() > MAX_BYTES
                {
                    self.commit(std::mem::take(&mut batch)).await?;
                }
                batch.bytes.extend(row.bytes);
                batch.count += row.count;
            }
            if !item.info.source.is_from_me {
                let sender = &item.info.source.sender;
                let push = clean_push_name(item.info.push_name.as_str());
                let business = item.info.verified_name.as_ref();
                let verified = business.and_then(|v| v.name.as_deref()).unwrap_or_default();
                if sender.is_pn() || sender.is_lid() {
                    let key = (sender.to_non_ad_string(), push.to_owned());
                    if seen_push.insert(key) {
                        let told = item.info.source.sender_alt.as_ref().map(Jid::to_string);
                        let sender_alt = if sender.to_non_ad() == item.info.source.chat.to_non_ad()
                        {
                            alternate
                        } else {
                            let told = opposite_jid(sender, told.as_deref());
                            resolve_alias(&client, sender, told).await
                        };
                        let mut contact_row = Batch::default();
                        contact_row.contact(ContactFrame {
                            jid: sender,
                            alias: &sender_alt,
                            flags: CONTACT_HAS_PUSH | CONTACT_HAS_VERIFIED,
                            at: item.info.timestamp.as_millis(),
                            saved_name: "",
                            push_name: push,
                            verified_name: verified,
                        })?;
                        if contact_row.count > 0 {
                            if batch.count + contact_row.count > MAX_RECORDS
                                || batch.bytes.len() + contact_row.bytes.len() > MAX_BYTES
                            {
                                self.commit(std::mem::take(&mut batch)).await?;
                            }
                            batch.bytes.extend(contact_row.bytes);
                            batch.count += contact_row.count;
                        }
                    }
                }
            }
        }
        self.commit(batch).await
    }
}

// Never split an SDK commit. Coalesce adjacent live commits for up to 8 ms.
async fn drain(mut rx: mpsc::Receiver<Pending>, sink: Arc<dyn Sink>) {
    let mut pending = rx.recv().await;
    while let Some(first) = pending.take() {
        let mut batch = first.batch;
        let mut replies = vec![first.done];
        let until = tokio::time::Instant::now() + Duration::from_millis(8);
        while let Ok(Some(next)) = tokio::time::timeout_at(until, rx.recv()).await {
            if batch.count + next.batch.count > MAX_RECORDS
                || batch.bytes.len() + next.batch.bytes.len() > MAX_BYTES
            {
                pending = Some(next);
                break;
            }
            batch.count += next.batch.count;
            batch.bytes.extend(next.batch.bytes);
            replies.push(next.done);
        }
        let target = sink.clone();
        let result = tokio::task::spawn_blocking(move || target.commit(&batch.encode())).await;
        if result.is_err() {
            sink.state(9, 0, "");
            return; // Closing the channel rejects this batch and all waiting commits.
        }
        let ok = matches!(result, Ok(true));
        for reply in replies {
            // Cancellation drops the waiter. The Room commit can still have succeeded.
            let _ = reply.send(ok);
        }
        if pending.is_none() {
            pending = rx.recv().await;
        }
    }
}

#[cfg(test)]
#[path = "incoming_tests.rs"]
mod tests;
