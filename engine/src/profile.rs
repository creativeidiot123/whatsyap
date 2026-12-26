use crate::jni_api::{RUNTIME, guard, string};
use crate::{Client, Jid, slot};
use jni::JNIEnv;
use jni::objects::{JObject, JString, JValue};
use std::io::Read;
use whatsapp_rust::features::{GroupProfilePictureOutcome, PictureType};
use whatsapp_rust::http::HttpRequest;
use whatsapp_rust::wacore::iq::groups::GetGroupProfilePicturesIq;
use whatsapp_rust::{
    ErrorChainExt, ProfilePictureLookup, ProfilePictureRequest, ProfilePictureTarget,
    ProfilePictureType,
};

const MAX_PHOTO: u64 = 1_048_576;

// None preserves a cached field. An empty string explicitly clears it.
#[derive(Default)]
pub(crate) struct Profile {
    pub(crate) about: Option<String>,
    photo_id: Option<String>,
    jpeg: Option<Vec<u8>>,
    pub(crate) backoff: u32,
}

impl Profile {
    pub(crate) fn rejected(&mut self, error: &impl ErrorChainExt) -> bool {
        let Some(reason) = error.server_rejection() else {
            return false;
        };
        self.observe_limit(Some(reason.code), reason.backoff)
    }

    pub(crate) fn observe_limit(&mut self, code: Option<u16>, seconds: Option<u32>) -> bool {
        if code == Some(429) || seconds.is_some() {
            self.backoff = self.backoff.max(seconds.unwrap_or(900).max(60));
            return true;
        }
        false
    }

    /// Notes what the server said about one group and returns the photo to download, if any.
    fn subgroup_answer(&mut self, answer: GroupProfilePictureOutcome) -> Option<(String, String)> {
        match answer {
            GroupProfilePictureOutcome::Found { url, photo_id, .. } => {
                // The ID is optional. Nothing here compares it, but an empty one means no photo.
                let id = photo_id.filter(|id| !id.is_empty() && id.len() <= 256);
                return Some((id.unwrap_or_else(|| "unnamed".into()), url));
            }
            GroupProfilePictureOutcome::NotFound
            | GroupProfilePictureOutcome::Error {
                code: 401 | 403 | 404 | 405,
            } => self.photo_id = Some(String::new()),
            GroupProfilePictureOutcome::Error { code } => {
                self.observe_limit(Some(code), None);
            }
            GroupProfilePictureOutcome::Unchanged => {}
        }
        None
    }

    pub(crate) fn into_java(self, env: &mut JNIEnv) -> jni::errors::Result<jni::sys::jobject> {
        let about = match self.about {
            Some(text) => JObject::from(env.new_string(text)?),
            None => JObject::null(),
        };
        let id = match self.photo_id {
            Some(text) => JObject::from(env.new_string(text)?),
            None => JObject::null(),
        };
        let bytes = match self.jpeg {
            Some(data) => JObject::from(env.byte_array_from_slice(&data)?),
            None => JObject::null(),
        };
        env.new_object(
            "com/ankit/whatsyap/ProfileReply",
            "(Ljava/lang/String;Ljava/lang/String;[BJ)V",
            &[
                JValue::Object(&about),
                JValue::Object(&id),
                JValue::Object(&bytes),
                JValue::Long(self.backoff.into()),
            ],
        )
        .map(JObject::into_raw)
    }
}

fn trusted(url: &str) -> bool {
    let Some((host, _)) = url.strip_prefix("https://").and_then(|s| s.split_once('/')) else {
        return false;
    };
    host.ends_with(".whatsapp.net")
        && host.split('.').all(|label| {
            !label.is_empty()
                && label
                    .bytes()
                    .all(|c| c.is_ascii_alphanumeric() || c == b'-')
        })
        && !url.bytes().any(|c| c.is_ascii_control() || c == b'\\')
}

fn read_photo(body: impl Read) -> Option<Vec<u8>> {
    let mut bytes = Vec::new();
    body.take(MAX_PHOTO + 1).read_to_end(&mut bytes).ok()?;
    (bytes.len() <= MAX_PHOTO as usize
        && bytes.starts_with(&[0xff, 0xd8])
        && bytes.ends_with(&[0xff, 0xd9]))
    .then_some(bytes)
}

async fn load(client: &Client, existing: &str) -> Option<Profile> {
    let me = client.pn().or_else(|| client.lid())?.to_non_ad();
    let mut result = Profile::default();
    match client
        .contacts()
        .get_user_info(std::slice::from_ref(&me))
        .await
    {
        Ok(users) => {
            let lid = client.lid().map(|j| j.to_non_ad());
            if let Some(user) = users
                .get(&me)
                .or_else(|| lid.as_ref().and_then(|j| users.get(j)))
            {
                if user.status_error.is_none() {
                    result.about =
                        Some(user.status.clone().unwrap_or_default()).filter(|s| s.len() <= 4096);
                }
                for error in [user.status_error.as_ref(), user.picture_error.as_ref()]
                    .into_iter()
                    .flatten()
                {
                    result.observe_limit(error.code, error.backoff);
                }
                if result.backoff > 0 {
                    return Some(result);
                }
                if !existing.is_empty()
                    && user.picture_error.is_none()
                    && user.picture_id.as_deref() == Some(existing)
                {
                    result.photo_id = Some(existing.to_owned());
                    return Some(result);
                }
            }
        }
        Err(e) if result.rejected(&e) => return Some(result),
        Err(_) => {}
    }
    let request =
        ProfilePictureRequest::new(ProfilePictureTarget::Contact(&me), ProfilePictureType::Full);
    picture(client, request, existing, result).await
}

