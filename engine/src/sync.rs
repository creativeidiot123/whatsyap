use super::*;
use std::collections::HashMap;
use whatsapp_rust::HistorySyncCaptureHook;
use whatsapp_rust::wacore::{history_sync::HistorySyncStream, time::from_millis};
use whatsapp_rust::waproto::whatsapp as wa;

// Build a strict 1:1 bidirectional PN <-> LID map from history sync mappings.
fn bidirectional_aliases(
    mappings: &[wa::PhoneNumberToLIDMapping],
    conv_pairs: &[(String, String)],
) -> HashMap<String, String> {
    let mut pn_to_lid: HashMap<String, Option<String>> = HashMap::new();
    let mut lid_to_pn: HashMap<String, Option<String>> = HashMap::new();
    let mut record = |pn_raw: &str, lid_raw: &str| {
        let (Ok(pn), Ok(lid)) = (pn_raw.trim().parse::<Jid>(), lid_raw.trim().parse::<Jid>())
        else {
            return;
        };
        if !pn.is_pn() || !lid.is_lid() {
            return;
        }
        let pn = pn.to_non_ad_string();
        let lid = lid.to_non_ad_string();
        pn_to_lid
            .entry(pn.clone())
            .and_modify(|slot| {
                if slot.as_deref() != Some(lid.as_str()) {
                    *slot = None;
                }
            })
            .or_insert_with(|| Some(lid.clone()));
        lid_to_pn
            .entry(lid)
            .and_modify(|slot| {
                if slot.as_deref() != Some(pn.as_str()) {
                    *slot = None;
                }
            })
            .or_insert_with(|| Some(pn));
    };
    for pair in mappings {
        if let (Some(pn), Some(lid)) = (pair.pn_jid.as_deref(), pair.lid_jid.as_deref()) {
            record(pn, lid);
        }
    }
    for (pn, lid) in conv_pairs {
        record(pn, lid);
    }
    let mut result = HashMap::new();
    for (pn, lid) in pn_to_lid {
        let Some(lid) = lid else { continue };
        if lid_to_pn.get(&lid).and_then(Option::as_deref) == Some(pn.as_str()) {
            result.insert(pn.clone(), lid.clone());
            result.insert(lid, pn);
        }
    }
    result
}

/// The phone knows how far our old messages got, and no receipt for them will ever come again.
fn past_level(status: Option<wa::web_message_info::Status>) -> Option<u8> {
    use wa::web_message_info::Status;
    match status? {
        Status::DELIVERY_ACK => Some(4),
        Status::READ | Status::PLAYED => Some(5),
        _ => None,
    }
}

struct SenderHint {
    jid: Jid,
    push_name: String,
    verified_name: String,
    at: i64,
}

/// The names an old message gives its sender. Kept without a name too: their number may still be known.
fn hint(hints: &mut HashMap<String, SenderHint>, web: &wa::WebMessageInfo, info: &MessageInfo) {
    let sender = info.source.sender.to_non_ad();
    if info.source.is_from_me || !(sender.is_pn() || sender.is_lid()) {
        return;
    }
    let at = info.timestamp.as_millis();
    let push = web.push_name.as_deref().map_or("", clean_push_name);
    let verified = web.verified_biz_name.as_deref();
    let verified = verified.map_or("", |name| trim_bounded(name, 256));
    let known = hints
        .entry(sender.to_string())
        .or_insert_with(|| SenderHint {
            jid: sender,
            push_name: String::new(),
            verified_name: String::new(),
            at,
        });
    let newer = at >= known.at;
    if !push.is_empty() && (newer || known.push_name.is_empty()) {
        known.push_name = push.to_owned();
    }
    if !verified.is_empty() && (newer || known.verified_name.is_empty()) {
        known.verified_name = verified.to_owned();
    }
    known.at = known.at.max(at);
}

