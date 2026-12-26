//! Poll votes, link previews and who saw a status: records that add to a row Kotlin already has.
use super::*;
use whatsapp_rust::PollVoteCiphertext;

const VOTE: u8 = 69;
const LINK: u8 = 70;
const STATUS_SEEN: u8 = 71;
const MINE: u8 = 2;

pub(super) struct VoteFrame<'a> {
    pub chat: &'a Jid,
    pub alias: &'a str,
    pub poll: &'a str,
    /// Empty for this account's own vote.
    pub voter: &'a str,
    pub at: i64,
}

impl Batch {
    fn extra(&mut self, head: (u8, u8, i64), fields: [&str; 5]) -> HookResult {
        if self.count >= MAX_RECORDS {
            return Err("batch record limit reached".into());
        }
        let (kind, flags, at) = head;
        self.bytes.extend([kind, flags]);
        self.bytes.extend(at.to_be_bytes());
        self.bytes.extend(0_i64.to_be_bytes());
        for value in fields {
            self.field(value)?;
        }
        self.count += 1;
        Ok(())
    }

    /// The whole selection, as option hashes. An empty one takes the vote back.
    pub(super) fn vote(&mut self, frame: VoteFrame<'_>, options: &[Vec<u8>]) -> HookResult {
        // Kotlin refuses a whole batch for one voter it can't read, so such a vote stops here.
        let voter = match frame.voter {
            "" => String::new(),
            raw => match raw.parse::<Jid>() {
                Ok(jid) if jid.is_pn() || jid.is_lid() => jid.to_non_ad_string(),
                _ => return Ok(()),
            },
        };
        if blank(frame.poll) || frame.at <= 0 || options.iter().any(|o| o.len() != 32) {
            return Ok(());
        }
        let mut body = String::new();
        for hash in options.iter().take(12) {
            body.extend(hash.iter().map(|b| format!("{b:02x}")));
        }
        let flags = u8::from(frame.chat.is_group()) | if voter.is_empty() { MINE } else { 0 };
        self.extra(
            (VOTE, flags, frame.at),
            [
                &frame.chat.to_non_ad_string(),
                frame.alias,
                frame.poll,
                &voter,
                &body,
            ],
        )
    }

    /// The preview a sender attached to a link. Kotlin never fetches the page itself.
    pub(super) fn link(&mut self, info: &MessageInfo, alias: &str, base: &Message) -> HookResult {
        use base64::{Engine, prelude::BASE64_STANDARD};
        let Some(text) = base.extended_text_message.as_option() else {
            return Ok(());
        };
        let (Some(url), Some(title)) = (
            text.matched_text
                .as_deref()
                .filter(|u| u.len() <= 2048 && !u.contains(char::is_whitespace)),
            text.title.as_deref().filter(|t| !t.trim().is_empty()),
        ) else {
            return Ok(());
        };
        let line = |v: &str| trim_bounded(v, 512).replace(['\n', '\r'], " ");
        let thumb = text
            .jpeg_thumbnail
            .as_deref()
            .filter(|t| t.len() <= 16384)
            .map(|t| BASE64_STANDARD.encode(t))
            .unwrap_or_default();
        let body = format!(
            "{}\n{}\n{}\n{thumb}",
            url,
            line(title),
            line(text.description.as_deref().unwrap_or_default())
        );
        let chat = &info.source.chat;
        self.extra(
            (LINK, u8::from(chat.is_group()), info.timestamp.as_millis()),
            [&chat.to_non_ad_string(), alias, &info.id, "", &body],
        )
    }

    /// Someone viewed one of our updates, or liked it when `emoji` is set.
    pub(super) fn status_seen(&mut self, id: &str, by: &Jid, emoji: &str, at: i64) -> HookResult {
        if blank(id)
            || at <= 0
            || !(by.is_pn() || by.is_lid())
            || emoji.len() > 64
            || emoji.contains(char::is_control)
        {
            return Ok(());
        }
        let emoji = if blank(emoji) { "" } else { emoji };
        self.extra(
            (STATUS_SEEN, 0, at),
            ["status@broadcast", "", id, &by.to_non_ad_string(), emoji],
        )
    }
}

