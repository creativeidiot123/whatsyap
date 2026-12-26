use super::*;
#[test]
fn fallback_url_never_supplies_a_host_and_documents_keep_the_title() {
    for bad in [
        "https://other.invalid/private",
        "//other.invalid/",
        "/../bad",
        "https://mmg.whatsapp.net@other.invalid/file",
    ] {
        assert!(direct_path(bad).is_none());
    }
    let mut item = Message::default();
    let mut doc = wa::DocumentMessage::default();
    doc.url = Some("https://mmg.whatsapp.net/v/file.enc?token=abc".into());
    doc.title = Some("notes.pdf".into());
    doc.file_length = Some(8);
    doc.media_key = Some(vec![1; 32]);
    doc.file_sha256 = Some(vec![2; 32]);
    doc.file_enc_sha256 = Some(vec![3; 32]);
    item.document_message = MessageField::some(doc);
    let a = attachment(&item, false).unwrap();
    assert_eq!(a.name, "notes.pdf");
    assert_eq!(&a.ticket[105..], b"/v/file.enc?token=abc");
}

#[test]
fn descriptors_round_trip_and_reject_invalid_downloads() {
    let mut item = Message::default();
    macro_rules! test_part {
        ($field:ident, $part:expr, $kind:expr) => {{
            let mut part = $part;
            part.file_length = Some(1024);
            part.media_key = Some(vec![1; 32]);
            part.file_sha256 = Some(vec![2; 32]);
            part.file_enc_sha256 = Some(vec![3; 32]);
            part.direct_path = Some("/v/test".into());
            item.$field = MessageField::some(part.clone());
            let context = whatsapp_rust::wacore::proto_helpers::build_quote_context(
                "id",
                "1@lid",
                &Message::text("original"),
            );
            assert!(item.set_context_info(context));
            assert_eq!(
                item.context_info().unwrap().stanza_id.as_deref(),
                Some("id")
            );
            let a = attachment(&item, false).unwrap();
            assert_eq!(a.ticket[0], $kind);
            assert_eq!(params(&a.ticket).unwrap().1, 1024);
            assert!(params(&a.ticket[..104]).is_none());
            part.file_length = Some(MAX + 1);
            item.$field = MessageField::some(part);
            assert!(attachment(&item, false).is_none());
            item.$field = MessageField::none();
        }};
    }
    test_part!(image_message, wa::ImageMessage::default(), 1);
    test_part!(video_message, wa::VideoMessage::default(), 2);
    test_part!(document_message, wa::DocumentMessage::default(), 3);
    let mut voice = wa::AudioMessage::default();
    voice.ptt = Some(true);
    test_part!(audio_message, voice, 4);
    test_part!(audio_message, wa::AudioMessage::default(), 5);
}

#[test]
fn streamed_sdk_payloads_round_trip_and_reject_corruption() {
    use whatsapp_rust::wacore::download::DownloadUtils;
    let original = vec![0x51; 131_079];
    for kind in 1..=6 {
        let media_type = category(kind).unwrap();
        let mut ciphertext = Vec::new();
        let encrypted =
            encrypt_media_streaming(original.as_slice(), &mut ciphertext, media_type).unwrap();
        let mut ticket = vec![kind];
        ticket.extend(encrypted.file_length.to_be_bytes());
        ticket.extend(encrypted.media_key);
        ticket.extend(encrypted.file_sha256);
        ticket.extend(encrypted.file_enc_sha256);
        ticket.extend(b"/v/test");
        let (source, size) = params(&ticket).unwrap();
        let decrypt = |bytes: &[u8], output: &mut Vec<u8>| {
            DownloadUtils::decrypt_stream_to_writer_with_hashes(
                bytes,
                source.media_key().unwrap(),
                source.app_info(),
                source.file_enc_sha256(),
                source.file_sha256(),
                output,
            )
        };
        let mut output = Vec::new();
        assert_eq!(decrypt(&ciphertext, &mut output).unwrap(), size);
        assert_eq!(original, output);
        ciphertext[65536] ^= 1;
        assert!(decrypt(&ciphertext, &mut Vec::new()).is_err());
    }
}

#[test]
fn album_and_gif_marks_round_trip_and_odd_options_are_refused() {
    let raw = r#"{"gif":true,"album":{"id":"PARENT","index":1,"photos":1,"videos":1}}"#;
    let options = extra::Options::parse(raw).unwrap();
    let mut message = Message::default();
    message.video_message = MessageField::some(wa::VideoMessage::default());
    options.apply(&mut message, &"1@g.us".parse().unwrap());
    assert_eq!(traits(&message, &message), "gif=1\nalbum=PARENT");
    assert!(extra::Options::parse("").is_some());
    assert!(extra::Options::parse(r#"{"unknown":1}"#).is_none());
}

#[test]
fn only_a_channel_may_publish_a_file_without_a_key() {
    let mut photo = wa::ImageMessage::default();
    photo.file_length = Some(42);
    photo.file_sha256 = Some(vec![2; 32]);
    photo.direct_path = Some("/v/photo".into());
    let mut message = Message::default();
    message.image_message = MessageField::some(photo);
    assert!(attachment(&message, false).is_none());
    let ticket = attachment(&message, true).unwrap().ticket;
    assert_eq!(ticket[0], 1 | extra::PLAIN);
    let (source, size) = params(&ticket).unwrap();
    assert_eq!(size, 42);
    assert!(source.media_key().is_none());
    assert_eq!(source.file_sha256(), Some([2; 32].as_slice()));
}