/// Who posted an update that was already up when this device was linked, and when.
/// `me` stands in for the author of our own, which the phone may leave out.
pub(super) fn past_update(web: &wa::WebMessageInfo, me: Option<&Jid>) -> Option<MessageInfo> {
    use wa::web_message_info::StubType;
    if matches!(
        web.message_stub_type,
        Some(StubType::REVOKE | StubType::ADMIN_REVOKE)
    ) {
        return None;
    }
    let key = web.key.as_option()?;
    let chat = Jid::status_broadcast();
    if key
        .remote_jid
        .as_deref()
        .is_some_and(|jid| jid != chat.to_string())
    {
        return None;
    }
    let seconds = i64::try_from(web.message_timestamp?).ok()?;
    let mut info = MessageInfo {
        id: key.id.as_deref()?.into(),
        timestamp: from_millis(seconds.checked_mul(1000)?)?,
        ..Default::default()
    };
    info.source.chat = chat;
    info.source.is_from_me = key.from_me.unwrap_or_default();
    let named = [key.participant.as_deref(), web.participant.as_deref()];
    info.source.sender = named
        .into_iter()
        .flatten()
        .filter_map(|jid| jid.parse::<Jid>().ok())
        .find(|jid| !jid.user.is_empty())
        .or_else(|| me.filter(|_| info.source.is_from_me).cloned())?;
    Some(info)
}

impl Batch {
    fn community_meta(
        &mut self,
        chat: &Jid,
        is_parent: bool,
        is_default_subgroup: bool,
        updated: i64,
        members: i64,
        parent_id: &str,
        title: &str,
        description: &str,
    ) -> HookResult {
        if !chat.is_group() {
            return Ok(());
        }
        let flags = u8::from(is_parent) | (u8::from(is_default_subgroup) << 1);
        self.bytes.extend([24, flags]);
        self.bytes.extend(updated.max(0).to_be_bytes());
        self.bytes.extend(members.clamp(0, 1_000_000).to_be_bytes());
        self.field(&chat.to_non_ad_string())?;
        self.field("")?;
        self.field(parent_id)?;
        self.field(title)?;
        self.field(description)?;
        self.count += 1;
        Ok(())
    }

    pub(super) fn meta(
        &mut self,
        chat: &Jid,
        alternate: &str,
        kind: u8,
        at: i64,
        data: &str,
    ) -> HookResult {
        if !(chat.is_group() || chat.is_pn() || chat.is_lid()) || blank(data) {
            return Ok(());
        }
        self.bytes.extend([kind, u8::from(chat.is_group())]);
        self.bytes.extend(at.to_be_bytes());
        self.bytes.extend(0_i64.to_be_bytes());
        self.field(&chat.to_non_ad_string())?;
        self.field(alternate)?;
        self.field(data)?;
        self.field("")?;
        self.field("")?;
        self.count += 1;
        Ok(())
    }
}

impl Incoming {
    /// Leaves space for everything that describes one chat or contact besides its messages.
    async fn make_room(&self, batch: &mut Batch) -> HookResult {
        if batch.count >= 128 || batch.bytes.len() > MAX_BYTES - 8192 {
            self.commit(std::mem::take(batch)).await?;
        }
        Ok(())
    }