pub(crate) async fn picture(
    client: &Client,
    request: ProfilePictureRequest<'_>,
    existing: &str,
    mut result: Profile,
) -> Option<Profile> {
    match client.pictures().lookup(request).await {
        Ok(ProfilePictureLookup::Found(pic)) if !pic.id.is_empty() && pic.id.len() <= 256 => {
            if pic.id == existing {
                result.photo_id = Some(pic.id);
            } else {
                download(client, pic.id, pic.url, &mut result).await;
            }
        }
        Ok(ProfilePictureLookup::NotFound | ProfilePictureLookup::NotAuthorized) => {
            result.photo_id = Some(String::new());
        }
        Err(e) => {
            result.rejected(&e);
        }
        _ => {}
    }
    Some(result)
}

async fn download(client: &Client, id: String, url: String, result: &mut Profile) {
    if !trusted(&url) {
        return;
    }
    // Use the session's no-redirect transport, never forward a signed URL to Android.
    let http = client.http_client().clone();
    let downloaded = tokio::task::spawn_blocking(move || {
        let response = http.execute_streaming(HttpRequest::get(url)).ok()?;
        Some((
            response.status_code,
            if response.status_code == 200 {
                read_photo(response.body)
            } else {
                None
            },
        ))
    })
    .await
    .ok()
    .flatten();
    match downloaded {
        Some((200, Some(bytes))) => {
            result.photo_id = Some(id);
            result.jpeg = Some(bytes);
        }
        Some((429, _)) => result.backoff = 900,
        _ => {}
    }
}

/// The photo of a community's group. The community is asked, because the group itself only
/// answers its members.
pub(crate) async fn subgroup_picture(
    client: &Client,
    community: &Jid,
    group: &Jid,
    size: PictureType,
) -> Option<Profile> {
    let mut result = Profile::default();
    let request = GetGroupProfilePicturesIq::with_type(&[(group.clone(), size)])
        .with_to_jid(community.clone());
    let pictures = match client.execute(request).await {
        Ok(pictures) => pictures,
        Err(error) => {
            result.rejected(&error);
            return Some(result);
        }
    };
    let answer = pictures.into_iter().find(|p| p.group_jid == *group)?;
    if let Some((id, url)) = result.subgroup_answer(answer.outcome()) {
        download(client, id, url, &mut result).await;
    }
    Some(result)
}

// SAFETY: WebNative.selfProfile(int, long, String) returns a local ProfileReply or null.
// The caller cannot supply a target JID or download URL.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ankit_whatsyap_WebNative_selfProfile(
    mut env: JNIEnv,
    _: JObject,
    index: i32,
    handle: i64,
    existing: JString,
) -> jni::sys::jobject {
    let none = std::ptr::null_mut();
    guard(index, Some(handle), none, || {
        let mut run = || {
            let id = string(&mut env, &existing)?;
            let profile = RUNTIME.as_ref().ok()?.block_on(async {
                let client = slot(index).ok()?.lock().await.online(handle)?;
                tokio::time::timeout(std::time::Duration::from_secs(20), load(&client, &id))
                    .await
                    .ok()?
            })?;
            profile.into_java(&mut env).ok()
        };
        run().unwrap_or(none)
    })
}

#[test]
fn profile_rate_limits_keep_the_longest_server_delay() {
    let mut profile = Profile::default();
    assert!(!profile.observe_limit(Some(403), None));
    assert!(profile.observe_limit(Some(429), None));
    assert_eq!(profile.backoff, 900);
    assert!(profile.observe_limit(None, Some(3600)));
    assert!(profile.observe_limit(Some(429), Some(120)));
    assert_eq!(profile.backoff, 3600);
}

#[test]
fn only_a_clear_answer_says_a_group_has_no_photo() {
    let ask = |answer| {
        let mut profile = Profile::default();
        let photo = profile.subgroup_answer(answer);
        (photo, profile.photo_id, profile.backoff)
    };
    let found = |id: Option<&str>| GroupProfilePictureOutcome::Found {
        url: "u".into(),
        direct_path: None,
        photo_id: id.map(Into::into),
    };
    let error = |code| GroupProfilePictureOutcome::Error { code };
    let nothing = Some(String::new());
    assert_eq!(
        ask(found(Some("7"))),
        (Some(("7".into(), "u".into())), None, 0)
    );
    assert_eq!(
        ask(found(None)),
        (Some(("unnamed".into(), "u".into())), None, 0)
    );
    assert_eq!(
        ask(GroupProfilePictureOutcome::NotFound),
        (None, nothing.clone(), 0)
    );
    assert_eq!(ask(error(403)), (None, nothing.clone(), 0));
    assert_eq!(ask(error(405)), (None, nothing, 0));
    assert_eq!(ask(error(500)), (None, None, 0));
    assert_eq!(ask(error(429)), (None, None, 900));
}

#[test]
fn photo_download_is_bounded_and_only_uses_https_whatsapp_hosts() {
    assert!(trusted("https://pps.whatsapp.net/avatar?token=example"));
    for url in [
        "http://pps.whatsapp.net/x",
        "https://pps.whatsapp.net.example.org/x",
        "https://pps.whatsapp.net@localhost/x",
        "https://localhost?.whatsapp.net/x",
        "https://evil.org\\x.whatsapp.net/x",
        "https://localhost/x",
    ] {
        assert!(!trusted(url));
    }
    assert!(read_photo(&[0xff, 0xd8, 0xff, 0xd9][..]).is_some());
    assert!(read_photo(&[0xff, 0xd8][..]).is_none());
    let mut huge = vec![0; MAX_PHOTO as usize + 1];
    huge[..2].copy_from_slice(&[0xff, 0xd8]);
    huge[MAX_PHOTO as usize - 1..].copy_from_slice(&[0xff, 0xd9]);
    assert!(read_photo(&huge[..]).is_none());
}
