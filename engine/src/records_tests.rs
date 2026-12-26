use super::*;
use whatsapp_rust::prelude::MessageBuilderExt;
use whatsapp_rust::wacore::time::from_millis;
use whatsapp_rust::waproto::protobuf::MessageField;
use whatsapp_rust::waproto::whatsapp::{ContextInfo, MessageKey, message as wa};

fn info() -> MessageInfo {
    let mut info = MessageInfo::default();
    info.source.chat = "123@g.us".parse().unwrap();
    info.source.sender = "456@s.whatsapp.net".parse().unwrap();
    info.timestamp = from_millis(1000).unwrap();
    info.id = "x".into();
    info
}

/// Kind, flags, expiry and text fields of a single plain record.
fn read(batch: &Batch) -> (u8, u8, i64, Vec<String>) {
    assert_eq!(batch.count, 1);
    let expiry = i64::from_be_bytes(batch.bytes[10..18].try_into().unwrap());
    let (mut rest, mut fields) = (&batch.bytes[18..], Vec::new());
    while let Some((len, tail)) = rest.split_first_chunk::<4>() {
        let (value, next) = tail.split_at(u32::from_be_bytes(*len) as usize);
        fields.push(String::from_utf8(value.to_vec()).unwrap());
        rest = next;
    }
    (batch.bytes[0], batch.bytes[1], expiry, fields)
}

fn encode(info: &MessageInfo, msg: &Message) -> (u8, u8, i64, Vec<String>) {
    let mut batch = Batch::default();
    batch.push(info, msg, None, "").unwrap();
    read(&batch)
}

fn revoke() -> Message {
    let mut protocol = wa::ProtocolMessage::default();
    protocol.r#type = Some(Type::REVOKE);
    let mut key = MessageKey::default();
    key.id = Some("target".into());
    protocol.key = MessageField::some(key);
    let mut msg = Message::default();
    msg.protocol_message = MessageField::some(protocol);
    msg
}

fn wrapped(inner: Message) -> Message {
    let mut shell = wa::FutureProofMessage::default();
    shell.message = MessageField::some(inner);
    let mut msg = Message::default();
    msg.ephemeral_message = MessageField::some(shell);
    msg
}

#[test]
fn a_revoke_says_who_sent_it_and_whether_an_admin_did() {
    let mut who = info();
    let (kind, flags, _, fields) = encode(&who, &revoke());
    assert_eq!((kind, flags), (2, GROUP));
    assert_eq!(fields[3], "456@s.whatsapp.net");
    who.edit = EditAttribute::AdminRevoke;
    assert_eq!(encode(&who, &revoke()).1, GROUP | ADMIN);
    // There are no admins in a direct chat, whatever the stanza claims.
    who.source.chat = "456@s.whatsapp.net".parse().unwrap();
    assert_eq!(encode(&who, &revoke()).1, 0);
    who.source.is_from_me = true;
    assert_eq!(encode(&who, &revoke()).1, MINE);
}

#[test]
fn an_edited_caption_is_an_edit_too() {
    let mut photo = wa::ImageMessage::default();
    photo.caption = Some("new caption".into());
    let mut edited = Message::default();
    edited.image_message = MessageField::some(photo);
    let mut msg = revoke();
    let protocol = msg.protocol_message.as_option_mut().unwrap();
    protocol.r#type = Some(Type::MESSAGE_EDIT);
    protocol.edited_message = MessageField::some(edited);
    let (kind, _, _, fields) = encode(&info(), &msg);
    assert_eq!((kind, fields[4].as_str()), (14, "new caption"));
}

#[test]
fn a_removed_caption_is_an_empty_edit() {
    for caption in [None, Some(String::new())] {
        let mut photo = wa::ImageMessage::default();
        photo.caption = caption;
        let mut image = Message::default();
        image.image_message = MessageField::some(photo);
        let mut msg = revoke();
        let protocol = msg.protocol_message.as_option_mut().unwrap();
        protocol.r#type = Some(Type::MESSAGE_EDIT);
        protocol.edited_message = MessageField::some(image);
        let (kind, _, _, fields) = encode(&info(), &msg);
        assert_eq!((kind, &fields[2][..], &fields[4][..]), (14, "target", ""));
    }
}

