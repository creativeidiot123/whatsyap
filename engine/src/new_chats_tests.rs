use super::*;

#[derive(Default)]
struct Heard(Mutex<Vec<(i32, i64)>>);

impl Sink for Heard {
    fn state(&self, code: i32, deadline: i64, _: &str) {
        self.0.lock().unwrap().push((code, deadline));
    }
    fn commit(&self, _: &[u8]) -> bool {
        true
    }
}

fn state(raw: &str) -> ReachoutTimelock {
    serde_json::from_str(raw).unwrap()
}

fn folder(name: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!("new-chats-{name}-{}", std::process::id()));
    let _ = fs::remove_dir_all(&dir);
    fs::create_dir_all(&dir).unwrap();
    dir
}

#[test]
fn a_notice_says_until_when_or_that_it_is_over() {
    let at = 1_000_000;
    let read = |raw| timelock(&state(raw), at);
    assert_eq!(
        read(r#"{"is_active":true,"time_enforcement_ends":"2000"}"#),
        Some(2_000_000)
    );
    assert_eq!(
        read(r#"{"is_active":true,"time_enforcement_ends":null}"#),
        Some(at + UNKNOWN)
    );
    assert_eq!(
        read(r#"{"is_active":true,"time_enforcement_ends":"soon"}"#),
        Some(at + UNKNOWN)
    );
    // Delivered after it had already ended.
    assert_eq!(
        read(r#"{"is_active":true,"time_enforcement_ends":"900"}"#),
        Some(0)
    );
    assert_eq!(
        read(r#"{"is_active":false,"time_enforcement_ends":"2000"}"#),
        Some(0)
    );
    assert_eq!(read("{}"), None);
}

#[test]
fn a_used_up_allowance_lasts_until_the_cycle_ends() {
    let mut info = NewChatMessageCapping::default();
    assert_eq!(cap(&info, 1_000_000), None);
    info.cycle_end_timestamp = Some(2000);
    info.capping_status = Some(CappingStatus::FirstWarning);
    assert_eq!(cap(&info, 1_000_000), Some(0));
    info.capping_status = Some(CappingStatus::Capped);
    assert_eq!(cap(&info, 1_000_000), Some(2_000_000));
}

#[test]
fn it_survives_a_restart_and_stays_with_its_account() {
    let (dir, other) = (folder("kept"), folder("other"));
    let sink = Arc::new(Heard::default());
    let until = now() + HOUR;
    NewChats::load(dir.join("new-chats"), sink.clone()).learn(Limit::Timelock, until);
    NewChats::load(dir.join("new-chats"), sink.clone()).restore();
    NewChats::load(other.join("new-chats"), sink.clone()).restore();
    assert_eq!(*sink.0.lock().unwrap(), [(26, until), (26, until)]);
    NewChats::load(dir.join("new-chats"), sink.clone()).learn(Limit::Timelock, 0);
    NewChats::load(dir.join("new-chats"), sink.clone()).restore();
    assert_eq!(sink.0.lock().unwrap()[2..], [(26, 0)]);
    fs::write(dir.join("new-chats"), "damaged").unwrap();
    let damaged = NewChats::load(dir.join("new-chats"), sink);
    assert_eq!(*damaged.saved.lock().unwrap(), Saved::default());
}

#[test]
fn an_old_restriction_is_not_announced() {
    let dir = folder("old");
    fs::write(dir.join("new-chats"), "5 5 0").unwrap();
    let sink = Arc::new(Heard::default());
    NewChats::load(dir.join("new-chats"), sink.clone()).restore();
    assert!(sink.0.lock().unwrap().is_empty());
}

#[test]
fn it_asks_once_an_hour_even_after_a_restart() {
    let dir = folder("asks");
    let load = || NewChats::load(dir.join("new-chats"), Arc::new(Heard::default()));
    let at = 100 * HOUR;
    assert!(load().may_ask(at));
    assert!(!load().may_ask(at + HOUR - 1));
    assert!(load().may_ask(at + HOUR));
    // The clock was set back.
    assert!(load().may_ask(at));
}

#[test]
fn a_refusal_keeps_its_number() {
    let ack = |error: Option<&str>| {
        refusal(
            &ServerAck::builder()
                .id("A".to_owned())
                .maybe_error(error.map(str::to_owned))
                .build(),
        )
    };
    assert_eq!(ack(None), None);
    assert_eq!(ack(Some("463")), Some(463));
    assert_eq!(ack(Some("strange")), Some(0));
    assert_eq!(ack(Some("70000")), Some(0));
}

/// A client that never connects, so every question to WhatsApp fails.
async fn hear(name: &str, events: Vec<Event>) -> Vec<(i32, i64)> {
    use whatsapp_rust::store::{SqliteDatabase, SqliteDatabaseConfig};
    let dir = folder(name);
    let db = SqliteDatabase::open(
        dir.join("session.db").to_str().unwrap(),
        SqliteDatabaseConfig::default().with_read_pool_size(1),
    )
    .await
    .unwrap();
    let bot = whatsapp_rust::bot::Bot::builder()
        .with_backend(db.store(1))
        .build()
        .await
        .unwrap();
    let sink = Arc::new(Heard::default());
    let limits = NewChats::load(dir.join("new-chats"), sink.clone());
    for event in events {
        limits.observe(&bot.client(), &event).await;
    }
    let heard = sink.0.lock().unwrap().clone();
    drop(bot);
    fs::remove_dir_all(dir).unwrap();
    heard
}

fn notice(raw: &str) -> Event {
    use whatsapp_rust::wacore::types::events::ReachoutTimelockUpdate;
    Event::ReachoutTimelockUpdate(ReachoutTimelockUpdate::builder().state(state(raw)).build())
}

fn answer(class: &str, error: Option<&str>) -> Event {
    Event::ServerAck(
        ServerAck::builder()
            .id("A".to_owned())
            .class(class.to_owned())
            .maybe_error(error.map(str::to_owned))
            .build(),
    )
}

#[tokio::test]
async fn a_notice_and_a_used_up_allowance_reach_the_app() {
    let seconds = now() / 1000 + 3600;
    let active = format!(r#"{{"is_active":true,"time_enforcement_ends":"{seconds}"}}"#);
    let heard = hear(
        "notice",
        vec![notice(&active), notice(r#"{"is_active":false}"#)],
    )
    .await;
    assert_eq!(heard, [(26, seconds * 1000), (26, 0)]);

    let start = now();
    let heard = hear("capped", vec![answer("message", Some("475"))]).await;
    assert_eq!(heard.len(), 1);
    assert!((start + UNKNOWN..=now() + UNKNOWN).contains(&heard[0].1));

    // Accepted messages, other refusals and receipts restrict nothing. Neither does a 463 by itself.
    let quiet = vec![
        answer("message", None),
        answer("message", Some("479")),
        answer("message", Some("463")),
        answer("receipt", Some("475")),
    ];
    assert_eq!(hear("quiet", quiet).await, []);
}

#[tokio::test]
async fn the_end_of_one_limit_leaves_the_other() {
    let start = now();
    let events = vec![
        answer("message", Some("475")),
        notice(r#"{"is_active":false}"#),
    ];
    let heard = hear("both", events).await;
    assert_eq!(heard.len(), 2);
    assert!(heard[1].1 >= start + UNKNOWN);
}

#[test]
fn a_late_answer_does_not_replace_newer_news() {
    let dir = folder("late");
    let limits = NewChats::load(dir.join("new-chats"), Arc::new(Heard::default()));
    let until = now() + HOUR;
    let before = limits.known(Limit::Timelock);
    limits.learn(Limit::Timelock, until);
    limits.answered(Limit::Timelock, before, 0);
    assert_eq!(limits.until(), until);
    limits.answered(Limit::Timelock, until, 0);
    assert_eq!(limits.until(), 0);
}
