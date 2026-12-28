use super::*;
use std::fs;
use std::sync::atomic::AtomicUsize;

use whatsapp_rust::ConnectAdmission;

#[derive(Default)]
struct Recorder(AtomicUsize, AtomicUsize);

impl Sink for Recorder {
    fn state(&self, code: i32, _: i64, _: &str) {
        self.0.fetch_add(1, Ordering::Relaxed);
        self.1.store(code as usize, Ordering::Relaxed);
    }
    fn commit(&self, _: &[u8]) -> bool {
        true
    }
}

fn root(name: &str) -> std::path::PathBuf {
    let dir = std::env::temp_dir().join(format!("web-{name}-{}", std::process::id()));
    fs::create_dir(&dir).unwrap();
    dir
}

#[tokio::test]
async fn four_offline_web_clients_never_share_a_session() {
    let dir = root("isolation");
    let sink = Arc::new(Recorder::default());
    let make = |i| open(i, &dir, sink.clone());
    assert!(make(-1).await.is_err());
    assert!(make(4).await.is_err());
    let (a, b) = tokio::join!(make(0), make(1));
    let (a, b) = (a.unwrap(), b.unwrap());
    assert!(make(0).await.is_err());
    assert!(slot(0).unwrap().lock().await.active(b).is_err());
    // Neither a stale generation nor a restored but unstarted bot can send or edit.
    for handle in [a, b] {
        assert!(
            send(
                slot(0).unwrap(),
                handle,
                "123@g.us",
                "id",
                compose::Body::Text("offline".into()),
                None,
                Default::default()
            )
            .await
            .is_err()
        );
        assert!(
            edit_text(slot(0).unwrap(), handle, "123@g.us", "id", "updated")
                .await
                .is_err()
        );
        assert!(
            edit_text(slot(0).unwrap(), handle, "123@g.us", "id", "   ")
                .await
                .is_err()
        );
        assert!(slot(0).unwrap().try_lock().is_ok());
    }
    let (c, d) = tokio::join!(make(2), make(3));
    let (c, d) = (c.unwrap(), d.unwrap());
    assert_eq!(sink.0.load(Ordering::Relaxed), 4);
    assert_eq!(jni_api::guard(0, Some(b), -1, || panic!("stale")), -1);
    assert_eq!(sink.0.load(Ordering::Relaxed), 4);
    assert_eq!(jni_api::guard(0, Some(a), -1, || panic!("send")), -1);
    assert_eq!(sink.1.load(Ordering::Relaxed), 9);
    assert_eq!(jni_api::guard(1, Some(b), -1, || 1), 1);
    for i in 0..4 {
        assert!(dir.join(format!("web-{i}/session.db")).is_file());
    }
    let close = |i, h, unlink| async move { slot(i).unwrap().lock().await.close(h, unlink).await };
    let other = slot(1).unwrap().lock().await;
    assert_eq!(close(0, a, true).await, Ok(2));
    assert!(other.active(b).is_ok());
    drop(other);
    let replaced = make(0).await.unwrap();
    assert_ne!(a, replaced);
    assert!(slot(0).unwrap().lock().await.active(a).is_err());
    assert_eq!(close(0, replaced, false).await, Ok(1));
    assert_eq!(close(1, b, false).await, Ok(1));
    // Exercise the real supervisor without opening a socket. Shutdown must wake
    // the admission gate and release every reference to the store.
    fs::write(
        dir.join("web-1/blocked"),
        (policy::now() + 600_000).to_string(),
    )
    .unwrap();
    let fresh = make(1).await.unwrap();
    assert_ne!(fresh, b);
    assert!(close(1, b, true).await.is_err());
    slot(1).unwrap().lock().await.start(fresh).unwrap();
    assert_eq!(sink.1.load(Ordering::Relaxed), 5);
    assert_eq!(close(1, fresh, false).await, Ok(1));
    assert_eq!(sink.1.load(Ordering::Relaxed), 9);
    let restored = make(1).await.unwrap();
    assert_eq!(close(1, restored, false).await, Ok(1));
    assert_eq!(close(2, c, false).await, Ok(1));
    assert_eq!(close(3, d, false).await, Ok(1));

    // A logged-out store stays closed until it is retired, then the slot links afresh.
    assert!(retire(2, &dir).await.is_err());
    assert!(retire(3, Path::new("relative")).await.is_err());
    fs::write(dir.join("web-3/blocked"), i64::MAX.to_string()).unwrap();
    assert!(blocked_for_good(3, &dir));
    assert!(!blocked_for_good(2, &dir));
    assert!(make(3).await.is_err());
    retire(3, &dir).await.unwrap();
    assert!(!dir.join("web-3").exists());
    let archived = fs::read_dir(&dir)
        .unwrap()
        .filter(|e| {
            let name = e.as_ref().unwrap().file_name();
            name.to_string_lossy().starts_with("web-3.retired-blocked-")
        })
        .count();
    assert_eq!(archived, 1);
    assert!(retire(3, &dir).await.is_err());
    let relinked = make(3).await.unwrap();
    assert!(!blocked_for_good(3, &dir));
    assert_eq!(close(3, relinked, false).await, Ok(1));
    fs::remove_dir_all(dir).unwrap();
}

