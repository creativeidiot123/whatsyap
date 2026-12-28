use crate::Sink;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use whatsapp_rust::ConnectAdmission;
use whatsapp_rust::pair_code::PairCodeRejection;
use whatsapp_rust::types::events::{
    ConnectFailure, ConnectFailureReason, DecryptFailMode, Event, EventHandler,
};
use whatsapp_rust::wacore::types::message::MessageSource;
use whatsapp_rust::wacore::types::presence::{ChatActivity, PresenceStatus};
use whatsapp_rust::wacore_binary::JidExt;
use whatsapp_rust::{Interception, OwnedNodeRef};

pub(crate) fn now() -> i64 {
    millis(SystemTime::now())
}

fn millis(time: SystemTime) -> i64 {
    time.duration_since(UNIX_EPOCH)
        .ok()
        .and_then(|d| d.as_millis().try_into().ok())
        .unwrap_or(0)
}

/// A ban whose length the server did not state. Long enough not to probe it.
const UNKNOWN_BAN: Duration = Duration::from_secs(24 * 3600);
/// A refusal that is neither a logout nor a ban. The engine has already stopped
/// this run; the credentials may still be valid, so wait instead of retiring them.
const REFUSED: Duration = Duration::from_secs(3600);

pub struct Policy {
    file: PathBuf,
    until: Mutex<i64>,
    sink: Arc<dyn Sink>,
}

/// The saved deadline: 0 when none, `i64::MAX` when the session must never reconnect.
pub(crate) fn read(file: &Path) -> Result<i64, ()> {
    let until = match fs::read_to_string(file) {
        Ok(raw) => raw.parse::<i64>().map_err(|_| ())?,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => 0,
        Err(_) => return Err(()),
    };
    if until < 0 {
        return Err(());
    }
    Ok(until.max(unfinished(&file.with_extension("tmp"))?))
}

/// The deadline in a save that never finished, because storage was full or the app died.
/// A text that was cut short can't say how long, so it counts as an unknown ban from then on.
fn unfinished(temp: &Path) -> Result<i64, ()> {
    let written = match fs::metadata(temp) {
        Ok(meta) => millis(meta.modified().map_err(|_| ())?),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(0),
        Err(_) => return Err(()),
    };
    let raw = fs::read(temp).map_err(|_| ())?;
    let text = String::from_utf8_lossy(&raw);
    let permanent = i64::MAX.to_string();
    if text == permanent {
        return Ok(i64::MAX);
    }
    // A deadline is never earlier than its save, but the start of one is.
    if let Ok(until) = text.parse::<i64>()
        && until >= written
        && !permanent.starts_with(&*text)
    {
        return Ok(until);
    }
    // The clock may have been set back since.
    let wait = i64::try_from(UNKNOWN_BAN.as_millis()).map_err(|_| ())?;
    Ok(written.min(now()).saturating_add(wait))
}

impl Policy {
    pub fn load(file: PathBuf, sink: Arc<dyn Sink>) -> Result<Arc<Self>, ()> {
        let until = read(&file)?;
        Ok(Arc::new(Self {
            file,
            until: Mutex::new(until),
            sink,
        }))
    }

    pub fn blocked(&self) -> bool {
        !self.delay().is_zero()
    }

    pub fn permanent(&self) -> bool {
        self.until.lock().map_or(true, |v| *v == i64::MAX)
    }

    pub fn announce_wait(&self) {
        let deadline = self.until.lock().map_or(i64::MAX, |v| *v);
        if deadline > now() {
            self.sink.state(5, deadline, "");
        }
    }

    pub fn failed(&self) {
        // No reconnect on an abnormal task exit. Preserve any saved admission deadline.
        self.sink.state(9, 0, "");
    }

    pub fn exited(&self) {
        let deadline = self.until.lock().map_or(i64::MAX, |v| *v);
        self.sink.state(9, deadline, "");
    }

    pub fn clear_pair_code(&self) {
        self.sink.state(15, 0, "");
    }

    pub fn pair_code_failed(&self) {
        self.sink.state(12, 0, "");
    }

    pub fn restrict(&self, duration: Option<Duration>) -> bool {
        let deadline = duration
            .filter(|d| !d.is_zero())
            .and_then(|d| i64::try_from(d.as_millis()).ok())
            .and_then(|ms| now().checked_add(ms))
            .unwrap_or(i64::MAX);
        let Ok(mut until) = self.until.lock() else {
            return false;
        };
        *until = deadline.max(*until);
        let temp = self.file.with_extension("tmp");
        let saved = fs::write(&temp, until.to_string())
            .and_then(|_| fs::rename(&temp, &self.file))
            .is_ok();
        let deadline = *until;
        drop(until);
        self.sink.state(if saved { 5 } else { 6 }, deadline, "");
        saved
    }
}

impl ConnectAdmission for Policy {
    fn delay(&self) -> Duration {
        let until = self.until.lock().map(|n| *n).unwrap_or(i64::MAX);
        Duration::from_millis(
            u64::try_from(until.saturating_sub(now()))
                .unwrap_or(0)
                .min(86_400_000),
        )
    }
    fn recheck(&self) -> Duration {
        self.delay()
    }
}