    pub(super) async fn update(&self, client: &Client, event: &Event) -> HookResult {
        match event {
            Event::ContactUpdate(c) => {
                if !(c.jid.is_pn() || c.jid.is_lid()) {
                    return Ok(());
                }
                let saved_name = c
                    .action
                    .full_name
                    .as_deref()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .or_else(|| {
                        c.action
                            .first_name
                            .as_deref()
                            .map(str::trim)
                            .filter(|s| !s.is_empty())
                    })
                    .unwrap_or_default();
                let explicit_alt = opposite_jid(&c.jid, c.action.lid_jid.as_deref())
                    .or_else(|| opposite_jid(&c.jid, c.action.pn_jid.as_deref()));
                let alt = resolve_alias(client, &c.jid, explicit_alt).await;
                let at = c.action_timestamp.unwrap_or(c.timestamp).as_millis().max(0);
                let flags = if saved_name.is_empty() {
                    CONTACT_HAS_SAVED
                } else {
                    CONTACT_HAS_SAVED | CONTACT_IS_SAVED
                };
                let mut batch = Batch::default();
                batch.contact(ContactFrame {
                    jid: &c.jid,
                    alias: &alt,
                    flags,
                    at,
                    saved_name,
                    push_name: "",
                    verified_name: "",
                })?;
                return self.commit(batch).await;
            }
            Event::ContactRemoved(r) => {
                if !(r.jid.is_pn() || r.jid.is_lid()) {
                    return Ok(());
                }
                let alt = alias(client, &r.jid).await.unwrap_or_default();
                let raw_at = r.action_timestamp.unwrap_or(r.timestamp).as_millis();
                let at = if raw_at > 0 {
                    raw_at
                } else {
                    crate::policy::now()
                };
                let mut batch = Batch::default();
                batch.contact(ContactFrame {
                    jid: &r.jid,
                    alias: &alt,
                    flags: CONTACT_HAS_SAVED,
                    at,
                    saved_name: "",
                    push_name: "",
                    verified_name: "",
                })?;
                return self.commit(batch).await;
            }
            Event::StarUpdate(s) => {
                if !(s.chat_jid.is_group() || s.chat_jid.is_pn() || s.chat_jid.is_lid())
                    || s.message_id.is_empty()
                {
                    return Ok(());
                }
                let alt = alias(client, &s.chat_jid).await.unwrap_or_default();
                let at = s.action_timestamp.unwrap_or(s.timestamp).as_millis().max(0);
                let mut batch = Batch::default();
                batch.star(
                    &s.chat_jid,
                    &alt,
                    &s.message_id,
                    s.action.starred.unwrap_or(false),
                    at,
                )?;
                return self.commit(batch).await;
            }
            _ => {}
        }
        let (chat, kind, at, value) = match event {
            Event::GroupUpdate(g) => return self.group_update(g).await,
            Event::UndecryptableMessage(u) => return self.undecryptable(client, u).await,
            Event::LockChatUpdate(l) => (
                &l.jid,
                super::records::LOCK,
                l.timestamp.as_millis(),
                l.action.locked.unwrap_or(false).to_string(),
            ),
            Event::PinUpdate(p) => (
                &p.jid,
                10,
                p.timestamp.as_millis(),
                p.action.pinned.unwrap_or(false).to_string(),
            ),
            Event::MarkChatAsReadUpdate(r) => (
                &r.jid,
                11,
                r.timestamp.as_millis(),
                r.action.read.unwrap_or(true).to_string(),
            ),
            Event::MuteUpdate(m) => (
                &m.jid,
                12,
                m.timestamp.as_millis(),
                if m.action.muted.unwrap_or(false) {
                    m.action
                        .mute_end_timestamp
                        // Already milliseconds, as our own mute requests send it.
                        .filter(|t| *t > 0)
                        .unwrap_or(i64::MAX)
                } else {
                    0
                }
                .to_string(),
            ),
            Event::ArchiveUpdate(a) => (
                &a.jid,
                13,
                a.timestamp.as_millis(),
                a.action.archived.unwrap_or(false).to_string(),
            ),
            Event::ClearChatUpdate(c) => (&c.jid, 16, c.timestamp.as_millis(), "clear".to_owned()),
            Event::DeleteChatUpdate(c) => {
                (&c.jid, 17, c.timestamp.as_millis(), "delete".to_owned())
            }
            Event::DeleteMessageForMeUpdate(d) => (
                &d.chat_jid,
                super::records::HIDE,
                crate::policy::now(),
                d.message_id.to_string(),
            ),
            _ => return Ok(()),
        };
        let mut batch = Batch::default();
        batch.meta(
            chat,
            &alias(client, chat).await.unwrap_or_default(),
            kind,
            at,
            &value,
        )?;
        self.commit(batch).await
    }
}

