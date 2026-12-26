use super::*;

#[test]
fn a_note_survives_the_trip_to_a_message_and_back() {
    for note in [
        "location\n52.520000,13.405000\nBerlin",
        "contact\nAda\n+4915112345678",
        "contact\nAda\n+4915112345678\nBob, Jr; \\o/\n+4915187654321",
        "poll\nLunch?\nPizza\nSoup",
        "poll_one\nLunch?\n Pizza \nSoup",
    ] {
        let message = Body::Note(note.into()).message(None).expect(note);
        assert_eq!(crate::incoming::describe(&message).as_deref(), Some(note));
    }
}

#[test]
fn nothing_malformed_is_ever_sent() {
    for note in [
        "location\n91.0,0.0\nNowhere",
        "location\n1.0\n",
        "contact\nAda\n12345678",
        "contact\n\n+4915112345678",
        "contact\nAda",
        "poll\nQ\nonly one",
        "poll\nQ\nsame\nsame",
        "poll\n \na\nb",
        "group_join\nx",
        "",
    ] {
        assert!(Body::Note(note.into()).message(None).is_none(), "{note:?}");
    }
    assert!(Body::Text("  ".into()).message(None).is_none());
}

#[test]
fn a_poll_carries_the_secret_its_voters_need() {
    let make = || {
        Body::Note("poll_one\nQ\na\nb".into())
            .message(None)
            .unwrap()
    };
    let secret = |m: &Message| m.message_context_info.message_secret.clone().unwrap();
    let (a, b) = (secret(&make()), secret(&make()));
    assert_eq!(a.len(), 32);
    assert_ne!(a, b);
}

#[test]
fn a_preview_is_only_sent_for_a_link_in_the_text() {
    let body =
        |link: &str| Body::Linked("see https://a.example now".into(), link.into()).message(None);
    let message = body("https://a.example\nTitle\n\n/9j/").unwrap();
    let text = message.extended_text_message.as_option().unwrap();
    assert_eq!(text.title.as_deref(), Some("Title"));
    assert_eq!(text.description, None);
    let plain = body("https://b.example\nTitle").unwrap();
    assert_eq!(plain.text_content(), Some("see https://a.example now"));
    assert!(!plain.extended_text_message.is_set());
}

#[test]
fn card_numbers_come_from_waid_or_an_international_number() {
    let phone = |line: &str| card_phone(&format!("BEGIN:VCARD\n{line}\nEND:VCARD"));
    assert_eq!(
        phone("item1.TEL;waid=4915112345678:0151 123").as_deref(),
        Some("+4915112345678")
    );
    assert_eq!(
        phone("TEL;type=CELL:+49 151 12345678").as_deref(),
        Some("+4915112345678")
    );
    assert_eq!(phone("TEL:0151 12345678"), None);
    assert_eq!(phone("EMAIL:+49 151 12345678"), None);
}

#[test]
fn an_answer_to_an_update_points_back_at_it() {
    let author = || "42@lid".to_owned();
    let update = crate::quoted("status@broadcast/ABC", author(), "Hi").unwrap();
    assert_eq!(update.stanza_id.as_deref(), Some("ABC"));
    assert_eq!(update.participant.as_deref(), Some("42@lid"));
    assert_eq!(update.remote_jid.as_deref(), Some("status@broadcast"));
    let plain = crate::quoted("ABC", author(), "Hi").unwrap();
    assert_eq!(plain.stanza_id.as_deref(), Some("ABC"));
    assert_eq!(plain.remote_jid, None);
    assert!(crate::quoted("status@broadcast/", author(), "Hi").is_none());
}
