package com.ankit.whatsyap

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

// Big endian. Version 2 adds an optional verified direct-chat alias and receipt records.
// Kinds from 64 on stay clear of the media bit. engine/src/records.rs writes them.
internal fun decodeBatch(bytes: ByteArray): List<ChatEvent>? {
    if (bytes.size !in 8..(1_048_576 + 8)) return null
    val input = ByteBuffer.wrap(bytes)
    val version = input.int
    if (version !in 1..2) return null
    val count = input.int
    if (count !in 1..256) return null
    fun field(): String? {
        if (input.remaining() < 4) return null
        val size = input.int
        if (size !in 0..input.remaining()) return null
        val value = ByteArray(size)
        input.get(value)
        return try {
            value.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            null
        }
    }
    val events = ArrayList<ChatEvent>(count)
    repeat(count) {
        if (input.remaining() < 18) return null
        val code = input.get().toInt()
        val mediaRecord = code and 32 != 0
        val kind = code and 32.inv()
        if (mediaRecord && (version != 2 || kind !in listOf(0, 1, 7, 8, 20, 21, 22, 23))) return null
        val group = input.get().toInt() and 0xff
        val time = input.long
        val expiry = input.long
        if ((kind !in 0..28 && kind !in 64..68) || (version == 1 && kind > 2)) return null
        if (kind == 27) {
            if (version != 2 || group !in 0..3 || time <= 0 || expiry != 0L) return null
            val chat = field()?.takeIf(String::isNotBlank) ?: return null
            val alias = (field() ?: return null).ifEmpty { null }
            val isGroup = (group and 1) != 0
            val fromMe = (group and 2) != 0
            if (alias != null && (isGroup || !validPair(chat, alias))) return null
            val targetId = field()?.takeIf(String::isNotBlank) ?: return null
            val sender = field() ?: return null
            val emoji = field() ?: return null
            if (emoji.encodeToByteArray().size > 64 || '\n' in emoji) return null
            if (!fromMe && sender.isBlank()) return null
            events.add(ChatEvent.Reaction(
                chat = chat,
                alias = alias,
                id = targetId,
                reactor = if (fromMe) "You" else sender,
                emoji = emoji,
                at = time,
            ))
            return@repeat
        }
        if (kind == 26 || kind == 28) {
            if (version != 2 || group !in 0..1) return null
            if (kind == 26 && (time < 0 || expiry != 0L)) return null
            if (kind == 28 && (time <= 0 || (group == 0 && expiry != 0L) || (group == 1 && expiry < time))) return null
            val chat = field()?.takeIf(String::isNotBlank) ?: return null
            val alias = (field() ?: return null).ifEmpty { null }
            if (alias != null && !validPair(chat, alias)) return null
            val targetId = field()?.takeIf(String::isNotBlank) ?: return null
            val sender = field() ?: return null
            val text = field() ?: return null
            if (sender.isNotEmpty() || text.isNotEmpty()) return null
            if (kind == 26) {
                events.add(ChatEvent.Starred(chat, alias, targetId, starred = group == 1, at = time))
            } else {
                events.add(ChatEvent.PinInChat(chat, alias, targetId, pinned = group == 1, at = time, until = expiry))
            }
            return@repeat
        }
        if (kind == 25) {
            if (version != 2 || group !in 1..15 || time < 0 || expiry != 0L) return null
            val jid = field()?.takeIf { isPersonJid(it) } ?: return null
            val alias = (field() ?: return null).ifEmpty { null }
            if (alias != null && !validPair(jid, alias)) return null
            val savedName = field() ?: return null
            val pushName = field() ?: return null
            val verifiedName = field() ?: return null
            events.add(ChatEvent.ContactSync(
                jid = jid,
                alias = alias,
                hasSaved = (group and 1) != 0,
                isSaved = (group and 2) != 0,
                hasPush = (group and 4) != 0,
                hasVerified = (group and 8) != 0,
                at = time,
                savedName = savedName,
                pushName = pushName,
                verifiedName = verifiedName,
            ))
            return@repeat
        }
        if (kind == 24) {
            if (version != 2 || group !in 0..3 || time < 0 || expiry !in 0L..1_000_000L) return null
            val chat = field()?.takeIf(String::isNotBlank) ?: return null
            val alias = (field() ?: return null).ifEmpty { null }
            if (alias != null) return null
            val parentId = field() ?: return null
            val isParent = (group and 1) != 0
            if (parentId == chat || (isParent && parentId.isNotEmpty())) return null
            val title = field() ?: return null
            val description = field() ?: return null
            events.add(ChatEvent.CommunityMeta(
                chatId = chat,
                title = title,
                isParent = isParent,
                parentGroupId = parentId,
                isDefaultSubgroup = (group and 2) != 0,
                description = description,
                memberCount = expiry.toInt(),
                updated = time,
            ))
            return@repeat
        }
        val content = kind in listOf(0, 1, 7, 8, 20, 21, 22, 23)
        if (when {
            content -> group and 4 != 0
            kind == 2 || kind == 14 -> group > 7
            else -> group > (if (kind == 68) 3 else 1)
        }) return null
        val groupChat = group and 1 != 0
        val chat = field()?.takeIf(String::isNotBlank) ?: return null
        val alias = if (version == 2) (field() ?: return null).ifEmpty { null } else null
        if (alias != null && (groupChat || !validPair(chat, alias))) return null
        val id = field()?.takeIf(String::isNotBlank) ?: return null
        val sender = field() ?: return null
        val text = field() ?: return null
        if (kind in 9..13 || kind in 15..17 || kind in 64..67) {
            if (version != 2 || expiry != 0L || sender.isNotEmpty() || text.isNotEmpty()) return null
            if (kind in 16..17 && (time <= 0 || id != (if (kind == 16) "clear" else "delete"))) return null
            if (kind in listOf(10, 11, 13, 64) && id.toBooleanStrictOrNull() == null) return null
            if (kind == 12 && id.toLongOrNull() == null) return null
            if (kind == 65 && (id.toIntOrNull() ?: -1) < 0) return null
            events.add(when (kind) {
                66 -> ChatEvent.HiddenHere(chat, alias, id, time)
                67 -> ChatEvent.ReadHere(chat, alias, id)
                else -> ChatEvent.Update(chat, alias, kind, time, id)
            })
            return@repeat
        }
        if (kind == 68) {
            if (!groupChat || alias != null || sender.isBlank() || text.isNotEmpty() || time <= 0 ||
                expiry !in 0..1_000_000) return null
            events.add(ChatEvent.MemberReceipt(chat, id, sender, read = group and 2 != 0, time, expiry.toInt()))
            return@repeat
        }
        if (kind in 3..6) {
            if (version != 2 || time != 0L || expiry != 0L || text.isNotEmpty() || sender.isNotEmpty()) return null
            val level = when (kind) {
                3 -> Delivery.Sent
                4 -> Delivery.Delivered
                5 -> Delivery.Read
                else -> Delivery.Failed
            }
            events.add(ChatEvent.Progress(chat, alias, id, level))
            return@repeat
        }
        if (time <= 0 || (expiry != 0L && expiry <= time)) return null
        if (kind in 18..19) {
            if (group != 0 || sender.isBlank() || time > Long.MAX_VALUE - STATUS_LIFETIME) return null
            if (kind == 19) events.add(ChatEvent.StatusRevoked(id, time))
            else {
                if (text.isEmpty()) return null
                events.add(ChatEvent.StatusPosted(Status(id, sender, text, 0xFF1565C0.toInt(), time,
                    minOf(time + STATUS_LIFETIME, expiry.takeIf { it > 0 } ?: Long.MAX_VALUE))))
            }
        } else if (kind == 14) {
            if (text.isEmpty() || sender.isEmpty()) return null
            events.add(ChatEvent.Edit(chat, alias, id, text, sender, time, mine = group and 2 != 0))
        } else if (kind == 2) {
            if (text.isNotEmpty()) return null
            // History from the account's own phone reports a delete without naming who did it.
            events.add(ChatEvent.Revoked(chat, id, time, groupChat, alias, sender.ifEmpty { null },
                mine = group and 2 != 0, admin = group and 4 != 0))
        } else {
            if (text.isEmpty()) return null
            val delivery = if (kind == 1 || kind == 8 || kind == 21 || kind == 23) Delivery.Sent else Delivery.Incoming
            val quote = if (kind >= 20) field()?.takeIf(String::isNotBlank) ?: return null else null
            val media = if (mediaRecord) {
                val mime = field() ?: return null
                val name = safeMediaName(field() ?: return null)
                val caption = field() ?: return null
                if (input.remaining() < 12) return null
                val duration = input.int.coerceAtLeast(0)
                val countBytes = input.int
                if (countBytes !in 0..8192 || input.remaining() < countBytes + 4) return null
                val preview = ByteArray(countBytes).also { input.get(it) }
                val length = input.int
                if (length !in 106..4201 || input.remaining() < length) return null
                val ticket = ByteArray(length).also { input.get(it) }
                val type = MediaKind.entries.find { it.code == ticket[0].toInt() } ?: return null
                val size = ByteBuffer.wrap(ticket, 1, 8).long
                if (size !in 1..MEDIA_LIMIT) return null
                MediaSpec(type, mime, name, size, duration, caption, ticket.base64(),
                    preview = preview.base64())
            } else null
            val note = media?.note ?: if (group and 2 != 0) text else ""
            val message = Message(chat, id, time, media?.label ?: if (note.isEmpty()) text else noteBody(note),
                sender, delivery, quoteId = quote, expiresAt = expiry.takeIf { it > 0 }, media = media,
                note = note, forwarded = group shr 3)
            events.add(ChatEvent.Received(message, chat, groupChat, alias, historical = kind in 7..8 || kind in 22..23))
        }
    }
    return events.takeUnless { input.hasRemaining() }
}

private val phoneAddress = Regex("""[0-9]+@s\.whatsapp\.net""")
private val lidAddress = Regex("""[0-9]+@lid""")
internal fun validPair(a: String, b: String) =
    (phoneAddress.matches(a) && lidAddress.matches(b)) || (lidAddress.matches(a) && phoneAddress.matches(b))