#[test]
fn only_logouts_retire_a_store_and_unknown_bans_wait() {
    use whatsapp_rust::types::events::{
        ConnectFailure, ConnectFailureReason, Event, EventHandler, TempBanReason, TemporaryBan,
    };
    let dir = root("refusals");
    let sink = Arc::new(Recorder::default());
    let fail = |name: &str, event: Event| {
        let policy = Policy::load(dir.join(name), sink.clone()).unwrap();
        Events(policy.clone()).handle_event(Arc::new(event));
        policy
    };
    let refused = |reason| Event::ConnectFailure(ConnectFailure::builder().reason(reason).build());
    let hour = Duration::from_secs(3600);

    let ban = fail(
        "zero",
        Event::TemporaryBan(Box::new(
            TemporaryBan::builder()
                .code(TempBanReason::BlockedByUsers)
                .expire(Duration::ZERO)
                .build(),
        )),
    );
    assert!(!ban.permanent());
    assert!(ban.recheck() > 23 * hour);
    let unstated = fail("unstated", refused(ConnectFailureReason::TempBanned));
    assert!(!unstated.permanent());
    assert!(unstated.recheck() > 23 * hour);
    for (name, reason) in [
        ("generic", ConnectFailureReason::Generic),
        ("cat", ConnectFailureReason::CatExpired),
        ("unknown", ConnectFailureReason::Unknown(0)),
    ] {
        let policy = fail(name, refused(reason));
        assert!(!policy.permanent());
        assert!(policy.recheck() > hour - Duration::from_secs(60));
        assert!(policy.recheck() <= hour);
    }
    assert!(fail("locked", refused(ConnectFailureReason::AccountLocked)).permanent());
    let retry = fail("busy", refused(ConnectFailureReason::ServiceUnavailable));
    assert!(retry.recheck() <= Duration::from_secs(60));
    fs::remove_dir_all(dir).unwrap();
}

#[test]
fn restriction_survives_reopen_without_spreading_to_other_accounts() {
    let dir = root("limits");
    let sink = Arc::new(Recorder::default());
    let load = |name| Policy::load(dir.join(name), sink.clone()).unwrap();
    let a = load("a");
    assert!(!a.blocked());
    assert!(a.restrict(Some(Duration::from_secs(600))));
    assert!(a.restrict(Some(Duration::from_secs(2))));
    assert!(load("a").recheck() > Duration::from_secs(500));
    assert!(!load("a").permanent());
    let update = load("update");
    use whatsapp_rust::types::events::{ClientOutdated, Event, EventHandler};
    Events(update.clone()).handle_event(Arc::new(Event::ClientOutdated(
        ClientOutdated::builder().build(),
    )));
    assert!(update.blocked());
    assert!(!load("update").blocked());
    assert!(!load("b").blocked());
    fs::write(dir.join("a"), "1").unwrap();
    assert!(!load("a").blocked());
    fs::write(dir.join("a"), "bad").unwrap();
    assert!(Policy::load(dir.join("a"), sink).is_err());
    fs::remove_dir_all(dir).unwrap();
}

