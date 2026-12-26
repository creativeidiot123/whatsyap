use super::*;
use whatsapp_rust::{
    download::ClientDownloadError,
    features::{MediaRetryResult, MediaReuploadRequest},
    wacore::types::message_ref::MessageRef,
};

use std::io::{self, Write};
use whatsapp_rust::wacore::download::DownloadWriter;

// Only the byte position crosses threads. JNI references stay on the calling thread.
struct Metered {
    file: File,
    position: Arc<AtomicU64>,
}

impl Write for Metered {
    fn write(&mut self, data: &[u8]) -> io::Result<usize> {
        let n = self.file.write(data)?;
        self.position.fetch_add(n as u64, Ordering::Relaxed);
        Ok(n)
    }

    fn flush(&mut self) -> io::Result<()> {
        self.file.flush()
    }
}

impl Seek for Metered {
    fn seek(&mut self, from: SeekFrom) -> io::Result<u64> {
        let offset = self.file.seek(from)?;
        self.position.store(offset, Ordering::Relaxed);
        Ok(offset)
    }
}

impl DownloadWriter for Metered {
    fn truncate(&mut self, len: u64) -> io::Result<()> {
        self.file.truncate(len)?;
        self.position.fetch_min(len, Ordering::Relaxed);
        Ok(())
    }
}

async fn measured<T>(
    env: &mut JNIEnv<'_>,
    gate: &JObject<'_>,
    position: &AtomicU64,
    operation: impl std::future::Future<Output = T>,
) -> Option<T> {
    tokio::pin!(operation);
    let mut idle = Idle::new(IDLE_LIMIT);
    loop {
        let moved = position.load(Ordering::Relaxed);
        if !idle.still_moving(moved) {
            return None;
        }
        let bytes = i64::try_from(moved).unwrap_or(i64::MAX);
        if !env
            .call_method(
                gate,
                "progress",
                "(J)Z",
                &[jni::objects::JValue::Long(bytes)],
            )
            .ok()?
            .z()
            .ok()?
        {
            return None;
        }
        if let Ok(value) = timeout(Duration::from_millis(200), &mut operation).await {
            return Some(value);
        }
    }
}

async fn refresh(
    client: &Client,
    source: &DownloadParams,
    target: MessageRef<'_>,
) -> Option<DownloadParams> {
    let media_key = source.media_key()?.try_into().ok()?;
    let request = MediaReuploadRequest { target, media_key };
    let MediaRetryResult::Success {
        direct_path: renewed,
        ..
    } = client.media_reupload().request(&request).await.ok()?
    else {
        return None;
    };
    // A re-upload may have a different ciphertext hash. The SDK still verifies
    // the HMAC and the original plaintext hash, using the original media key.
    DownloadParams::reupload(
        direct_path(&renewed)?,
        media_key,
        source.file_sha256()?,
        source.file_length()?,
        source.app_info(),
    )
    .ok()
}

// SAFETY: matches WebNative.fetch. Kotlin supplies an empty, app-private temporary file.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_fetch(
    mut env: JNIEnv,
    _: JObject,
    index: i32,
    handle: i64,
    ticket: JByteArray,
    path: JString,
    chat: JString,
    id: JString,
    sender: JString,
    mine: jni::sys::jboolean,
    gate: JObject,
) -> i32 {
    crate::jni_api::guard(index, Some(handle), 0, || {
        let (Ok(rt), Ok(slot), Some(path)) =
            (RUNTIME.as_ref(), slot(index), string(&mut env, &path))
        else {
            return 0;
        };
        let Some((source, size)) = env
            .convert_byte_array(&ticket)
            .ok()
            .and_then(|t| params(&t))
        else {
            return 0;
        };
        let [Some(chat), Some(id), Some(sender)] = [chat, id, sender].map(|s| string(&mut env, &s))
        else {
            return 0;
        };
        let Ok(chat) = chat.parse::<Jid>() else {
            return 0;
        };
        if !(chat.is_group()
            || chat.is_lid()
            || chat.is_pn()
            || chat.is_status_broadcast()
            || chat.is_newsletter())
        {
            return 0;
        }
        let sender = sender
            .parse::<Jid>()
            .ok()
            .filter(|j| j.is_lid() || j.is_pn());
        let position = Arc::new(AtomicU64::new(0));
        let open = || {
            position.store(0, Ordering::Relaxed);
            File::options()
                .write(true)
                .truncate(true)
                .open(&path)
                .map(|file| Metered {
                    file,
                    position: position.clone(),
                })
        };
        rt.block_on(async {
            let Some(client) = slot.lock().await.online(handle) else {
                return 0;
            };
            let Ok(file) = open() else {
                return 0;
            };
            let limits = DownloadLimits::new(size.saturating_add(32) * 2, size * 2);
            let out = match measured(
                &mut env,
                &gate,
                &position,
                client.download_to_writer(&source, file, limits),
            )
            .await
            {
                Some(Ok(file)) => file,
                // Only a rejected reference merits one recovery request. Never ask
                // another device on local IO, cancellation, hash or transport failures.
                Some(Err(ClientDownloadError::ReferenceRejected(_))) => {
                    let Ok(mid) = MessageId::new(id) else {
                        return 0;
                    };
                    let Ok(target) = MessageRef::new(&chat, mid, sender.as_ref(), mine != 0) else {
                        return 0;
                    };
                    if slot.lock().await.online(handle).is_none()
                        || !matches!(
                            env.call_method(&gate, "claim", "()Z", &[])
                                .and_then(|v| v.z()),
                            Ok(true)
                        )
                    {
                        return 0;
                    }
                    let Some(Some(fresh)) = transfer(
                        &mut env,
                        &gate,
                        &position,
                        refresh(&client, &source, target),
                    )
                    .await
                    else {
                        return 0;
                    };
                    if slot.lock().await.online(handle).is_none() {
                        return 0;
                    }
                    let Ok(file) = open() else { return 0 };
                    let Some(Ok(file)) = measured(
                        &mut env,
                        &gate,
                        &position,
                        client.download_to_writer(&fresh, file, limits),
                    )
                    .await
                    else {
                        return 0;
                    };
                    file
                }
                _ => return 0,
            };
            let out = out.file;
            i32::from(out.metadata().is_ok_and(|m| m.len() == size) && out.sync_all().is_ok())
        })
    })
}

#[test]
fn retry_rewinds_progress_and_truncate_discards_old_bytes() {
    let path = std::env::temp_dir().join(format!("whatsyap-meter-{}", std::process::id()));
    let file = File::options()
        .create_new(true)
        .write(true)
        .open(&path)
        .unwrap();
    let position = Arc::new(AtomicU64::new(0));
    let mut sink = Metered {
        file,
        position: position.clone(),
    };
    sink.write_all(b"first").unwrap();
    assert_eq!(position.load(Ordering::Relaxed), 5);
    sink.seek(SeekFrom::Start(0)).unwrap();
    sink.truncate(0).unwrap();
    assert_eq!(position.load(Ordering::Relaxed), 0);
    sink.write_all(b"ok").unwrap();
    assert_eq!(position.load(Ordering::Relaxed), 2);
    drop(sink);
    assert_eq!(std::fs::read(&path).unwrap(), b"ok");
    std::fs::remove_file(path).unwrap();
}
