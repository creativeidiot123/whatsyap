//! Only small descriptors cross JNI. Plaintext and encrypted bodies stream through private files.
use super::*;
use crate::jni_api::{RUNTIME, string};
use jni::{
    JNIEnv,
    objects::{JByteArray, JObject, JString},
};
use std::{
    fs::File,
    io::{Read, Seek, SeekFrom},
    path::PathBuf,
    sync::atomic::AtomicU64,
};
use whatsapp_rust::{
    download::{DownloadLimits, DownloadParams, Downloadable, MediaType},
    proto_helpers::MessageExt,
    upload::UploadResponse,
    wacore::upload::{UploadSource, encrypt_media_streaming},
    waproto::{protobuf::MessageField, whatsapp::message as wa},
};

const MAX: u64 = 128 * 1024 * 1024;
const MAX_PATH: usize = 4096;

pub(crate) struct Attachment<'a> {
    pub mime: &'a str,
    pub name: &'a str,
    pub caption: &'a str,
    pub seconds: u32,
    pub ticket: Vec<u8>,
    pub preview: &'a [u8],
}

/// `plain` also accepts a file without a key, which is how channels publish theirs.
pub(crate) fn attachment(m: &Message, plain: bool) -> Option<Attachment<'_>> {
    let (kind, source, mime, name, caption, seconds): (u8, &dyn Downloadable, _, _, _, _) =
        if let Some(v) = m.image_message.as_option() {
            (
                1,
                v,
                v.mimetype.as_deref(),
                None,
                v.caption.as_deref(),
                None,
            )
        } else if let Some(v) = m.sticker_message.as_option() {
            (6, v, v.mimetype.as_deref(), None, None, None)
        } else if let Some(v) = m
            .video_message
            .as_option()
            .or_else(|| m.ptv_message.as_option())
        {
            (
                2,
                v,
                v.mimetype.as_deref(),
                None,
                v.caption.as_deref(),
                v.seconds,
            )
        } else if let Some(v) = m.document_message.as_option() {
            (
                3,
                v,
                v.mimetype.as_deref(),
                v.file_name
                    .as_deref()
                    .filter(|n| !n.is_empty())
                    .or(v.title.as_deref()),
                v.caption.as_deref(),
                None,
            )
        } else {
            let v = m.audio_message.as_option()?;
            (
                if v.ptt == Some(true) { 4 } else { 5 },
                v,
                v.mimetype.as_deref(),
                None,
                None,
                v.seconds,
            )
        };
    let length = source.file_length()?;
    // Retain only a validated path. The SDK selects the actual CDN host.
    let path = source
        .direct_path()
        .and_then(direct_path)
        .or_else(|| source.static_url().and_then(direct_path))
        .or_else(|| {
            match kind {
                1 => m.image_message.url.as_deref(),
                2 => m
                    .video_message
                    .url
                    .as_deref()
                    .or(m.ptv_message.url.as_deref()),
                6 => m.sticker_message.url.as_deref(),
                3 => m.document_message.url.as_deref(),
                _ => m.audio_message.url.as_deref(),
            }
            .and_then(direct_path)
        })?;
    let open = plain && source.media_key().is_none();
    let sealed = |bytes| {
        if open {
            Some([0; 32].as_slice())
        } else {
            bytes
        }
    };
    let mut ticket = vec![if open { kind | extra::PLAIN } else { kind }];
    ticket.extend(length.to_be_bytes());
    for bytes in [
        sealed(source.media_key())?,
        source.file_sha256()?,
        sealed(source.file_enc_sha256())?,
    ] {
        if bytes.len() != 32 {
            return None;
        }
        ticket.extend(bytes);
    }
    ticket.extend(path.as_bytes());
    params(&ticket)?;
    let preview = match kind {
        1 => m.image_message.jpeg_thumbnail.as_deref(),
        2 => m
            .video_message
            .jpeg_thumbnail
            .as_deref()
            .or(m.ptv_message.jpeg_thumbnail.as_deref()),
        4 => m
            .audio_message
            .waveform
            .as_deref()
            .filter(|v| v.len() == 64),
        _ => None,
    };
    Some(Attachment {
        preview: preview.filter(|v| v.len() <= 8192).unwrap_or_default(),
        mime: mime.filter(|v| v.len() <= 128).unwrap_or_default(),
        name: name.filter(|v| v.len() <= 512).unwrap_or_default(),
        caption: caption.filter(|v| v.len() <= 65536).unwrap_or_default(),
        seconds: seconds.unwrap_or_default(),
        ticket,
    })
}

