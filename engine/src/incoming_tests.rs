use super::*;
use std::sync::Mutex;
use whatsapp_rust::prelude::MessageBuilderExt;
use whatsapp_rust::wacore::time::from_millis;

fn info() -> MessageInfo {
    let mut info = MessageInfo::default();
    info.source.chat = "123@g.us".parse().unwrap();
    info.source.sender = "456@s.whatsapp.net".parse().unwrap();
    info.timestamp = from_millis(1000).unwrap();
    info.id = "x".into();
    info
}

fn text() -> Batch {
    let mut batch = Batch::default();
    batch
        .push(&info(), &Message::text("hello 👋"), Some(60), "")
        .unwrap();
    batch
}

#[derive(Default)]
struct Receiver(Mutex<Vec<Vec<u8>>>);

impl Sink for Receiver {
    fn state(&self, _: i32, _: i64, _: &str) {}
    fn commit(&self, data: &[u8]) -> bool {
        let mut batches = self.0.lock().unwrap();
        batches.push(data.to_vec());
        batches.len() > 1
    }
}

#[tokio::test]
async fn panicking_commit_rejects_waiters_and_stops_its_worker() {
    #[derive(Default)]
    struct Broken(std::sync::atomic::AtomicI32);
    impl Sink for Broken {
        fn state(&self, code: i32, _: i64, _: &str) {
            self.0.store(code, std::sync::atomic::Ordering::Relaxed);
        }
        fn commit(&self, _: &[u8]) -> bool {
            panic!("simulated sink failure")
        }
    }
    let sink = Arc::new(Broken::default());
    let (incoming, worker) = Incoming::start(sink.clone());
    let (a, b) = tokio::join!(incoming.commit(text()), incoming.commit(text()));
    assert!(a.is_err() && b.is_err());
    worker.await.unwrap();
    assert!(incoming.commit(text()).await.is_err());
    assert_eq!(sink.0.load(std::sync::atomic::Ordering::Relaxed), 9);
}

#[tokio::test]
async fn failed_transaction_rejects_all_waiters_then_replay_can_commit() {
    let receiver = Arc::new(Receiver::default());
    let (incoming, worker) = Incoming::start(receiver.clone());
    let (a, b) = tokio::join!(incoming.commit(text()), incoming.commit(text()));
    assert!(a.is_err() && b.is_err());
    incoming.commit(text()).await.unwrap();
    drop(incoming);
    worker.await.unwrap();
    let batches = receiver.0.lock().unwrap();
    assert_eq!(batches.len(), 2);
    assert_eq!(&batches[0][..8], &[0, 0, 0, 2, 0, 0, 0, 2]);
    assert_eq!(&batches[1][8..10], &[0, 1]);
    assert_eq!(&batches[1][18..26], &61000_i64.to_be_bytes());
    assert!(batches[1].ends_with("hello 👋".as_bytes()));
}

#[test]
fn linked_device_messages_use_the_account_address() {
    let mut device = info();
    device.source.chat = "12025550101:3@s.whatsapp.net".parse().unwrap();
    let mut batch = Batch::default();
    batch
        .push(&device, &Message::text("hello"), None, "456@lid")
        .unwrap();
    let address = b"12025550101@s.whatsapp.net";
    assert_eq!(&batch.bytes[22..22 + address.len()], address);
}

#[test]
fn rejects_oversized_input_and_never_copies_view_once() {
    let mut msg = Message::text("secret");
    msg.view_once_message =
        whatsapp_rust::waproto::protobuf::MessageField::some(Default::default());
    let mut batch = Batch::default();
    batch.push(&info(), &msg, None, "").unwrap();
    assert!(batch.bytes.ends_with(b"view_once"));
    assert!(!batch.bytes.windows(6).any(|w| w == b"secret"));
    assert!(
        batch
            .push(&info(), &Message::text("x".repeat(MAX_BYTES)), None, "")
            .is_err()
    );
}

