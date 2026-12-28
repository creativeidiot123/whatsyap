mod ask;
mod channels;
mod compose;
mod incoming;
mod jni_api;
mod media;
mod new_chats;
mod peer_profiles;
mod policy;
mod profile;
mod revoke;
mod settings;
mod status;

use incoming::Incoming;
use new_chats::NewChats;
use policy::{Events, Policy};
use std::path::Path;
use std::sync::Arc;
use std::sync::atomic::{AtomicI64, Ordering};
use std::time::Duration;
use tokio::sync::Mutex;
use tokio::time::timeout;
use whatsapp_rust::DeregistrationOutcome;
use whatsapp_rust::bot::Bot;
use whatsapp_rust::client::Client;
use whatsapp_rust::features::PresencePolicy;
use whatsapp_rust::prelude::MessageBuilderExt;
use whatsapp_rust::send::{SendOptions, SendRequest};
use whatsapp_rust::store::{SqliteDatabase, SqliteDatabaseConfig};
use whatsapp_rust::types::events::EventKind;
use whatsapp_rust::wacore::types::message_ref::MessageId;
use whatsapp_rust::wacore_binary::{Jid, JidExt};
use whatsapp_rust::waproto::whatsapp::{ContextInfo, Message};
use whatsapp_rust::{EditRequest, InterceptorHandle, MessageRef, OwnedNodeRef};

trait Sink: Send + Sync + 'static {
    fn state(&self, code: i32, deadline: i64, data: &str);
    fn commit(&self, batch: &[u8]) -> bool;
}

enum Driver {
    Ready(Bot),
    Running(Arc<Client>, tokio::task::JoinSet<()>),
}

impl Driver {
    async fn stop(self, unlink: bool) -> Result<bool, ()> {
        let client = match &self {
            Self::Ready(bot) => bot.client(),
            Self::Running(client, _) => client.clone(),
        };
        let release = client.store_release();
        let (clean, confirmed) = if unlink {
            let report = client.logout().await;
            (
                report.shutdown.is_clean(),
                matches!(report.deregistration, DeregistrationOutcome::Confirmed),
            )
        } else {
            (client.shutdown().await.is_clean(), false)
        };
        match self {
            Self::Running(held, mut supervisor) => {
                drop(held);
                supervisor.join_next().await.ok_or(())?.map_err(|_| ())?;
            }
            Self::Ready(bot) => drop(bot),
        }
        drop(client);
        release.wait().await;
        if clean { Ok(confirmed) } else { Err(()) }
    }
}

struct Session {
    handle: i64,
    dir: std::path::PathBuf,
    driver: Driver,
    policy: Arc<Policy>,
    drain: tokio::task::JoinHandle<()>,
    pair_task: Option<tokio::task::JoinHandle<()>>,
    /// Dropping it stops the group online counts.
    _online_counts: InterceptorHandle,
}

#[derive(Default)]
enum Slot {
    #[default]
    Free,
    Active(Box<Session>),
    Quarantined,
}

static SLOTS: [Mutex<Slot>; 4] = [const { Mutex::const_new(Slot::Free) }; 4];
static GENERATION: AtomicI64 = AtomicI64::new(1);

fn slot(index: i32) -> Result<&'static Mutex<Slot>, ()> {
    SLOTS.get(usize::try_from(index).map_err(|_| ())?).ok_or(())
}