fn category(kind: u8) -> Option<MediaType> {
    Some(match kind {
        1 => MediaType::Image,
        2 => MediaType::Video,
        3 => MediaType::Document,
        4 => MediaType::Ptt,
        5 => MediaType::Audio,
        6 => MediaType::Sticker,
        _ => return None,
    })
}

fn direct_path(value: &str) -> Option<&str> {
    let path = if let Some(url) = value.strip_prefix("https://") {
        let (host, path) = url.split_at(url.find('/')?);
        if !host.ends_with(".whatsapp.net")
            || !host
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'.'))
        {
            return None;
        }
        path
    } else {
        value
    };
    (path.len() > 1
        && path.len() <= MAX_PATH
        && path.starts_with('/')
        && !path.starts_with("//")
        && !path.contains(['#', '\\'])
        && !path.chars().any(|c| c.is_control() || c.is_whitespace())
        && !path.split('/').any(|p| matches!(p, "." | "..")))
    .then_some(path)
}

fn params(t: &[u8]) -> Option<(DownloadParams, u64)> {
    let size = u64::from_be_bytes(t.get(1..9)?.try_into().ok()?);
    let path = std::str::from_utf8(t.get(105..)?).ok()?;
    if !(1..=MAX).contains(&size) || direct_path(path) != Some(path) {
        return None;
    }
    let kind = *t.first()?;
    if kind & extra::PLAIN != 0 {
        let kind = category(kind & !extra::PLAIN)?;
        return Some((
            DownloadParams::plaintext(path, t.get(41..73)?, size, kind).ok()?,
            size,
        ));
    }
    Some((
        DownloadParams::encrypted(
            path,
            t.get(9..41)?,
            t.get(41..73)?,
            t.get(73..105)?,
            size,
            category(kind)?,
        )
        .ok()?,
        size,
    ))
}

struct CipherFile {
    path: PathBuf,
    size: u64,
    sent: Arc<AtomicU64>,
}
impl Drop for CipherFile {
    fn drop(&mut self) {
        let _ = std::fs::remove_file(&self.path);
    }
}
impl UploadSource for CipherFile {
    fn len(&self) -> u64 {
        self.size
    }
    fn reader_from(&self, offset: u64) -> std::io::Result<Box<dyn Read + Send>> {
        let mut f = File::open(&self.path)?;
        f.seek(SeekFrom::Start(offset))?;
        Ok(Box::new(Counted(f, self.sent.clone())))
    }
}

/// Counts bytes handed to the network, so a slow upload is not taken for a dead one.
struct Counted(File, Arc<AtomicU64>);
impl Read for Counted {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        let n = self.0.read(buf)?;
        self.1.fetch_add(n as u64, Ordering::Relaxed);
        Ok(n)
    }
}

struct Upload {
    kind: u8,
    mime: String,
    name: String,
    caption: String,
    seconds: u32,
    width: u32,
    height: u32,
    preview: Option<Vec<u8>>,
}