#[test]
fn incomplete_attachments_keep_only_the_label() {
    let mut image = Message::default();
    let mut photo = whatsapp_rust::waproto::whatsapp::message::ImageMessage::default();
    photo.caption = Some("private caption".into());
    image.image_message = whatsapp_rust::waproto::protobuf::MessageField::some(photo);
    let mut batch = text();
    batch.push(&info(), &image, None, "").unwrap();
    assert_eq!(batch.count, 2);
    assert!(batch.bytes.ends_with(b"photo"));
    assert!(!batch.bytes.windows(7).any(|s| s == b"private"));
    batch.push(&info(), &Message::default(), None, "").unwrap();
    assert_eq!(batch.count, 2);
}

#[test]
fn media_frames_keep_metadata_but_exclude_view_once() {
    use whatsapp_rust::waproto::{protobuf::MessageField, whatsapp::message::ImageMessage};
    let mut image = Message::default();
    let mut photo = ImageMessage::default();
    photo.file_length = Some(42);
    photo.media_key = Some(vec![1; 32]);
    photo.file_sha256 = Some(vec![2; 32]);
    photo.file_enc_sha256 = Some(vec![3; 32]);
    photo.direct_path = Some("/v/photo".into());
    photo.caption = Some("caption".into());
    image.image_message = MessageField::some(photo.clone());
    let mut batch = Batch::default();
    batch.push(&info(), &image, None, "").unwrap();
    assert_eq!(batch.bytes[0], 32);
    assert!(batch.bytes.ends_with(b"/v/photo"));
    assert!(batch.bytes.windows(7).any(|s| s == b"caption"));
    photo.view_once = Some(true);
    image.image_message = MessageField::some(photo);
    let before = batch.bytes.len();
    batch.push(&info(), &image, None, "").unwrap();
    let hidden = &batch.bytes[before..];
    assert_eq!(hidden[0], 0);
    assert!(hidden.ends_with(b"view_once"));
    assert!(!hidden.windows(7).any(|s| s == b"caption"));
}

#[tokio::test]
async fn compressed_history_waits_for_storage_and_is_silent() {
    use whatsapp_rust::{
        HistorySyncCaptureHook,
        bot::Bot,
        store::{SqliteDatabase, SqliteDatabaseConfig},
    };
    // Zlib HistorySync containing a Friends group and one incoming conversation text.
    let chunk = &[
        120, 156, 227, 96, 16, 114, 226, 226, 48, 52, 50, 118, 72, 215, 43, 45, 22, 210, 229, 210,
        230, 18, 71, 240, 165, 152, 50, 83, 148, 216, 77, 76, 205, 28, 114, 50, 83, 132, 248, 184,
        120, 10, 18, 139, 75, 20, 114, 83, 139, 139, 19, 211, 83, 37, 82, 178, 216, 221, 138, 50,
        83, 243, 82, 138, 1, 4, 138, 17, 145,
    ];
    let dir = std::env::temp_dir().join(format!("daily-history-{}", std::process::id()));
    std::fs::create_dir(&dir).unwrap();
    let db = SqliteDatabase::open(
        dir.join("history.db").to_str().unwrap(),
        SqliteDatabaseConfig::default().with_read_pool_size(1),
    )
    .await
    .unwrap();
    let bot = Bot::builder()
        .with_backend(db.store(1))
        .build()
        .await
        .unwrap();
    let sink = Arc::new(Receiver::default());
    let (incoming, worker) = Incoming::start(sink.clone());
    assert!(
        incoming
            .on_history_sync(bot.client(), "chunk", None, chunk)
            .await
            .is_err()
    );
    incoming
        .on_history_sync(bot.client(), "chunk", None, chunk)
        .await
        .unwrap();
    drop(incoming);
    worker.await.unwrap();
    let batches = sink.0.lock().unwrap();
    assert_eq!(batches.len(), 2);
    assert_eq!(batches[0], batches[1]);
    assert_eq!(batches[1][8], 7);
    assert!(batches[1].windows(12).any(|s| s == b"past message"));
    assert!(batches[1].windows(7).any(|s| s == b"Friends"));
    drop(batches);
    drop(bot);
    drop(db);
    std::fs::remove_dir_all(dir).unwrap();
}