// Decode one conversation at a time. Never retain the compressed chunk or view-once data.
// Replays are safe because Room keys every row by the account, thread and WhatsApp ID.
#[async_trait::async_trait]
impl HistorySyncCaptureHook for Incoming {
    async fn on_history_sync(
        &self,
        client: Arc<Client>,
        _id: &str,
        _ty: Option<wa::message::HistorySyncType>,
        compressed: &[u8],
    ) -> HookResult {
        let mut stream = HistorySyncStream::new(compressed, 64 * 1024 * 1024);
        let mut batch = Batch::default();
        let mut conv_pairs: Vec<(String, String)> = Vec::new();
        let mut sender_hints: HashMap<String, SenderHint> = HashMap::new();
        while let Some(conv) = stream.next_conversation()? {
            let Ok(chat) = conv.id.parse::<Jid>() else {
                continue;
            };
            if !(chat.is_group() || chat.is_lid() || chat.is_pn()) {
                continue;
            }
            if let (Some(pn), Some(lid)) = (conv.pn_jid.as_deref(), conv.lid_jid.as_deref()) {
                conv_pairs.push((pn.to_owned(), lid.to_owned()));
            }
            let explicit_alt = opposite_jid(&chat, conv.lid_jid.as_deref())
                .or_else(|| opposite_jid(&chat, conv.pn_jid.as_deref()));
            let alt = resolve_alias(&client, &chat, explicit_alt).await;
            let title = conv
                .name
                .as_deref()
                .or(conv.display_name.as_deref())
                .unwrap_or_default()
                .trim();
            let is_parent = conv.is_parent_group.unwrap_or(false);
            let is_default_subgroup = conv.is_default_subgroup.unwrap_or(false);
            let chat_str = chat.to_non_ad_string();
            let parent_id = if is_parent {
                String::new()
            } else {
                conv.parent_group_id
                    .as_deref()
                    .map(str::trim)
                    .filter(|s| !s.is_empty() && s.len() < 256)
                    .and_then(|raw| {
                        let parsed =
                            raw.parse::<Jid>()
                                .ok()
                                .filter(JidExt::is_group)
                                .or_else(|| {
                                    raw.bytes()
                                        .all(|b| b.is_ascii_digit())
                                        .then(|| format!("{raw}@g.us").parse::<Jid>().ok())
                                        .flatten()
                                        .filter(JidExt::is_group)
                                })?;
                        let normalized = parsed.to_non_ad_string();
                        (normalized != chat_str).then_some(normalized)
                    })
                    .unwrap_or_default()
            };
            let description = conv
                .description
                .as_deref()
                .map(str::trim)
                .unwrap_or_default();
            let description = if description.len() > 1024 {
                let mut end = 1024;
                while end > 0 && !description.is_char_boundary(end) {
                    end -= 1;
                }
                &description[..end]
            } else {
                description
            };
            let members = i64::try_from(conv.participant.len()).unwrap_or(0);
            let conv_updated = conv
                .conversation_timestamp
                .and_then(|t| i64::try_from(t).ok())
                .and_then(|t| t.checked_mul(1000))
                .filter(|t| *t > 0)
                .unwrap_or(0);
            // Before its messages, so a locked chat is never listed in between.
            self.make_room(&mut batch).await?;
            if conv.locked == Some(true) {
                batch.meta(&chat, &alt, super::records::LOCK, conv_updated, "true")?;
            }
            let mut imported = false;
            for entry in conv.messages {
                let Some(web) = entry.message.as_option() else {
                    continue;
                };
                let Some(key) = web.key.as_option() else {
                    continue;
                };
                let Some(id) = key.id.as_deref().filter(|s| !blank(s)) else {
                    continue;
                };
                let Some(stamp) = web
                    .message_timestamp
                    .and_then(|t| i64::try_from(t).ok())
                    .and_then(|t| t.checked_mul(1000))
                    .filter(|t| *t > 0)
                else {
                    continue;
                };
                let Some(timestamp) = from_millis(stamp) else {
                    continue;
                };
                let mut row = Batch::default();
                if web.message_stub_type == Some(wa::web_message_info::StubType::REVOKE)
                    || web.message_stub_type == Some(wa::web_message_info::StubType::ADMIN_REVOKE)
                {
                    row.meta(&chat, &alt, 2, stamp, id)?;
                } else if let Some(msg) = web.message.as_option() {
                    let mut info = MessageInfo {
                        id: id.into(),
                        timestamp,
                        ..Default::default()
                    };
                    info.source.chat = chat.clone();
                    info.source.sender = key
                        .participant
                        .as_deref()
                        .or(web.participant.as_deref())
                        .and_then(|p| p.parse().ok())
                        .unwrap_or_else(|| chat.clone());
                    info.source.is_from_me = key.from_me.unwrap_or_default();
                    hint(&mut sender_hints, web, &info);
                    // The chat's timer says nothing about messages from before it was turned on.
                    let timer = msg
                        .get_base_message()
                        .context_info()
                        .and_then(|c| c.expiration)
                        .or(web.ephemeral_duration)
                        .or(conv.ephemeral_expiration.filter(|_| msg.is_ephemeral()));
                    if row.push(&info, msg, timer, &alt).is_err() {
                        // As with live messages, one bad record must not cost the whole chunk.
                        row = Batch::default();
                        row.push_notice(&info, &alt, "unsupported")?;
                    }
                    if let Some(kind) = row.bytes.first_mut() {
                        if *kind & !32 <= 1 {
                            *kind += 7;
                        } else if matches!(*kind & !32, 20 | 21) {
                            *kind += 2;
                        }
                    }
                    // A message that fills a batch by itself has no space for its reactions.
                    if row.count > 0 && row.bytes.len() < MAX_BYTES / 2 {
                        if web.starred == Some(true) && row.count < MAX_RECORDS {
                            row.star(&chat, &alt, id, true, stamp)?;
                        }
                        if info.source.is_from_me
                            && let Some(level) = past_level(web.status)
                        {
                            row.level(&chat, &alt, id, level)?;
                        }
                        votes::past_votes(&mut row, web, &chat, &alt, id)?;
                        for react in web.reactions.iter().take(64) {
                            if row.count >= MAX_RECORDS {
                                break;
                            }
                            let Some(emoji) = react.text.as_deref() else {
                                continue;
                            };
                            let from_me = react
                                .key
                                .as_option()
                                .and_then(|k| k.from_me)
                                .unwrap_or(false);
                            let reactor = if from_me {
                                ""
                            } else {
                                react
                                    .key
                                    .as_option()
                                    .and_then(|k| k.participant.as_deref())
                                    .unwrap_or(&chat_str)
                            };
                            let ts = react
                                .sender_timestamp_ms
                                .filter(|&t| t > 0)
                                .unwrap_or(stamp);
                            row.reaction(ReactionFrame {
                                chat: &chat,
                                alias: &alt,
                                target_id: id,
                                reactor,
                                emoji,
                                from_me,
                                at: ts,
                            })?;
                        }
                    }
                }
                if row.count == 0 {
                    continue;
                }
                if batch.count + row.count > MAX_RECORDS
                    || batch.count >= 128
                    || batch.bytes.len() + row.bytes.len() > MAX_BYTES
                {
                    self.commit(std::mem::take(&mut batch)).await?;
                }
                imported = true;
                batch.bytes.extend(row.bytes);
                batch.count += row.count;
            }
            self.make_room(&mut batch).await?;
            if let Some(timer) = conv.ephemeral_expiration.filter(|t| *t > 0) {
                let at = conv
                    .ephemeral_setting_timestamp
                    .and_then(|t| t.checked_mul(1000))
                    .unwrap_or(0);
                batch.meta(
                    &chat,
                    &alt,
                    super::records::TIMER,
                    at,
                    &super::records::timer(timer),
                )?;
            }
            if chat.is_group() && (is_parent || !parent_id.is_empty() || is_default_subgroup) {
                let safe_title = if title.len() < 1024 { title } else { "" };
                batch.community_meta(
                    &chat,
                    is_parent,
                    is_default_subgroup,
                    conv_updated,
                    members,
                    &parent_id,
                    safe_title,
                    description,
                )?;
            }
            if !title.is_empty() && imported && title.len() < 1024 {
                batch.meta(&chat, &alt, 15, 0, title)?;
            }
        }
        let remainder = stream.remainder()?;
        let mut alias_cache: HashMap<String, String> =
            bidirectional_aliases(&remainder.phone_number_to_lid_mappings, &conv_pairs);
        let device = client.persistence_manager().get_device_snapshot();
        let me = device.pn.as_ref().or(device.lid.as_ref());
        for web in &remainder.status_v3_messages {
            let (Some(info), Some(msg)) = (past_update(web, me), web.message.as_option()) else {
                continue;
            };
            hint(&mut sender_hints, web, &info);
            let mut row = Batch::default();
            // Kotlin drops the ones that are over a day old. One that can't be encoded is left out.
            if row.push(&info, msg, None, "").is_err() || row.count == 0 {
                continue;
            }
            if web.status_already_viewed == Some(true) && row.bytes[0] & !32 == 18 {
                row.bytes[1] |= super::records::SEEN;
            }
            if batch.count >= 128 || batch.bytes.len() + row.bytes.len() > MAX_BYTES {
                self.commit(std::mem::take(&mut batch)).await?;
            }
            batch.bytes.extend(row.bytes);
            batch.count += row.count;
        }
        for contact in &remainder.inline_contacts {
            let saved_name = contact
                .full_name
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .or_else(|| {
                    contact
                        .first_name
                        .as_deref()
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                })
                .unwrap_or_default();
            if saved_name.is_empty() {
                continue;
            }
            let primary = contact
                .pn_jid
                .as_deref()
                .and_then(|s| s.trim().parse::<Jid>().ok())
                .filter(|j| j.is_pn())
                .or_else(|| {
                    contact
                        .lid_jid
                        .as_deref()
                        .and_then(|s| s.trim().parse::<Jid>().ok())
                        .filter(|j| j.is_lid())
                });
            let Some(jid) = primary else {
                continue;
            };
            let jid_str = jid.to_non_ad_string();
            let known = opposite_jid(&jid, contact.lid_jid.as_deref())
                .or_else(|| opposite_jid(&jid, contact.pn_jid.as_deref()))
                .or_else(|| alias_cache.get(&jid_str).cloned());
            let alt = match known {
                Some(v) => v,
                None => {
                    let looked = alias(&client, &jid).await.unwrap_or_default();
                    alias_cache.insert(jid_str, looked.clone());
                    looked
                }
            };
            self.make_room(&mut batch).await?;
            batch.contact(ContactFrame {
                jid: &jid,
                alias: &alt,
                flags: CONTACT_HAS_SAVED | CONTACT_IS_SAVED,
                at: 0,
                saved_name,
                push_name: "",
                verified_name: "",
            })?;
        }
        for entry in &remainder.pushnames {
            let Some(push) = entry
                .pushname
                .as_deref()
                .map(clean_push_name)
                .filter(|s| !s.is_empty())
            else {
                continue;
            };
            let Some(jid) = entry
                .id
                .as_deref()
                .and_then(|s| s.trim().parse::<Jid>().ok())
                .filter(|j| j.is_pn() || j.is_lid())
            else {
                continue;
            };
            let jid_str = jid.to_non_ad_string();
            let alt = match alias_cache.get(&jid_str) {
                Some(v) => v.clone(),
                None => {
                    let looked = alias(&client, &jid).await.unwrap_or_default();
                    alias_cache.insert(jid_str, looked.clone());
                    looked
                }
            };
            self.make_room(&mut batch).await?;
            batch.contact(ContactFrame {
                jid: &jid,
                alias: &alt,
                flags: CONTACT_HAS_PUSH,
                at: 0,
                saved_name: "",
                push_name: push,
                verified_name: "",
            })?;
        }
        for hint in sender_hints.values() {
            let mut flags = 0;
            if !hint.push_name.is_empty() {
                flags |= CONTACT_HAS_PUSH;
            }
            if !hint.verified_name.is_empty() {
                flags |= CONTACT_HAS_VERIFIED;
            }
            let jid_str = hint.jid.to_non_ad_string();
            let alt = match alias_cache.get(&jid_str) {
                Some(v) => v.clone(),
                None => {
                    let looked = alias(&client, &hint.jid).await.unwrap_or_default();
                    alias_cache.insert(jid_str, looked.clone());
                    looked
                }
            };
            self.make_room(&mut batch).await?;
            batch.contact(ContactFrame {
                jid: &hint.jid,
                alias: &alt,
                flags,
                at: hint.at,
                saved_name: "",
                push_name: &hint.push_name,
                verified_name: &hint.verified_name,
            })?;
        }
        self.commit(batch).await
    }
}