impl Upload {
    fn message(self, u: UploadResponse) -> Option<Message> {
        let mut m = Message::default();
        macro_rules! fields {
            ($part:ident) => {{
                $part.url = Some(u.url);
                $part.direct_path = Some(u.direct_path);
                $part.media_key = Some(u.media_key.to_vec());
                $part.file_sha256 = Some(u.file_sha256.to_vec());
                $part.file_enc_sha256 = Some(u.file_enc_sha256.to_vec());
                $part.file_length = Some(u.file_length);
                $part.media_key_timestamp = Some(u.media_key_timestamp);
                $part.mimetype = Some(self.mime);
            }};
        }
        let dimensions = self.width > 0 && self.height > 0;
        let caption = (!self.caption.is_empty()).then_some(self.caption);
        let seconds = (self.seconds > 0).then_some(self.seconds);
        match self.kind {
            1 => {
                let mut p = wa::ImageMessage::default();
                p.caption = caption;
                p.width = dimensions.then_some(self.width);
                p.height = dimensions.then_some(self.height);
                p.jpeg_thumbnail = self.preview;
                fields!(p);
                m.image_message = MessageField::some(p);
            }
            2 => {
                let mut p = wa::VideoMessage::default();
                p.caption = caption;
                p.width = dimensions.then_some(self.width);
                p.height = dimensions.then_some(self.height);
                p.jpeg_thumbnail = self.preview;
                p.seconds = seconds;
                p.streaming_sidecar = u.streaming_sidecar;

                fields!(p);
                m.video_message = MessageField::some(p);
            }
            3 => {
                let mut p = wa::DocumentMessage::default();
                p.caption = caption;
                p.title = Some(self.name.clone());
                p.file_name = Some(self.name);

                fields!(p);
                m.document_message = MessageField::some(p);
            }
            4 | 5 => {
                let mut p = wa::AudioMessage::default();
                p.ptt = Some(self.kind == 4);
                p.waveform = self.preview.filter(|v| v.len() == 64);
                p.seconds = seconds;
                p.streaming_sidecar = u.streaming_sidecar;

                fields!(p);
                m.audio_message = MessageField::some(p);
            }
            6 => {
                let mut p = wa::StickerMessage::default();
                p.width = dimensions.then_some(self.width);
                p.height = dimensions.then_some(self.height);
                fields!(p);
                m.sticker_message = MessageField::some(p);
            }
            _ => return None,
        }
        Some(m)
    }
}

async fn upload(
    client: Arc<Client>,
    path: PathBuf,
    kind: MediaType,
    sent: Arc<AtomicU64>,
) -> Option<UploadResponse> {
    let (file, info) = tokio::task::spawn_blocking(move || {
        let input = File::open(&path).ok()?;
        let size = input.metadata().ok()?.len();
        if !(1..=MAX).contains(&size) {
            return None;
        }
        let encrypted = path.with_extension("upload");
        let mut out = File::create_new(&encrypted).ok()?;
        let mut file = CipherFile {
            path: encrypted,
            size: 0,
            sent,
        };
        let info = encrypt_media_streaming(input.take(MAX + 1), &mut out, kind).ok()?;
        if info.file_length != size {
            return None;
        }
        file.size = out.metadata().ok()?.len();
        Some((file, info))
    })
    .await
    .ok()??;
    client.upload_stream(file, info, kind).await.ok()
}

// Poll only while moving bytes. Dropping the future on navigation or unlink
// must never turn a possibly dispatched message into a retryable failure.
async fn transfer<T>(
    env: &mut JNIEnv<'_>,
    gate: &JObject<'_>,
    moved: &AtomicU64,
    operation: impl std::future::Future<Output = T>,
) -> Option<T> {
    tokio::pin!(operation);
    let mut idle = Idle::new(IDLE_LIMIT);
    while idle.still_moving(moved.load(Ordering::Relaxed)) {
        if !env.call_method(gate, "active", "()Z", &[]).ok()?.z().ok()? {
            return None;
        }
        if let Ok(value) = timeout(Duration::from_secs(1), &mut operation).await {
            return Some(value);
        }
    }
    None
}

/// Give up after this long without a single byte. A slow transfer may take as long as it needs.
const IDLE_LIMIT: Duration = Duration::from_secs(90);

struct Idle {
    limit: Duration,
    last: u64,
    since: std::time::Instant,
}

impl Idle {
    fn new(limit: Duration) -> Self {
        Self {
            limit,
            last: 0,
            since: std::time::Instant::now(),
        }
    }

    fn still_moving(&mut self, position: u64) -> bool {
        if position != self.last {
            self.last = position;
            self.since = std::time::Instant::now();
        }
        self.since.elapsed() < self.limit
    }
}

#[path = "media_extra.rs"]
mod extra;
#[path = "media_fetch.rs"]
mod fetch;

pub(crate) use extra::describe as traits;