#[test]
fn contact_frame_validates_jids_aliases_and_pushname_sentinel() {
    let mut batch = Batch::default();
    let pn: Jid = "15551234567@s.whatsapp.net".parse().unwrap();
    let group: Jid = "123@g.us".parse().unwrap();
    // Group JIDs and "-" pushname sentinel are silently ignored.
    batch
        .contact(ContactFrame {
            jid: &group,
            alias: "",
            flags: CONTACT_HAS_SAVED | CONTACT_IS_SAVED,
            at: 100,
            saved_name: "Group",
            push_name: "",
            verified_name: "",
        })
        .unwrap();
    batch
        .contact(ContactFrame {
            jid: &pn,
            alias: "",
            flags: CONTACT_HAS_PUSH,
            at: 100,
            saved_name: "",
            push_name: "-",
            verified_name: "",
        })
        .unwrap();
    assert_eq!(batch.count, 0);

    // Valid contact with opposite LID alias encodes kind=25.
    batch
        .contact(ContactFrame {
            jid: &pn,
            alias: "999@lid",
            flags: CONTACT_HAS_SAVED | CONTACT_IS_SAVED,
            at: 500,
            saved_name: "Alice",
            push_name: "",
            verified_name: "",
        })
        .unwrap();
    assert_eq!(batch.count, 1);
    assert_eq!(batch.bytes[0], 25);
    assert_eq!(batch.bytes[1], CONTACT_HAS_SAVED | CONTACT_IS_SAVED);
    assert!(batch.bytes.windows(7).any(|w| w == b"999@lid"));
    assert!(batch.bytes.windows(5).any(|w| w == b"Alice"));

    // No name, but the hidden address of a number is worth a row. Neither is not.
    for (alias, rows) in [("999@lid", 1), ("", 0)] {
        let mut nameless = Batch::default();
        nameless
            .contact(ContactFrame {
                jid: &pn,
                alias,
                flags: CONTACT_HAS_PUSH | CONTACT_HAS_VERIFIED,
                at: 500,
                saved_name: "",
                push_name: "",
                verified_name: "",
            })
            .unwrap();
        assert_eq!(nameless.count, rows);
        assert!(rows == 0 || nameless.bytes[..2] == [25, 0]);
    }

    // Same-domain alias is dropped rather than emitted.
    let mut same_domain = Batch::default();
    same_domain
        .contact(ContactFrame {
            jid: &pn,
            alias: "15559999999@s.whatsapp.net",
            flags: CONTACT_HAS_PUSH,
            at: 200,
            saved_name: "",
            push_name: "Ali",
            verified_name: "",
        })
        .unwrap();
    assert_eq!(same_domain.count, 1);
    assert!(!same_domain.bytes.windows(11).any(|w| w == b"15559999999"));
}

#[derive(Default)]
struct AcceptAll(Mutex<Vec<Vec<u8>>>);

impl Sink for AcceptAll {
    fn state(&self, _: i32, _: i64, _: &str) {}
    fn commit(&self, data: &[u8]) -> bool {
        self.0.lock().unwrap().push(data.to_vec());
        true
    }
}