#[test]
fn a_missing_timer_never_blocks_the_batch_or_keeps_the_message() {
    let (kind, _, expiry, _) = encode(&info(), &wrapped(Message::text("brief")));
    assert_eq!(kind, 0);
    assert_eq!(expiry, 1000 + i64::from(FALLBACK_TIMER) * 1000);
}

#[test]
fn content_that_stays_on_the_phone_is_still_announced() {
    let mut inner = wa::FutureProofMessage::default();
    inner.message = MessageField::some(Message::text("secret"));
    let mut once = Message::default();
    once.view_once_message = MessageField::some(inner);
    let (kind, flags, _, fields) = encode(&info(), &once);
    assert_eq!((kind, flags), (0, GROUP | NOTICE));
    assert_eq!(fields[4], "view_once");
}

#[test]
fn notices_keep_their_values_on_separate_lines() {
    let mut poll = wa::PollCreationMessage::default();
    poll.name = Some("Lunch\nor dinner?".into());
    let mut option = wa::poll_creation_message::Option::default();
    option.option_name = Some("Pizza".into());
    poll.options = vec![option];
    let mut msg = Message::default();
    msg.poll_creation_message_v5 = MessageField::some(poll);
    let (_, flags, _, fields) = encode(&info(), &msg);
    assert_eq!(flags, GROUP | NOTICE);
    assert_eq!(fields[4], "poll\nLunch or dinner?\nPizza");
    // Key distribution and other plumbing stays invisible.
    assert!(describe(&Message::default()).is_none());
}

#[test]
fn forwarded_text_keeps_its_score_and_typed_text_is_never_a_notice() {
    let mut context = ContextInfo::default();
    context.is_forwarded = Some(true);
    let once = Message::text_with_context("view_once", context.clone());
    assert_eq!(encode(&info(), &once).1, GROUP | 1 << FORWARD_SHIFT);
    context.forwarding_score = Some(900);
    let often = Message::text_with_context("hi", context);
    assert_eq!(encode(&info(), &often).1 >> FORWARD_SHIFT, 31);
}

#[test]
fn a_timer_change_updates_the_chat_instead_of_vanishing() {
    let mut protocol = wa::ProtocolMessage::default();
    protocol.r#type = Some(Type::EPHEMERAL_SETTING);
    protocol.ephemeral_expiration = Some(86_400);
    let mut msg = Message::default();
    msg.protocol_message = MessageField::some(protocol);
    let (kind, _, _, fields) = encode(&info(), &msg);
    assert_eq!((kind, fields[2].as_str()), (TIMER, "86400"));
}

#[test]
fn group_changes_name_the_people_and_tell_leaving_from_removal() {
    let ada: Jid = "1@lid".parse().unwrap();
    let person = GroupParticipantInfo::builder().jid(ada.clone()).build();
    let update = |actor: Option<Jid>, action: Action| {
        GroupUpdate::builder()
            .group_jid("123@g.us".parse().unwrap())
            .maybe_participant(actor)
            .timestamp(from_millis(1000).unwrap())
            .is_lid_addressing_mode(true)
            .action(Box::new(action))
            .build()
    };
    let removed = || Action::remove().participants(vec![person.clone()]).build();
    assert_eq!(
        group_notice(&update(Some(ada.clone()), removed())).unwrap(),
        "group_leave\n1@lid\n1"
    );
    assert_eq!(
        group_notice(&update(Some("2@lid".parse().unwrap()), removed())).unwrap(),
        "group_remove\n1@lid\n1"
    );
    assert!(group_notice(&update(None, Action::RevokeInvite)).is_none());
}