pub struct Events(pub Arc<Policy>);

/// The chat, and on a second line who is typing when it is a group.
fn typing_payload(source: &MessageSource) -> String {
    let chat = source.chat.to_non_ad_string();
    if source.is_group {
        format!("{chat}\n{}", source.sender.to_non_ad_string())
    } else {
        chat
    }
}

/// How many people in a group are online. The engine's presence event leaves the number out.
/// WhatsApp sends none when we may not know it, which counts as zero.
pub(crate) fn online_count(sink: &dyn Sink, stanza: &OwnedNodeRef) -> Interception {
    let node = stanza.get();
    let group = node
        .get_attr("from")
        .and_then(|from| from.to_jid())
        .filter(|from| stanza.tag() == "presence" && from.is_group());
    if let Some(group) = group {
        let count = node
            .get_attr("count")
            .and_then(|count| count.as_str().parse::<u32>().ok())
            .unwrap_or(0);
        sink.state(25, i64::from(count), &group.to_non_ad_string());
    }
    Interception::Pass
}

impl EventHandler for Events {
    fn handle_event(&self, event: Arc<Event>) {
        let policy = &self.0;
        match &*event {
            Event::TemporaryBan(ban) => {
                let wait = if ban.expire.is_zero() {
                    UNKNOWN_BAN
                } else {
                    ban.expire
                };
                policy.restrict(Some(wait));
            }
            Event::ClientOutdated(_)
            | Event::ConnectFailure(ConnectFailure {
                reason: ConnectFailureReason::ClientOutdated,
                ..
            }) => {
                // Stop this driver. A newer build must still be able to open the store.
                if let Ok(mut until) = policy.until.lock() {
                    *until = i64::MAX;
                }
                policy.sink.state(10, 0, "");
            }
            Event::LoggedOut(_) | Event::StreamReplaced(_) => {
                policy.restrict(None);
            }
            Event::ConnectFailure(failure) if failure.reason.is_logged_out() => {
                policy.restrict(None);
            }
            Event::ConnectFailure(failure) if !failure.reason.should_reconnect() => {
                let wait = if failure.reason == ConnectFailureReason::TempBanned {
                    UNKNOWN_BAN
                } else {
                    REFUSED
                };
                policy.restrict(Some(wait));
            }
            Event::StreamError(error) if matches!(error.code.as_str(), "429" | "503") => {
                let seconds = if error.code == "429" { 180 } else { 60 };
                policy.restrict(Some(Duration::from_secs(seconds)));
            }
            Event::ConnectFailure(failure)
                if failure.reason == ConnectFailureReason::ServiceUnavailable =>
            {
                policy.restrict(Some(Duration::from_secs(60)));
            }
            _ if policy.blocked() => {}
            Event::PairingQrCode(qr) => {
                let ttl = i64::try_from(qr.timeout.as_millis()).unwrap_or(0);
                policy.sink.state(2, now().saturating_add(ttl), &qr.code);
            }
            Event::PairingCode(pc) => {
                let ttl = i64::try_from(pc.timeout.as_millis()).unwrap_or(0);
                policy.sink.state(11, now().saturating_add(ttl), &pc.code);
            }
            Event::PairingCodeError(err) => {
                let reason = match err.rejection {
                    Some(r) if r.is_throttled() => 1,
                    Some(PairCodeRejection::FeatureNotAvailable) => 2,
                    _ => 0,
                };
                policy.sink.state(12, reason, "");
            }
            Event::PairingCodeRefresh(_) => policy.sink.state(13, 0, ""),
            Event::PairingQrCodesExhausted(exhausted) => {
                if exhausted.disconnected {
                    policy.sink.state(8, 0, "");
                } else {
                    policy.sink.state(14, 0, "");
                }
            }
            Event::Presence(p) if !p.from.is_group() => policy.sink.state(
                if p.status == PresenceStatus::Available {
                    21
                } else {
                    20
                },
                // Only sent when the contact shares it.
                p.last_seen.map_or(0, |t| t.as_millis()),
                &p.from.to_non_ad_string(),
            ),
            Event::ChatPresence(p) if !p.source.is_from_me => {
                let code = match p.state {
                    ChatActivity::Typing => 22,
                    ChatActivity::RecordingAudio => 23,
                    _ => 24,
                };
                policy.sink.state(code, 0, &typing_payload(&p.source));
            }
            // Whether there was nothing to open at all. Who posted it stays here.
            Event::UndecryptableMessage(lost)
                if (lost.info.is_status_stanza || lost.info.source.chat.is_status_broadcast())
                    && !lost.info.source.is_from_me
                    && lost.decrypt_fail_mode != DecryptFailMode::Hide =>
            {
                policy.sink.state(27, i64::from(lost.is_unavailable), "");
            }
            Event::Connected(_) => policy.sink.state(3, 0, ""),
            // Pairing normally hands off to a new connection. Only a terminal
            // pairing event should end the flow during this transition.
            Event::PairSuccess(_) => policy.sink.state(7, 0, ""),
            Event::PairError(_) => policy.sink.state(8, 0, ""),
            Event::Disconnected(_) | Event::ConnectFailure(_) => policy.sink.state(4, 0, ""),
            _ => {}
        }
    }
}