#[test]
fn an_unfinished_cooldown_save_still_waits_but_never_locks_the_account_out() {
    let dir = root("unfinished");
    let sink = Arc::new(Recorder::default());
    let hour = Duration::from_secs(3600);
    let start = std::time::SystemTime::now();
    let leftover = |name: &str, text: &str, written| {
        let path = dir.join(name).with_extension("tmp");
        fs::write(&path, text).unwrap();
        let file = fs::File::options().write(true).open(path).unwrap();
        file.set_modified(written).unwrap();
    };
    let load = |name: &str| Policy::load(dir.join(name), sink.clone()).unwrap();

    // Cut short: nobody knows how long the wait was, so it counts as an unknown ban from then on.
    for (name, text) in [
        ("empty", ""),
        ("short", "17"),
        ("cut-logout", "9223372036854"),
        ("zeros", "\0\0\0"),
    ] {
        leftover(name, text, start - hour);
        let policy = load(name);
        assert!(!policy.permanent(), "{name}");
        assert!(policy.recheck() > 22 * hour, "{name}");
        assert!(policy.recheck() <= 23 * hour, "{name}");
        leftover(name, text, start - 25 * hour);
        assert!(!load(name).blocked(), "{name}");
    }

    // Written in full, only the last step is missing.
    let soon = policy::now() + 600_000;
    leftover("full", &soon.to_string(), start);
    assert_eq!(policy::read(&dir.join("full")), Ok(soon));

    // The longer wait counts, whichever file it is in.
    fs::write(dir.join("both"), (soon + 1).to_string()).unwrap();
    leftover("both", &soon.to_string(), start);
    assert_eq!(policy::read(&dir.join("both")), Ok(soon + 1));
    leftover("both", &(soon + 2).to_string(), start);
    assert_eq!(policy::read(&dir.join("both")), Ok(soon + 2));

    // A clock that was set back since doesn't add to the wait.
    leftover("clock", "", start + 48 * hour);
    let day = i64::try_from((24 * hour).as_millis()).unwrap();
    assert!(policy::read(&dir.join("clock")).unwrap() <= policy::now() + day);

    // A logout stays one, so the app can offer to remove the account.
    fs::create_dir(dir.join("web-0")).unwrap();
    leftover("web-0/blocked", &i64::MAX.to_string(), start - 48 * hour);
    assert!(load("web-0/blocked").permanent());
    assert!(blocked_for_good(0, &dir));

    // The next save that works cleans up.
    assert!(load("empty").restrict(Some(hour)));
    assert!(!dir.join("empty.tmp").exists());
    assert!(load("empty").recheck() > hour - Duration::from_secs(60));
    fs::remove_dir_all(dir).unwrap();
}

#[test]
fn pair_code_events_and_phone_validation_map_cleanly() {
    use std::sync::Mutex as StdMutex;
    use whatsapp_rust::pair_code::PairCodeRejection;
    use whatsapp_rust::types::events::{
        Event, EventHandler, PairingCode, PairingCodeError, PairingCodeRefresh,
        PairingQrCodesExhausted,
    };

    for bad in [
        "",
        "123456",
        "01234567",
        "+12025550101",
        "12025550101a",
        "1234567890123456",
    ] {
        assert!(!valid_pair_phone(bad), "should reject {bad:?}");
    }
    for good in ["1234567", "12025550101", "123456789012345"] {
        assert!(valid_pair_phone(good), "should accept {good:?}");
    }

    #[derive(Default)]
    struct Log(StdMutex<Vec<(i32, i64, String)>>);
    impl Sink for Log {
        fn state(&self, code: i32, deadline: i64, data: &str) {
            self.0
                .lock()
                .unwrap()
                .push((code, deadline, data.to_owned()));
        }
        fn commit(&self, _: &[u8]) -> bool {
            true
        }
    }

    let dir = root("pair-events");
    let log = Arc::new(Log::default());
    let policy = Policy::load(dir.join("blocked"), log.clone()).unwrap();
    let handler = Events(policy);

    handler.handle_event(Arc::new(Event::PairingCode(
        PairingCode::builder()
            .code("ABCD1234".to_string())
            .timeout(Duration::from_secs(180))
            .build(),
    )));
    handler.handle_event(Arc::new(Event::PairingQrCodesExhausted(
        PairingQrCodesExhausted::builder()
            .disconnected(false)
            .build(),
    )));
    handler.handle_event(Arc::new(Event::PairingQrCodesExhausted(
        PairingQrCodesExhausted::builder()
            .disconnected(true)
            .build(),
    )));
    handler.handle_event(Arc::new(Event::PairingCodeError(
        PairingCodeError::builder()
            .rejection(PairCodeRejection::RateOverlimit)
            .error("rate-overlimit".to_string())
            .build(),
    )));
    handler.handle_event(Arc::new(Event::PairingCodeError(
        PairingCodeError::builder()
            .rejection(PairCodeRejection::BadRequest)
            .error("bad-request".to_string())
            .build(),
    )));
    handler.handle_event(Arc::new(Event::PairingCodeError(
        PairingCodeError::builder()
            .rejection(PairCodeRejection::FeatureNotAvailable)
            .error("feature-not-available".to_string())
            .build(),
    )));
    handler.handle_event(Arc::new(Event::PairingCodeError(
        PairingCodeError::builder()
            .error("timeout".to_string())
            .build(),
    )));
    handler.handle_event(Arc::new(Event::PairingCodeRefresh(
        PairingCodeRefresh::builder().force_manual(true).build(),
    )));

    let recorded = log.0.lock().unwrap().clone();
    assert_eq!(recorded.len(), 8);
    assert_eq!(recorded[0].0, 11);
    assert!(recorded[0].1 > policy::now());
    assert_eq!(recorded[0].2, "ABCD1234");
    assert_eq!(recorded[1], (14, 0, String::new()));
    assert_eq!(recorded[2], (8, 0, String::new()));
    assert_eq!(recorded[3], (12, 1, String::new()));
    assert_eq!(recorded[4], (12, 1, String::new()));
    assert_eq!(recorded[5], (12, 2, String::new()));
    assert_eq!(recorded[6], (12, 0, String::new()));
    assert_eq!(recorded[7], (13, 0, String::new()));
    fs::remove_dir_all(dir).unwrap();
}

