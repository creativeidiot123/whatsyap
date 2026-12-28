//! WhatsApp can stop an account from writing to people it has no chat with yet. This keeps until
//! when, so the app can hold such messages back instead of sending them to be refused.
use crate::Sink;
use crate::policy::now;
use std::fs;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::time::timeout;
use whatsapp_rust::client::Client;
use whatsapp_rust::features::{CappingStatus, NewChatMessageCapping, ReachoutTimelock};
use whatsapp_rust::types::events::Event;
use whatsapp_rust::wacore::types::events::ServerAck;

const HOUR: i64 = 3_600_000;
/// A restriction whose end WhatsApp did not name.
const UNKNOWN: i64 = 24 * HOUR;
/// The person has never written to us. It often means new chats are restricted, but not always.
const NO_TOKEN: u16 = 463;
/// The account used up the new chats it may start.
const CAPPED: u16 = 475;

/// Why the server refused a message of ours, 0 when it gave no number. `None` when it accepted it.
pub(crate) fn refusal(ack: &ServerAck) -> Option<u16> {
    let error = ack.error.as_deref()?;
    Some(error.trim().parse().unwrap_or(0))
}

/// WhatsApp has two separate limits. News about one says nothing about the other.
#[derive(Clone, Copy)]
enum Limit {
    Timelock,
    Cap,
}

/// Milliseconds, 0 for never.
#[derive(Clone, Copy, Default, PartialEq, Debug)]
struct Saved {
    timelock: i64,
    cap: i64,
    asked: i64,
}

impl Saved {
    fn read(raw: &str) -> Option<Self> {
        let mut parts = raw.split(' ').map(|part| part.parse().ok());
        Some(Self {
            timelock: parts.next()??,
            cap: parts.next()??,
            asked: parts.next()??,
        })
    }

    fn end(&mut self, limit: Limit) -> &mut i64 {
        match limit {
            Limit::Timelock => &mut self.timelock,
            Limit::Cap => &mut self.cap,
        }
    }

    fn until(&self) -> i64 {
        self.timelock.max(self.cap)
    }
}

pub(crate) struct NewChats {
    file: PathBuf,
    saved: Mutex<Saved>,
    sink: Arc<dyn Sink>,
}

/// When a restriction ends, 0 when there is none. `None` when the answer doesn't say.
fn end(active: Option<bool>, seconds: Option<i64>, now: i64) -> Option<i64> {
    if !active? {
        return Some(0);
    }
    let Some(seconds) = seconds.filter(|s| *s > 0) else {
        return Some(now.saturating_add(UNKNOWN));
    };
    // A notice can arrive long after it was sent.
    let until = seconds.saturating_mul(1000);
    Some(if until > now { until } else { 0 })
}

fn timelock(state: &ReachoutTimelock, now: i64) -> Option<i64> {
    let ends = state.time_enforcement_ends.as_deref();
    end(state.is_active, ends.and_then(|s| s.parse().ok()), now)
}

fn cap(state: &NewChatMessageCapping, now: i64) -> Option<i64> {
    let capped = state.capping_status.as_ref()? == &CappingStatus::Capped;
    end(Some(capped), state.cycle_end_timestamp, now)
}

impl NewChats {
    pub(crate) fn load(file: PathBuf, sink: Arc<dyn Sink>) -> Arc<Self> {
        // Losing this only costs one more refused message, so a damaged file counts as none.
        let saved = fs::read_to_string(&file)
            .ok()
            .and_then(|raw| Saved::read(&raw))
            .unwrap_or_default();
        Arc::new(Self {
            file,
            saved: Mutex::new(saved),
            sink,
        })
    }

    fn until(&self) -> i64 {
        self.saved.lock().map_or(0, |s| s.until())
    }

    /// Tells the app about a restriction from before it was opened. It expects none otherwise.
    pub(crate) fn restore(&self) {
        if self.until() > now() {
            self.announce();
        }
    }

    fn announce(&self) {
        // Held while telling the app, so that older news can't arrive last.
        let Ok(saved) = self.saved.lock() else { return };
        let until = saved.until();
        self.sink
            .state(26, if until > now() { until } else { 0 }, "");
    }

    fn change(&self, how: impl FnOnce(&mut Saved)) {
        if let Ok(mut saved) = self.saved.lock() {
            how(&mut saved);
            let temp = self.file.with_extension("tmp");
            let text = format!("{} {} {}", saved.timelock, saved.cap, saved.asked);
            // Without room on the phone it still holds until the app is closed.
            let _ = fs::write(&temp, text).and_then(|()| fs::rename(&temp, &self.file));
        }
    }

    fn known(&self, limit: Limit) -> i64 {
        self.saved.lock().map_or(0, |mut s| *s.end(limit))
    }

    fn learn(&self, limit: Limit, until: i64) {
        self.change(|saved| *saved.end(limit) = until);
        self.announce();
    }

    /// An answer is older than any news that came in while we waited for it.
    fn answered(&self, limit: Limit, before: i64, until: i64) {
        self.change(|saved| {
            let end = saved.end(limit);
            if *end == before {
                *end = until;
            }
        });
        self.announce();
    }

    /// At most one question an hour, also across restarts.
    fn may_ask(&self, now: i64) -> bool {
        let mut may = false;
        self.change(|saved| {
            may = !(0..HOUR).contains(&now.saturating_sub(saved.asked));
            if may {
                saved.asked = now;
            }
        });
        may
    }

    pub(crate) async fn observe(&self, client: &Client, event: &Event) {
        match event {
            Event::ReachoutTimelockUpdate(update) => {
                if let Some(until) = timelock(&update.state, now()) {
                    self.learn(Limit::Timelock, until);
                }
            }
            Event::ServerAck(ack) if ack.class.as_deref() == Some("message") => {
                if let Some(code) = refusal(ack) {
                    self.refused(client, code).await;
                }
            }
            _ => {}
        }
    }

    /// The refusal itself never says how long it lasts.
    async fn refused(&self, client: &Client, code: u16) {
        let limit = match code {
            NO_TOKEN => Limit::Timelock,
            CAPPED => Limit::Cap,
            _ => return,
        };
        let at = now();
        if code == CAPPED && self.known(limit) <= at {
            self.learn(limit, at.saturating_add(UNKNOWN));
        }
        if !self.may_ask(at) {
            return;
        }
        let before = self.known(limit);
        let mex = client.mex();
        let answer = timeout(Duration::from_secs(20), async {
            match limit {
                Limit::Timelock => timelock(&mex.fetch_reachout_timelock().await.ok()?, now()),
                Limit::Cap => cap(
                    &mex.fetch_new_chat_message_capping_info().await.ok()?,
                    now(),
                ),
            }
        });
        if let Ok(Some(until)) = answer.await {
            self.answered(limit, before, until);
        }
    }
}

#[cfg(test)]
#[path = "new_chats_tests.rs"]
mod tests;