// SAFETY: matches WebNative.sendMedia. The local callback stays on the calling thread.
// Uploading is safe to retry. Claim the durable message only when dispatch is imminent.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_sendMedia(
    mut env: JNIEnv,
    _: JObject,
    index: i32,
    handle: i64,
    chat: JString,
    id: JString,
    path: JString,
    kind: i32,
    mime: JString,
    name: JString,
    caption: JString,
    seconds: i32,
    width: i32,
    height: i32,
    preview: JByteArray,
    quote: JString,
    author: JString,
    body: JString,
    timer: i32,
    forwarded: i32,
    more: JString,
    claim: JObject,
) -> i32 {
    crate::jni_api::guard(index, Some(handle), -1, || {
        let (Ok(rt), Ok(slot), Ok(kind)) = (RUNTIME.as_ref(), slot(index), u8::try_from(kind))
        else {
            return 0;
        };
        let [
            Some(chat),
            Some(id),
            Some(path),
            Some(mime),
            Some(name),
            Some(caption),
            Some(more),
        ] = [chat, id, path, mime, name, caption, more].map(|s| string(&mut env, &s))
        else {
            return 0;
        };
        let (Ok(to), Ok(mid), Some(ty)) = (
            chat.parse::<Jid>(),
            MessageId::new(id.clone()),
            category(kind),
        ) else {
            return 0;
        };
        let Some(options) = extra::Options::parse(&more) else {
            return 0;
        };
        let status = to.is_status_broadcast() && matches!(kind, 1 | 2);
        let ty = if options.gif { MediaType::Gif } else { ty };
        if !(to.is_pn() || to.is_lid() || to.is_group() || status)
            || to.to_string() != chat
            || mime.len() > 128
            || name.len() > 512
            || caption.len() > 65536
        {
            return 0;
        }
        let Some(client) = rt.block_on(async { slot.lock().await.online(handle) }) else {
            return 0;
        };
        let [Some(qid), Some(author), Some(body)] =
            [quote, author, body].map(|s| string(&mut env, &s))
        else {
            return 0;
        };
        let quoted = if qid.is_empty() {
            None
        } else {
            let Ok(context) = quote_context(&client, (qid, author, body)) else {
                return 0;
            };
            Some(context)
        };
        let extras = crate::jni_api::extras(timer, forwarded, "");
        let context = extras.context(quoted);
        let request = Upload {
            kind,
            mime,
            name,
            caption,
            seconds: seconds.max(0) as u32,
            width: width.max(0) as u32,
            height: height.max(0) as u32,
            preview: env
                .convert_byte_array(&preview)
                .ok()
                .filter(|v| !v.is_empty() && v.len() <= 8192),
        };
        let Some(Some(response)) = rt.block_on(async {
            let sent = Arc::new(AtomicU64::new(0));
            let work = upload(client.clone(), path.into(), ty, sent.clone());
            transfer(&mut env, &claim, &sent, work).await
        }) else {
            return 0;
        };
        let Some(mut content) = request.message(response) else {
            return 0;
        };
        options.apply(&mut content, &to);
        if let Some(sound) = options.sound.as_ref().filter(|_| kind == 6) {
            let sent = Arc::new(AtomicU64::new(0));
            let work = extra::attach_sound(client.clone(), &mut content, sound, sent.clone());
            if !matches!(
                rt.block_on(transfer(&mut env, &claim, &sent, work)),
                Some(Some(()))
            ) {
                return 0;
            }
        }
        if context.is_some_and(|ctx| !content.set_context_info(ctx)) {
            return 0;
        }
        if !rt.block_on(async { slot.lock().await.online(handle).is_some() }) {
            return 0;
        }
        if !matches!(
            env.call_method(&claim, "claim", "()Z", &[])
                .and_then(|v| v.z()),
            Ok(true)
        ) {
            return 0;
        }
        rt.block_on(async {
            if status {
                return extra::post_status(&client, content, mid, &options.audience).await;
            }
            options.open_album(&client, &to, extras.timer).await;
            dispatch(&client, &to, &id, content, extras.options(mid)).await
        })
    })
}

#[cfg(test)]
#[path = "media_tests.rs"]
mod tests;