#[test]
fn typing_names_the_person_only_in_groups() {
    use whatsapp_rust::types::events::{ChatPresenceUpdate, Event, EventHandler};
    use whatsapp_rust::wacore::types::{message::MessageSource, presence::ChatActivity};
    #[derive(Default)]
    struct Log(std::sync::Mutex<Vec<(i32, String)>>);
    impl Sink for Log {
        fn state(&self, code: i32, _: i64, data: &str) {
            self.0.lock().unwrap().push((code, data.into()));
        }
        fn commit(&self, _: &[u8]) -> bool {
            true
        }
    }
    let dir = root("typing");
    let log = Arc::new(Log::default());
    let handler = Events(Policy::load(dir.join("blocked"), log.clone()).unwrap());
    let typing = |chat: &str, sender: &str, is_group, state| {
        let source = MessageSource {
            chat: chat.parse().unwrap(),
            sender: sender.parse().unwrap(),
            is_group,
            ..Default::default()
        };
        let update = ChatPresenceUpdate::builder()
            .source(source)
            .state(state)
            .build();
        handler.handle_event(Arc::new(Event::ChatPresence(update)));
    };
    typing("7@lid", "7@lid", false, ChatActivity::Typing);
    typing("5@g.us", "7:3@lid", true, ChatActivity::RecordingAudio);
    typing("5@g.us", "7:3@lid", true, ChatActivity::Idle);
    assert_eq!(
        *log.0.lock().unwrap(),
        [
            (22, "7@lid".to_string()),
            (23, "5@g.us\n7@lid".to_string()),
            (24, "5@g.us\n7@lid".to_string()),
        ]
    );
    fs::remove_dir_all(dir).unwrap();
}

#[test]
fn a_group_reports_how_many_are_online() {
    use whatsapp_rust::types::events::{Event, EventHandler, PresenceUpdate};
    use whatsapp_rust::wacore::types::presence::PresenceStatus;
    use whatsapp_rust::{Interception, NodeBuilder};
    #[derive(Default)]
    struct Log(std::sync::Mutex<Vec<(i32, i64, String)>>);
    impl Sink for Log {
        fn state(&self, code: i32, value: i64, data: &str) {
            self.0.lock().unwrap().push((code, value, data.into()));
        }
        fn commit(&self, _: &[u8]) -> bool {
            true
        }
    }
    let log = Arc::new(Log::default());
    let hear = |tag: &'static str, from: &str, count: Option<&str>| {
        let mut node = NodeBuilder::new(tag).attr("from", from);
        if let Some(count) = count {
            node = node.attr("count", count);
        }
        let bytes = whatsapp_rust::wacore_binary::marshal::marshal(&node.build()).unwrap();
        // The first byte is the format, which a decoded stanza no longer has.
        let stanza = OwnedNodeRef::new(bytes[1..].to_vec()).unwrap();
        assert_eq!(
            policy::online_count(log.as_ref(), &stanza),
            Interception::Pass
        );
    };
    hear("presence", "5@g.us", Some("12"));
    hear("presence", "5@g.us", None);
    hear("presence", "5@g.us", Some("many"));
    hear("presence", "7@s.whatsapp.net", Some("3"));
    hear("receipt", "5@g.us", Some("3"));
    // The engine reports the same stanza again without its number.
    let dir = root("online");
    let handler = Events(Policy::load(dir.join("blocked"), log.clone()).unwrap());
    for from in ["5@g.us", "7@s.whatsapp.net"] {
        let update = PresenceUpdate::builder()
            .from(from.parse().unwrap())
            .status(PresenceStatus::Available)
            .build();
        handler.handle_event(Arc::new(Event::Presence(update)));
    }
    assert_eq!(
        *log.0.lock().unwrap(),
        [
            (25, 12, "5@g.us".to_string()),
            (25, 0, "5@g.us".to_string()),
            (25, 0, "5@g.us".to_string()),
            (21, 0, "7@s.whatsapp.net".to_string()),
        ]
    );
    fs::remove_dir_all(dir).unwrap();
}

