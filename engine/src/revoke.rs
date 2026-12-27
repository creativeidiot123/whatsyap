//! Deleting for everyone. The library returns once the delete is written to the socket, and
//! WhatsApp may still refuse it, so this waits for the server's answer to that one stanza.
use whatsapp_rust::client::Client;
use whatsapp_rust::types::events::{ChannelEventHandler, Event, EventInterest, EventKind};
use whatsapp_rust::{MessageRef, SendError};

/// Whether the server accepted the message `id`, if this event is its answer to that one.
pub(crate) fn accepted(event: &Event, id: &str) -> Option<bool> {
    match event {
        Event::ServerAck(ack) if ack.id == id && ack.class.as_deref() == Some("message") => {
            Some(ack.error.is_none())
        }
        _ => None,
    }
}

/// Whether WhatsApp accepted the delete. The caller limits how long this may take.
pub(crate) async fn revoke(client: &Client, target: &MessageRef<'_>) -> Result<bool, SendError> {
    let (handler, answers) = ChannelEventHandler::unbounded();
    // Listens before sending, because the answer can be here before the send returns.
    let _listening = client.subscribe(EventInterest::of(&[EventKind::ServerAck]), handler);
    let sent = client.revoke_message(target).await?;
    while let Ok(event) = answers.recv().await {
        if let Some(ok) = accepted(&event, sent.message_id.as_ref()) {
            return Ok(ok);
        }
    }
    Ok(false)
}
