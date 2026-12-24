# Engine architecture

`whatsyap_web` is a thin adapter between `whatsapp-rust` and Kotlin. It decides nothing about storage or the UI.

| File | Job |
| --- | --- |
| `lib.rs` | A slot: opening, running, stopping and sending |
| `jni_api.rs` | JNI entry points and `guard`, which catches panics |
| `incoming.rs` | The durability hook: turns a message into a record and commits batches |
| `records.rs` | Record kinds, flags and notice codes |
| `sync.rs` | History, app state, contacts, groups and receipts |
| `media.rs`, `media_fetch.rs` | Uploads and downloads |
| `policy.rs` | Server cooldowns and refusals |
| `profile.rs`, `peer_profiles.rs`, `settings.rs` | Profile and account settings requests |

## Record format, version 2

Big endian. A `u32` version and a `u32` count, then for each record: kind `u8`, flags `u8`, time `i64`, expiry `i64`, and length-prefixed UTF-8 fields: chat, alias, id, sender, body. Quoted and media records add their own fields. The reader is `WebBatch.kt`. Change both together and cover both with tests.

## Rules

- Every entry point runs inside `guard`, takes a slot and a handle, and returns a failure for a stale handle.
- A batch is acknowledged only after Kotlin has committed it.
- Kotlin refuses a batch with a blank ID or an impossible timer. Drop or clamp such values here (`blank`, `records::timer`), because senders choose them.
- One history message that can't be encoded becomes a notice. It never fails the chunk.
- A live delete or edit always names its sender. Only a delete read from history leaves it empty.
- Nothing from a message, number, key or code goes to a log or an error string.