async fn open(index: i32, root: &Path, sink: Arc<dyn Sink>) -> Result<i64, ()> {
    let mut slot = slot(index)?.lock().await;
    if !matches!(*slot, Slot::Free) || !root.is_absolute() {
        return Err(());
    }
    let handle = GENERATION
        .try_update(Ordering::Relaxed, Ordering::Relaxed, |n| n.checked_add(1))
        .map_err(|_| ())?;
    let dir = root.join(format!("web-{index}"));
    std::fs::create_dir_all(&dir).map_err(|_| ())?;
    let policy = Policy::load(dir.join("blocked"), sink.clone())?;
    if policy.permanent() {
        return Err(());
    }
    let path = dir.join("session.db");
    let db = SqliteDatabase::open(
        path.to_str().ok_or(())?,
        SqliteDatabaseConfig::default().with_read_pool_size(1),
    )
    .await
    .map_err(|_| ())?;
    let (incoming, drain) = Incoming::start(sink.clone());
    let receipts = incoming.clone();
    let new_chats = NewChats::load(dir.join("new-chats"), sink.clone());
    let limits = new_chats.clone();
    let result = Bot::builder()
        .with_presence_policy(PresencePolicy::Manual)
        .on_event_for(
            &[
                EventKind::ServerAck,
                EventKind::Receipt,
                EventKind::ContactUpdate,
                EventKind::ContactRemoved,
                EventKind::GroupUpdate,
                EventKind::PinUpdate,
                EventKind::MarkChatAsReadUpdate,
                EventKind::MuteUpdate,
                EventKind::ArchiveUpdate,
                EventKind::StarUpdate,
                EventKind::DeleteMessageForMeUpdate,
                EventKind::ClearChatUpdate,
                EventKind::DeleteChatUpdate,
                EventKind::LockChatUpdate,
                EventKind::UndecryptableMessage,
                EventKind::ReachoutTimelockUpdate,
            ],
            move |event, client| {
                let receipts = receipts.clone();
                let limits = limits.clone();
                async move {
                    receipts.progress(&client, &event).await;
                    limits.observe(&client, &event).await;
                }
            },
        )
        .with_backend(db.store(1))
        .with_connect_admission_arc(policy.clone())
        .with_history_sync_capture_hook(incoming.clone())
        .with_inbound_durability_hook(incoming)
        .with_event_handler(Events(policy.clone()))
        .build()
        .await;
    let Ok(bot) = result else {
        drain.abort();
        let _ = drain.await;
        return Err(());
    };
    let counts = sink.clone();
    let online_counts =
        bot.client()
            .add_stanza_interceptor(Arc::new(move |stanza: &OwnedNodeRef| {
                policy::online_count(counts.as_ref(), stanza)
            }));
    let snapshot = bot.client().persistence_manager().get_device_snapshot();
    let restored = snapshot.pn.is_some() || snapshot.lid.is_some();
    // A slot can be reused. Bind the local outbox to this linked device's
    // persistent identity, without exposing keys or phone numbers to Room.
    let owner = ring::digest::digest(
        &ring::digest::SHA256,
        snapshot.identity_key.public_key.public_key_bytes(),
    );
    let owner: String = owner.as_ref().iter().map(|b| format!("{b:02x}")).collect();
    sink.state(i32::from(restored), 0, &owner);
    new_chats.restore();
    *slot = Slot::Active(Box::new(Session {
        handle,
        dir,
        driver: Driver::Ready(bot),
        policy,
        drain,
        pair_task: None,
        _online_counts: online_counts,
    }));
    Ok(handle)
}

/// Whether a slot's store may never connect again (logout, takeover).
fn blocked_for_good(index: i32, root: &Path) -> bool {
    policy::read(&root.join(format!("web-{index}")).join("blocked")) == Ok(i64::MAX)
}

/// Moves a permanently blocked store aside so the slot can link a new account.
/// Its credentials are never opened again; usable sessions must unlink instead.
async fn retire(index: i32, root: &Path) -> Result<(), ()> {
    let slot = slot(index)?.lock().await;
    let dir = root.join(format!("web-{index}"));
    if !matches!(*slot, Slot::Free)
        || !root.is_absolute()
        || policy::read(&dir.join("blocked"))? != i64::MAX
    {
        return Err(());
    }
    let archive = dir.with_extension(format!("retired-blocked-{}", policy::now()));
    if archive.try_exists().map_err(|_| ())? {
        return Err(());
    }
    std::fs::rename(dir, archive).map_err(|_| ())
}

impl Slot {
    fn active(&self, handle: i64) -> Result<&Session, ()> {
        match self {
            Self::Active(session) if session.handle == handle => Ok(session),
            _ => Err(()),
        }
    }

    fn take(&mut self, handle: i64) -> Result<Box<Session>, ()> {
        self.active(handle)?;
        let Self::Active(session) = std::mem::replace(self, Self::Quarantined) else {
            return Err(());
        };
        Ok(session)
    }

    fn start(&mut self, handle: i64) -> Result<(), ()> {
        if self.active(handle)?.policy.permanent() {
            return Err(());
        }
        let mut session = self.take(handle)?;
        if let Driver::Ready(bot) = session.driver {
            let policy = session.policy.clone();
            policy.announce_wait();
            let runner = bot.spawn();
            let client = runner.client();
            let mut supervisor = tokio::task::JoinSet::new();
            supervisor.spawn(async move {
                match runner.await {
                    whatsapp_rust::BotRunOutcome::Completed(_) => policy.exited(),
                    _ => policy.failed(),
                }
            });
            session.driver = Driver::Running(client, supervisor);
        }
        *self = Self::Active(session);
        Ok(())
    }