/// Runs a history chunk through the real hook and returns what reached the app.
async fn import(name: &str, sync: &whatsapp_rust::waproto::whatsapp::HistorySync) -> Vec<Vec<u8>> {
    use whatsapp_rust::{
        HistorySyncCaptureHook,
        bot::Bot,
        store::{SqliteDatabase, SqliteDatabaseConfig},
        waproto::protobuf::Message as ProtoMessage,
    };
    let mut raw = Vec::new();
    sync.encode(&mut raw);
    let dir = std::env::temp_dir().join(format!("{name}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir(&dir).unwrap();
    let db = SqliteDatabase::open(
        dir.join("history.db").to_str().unwrap(),
        SqliteDatabaseConfig::default().with_read_pool_size(1),
    )
    .await
    .unwrap();
    let bot = Bot::builder()
        .with_backend(db.store(1))
        .build()
        .await
        .unwrap();
    let sink = Arc::new(AcceptAll::default());
    let (incoming, worker) = Incoming::start(sink.clone());
    incoming
        .on_history_sync(bot.client(), "chunk", None, &zlib_store(&raw))
        .await
        .unwrap();
    drop(incoming);
    worker.await.unwrap();
    drop(bot);
    drop(db);
    std::fs::remove_dir_all(dir).unwrap();
    std::mem::take(&mut *sink.0.lock().unwrap())
}

/// An uncompressed zlib stream, in as many stored blocks as the data needs.
fn zlib_store(raw: &[u8]) -> Vec<u8> {
    let mut out = vec![0x78, 0x01];
    let blocks = raw.chunks(usize::from(u16::MAX));
    let last = blocks.len().saturating_sub(1);
    for (index, block) in blocks.enumerate() {
        let len = block.len() as u16;
        out.push(u8::from(index == last));
        out.extend(len.to_le_bytes());
        out.extend((!len).to_le_bytes());
        out.extend(block);
    }
    let (mut s1, mut s2) = (1u32, 0u32);
    for &b in raw {
        s1 = (s1 + u32::from(b)) % 65521;
        s2 = (s2 + s1) % 65521;
    }
    out.extend(((s2 << 16) | s1).to_be_bytes());
    out
}

#[tokio::test]
async fn history_sync_emits_inline_contacts_pushnames_and_strict_aliases() {
    use whatsapp_rust::waproto::whatsapp as wa;

    fn pair(pn: &str, lid: &str) -> wa::PhoneNumberToLIDMapping {
        let mut m = wa::PhoneNumberToLIDMapping::default();
        m.pn_jid = Some(pn.into());
        m.lid_jid = Some(lid.into());
        m
    }

    fn pushname(id: &str, name: &str) -> wa::Pushname {
        let mut p = wa::Pushname::default();
        p.id = Some(id.into());
        p.pushname = Some(name.into());
        p
    }

    let mut inline = wa::InlineContact::default();
    inline.pn_jid = Some("15550001111@s.whatsapp.net".into());
    inline.full_name = Some("Alice Saved".into());

    let mut sync = wa::HistorySync::default();
    sync.sync_type = wa::history_sync::HistorySyncType::PUSH_NAME;
    sync.phone_number_to_lid_mappings = vec![
        pair("15550001111@s.whatsapp.net", "111@lid"),
        // Colliding mapping: same PN maps to two different LIDs -> must be rejected.
        pair("15550002222@s.whatsapp.net", "222@lid"),
        pair("15550002222@s.whatsapp.net", "333@lid"),
    ];
    sync.inline_contacts = vec![inline];
    sync.pushnames = vec![
        pushname("15550001111@s.whatsapp.net", "Ali"),
        pushname("15550002222@s.whatsapp.net", "Bob"),
        pushname("15550003333@s.whatsapp.net", "-"),
    ];

    let batches = import("contacts-history", &sync).await;
    assert_eq!(batches.len(), 1);
    let payload = &batches[0];
    // 1 inline contact + 2 valid pushnames (the "-" sentinel is skipped) = 3 records.
    assert_eq!(&payload[4..8], &3u32.to_be_bytes());
    assert!(payload.windows(11).any(|w| w == b"Alice Saved"));
    assert!(payload.windows(7).any(|w| w == b"111@lid"));
    assert!(payload.windows(3).any(|w| w == b"Bob"));
    assert!(!payload.windows(7).any(|w| w == b"222@lid"));
    assert!(!payload.windows(7).any(|w| w == b"333@lid"));
    assert!(!payload.windows(11).any(|w| w == b"15550003333"));
}

fn past(id: &str, msg: Message) -> whatsapp_rust::waproto::whatsapp::HistorySyncMsg {
    use whatsapp_rust::waproto::{protobuf::MessageField, whatsapp as wa};
    let mut key = wa::MessageKey::default();
    key.id = Some(id.into());
    let mut web = wa::WebMessageInfo::default();
    web.key = MessageField::some(key);
    web.message_timestamp = Some(1_700_000_000);
    web.message = MessageField::some(msg);
    let mut entry = wa::HistorySyncMsg::default();
    entry.message = MessageField::some(web);
    entry
}

fn conversation(
    messages: Vec<whatsapp_rust::waproto::whatsapp::HistorySyncMsg>,
) -> whatsapp_rust::waproto::whatsapp::HistorySync {
    use whatsapp_rust::waproto::whatsapp as wa;
    let mut conv = wa::Conversation::default();
    conv.id = "456@s.whatsapp.net".into();
    conv.messages = messages;
    let mut sync = wa::HistorySync::default();
    sync.sync_type = wa::history_sync::HistorySyncType::RECENT;
    sync.conversations = vec![conv];
    sync
}

#[tokio::test]
async fn an_old_message_does_not_inherit_the_timer_its_chat_has_now() {
    let mut timed = past("timed", Message::text("after"));
    timed.message.as_option_mut().unwrap().ephemeral_duration = Some(60);
    let mut sync = conversation(vec![past("plain", Message::text("before")), timed]);
    sync.conversations[0].ephemeral_expiration = Some(86_400);
    let batches = import("timer-history", &sync).await;
    let expiry = |bytes: &[u8]| i64::from_be_bytes(bytes[10..18].try_into().unwrap());
    let records = &batches[0][8..];
    assert_eq!(expiry(records), 0);
    let start = records.windows(5).position(|w| w == b"timed").unwrap();
    // Kind, flags, two times, the chat, an empty alias, then the length of the ID.
    let second = start - 4 - 4 - ("456@s.whatsapp.net".len() + 4) - 18;
    assert_eq!(expiry(&records[second..]), 1_700_000_060_000);
}

#[tokio::test]
async fn our_old_messages_keep_how_far_they_got() {
    use whatsapp_rust::waproto::whatsapp::web_message_info::Status;
    let sent = |id: &str, from_me: bool, status: Status| {
        let mut entry = past(id, Message::text("hi"));
        let web = entry.message.as_option_mut().unwrap();
        web.status = Some(status);
        web.key.as_option_mut().unwrap().from_me = Some(from_me);
        entry
    };
    let batches = import(
        "status-history",
        &conversation(vec![
            sent("read", true, Status::READ),
            sent("played", true, Status::PLAYED),
            sent("arrived", true, Status::DELIVERY_ACK),
            sent("waiting", true, Status::SERVER_ACK),
            sent("theirs", false, Status::READ),
        ]),
    )
    .await;
    let mut rest = &batches[0][8..];
    let mut records = Vec::new();
    while !rest.is_empty() {
        let kind = rest[0];
        rest = &rest[18..];
        let fields: Vec<String> = (0..5)
            .map(|_| {
                let (len, tail) = rest.split_at(4);
                let len = u32::from_be_bytes(len.try_into().unwrap()) as usize;
                let (text, tail) = tail.split_at(len);
                rest = tail;
                String::from_utf8(text.to_vec()).unwrap()
            })
            .collect();
        records.push((kind, fields[2].clone()));
    }
    let expected = [
        (8, "read"),
        (5, "read"),
        (8, "played"),
        (5, "played"),
        (8, "arrived"),
        (4, "arrived"),
        (8, "waiting"),
        (7, "theirs"),
    ];
    assert_eq!(records, expected.map(|(kind, id)| (kind, id.to_owned())));
}

#[tokio::test]
async fn one_unreadable_message_or_a_full_batch_never_loses_a_history_chunk() {
    let huge = past("huge", Message::text("x".repeat(MAX_BYTES)));
    let batches = import(
        "broken-history",
        &conversation(vec![huge, past("fine", Message::text("still here"))]),
    )
    .await;
    let all = batches.concat();
    assert!(all.windows(11).any(|w| w == b"unsupported"));
    assert!(all.windows(10).any(|w| w == b"still here"));

    // The messages leave less space than the chat's own records need.
    let frame = 18 + 5 * 4 + 2 * "456@s.whatsapp.net".len() + 1;
    let mut sync = conversation(vec![past(
        "a",
        Message::text("y".repeat(MAX_BYTES - frame - 8)),
    )]);
    sync.conversations[0].ephemeral_expiration = Some(86_400);
    sync.conversations[0].name = Some("Ana".into());
    let batches = import("full-history", &sync).await;
    assert_eq!(batches.len(), 2);
    assert!(batches[1].windows(3).any(|w| w == b"Ana"));
}

#[test]
fn a_reaction_from_nobody_is_left_out() {
    let chat: Jid = "123@g.us".parse().unwrap();
    for (reactor, from_me, count) in [("", false, 0), ("", true, 1), ("456@lid", false, 1)] {
        let mut batch = Batch::default();
        let frame = ReactionFrame {
            chat: &chat,
            alias: "",
            target_id: "m",
            reactor,
            emoji: "x",
            from_me,
            at: 5,
        };
        batch.reaction(frame).unwrap();
        assert_eq!(batch.count, count, "{reactor} {from_me}");
    }
}

#[test]
fn reaction_and_pin_in_chat_encode_dedicated_records() {
    use whatsapp_rust::waproto::protobuf::MessageField;
    use whatsapp_rust::waproto::whatsapp::{
        MessageContextInfo, MessageKey,
        message::{PinInChatMessage, ReactionMessage, pin_in_chat_message::Type as PinType},
    };

    let mut react_msg = Message::default();
    let mut r = ReactionMessage::default();
    let mut r_key = MessageKey::default();
    r_key.id = Some("target-1".into());
    r.key = MessageField::some(r_key);
    r.text = Some("❤️".into());
    r.sender_timestamp_ms = Some(5000);
    react_msg.reaction_message = MessageField::some(r);

    let mut pin_msg = Message::default();
    let mut p = PinInChatMessage::default();
    let mut p_key = MessageKey::default();
    p_key.id = Some("target-2".into());
    p.key = MessageField::some(p_key);
    p.r#type = Some(PinType::PinForAll);
    p.sender_timestamp_ms = Some(6000);
    pin_msg.pin_in_chat_message = MessageField::some(p);
    let mut ctx = MessageContextInfo::default();
    ctx.message_add_on_duration_in_secs = Some(86_400);
    pin_msg.message_context_info = MessageField::some(ctx);

    let mut unpin_msg = Message::default();
    let mut u = PinInChatMessage::default();
    let mut u_key = MessageKey::default();
    u_key.id = Some("target-2".into());
    u.key = MessageField::some(u_key);
    u.r#type = Some(PinType::UnpinForAll);
    u.sender_timestamp_ms = Some(7000);
    unpin_msg.pin_in_chat_message = MessageField::some(u);

    let mut batch = Batch::default();
    batch.push(&info(), &react_msg, None, "").unwrap();
    assert_eq!(batch.count, 1);
    assert_eq!(batch.bytes[0], 27);
    assert!(
        batch
            .bytes
            .windows("❤️".len())
            .any(|w| w == "❤️".as_bytes())
    );

    batch.push(&info(), &pin_msg, None, "").unwrap();
    batch.push(&info(), &unpin_msg, None, "").unwrap();
    let chat: Jid = "123@g.us".parse().unwrap();
    batch.star(&chat, "", "target-1", true, 8000).unwrap();
    assert_eq!(batch.count, 4);

    // Ephemeral-wrapped reactions without an explicit timer must not reject the batch.
    let mut ephemeral_react = Message::default();
    let mut inner = whatsapp_rust::waproto::whatsapp::message::FutureProofMessage::default();
    inner.message = MessageField::some(react_msg);
    ephemeral_react.ephemeral_message = MessageField::some(inner);
    batch.push(&info(), &ephemeral_react, None, "").unwrap();
    assert_eq!(batch.count, 5);
}

#[tokio::test]
async fn updates_that_were_up_at_linking_arrive_with_their_authors() {
    use whatsapp_rust::waproto::whatsapp as wa;
    let update = |id: &str, author: Option<&str>, chat: &str| {
        let mut entry = past(id, Message::text(id));
        let mut web = std::mem::take(entry.message.as_option_mut().unwrap());
        web.push_name = Some("Linus".into());
        let key = web.key.as_option_mut().unwrap();
        key.remote_jid = Some(chat.into());
        key.participant = author.map(Into::into);
        web
    };
    let mut own = update("ours", None, "status@broadcast");
    own.key.as_option_mut().unwrap().from_me = Some(true);
    let mut watched = update("watched", Some(""), "status@broadcast");
    watched.participant = Some("8@lid".into());
    watched.status_already_viewed = Some(true);
    let mut posted = own.clone();
    posted.participant = Some("42@s.whatsapp.net".into());
    let mut deleted = update("deleted", Some("7@lid"), "status@broadcast");
    deleted.message_stub_type = Some(wa::web_message_info::StubType::REVOKE);
    let mut empty = update("empty", Some("7@lid"), "status@broadcast");
    empty.message = Default::default();
    let mut sync = wa::HistorySync::default();
    sync.sync_type = wa::history_sync::HistorySyncType::INITIAL_STATUS_V3;
    sync.status_v3_messages = vec![
        update("sunset", Some("7:3@lid"), "status@broadcast"),
        update("nobody", None, "status@broadcast"),
        update("elsewhere", Some("7@lid"), "5@g.us"),
        update("nameless", Some("lid"), "status@broadcast"),
        empty,
        deleted,
        watched,
        posted,
    ];
    let batches = import("update-history", &sync).await;
    assert_eq!(batches.len(), 1);
    let bytes = &batches[0];
    let record = |flags: u8, id: &str, author: &str| {
        let mut out = vec![18, flags];
        out.extend(1_700_000_000_000i64.to_be_bytes());
        out.extend(0i64.to_be_bytes());
        for field in ["status@broadcast", "", id, author, id] {
            out.extend((field.len() as u32).to_be_bytes());
            out.extend(field.as_bytes());
        }
        out
    };
    let shown = [
        record(0, "sunset", "7@lid"),
        record(4, "watched", "8@lid"),
        record(2, "ours", "42@s.whatsapp.net"),
    ]
    .concat();
    assert!(bytes[8..].starts_with(&shown));
    // Only the names of the two other people follow.
    assert_eq!(bytes[4..8], 5u32.to_be_bytes());
    assert_eq!(bytes.windows(5).filter(|w| w == b"Linus").count(), 2);

    // The phone may leave out who posted our own.
    let me: Jid = "42:9@s.whatsapp.net".parse().unwrap();
    assert!(sync::past_update(&own, None).is_none());
    let info = sync::past_update(&own, Some(&me)).unwrap();
    assert!(info.source.is_from_me && info.source.sender == me);
    // Somebody else's without an author is never taken for ours.
    let nobody = update("nobody", None, "status@broadcast");
    assert!(sync::past_update(&nobody, Some(&me)).is_none());
}

#[tokio::test]
async fn many_updates_are_split_into_batches_kotlin_accepts() {
    use whatsapp_rust::waproto::whatsapp as wa;
    let mut sync = wa::HistorySync::default();
    sync.status_v3_messages = (0..300)
        .map(|n| {
            let mut entry = past(&format!("up{n}"), Message::text("hi"));
            let mut web = std::mem::take(entry.message.as_option_mut().unwrap());
            web.participant = Some("7@lid".into());
            web
        })
        .collect();
    let batches = import("many-updates", &sync).await;
    let counts = batches
        .iter()
        .map(|b| u32::from_be_bytes(b[4..8].try_into().unwrap()));
    // Each update, and one record that says which number the author has or what they are called.
    assert!(counts.clone().all(|count| count <= MAX_RECORDS));
    let updates: usize = batches
        .iter()
        .map(|b| b.windows(2).filter(|w| *w == b"up").count())
        .sum();
    assert_eq!(updates, 300);
}

#[test]
fn a_refused_message_carries_the_number_and_other_levels_carry_none() {
    let chat: Jid = "456@s.whatsapp.net".parse().unwrap();
    let mut refused = Batch::default();
    refused.outcome(&chat, "", "x", 6, 463).unwrap();
    assert_eq!(refused.bytes[..2], [6, 0]);
    assert_eq!(refused.bytes[2..10], [0; 8]);
    assert_eq!(refused.bytes[10..18], 463i64.to_be_bytes());
    let mut sent = Batch::default();
    sent.level(&chat, "", "x", 3).unwrap();
    assert_eq!(sent.bytes[2..18], [0; 16]);
}
