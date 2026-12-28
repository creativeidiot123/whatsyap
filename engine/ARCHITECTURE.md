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
| `media_extra.rs` | What a file carries besides itself: GIF, album, sticker sound |
| `compose.rs` | Builds polls, places, contact cards, mentions and link cards |
| `votes.rs` | Opens encrypted poll votes |
| `status.rs` | Our own updates and who may see them |
| `channels.rs` | Reads, follows and posts to channels |
| `ask.rs` | JSON requests from Kotlin that need an answer |
| `policy.rs` | Server cooldowns and refusals |
| `new_chats.rs` | Until when WhatsApp lets the account start no new chats |
| `profile.rs`, `peer_profiles.rs`, `settings.rs` | Profile and account settings requests |

## Record format, version 2

Big endian. A `u32` version and a `u32` count, then for each record: kind `u8`, flags `u8`, time `i64`, expiry `i64`, and length-prefixed UTF-8 fields: chat, alias, id, sender, body. Quoted and media records add their own fields. The reader is `WebBatch.kt`. Change both together and cover both with tests.

A failed message (kind 6) puts the number WhatsApp refused it with in the expiry, 0 to 65535.

## Rules

- Every entry point runs inside `guard`, takes a slot and a handle, and returns a failure for a stale handle.
- A batch is acknowledged only after Kotlin has committed it.
- Kotlin refuses a batch with a blank ID or an impossible timer. Drop or clamp such values here (`blank`, `records::timer`), because senders choose them.
- One history message that can't be encoded becomes a notice. It never fails the chunk.
- History keeps the updates that are up at linking apart from chats, in `status_v3_messages`. Kotlin drops the ones older than a day.
- A contact's update that can't be opened at first is reported with state 27, which Kotlin logs without saying whose it was. The library usually asks for it again, so it may still arrive.
- A live delete or edit always names its sender. Only a delete read from history leaves it empty.
- An update goes only to the people the phone's privacy setting allows. If that setting has not arrived, `summary` says `unknown` and the app tells the user before posting.
- Channels have no unencrypted upload upstream, so own channels take text only.
- The photo of a group we aren't in is asked from its community. `profile` takes the community in the place where a person's shared group goes.
- A join answers `joined`, `pending`, `refused` or a wait. No answer means nobody knows, and Kotlin checks the list of groups.
- The library's presence event has no group count, so `policy::online_count` reads it from the stanza and always passes the stanza on.
- Nothing from a message, number, key or code goes to a log or an error string.