    async fn close(&mut self, handle: i64, unlink: bool) -> Result<i32, ()> {
        let session = self.take(handle)?;
        let reusable = unlink && !session.policy.blocked();
        let recorded = !unlink || session.policy.restrict(None);
        // Shutdown can wait on SDK flushes. Never reassign a store after an
        // incomplete shutdown or leave its batch worker waiting for new input.
        let Session {
            driver,
            dir,
            mut drain,
            pair_task,
            ..
        } = *session;
        let shutdown = async {
            if let Some(task) = pair_task {
                task.abort();
                let _ = task.await;
            }
            let confirmed = driver.stop(unlink).await?;
            (&mut drain).await.map_err(|_| ())?;
            Ok::<_, ()>(confirmed)
        };
        let Ok(Ok(confirmed)) = timeout(Duration::from_secs(30), shutdown).await else {
            drain.abort();
            return Err(());
        };
        if !recorded {
            return Err(());
        }
        // Keep all old credentials isolated. The blocked marker survives an interrupted move.
        if reusable {
            let archive = dir.with_extension(format!("retired-{handle}-{}", policy::now()));
            if archive.exists() {
                return Err(());
            }
            std::fs::rename(dir, archive).map_err(|_| ())?;
        }
        *self = Slot::Free;
        Ok(if !unlink || confirmed { 1 } else { 2 })
    }

    fn request_pair_code(&mut self, handle: i64, phone: String) -> Result<(), ()> {
        if !valid_pair_phone(&phone) {
            return Err(());
        }
        let Self::Active(session) = self else {
            return Err(());
        };
        if session.handle != handle || session.policy.blocked() {
            return Err(());
        }
        let Driver::Running(client, _) = &session.driver else {
            return Err(());
        };
        if client.is_logged_in() {
            return Err(());
        }
        let previous = session.pair_task.take();
        let client = client.clone();
        let policy = session.policy.clone();
        policy.clear_pair_code();
        session.pair_task = Some(tokio::spawn(async move {
            if let Some(task) = previous {
                task.abort();
                let _ = task.await;
            }
            if client
                .wait_for_socket_ready(Duration::from_secs(30))
                .await
                .is_err()
            {
                if !policy.blocked() && !client.is_logged_in() {
                    policy.pair_code_failed();
                }
                return;
            }
            if policy.blocked() || client.is_logged_in() {
                return;
            }
            client.cancel_pair_code().await;
            let options = whatsapp_rust::pair_code::PairCodeOptions {
                phone_number: phone,
                ..Default::default()
            };
            let _ = client.pair_with_code(options).await;
        }));
        Ok(())
    }

    fn online(&self, handle: i64) -> Option<Arc<Client>> {
        let session = self.active(handle).ok()?;
        let Driver::Running(client, _) = &session.driver else {
            return None;
        };
        if session.policy.blocked() || !client.is_logged_in() || !client.is_socket_connected() {
            return None;
        }
        Some(client.clone())
    }
}

fn valid_pair_phone(phone: &str) -> bool {
    (7..=15).contains(&phone.len())
        && !phone.starts_with('0')
        && phone.bytes().all(|b| b.is_ascii_digit())
}

async fn cancel_pair_code(slot: &Mutex<Slot>, handle: i64) -> Result<(), ()> {
    let (client, previous) = {
        let mut guard = slot.lock().await;
        let Slot::Active(session) = &mut *guard else {
            return Err(());
        };
        if session.handle != handle {
            return Err(());
        }
        let Driver::Running(client, _) = &session.driver else {
            return Err(());
        };
        if client.is_logged_in() {
            return Err(());
        }
        session.policy.clear_pair_code();
        (client.clone(), session.pair_task.take())
    };
    if let Some(task) = previous {
        task.abort();
        let _ = task.await;
    }
    client.cancel_pair_code().await;
    Ok(())
}

/// What a send carries besides its content.
#[derive(Default)]
pub(crate) struct Extras {
    /// Seconds until the message disappears, 0 to keep it.
    pub timer: u32,
    /// How often it was forwarded, 0 when it is original.
    pub forwarded: u32,
    /// People named in the text, so their phones notify them.
    pub mentions: Vec<String>,
    /// The text says @all, which WhatsApp sends as a flag instead of a list.
    pub everyone: bool,
}