#[test]
fn a_members_message_is_only_addressed_with_its_sender() {
    let jid = |s: &str| s.parse::<whatsapp_rust::wacore_binary::Jid>().unwrap();
    let (group, member) = (jid("1@g.us"), jid("42@lid"));
    // Without a sender it would pass for our own message.
    assert!(crate::jni_api::message_target(&group, None, "A", false).is_none());
    let target = crate::jni_api::message_target(&group, Some(&member), "A", false).unwrap();
    assert!(!target.from_me());
    assert_eq!(target.sender(), Some(&member));
}

#[test]
fn an_admin_delete_names_someone_elses_message() {
    assert!(crate::jni_api::names_own_message(20));
    assert!(!crate::jni_api::names_own_message(31));
}

#[test]
fn a_delete_counts_only_once_the_server_accepts_it() {
    use whatsapp_rust::types::events::Event;
    use whatsapp_rust::wacore::types::events::ServerAck;
    let answer = |id: &str, class: &str, error: Option<&str>| {
        let ack = ServerAck::builder()
            .id(id.to_owned())
            .class(class.to_owned())
            .maybe_error(error.map(str::to_owned))
            .build();
        crate::revoke::accepted(&Event::ServerAck(ack), "GONE")
    };
    assert_eq!(answer("GONE", "message", None), Some(true));
    assert_eq!(answer("GONE", "message", Some("403")), Some(false));
    // Neither the answer to another message nor one to a receipt says anything.
    assert_eq!(answer("OTHER", "message", None), None);
    assert_eq!(answer("GONE", "receipt", None), None);
}

#[test]
fn an_update_that_cannot_be_opened_is_reported_without_its_author() {
    use whatsapp_rust::types::events::{
        DecryptFailMode, Event, EventHandler, UnavailableType, UndecryptableMessage,
    };
    use whatsapp_rust::types::message::MessageInfo;
    #[derive(Default)]
    struct Log(std::sync::Mutex<Vec<(i32, i64, String)>>);
    impl Sink for Log {
        fn state(&self, code: i32, value: i64, data: &str) {
            self.0.lock().unwrap().push((code, value, data.into()));
        }
        fn commit(&self, _: &[u8]) -> bool {
            true
        }
    }
    let dir = root("lost-update");
    let log = Arc::new(Log::default());
    let handler = Events(Policy::load(dir.join("blocked"), log.clone()).unwrap());
    let lose = |chat: &str, from_me, unavailable, mode| {
        let mut info = MessageInfo::default();
        info.source.chat = chat.parse().unwrap();
        info.source.sender = "7@lid".parse().unwrap();
        info.source.is_from_me = from_me;
        let lost = UndecryptableMessage::builder()
            .info(Arc::new(info))
            .is_unavailable(unavailable)
            .unavailable_type(UnavailableType::Unknown)
            .decrypt_fail_mode(mode)
            .build();
        handler.handle_event(Arc::new(Event::UndecryptableMessage(lost)));
    };
    lose("status@broadcast", false, false, DecryptFailMode::Show);
    lose("status@broadcast", false, true, DecryptFailMode::Show);
    lose("status@broadcast", false, false, DecryptFailMode::Hide);
    lose("status@broadcast", true, false, DecryptFailMode::Show);
    lose("7@lid", false, false, DecryptFailMode::Show);
    assert_eq!(
        *log.0.lock().unwrap(),
        [(27, 0, String::new()), (27, 1, String::new())]
    );
    fs::remove_dir_all(dir).unwrap();
}