/// The key a poll's votes are encrypted with. The SDK saves it with the poll, under whichever
/// address the poll came from, so try both addresses of the chat and of its author.
pub(crate) async fn poll_secret(
    client: &Client,
    chat: &Jid,
    creator: &Jid,
    id: &str,
) -> Option<Vec<u8>> {
    let both = async |jid: &Jid| {
        let mut names = vec![jid.to_non_ad_string()];
        names.extend(alias(client, jid).await);
        names
    };
    let (chats, creators) = (both(chat).await, both(creator).await);
    let backend = client.persistence_manager().backend();
    // A vote can overtake the write of its own poll by a moment.
    for wait in [0, 300, 1200] {
        tokio::time::sleep(Duration::from_millis(wait)).await;
        for chat in &chats {
            for creator in &creators {
                if let Ok(Some(secret)) = backend.get_msg_secret(chat, creator, id).await {
                    return Some(secret);
                }
            }
        }
    }
    None
}

fn own(client: &Client) -> Option<Jid> {
    client.lid().or_else(|| client.pn()).map(|j| j.to_non_ad())
}

/// `None` when this is not a vote. An unreadable vote is an empty batch: asking again won't help.
pub(super) async fn vote(client: &Client, item: &InboundMessage, alias: &str) -> Option<Batch> {
    let base = item.message.get_base_message();
    let update = base.poll_update_message.as_option()?;
    let mut batch = Batch::default();
    if read_vote(client, item, alias, update, &mut batch)
        .await
        .is_none()
    {
        batch = Batch::default();
    }
    Some(batch)
}

async fn read_vote(
    client: &Client,
    item: &InboundMessage,
    alias: &str,
    update: &whatsapp_rust::waproto::whatsapp::message::PollUpdateMessage,
    batch: &mut Batch,
) -> Option<()> {
    let source = &item.info.source;
    let key = update.poll_creation_message_key.as_option()?;
    let poll = key.id.as_deref().filter(|id| !blank(id))?;
    let vote = update.vote.as_option()?;
    // The key is written from the voter's side: "from me" means the voter made the poll.
    let creator = match key.participant.as_deref().and_then(|p| p.parse().ok()) {
        Some(jid) => jid,
        None if key.from_me == Some(true) => source.sender.clone(),
        None if source.is_from_me => source.chat.clone(),
        None => own(client)?,
    };
    let secret = poll_secret(client, &source.chat, &creator, poll).await?;
    let cipher = PollVoteCiphertext {
        enc_payload: vote.enc_payload.as_deref()?,
        enc_iv: vote.enc_iv.as_deref()?,
    };
    let options = client
        .polls()
        .decrypt_vote_raw(cipher, &secret, poll, &creator, &source.sender)
        .await
        .ok()?;
    let voter = if source.is_from_me {
        String::new()
    } else {
        source.sender.to_non_ad_string()
    };
    let at = update
        .sender_timestamp_ms
        .filter(|t| *t > 0)
        .unwrap_or(item.info.timestamp.as_millis());
    let frame = VoteFrame {
        chat: &source.chat,
        alias,
        poll,
        voter: &voter,
        at,
    };
    batch.vote(frame, &options).ok()
}

/// Votes the phone already decrypted for its history.
pub(super) fn past_votes(
    batch: &mut Batch,
    web: &whatsapp_rust::waproto::whatsapp::WebMessageInfo,
    chat: &Jid,
    alias: &str,
    id: &str,
) -> HookResult {
    let direct = chat.to_non_ad_string();
    for update in web.poll_updates.iter().take(200) {
        let (Some(key), Some(vote)) = (
            update.poll_update_message_key.as_option(),
            update.vote.as_option(),
        ) else {
            continue;
        };
        let voter = if key.from_me == Some(true) {
            ""
        } else {
            key.participant.as_deref().unwrap_or(&direct)
        };
        if batch.count >= MAX_RECORDS || batch.bytes.len() > MAX_BYTES / 2 {
            break;
        }
        let at = update
            .sender_timestamp_ms
            .or(update.server_timestamp_ms)
            .unwrap_or_default();
        let frame = VoteFrame {
            chat,
            alias,
            poll: id,
            voter,
            at,
        };
        batch.vote(frame, &vote.selected_options)?;
    }
    Ok(())
}
