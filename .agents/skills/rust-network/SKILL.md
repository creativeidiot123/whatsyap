---
name: rust-network
description: "Rust networking: HTTP servers (axum) and clients (reqwest), deadlines, retries with backoff, idempotency, body limits, WebSockets, reconnect, streaming and request IDs."
---

# Make network outcomes explicit

Trace through the actual middleware order and client configuration. Check who owns connection reuse, redirects, authorization, retries and cancellation. Avoid multiplying attempts across SDK, transport and application.

## Decide by outcome

| Evidence | Handling |
| --- | --- |
| Invalid request or permanent rejection | Return a stable actionable failure |
| Rate limit or temporary unavailability | Respect server guidance within the caller's budget if replay is safe |
| Timeout after possible dispatch | Query status or reuse a supported idempotency key before replay |
| Partial stream delivered | Resume only with a verified offset and resource identity, or explicitly restart |

Log each attempt at debug with operation ID, attempt number, status and elapsed time. Log the final failure once with the total attempt count. A server creates or propagates a request ID and records it on the request span with method, route, status and latency.

Use one overall deadline covering queueing, connection, response body and backoff. Limit each attempt to remaining time. Apply capped jittered backoff and an attempt limit. Avoid retrying one-shot request bodies without a replay source. For deduplication, keep the same operation ID across attempts and check the server's retention and payload-matching contract.

## Service boundary

Apply body and decompressed-size limits while streaming. Enforce admission before expensive work. Verify access for the selected resource and account. Map errors consistently. Check proxy trust, cross-origin redirects and credential forwarding. Keep response details safe. A disconnected peer may have submitted a mutation that still needs completion or reconciliation.

## Persistent connection

Give one owner responsibility for reconnect. Track a connection generation and ignore stale events from retired sockets. Serialize frame writes. Bound outbound bytes, distinguish queued from acknowledged messages and define how gaps are detected on resume. Reset backoff after meaningful stability. Stop reconnect on intentional closure, revoked credentials or exhausted budget. Use a liveness deadline with a specified response, not an endlessly resetting timer on unrelated traffic.

## Test

Use a controlled peer that commits then drops the response. Observe remote effect count, retry count, final local state and elapsed budget. Also test a slow body, malformed frame, rejected credentials or late old-socket callback as appropriate. Never send test mutations to production.