#[tokio::test]
async fn one_group_change_becomes_one_setting_and_one_line() {
    struct Keep(std::sync::Mutex<Vec<Vec<u8>>>);
    impl Sink for Keep {
        fn state(&self, _: i32, _: i64, _: &str) {}
        fn commit(&self, data: &[u8]) -> bool {
            self.0.lock().unwrap().push(data.to_vec());
            true
        }
    }
    let sink = Arc::new(Keep(Default::default()));
    let (incoming, worker) = Incoming::start(sink.clone());
    let update = GroupUpdate::builder()
        .group_jid("123@g.us".parse().unwrap())
        .notification_id("n1".into())
        .timestamp(from_millis(1000).unwrap())
        .is_lid_addressing_mode(false)
        .action(Box::new(Action::ephemeral().expiration(86_400).build()))
        .build();
    incoming.group_update(&update).await.unwrap();
    drop(incoming);
    worker.await.unwrap();
    let batches = sink.0.lock().unwrap();
    assert_eq!(&batches[0][4..8], &2u32.to_be_bytes());
    assert_eq!(batches[0][8], TIMER);
    assert!(batches[0].windows(11).any(|w| w == b"notice-n1-0"));
}

/// Kotlin refuses the whole batch for any of these, and then nothing after it arrives either.
#[test]
fn values_a_sender_made_up_never_block_the_batch() {
    let keyed = |kind| {
        let mut msg = revoke();
        msg.protocol_message.as_option_mut().unwrap().r#type = Some(kind);
        msg
    };
    for id in ["", " ", "\u{a0}", "\u{1c}\n", "\u{180e}"] {
        let mut context = ContextInfo::default();
        context.stanza_id = Some(id.into());
        let mut text = wa::ExtendedTextMessage::default();
        text.text = Some("hi".into());
        text.context_info = MessageField::some(context);
        let mut quoting = Message::default();
        quoting.extended_text_message = MessageField::some(text);
        assert_eq!(encode(&info(), &quoting).0, 0, "not a reply: {id:?}");

        let mut batch = Batch::default();
        for kind in [Type::REVOKE, Type::MESSAGE_EDIT] {
            let mut msg = keyed(kind);
            let protocol = msg.protocol_message.as_option_mut().unwrap();
            protocol.key.as_option_mut().unwrap().id = Some(id.into());
            protocol.edited_message = MessageField::some(Message::text("new"));
            batch.push(&info(), &msg, None, "").unwrap();
        }
        let mut key = MessageKey::default();
        key.id = Some(id.into());
        let mut reaction = wa::ReactionMessage::default();
        reaction.key = MessageField::some(key.clone());
        reaction.text = Some("👍".into());
        let mut msg = Message::default();
        msg.reaction_message = MessageField::some(reaction);
        batch.push(&info(), &msg, None, "").unwrap();
        let mut pin = wa::PinInChatMessage::default();
        pin.key = MessageField::some(key);
        pin.r#type = Some(wa::pin_in_chat_message::Type::PinForAll);
        let mut msg = Message::default();
        msg.pin_in_chat_message = MessageField::some(pin);
        batch.push(&info(), &msg, None, "").unwrap();
        let mut unnamed = info();
        unnamed.id = id.into();
        batch
            .push(&unnamed, &Message::text("hi"), None, "")
            .unwrap();
        batch.push_notice(&unnamed, "", "waiting").unwrap();
        batch.meta(&info().source.chat, "", 9, 1, id).unwrap();
        assert_eq!(batch.count, 0, "{id:?}");
        assert!(batch.bytes.is_empty());
    }
    let mut setting = keyed(Type::EPHEMERAL_SETTING);
    let protocol = setting.protocol_message.as_option_mut().unwrap();
    protocol.ephemeral_expiration = Some(u32::MAX);
    let (kind, _, _, fields) = encode(&info(), &setting);
    assert_eq!(kind, TIMER);
    assert!(fields[2].parse::<i32>().unwrap() > 0);
}

fn status(from_me: bool) -> MessageInfo {
    let mut info = info();
    info.source.chat = "status@broadcast".parse().unwrap();
    info.source.is_from_me = from_me;
    info
}

