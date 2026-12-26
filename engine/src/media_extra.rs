//! What a media message carries besides its file: a GIF or album mark, a sticker's sound, or the
//! audience of a status.
use super::*;
use whatsapp_rust::features::StatusSendOptions;
use whatsapp_rust::waproto::whatsapp::{
    MessageAssociation, MessageContextInfo, MessageKey, message_association::AssociationType,
};

/// Set on the first byte of a ticket whose file is not encrypted, as in channels.
pub(super) const PLAIN: u8 = 0x80;

/// `key=value` lines. Kotlin ignores a key it does not know.
pub(crate) fn describe(outer: &Message, m: &Message) -> String {
    use base64::{Engine, prelude::BASE64_STANDARD};
    let mut lines = Vec::new();
    if m.video_message.gif_playback == Some(true) {
        lines.push("gif=1".to_owned());
    }
    if let Some(parent) = album_parent(outer).or_else(|| album_parent(m)) {
        lines.push(format!("album={parent}"));
    }
    if let Some(wa::sticker_message::Audio::AudioMessage(sound)) = &m.sticker_message.audio {
        let mut carrier = Message::default();
        carrier.audio_message = MessageField::some((**sound).clone());
        if let Some(sound) = attachment(&carrier, false) {
            let ticket = BASE64_STANDARD.encode(&sound.ticket);
            lines.push(format!("sound={},{ticket}", sound.seconds));
        }
    }
    lines.join("\n")
}

fn album_parent(m: &Message) -> Option<&str> {
    let link = m
        .message_context_info
        .as_option()?
        .message_association
        .as_option()?;
    let id = link.parent_message_key.as_option()?.id.as_deref()?;
    (link.association_type == Some(AssociationType::MEDIA_ALBUM)
        && (1..=128).contains(&id.len())
        && id.bytes().all(|b| b.is_ascii_graphic()))
    .then_some(id)
}

#[derive(Default, serde::Deserialize)]
#[serde(default, deny_unknown_fields)]
pub(super) struct Options {
    pub gif: bool,
    pub animated: bool,
    pub album: Option<Album>,
    pub sound: Option<Sound>,
    /// Who gets a status. Empty for a chat.
    pub audience: Vec<String>,
}

#[derive(serde::Deserialize)]
pub(super) struct Album {
    pub id: String,
    pub index: i32,
    pub photos: u32,
    pub videos: u32,
}

#[derive(serde::Deserialize)]
pub(super) struct Sound {
    pub path: PathBuf,
    pub mime: String,
    pub seconds: u32,
}

impl Options {
    pub(super) fn parse(raw: &str) -> Option<Self> {
        if raw.is_empty() {
            return Some(Self::default());
        }
        serde_json::from_str(raw).ok()
    }

    /// Marks that need no upload of their own.
    pub(super) fn apply(&self, content: &mut Message, to: &Jid) {
        if self.gif && content.video_message.is_set() {
            content.video_message.get_or_insert_default().gif_playback = Some(true);
        }
        if self.animated && content.sticker_message.is_set() {
            content.sticker_message.get_or_insert_default().is_animated = Some(true);
        }
        if let Some(album) = &self.album {
            let mut key = MessageKey::default();
            key.remote_jid = Some(to.to_string());
            key.from_me = Some(true);
            key.id = Some(album.id.clone());
            let mut link = MessageAssociation::default();
            link.association_type = Some(AssociationType::MEDIA_ALBUM);
            link.parent_message_key = MessageField::some(key);
            link.message_index = Some(album.index);
            let mut info = MessageContextInfo::default();
            info.message_association = MessageField::some(link);
            content.message_context_info = MessageField::some(info);
        }
    }

    /// The first photo opens the album. The photos still arrive one by one if this one is lost.
    pub(super) async fn open_album(&self, client: &Client, to: &Jid, timer: u32) {
        let Some(album) = self.album.as_ref().filter(|a| a.index == 0) else {
            return;
        };
        let Ok(id) = MessageId::new(album.id.clone()) else {
            return;
        };
        let mut head = wa::AlbumMessage::default();
        head.expected_image_count = Some(album.photos);
        head.expected_video_count = Some(album.videos);
        let mut m = Message::default();
        m.album_message = MessageField::some(head);
        let extras = crate::Extras {
            timer,
            ..Default::default()
        };
        dispatch(client, to, &album.id, m, extras.options(id)).await;
    }
}

/// A sound is its own upload, tied to the sticker only by the message.
pub(super) async fn attach_sound(
    client: Arc<Client>,
    content: &mut Message,
    sound: &Sound,
    sent: Arc<AtomicU64>,
) -> Option<()> {
    let request = Upload {
        kind: 5,
        mime: sound.mime.clone(),
        name: String::new(),
        caption: String::new(),
        seconds: sound.seconds,
        width: 0,
        height: 0,
        preview: None,
    };
    let response = upload(client, sound.path.clone(), MediaType::Audio, sent).await?;
    let mut carrier = request.message(response)?;
    let audio = carrier.audio_message.take()?;
    content.sticker_message.get_or_insert_default().audio =
        Some(wa::sticker_message::Audio::AudioMessage(Box::new(audio)));
    Some(())
}

pub(super) async fn post_status(
    client: &Client,
    content: Message,
    id: MessageId,
    contacts: &[String],
) -> i32 {
    let Some((people, privacy)) = crate::status::audience(client, contacts) else {
        return 0;
    };
    let options = StatusSendOptions::default()
        .with_message_id(id)
        .with_privacy(privacy);
    let status = client.status();
    let post = status.send_raw(content, &people, options);
    match timeout(Duration::from_secs(60), post).await {
        Ok(Ok(_)) => 1,
        _ => 2,
    }
}