impl Extras {
    fn options(&self, id: MessageId) -> SendOptions {
        let options = SendOptions::default().with_message_id(id);
        if self.timer > 0 {
            options.with_ephemeral_expiration(self.timer)
        } else {
            options
        }
    }

    fn context(&self, quoted: Option<ContextInfo>) -> Option<ContextInfo> {
        if self.forwarded == 0 && self.mentions.is_empty() && !self.everyone {
            return quoted;
        }
        let mut context = quoted.unwrap_or_default();
        if self.forwarded > 0 {
            context.is_forwarded = Some(true);
            context.forwarding_score = Some(self.forwarded);
        }
        context.mentioned_jid = self.mentions.clone();
        context.non_jid_mentions = self.everyone.then_some(1);
        Some(context)
    }
}

// Kotlin joins every send before it closes the session. A slow send must not hold the
// native slot mutex needed by network changes, local lookups or read receipts.
async fn send(
    slot: &Mutex<Slot>,
    handle: i64,
    chat: &str,
    id: &str,
    body: compose::Body,
    quote: Option<(String, String, String)>,
    extras: Extras,
) -> Result<i32, ()> {
    let client = slot.lock().await.online(handle).ok_or(())?;
    let to: Jid = chat.parse().map_err(|_| ())?;
    if !(to.is_pn() || to.is_lid() || to.is_group()) || to.to_string() != chat {
        return Err(());
    }
    let options = extras.options(MessageId::new(id).map_err(|_| ())?);
    let quoted = match quote {
        Some(parts) => Some(quote_context(&client, parts)?),
        None => None,
    };
    let content = body.message(extras.context(quoted)).ok_or(())?;
    Ok(dispatch(&client, &to, id, content, options).await)
}

fn quote_context(
    client: &Client,
    (qid, author, body): (String, String, String),
) -> Result<ContextInfo, ()> {
    if qid.is_empty() || body.is_empty() || body.len() > 65536 {
        return Err(());
    }
    let sender = if author.is_empty() {
        let snapshot = client.persistence_manager().get_device_snapshot();
        snapshot
            .lid
            .as_ref()
            .or(snapshot.pn.as_ref())
            .ok_or(())?
            .to_non_ad_string()
    } else {
        let jid = author.parse::<Jid>().map_err(|_| ())?;
        if !jid.is_lid() && !jid.is_pn() {
            return Err(());
        }
        jid.to_non_ad_string()
    };
    quoted(&qid, sender, &body).ok_or(())
}

/// An answer to an update goes to its author's chat and points back at the update.
fn quoted(qid: &str, sender: String, body: &str) -> Option<ContextInfo> {
    let update = qid.strip_prefix("status@broadcast/");
    let id = update.unwrap_or(qid);
    if id.is_empty() {
        return None;
    }
    let mut context =
        whatsapp_rust::wacore::proto_helpers::build_quote_context(id, sender, &Message::text(body));
    if update.is_some() {
        context.remote_jid = Some("status@broadcast".to_owned());
    }
    Some(context)
}

async fn dispatch(
    client: &Client,
    to: &Jid,
    id: &str,
    content: Message,
    options: SendOptions,
) -> i32 {
    let request = SendRequest::new(to, content).with_options(options);
    // After dispatch a failure or timeout cannot prove the server rejected the write.
    match timeout(Duration::from_secs(30), client.send(request)).await {
        Ok(Ok(result)) if result.message_id == id => 1,
        _ => 2,
    }
}

async fn edit_text(
    slot: &Mutex<Slot>,
    handle: i64,
    chat: &str,
    id: &str,
    text: &str,
) -> Result<i32, ()> {
    if text.trim().is_empty() || text.len() > 65536 {
        return Err(());
    }
    let client = slot.lock().await.online(handle).ok_or(())?;
    let to: Jid = chat.parse().map_err(|_| ())?;
    if !(to.is_pn() || to.is_lid() || to.is_group()) || to.to_string() != chat {
        return Err(());
    }
    let msg_id = MessageId::new(id).map_err(|_| ())?;
    let target = MessageRef::new(&to, msg_id, None, true).map_err(|_| ())?;
    let request = EditRequest::new(target, Message::text(text));
    Ok(i32::from(matches!(
        timeout(Duration::from_secs(15), client.edit_message(request)).await,
        Ok(Ok(_))
    )))
}

#[cfg(test)]
mod tests;
