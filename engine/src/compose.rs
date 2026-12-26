//! Outgoing content that is not plain text. A note uses the same `code\nvalue...` lines that
//! records.rs writes for incoming messages, so Kotlin stores one format for both directions.
use whatsapp_rust::waproto::protobuf::MessageField;
use whatsapp_rust::waproto::whatsapp::{ContextInfo, Message, MessageContextInfo, message as wa};
use whatsapp_rust::{prelude::MessageBuilderExt, proto_helpers::MessageExt};

/// What a text send carries.
pub(crate) enum Body {
    Text(String),
    Note(String),
    /// Text and `url\ntitle\ndescription\nbase64 thumbnail`.
    Linked(String, String),
}

const MAX_TEXT: usize = 65536;
const MAX_CARDS: usize = 10;

impl Body {
    pub(crate) fn message(self, context: Option<ContextInfo>) -> Option<Message> {
        let mut content = match self {
            Self::Text(text) if usable(&text) => match context {
                Some(context) => return Some(Message::text_with_context(text, context)),
                None => return Some(Message::text(text)),
            },
            Self::Note(note) => compose(&note)?,
            Self::Linked(text, link) if usable(&text) => linked(text, &link)?,
            _ => return None,
        };
        if context.is_some_and(|context| !content.set_context_info(context)) {
            return None;
        }
        Some(content)
    }
}

fn usable(text: &str) -> bool {
    !text.trim().is_empty() && text.len() <= MAX_TEXT
}

fn compose(note: &str) -> Option<Message> {
    if note.len() > MAX_TEXT {
        return None;
    }
    let mut lines = note.split('\n');
    let code = lines.next()?;
    let values: Vec<&str> = lines.collect();
    match code {
        "location" => location(&values),
        "contact" => contacts(&values),
        "poll" => poll(&values, false),
        "poll_one" => poll(&values, true),
        _ => None,
    }
}

fn location(values: &[&str]) -> Option<Message> {
    let (lat, lng) = values.first()?.split_once(',')?;
    let (lat, lng) = (lat.parse::<f64>().ok()?, lng.parse::<f64>().ok()?);
    if !(-90.0..=90.0).contains(&lat) || !(-180.0..=180.0).contains(&lng) {
        return None;
    }
    let mut place = wa::LocationMessage::default();
    place.degrees_latitude = Some(lat);
    place.degrees_longitude = Some(lng);
    place.name = values
        .get(1)
        .filter(|name| !name.is_empty())
        .map(|name| (*name).to_owned());
    let mut m = Message::default();
    m.location_message = MessageField::some(place);
    Some(m)
}

fn contacts(values: &[&str]) -> Option<Message> {
    let cards: Option<Vec<_>> = values.chunks(2).map(card).collect();
    let mut cards = cards.filter(|c| (1..=MAX_CARDS).contains(&c.len()))?;
    let mut m = Message::default();
    if cards.len() == 1 {
        m.contact_message = MessageField::some(cards.remove(0));
    } else {
        let mut list = wa::ContactsArrayMessage::default();
        list.display_name = Some(format!("{} contacts", cards.len()));
        list.contacts = cards;
        m.contacts_array_message = MessageField::some(list);
    }
    Some(m)
}

fn card(pair: &[&str]) -> Option<wa::ContactMessage> {
    let [name, phone] = pair else { return None };
    let digits = phone.strip_prefix('+')?;
    if name.trim().is_empty()
        || !(7..=15).contains(&digits.len())
        || !digits.bytes().all(|b| b.is_ascii_digit())
    {
        return None;
    }
    let shown = name
        .replace('\\', "\\\\")
        .replace(';', "\\;")
        .replace(',', "\\,")
        .replace('\r', " ");
    let mut contact = wa::ContactMessage::default();
    contact.display_name = Some((*name).to_owned());
    contact.vcard = Some(format!(
        "BEGIN:VCARD\nVERSION:3.0\nN:;{shown};;;\nFN:{shown}\nTEL;type=CELL;waid={digits}:+{digits}\nEND:VCARD"
    ));
    Some(contact)
}

/// The number on a card, as `+digits`. WhatsApp's own `waid` wins over whatever was typed.
pub(crate) fn card_phone(vcard: &str) -> Option<String> {
    let mut typed = None;
    for line in vcard.lines().take(200) {
        let Some((head, value)) = line.trim_end().rsplit_once(':') else {
            continue;
        };
        let head = head.to_ascii_uppercase();
        // Apple prefixes grouped fields: "item1.TEL;waid=...".
        let field = head.split(';').next().unwrap_or_default();
        if field != "TEL" && !field.ends_with(".TEL") {
            continue;
        }
        if let Some(id) = head.split(';').find_map(|p| p.strip_prefix("WAID=")) {
            return number(id);
        }
        typed = typed.or_else(|| {
            value
                .trim()
                .starts_with('+')
                .then(|| number(value))
                .flatten()
        });
    }
    typed
}

fn number(raw: &str) -> Option<String> {
    let digits: String = raw.chars().filter(char::is_ascii_digit).collect();
    (7..=15)
        .contains(&digits.len())
        .then(|| format!("+{digits}"))
}

fn poll(values: &[&str], single: bool) -> Option<Message> {
    let (question, options) = values.split_first()?;
    let distinct: std::collections::HashSet<_> = options.iter().collect();
    if question.trim().is_empty()
        || !(2..=12).contains(&options.len())
        || distinct.len() != options.len()
        || options.iter().any(|o| o.trim().is_empty())
    {
        return None;
    }
    let mut poll = wa::PollCreationMessage::default();
    poll.name = Some((*question).to_owned());
    poll.options = options
        .iter()
        .map(|name| {
            let mut option = wa::poll_creation_message::Option::default();
            option.option_name = Some((*name).to_owned());
            option
        })
        .collect();
    poll.selectable_options_count = Some(if single { 1 } else { options.len() as u32 });
    poll.poll_content_type = Some(wa::PollContentType::TEXT);
    let mut m = Message::default();
    if single {
        m.poll_creation_message_v3 = MessageField::some(poll);
    } else {
        m.poll_creation_message = MessageField::some(poll);
    }
    // Voters encrypt with this. The SDK keeps it with the sent message, so our own votes work too.
    let mut secret = [0u8; 32];
    ring::rand::SecureRandom::fill(&ring::rand::SystemRandom::new(), &mut secret).ok()?;
    let mut info = MessageContextInfo::default();
    info.message_secret = Some(secret.to_vec());
    m.message_context_info = MessageField::some(info);
    Some(m)
}

fn linked(text: String, link: &str) -> Option<Message> {
    use base64::{Engine, prelude::BASE64_STANDARD};
    let mut parts = link.splitn(4, '\n');
    let Some(url) = parts.next().filter(|url| text.contains(url)) else {
        // A forwarded preview may name its page differently. The words still have to go out.
        return Some(Message::text(text));
    };
    let mut field = || parts.next().filter(|v| !v.is_empty()).map(str::to_owned);
    let mut m = wa::ExtendedTextMessage::default();
    m.matched_text = Some(url.to_owned());
    m.title = field();
    m.description = field();
    m.jpeg_thumbnail = field()
        .and_then(|data| BASE64_STANDARD.decode(data).ok())
        .filter(|data| data.starts_with(&[0xff, 0xd8]) && data.len() <= 65536);
    m.preview_type = Some(wa::extended_text_message::PreviewType::NONE);
    m.text = Some(text);
    let mut message = Message::default();
    message.extended_text_message = MessageField::some(m);
    Some(message)
}

#[cfg(test)]
#[path = "compose_tests.rs"]
mod tests;