#[test]
fn an_update_keeps_its_color_and_who_posted_it() {
    let mut text = wa::ExtendedTextMessage::default();
    text.text = Some("hi".into());
    text.background_argb = Some(0xff11_2233);
    let mut msg = Message::default();
    msg.extended_text_message = MessageField::some(text);
    let (kind, flags, _, fields) = encode(&status(false), &msg);
    assert_eq!((kind, flags), (18, 0));
    assert_eq!(fields[1], 0xff11_2233_u32.to_string());
    assert_eq!(encode(&status(true), &msg).1, 2);
}

#[test]
fn a_like_names_the_update_and_our_own_like_is_ignored() {
    let mut like = wa::ReactionMessage::default();
    let mut key = MessageKey::default();
    key.id = Some("update".into());
    like.key = MessageField::some(key);
    like.text = Some("\u{1f49a}".into());
    let mut msg = Message::default();
    msg.reaction_message = MessageField::some(like);
    let (kind, _, _, fields) = encode(&status(false), &msg);
    assert_eq!(kind, 71);
    assert_eq!(fields[2..], ["update", "456@s.whatsapp.net", "\u{1f49a}"]);
    let mut batch = Batch::default();
    batch.push(&status(true), &msg, None, "").unwrap();
    assert_eq!(batch.count, 0);
}

#[test]
fn a_link_preview_follows_its_message() {
    let mut text = wa::ExtendedTextMessage::default();
    text.text = Some("see https://a.example".into());
    text.matched_text = Some("https://a.example".into());
    text.title = Some("Two\nlines".into());
    text.jpeg_thumbnail = Some(vec![0xff, 0xd8, 0xff]);
    let mut msg = Message::default();
    msg.extended_text_message = MessageField::some(text);
    let mut batch = Batch::default();
    batch.push(&info(), &msg, None, "").unwrap();
    assert_eq!(batch.count, 2);
    assert!(
        batch
            .bytes
            .ends_with(b"https://a.example\nTwo lines\n\n/9j/")
    );
}

#[test]
fn a_vote_replaces_the_whole_choice_and_refuses_a_bad_hash() {
    let chat = "123@g.us".parse().unwrap();
    let vote = |voter, options: &[Vec<u8>]| {
        let mut batch = Batch::default();
        let frame = votes::VoteFrame {
            chat: &chat,
            alias: "",
            poll: "poll",
            voter,
            at: 5,
        };
        batch.vote(frame, options).unwrap();
        batch
    };
    let (kind, flags, _, fields) = read(&vote("456@lid", &[vec![0xab; 32]]));
    assert_eq!((kind, flags), (69, 1));
    assert_eq!(
        fields[2..],
        ["poll".into(), "456@lid".into(), "ab".repeat(32)]
    );
    let (_, flags, _, fields) = read(&vote("", &[]));
    assert_eq!((flags, fields[4].as_str()), (3, ""));
    assert_eq!(vote("456@lid", &[vec![1; 31]]).count, 0);
    // History can name a voter by device, or in a group not at all.
    for person in ["456:7@s.whatsapp.net", "456@c.us"] {
        let (_, _, _, fields) = read(&vote(person, &[]));
        assert_eq!(fields[3], "456@s.whatsapp.net", "{person}");
    }
    for nobody in ["123@g.us", "nobody"] {
        assert_eq!(vote(nobody, &[]).count, 0, "{nobody}");
    }
}

#[test]
fn a_long_link_stays_whole_and_a_like_cannot_forge_a_line() {
    let url = format!("https://a.example/{}", "x".repeat(900));
    let mut text = wa::ExtendedTextMessage::default();
    text.text = Some(url.clone());
    text.matched_text = Some(url.clone());
    text.title = Some("Title".into());
    let mut msg = Message::default();
    msg.extended_text_message = MessageField::some(text);
    let mut batch = Batch::default();
    batch.push(&info(), &msg, None, "").unwrap();
    assert!(
        batch
            .bytes
            .ends_with(format!("{url}\nTitle\n\n").as_bytes())
    );
    let by = "456@lid".parse().unwrap();
    let mut batch = Batch::default();
    batch.status_seen("s", &by, "x\n9@lid 5 x", 5).unwrap();
    assert_eq!(batch.count, 0);
}
