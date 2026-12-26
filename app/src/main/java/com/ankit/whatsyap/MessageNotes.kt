package com.ankit.whatsyap

import android.content.res.Resources

// Codes shared with engine/src/records.rs. A row stores the code, so its words follow the app language.
internal const val NOTE_WAITING = "waiting"
private const val SHOWN_NAMES = 3

private fun String.values() = split('\n').drop(1)

/** Text worth copying, searching or quoting. Empty when the note only names a kind of message. */
internal fun noteBody(note: String): String = when (note.substringBefore('\n')) {
    POLL_MANY, POLL_ONE, "event", "invite", "sticker" -> note.values().firstOrNull().orEmpty()
    "contact" -> noteContacts(note).joinToString(", ") { it.name }
    "location" -> note.values().getOrNull(1).orEmpty()
    else -> ""
}

/** The people on a contact card. The number is "+…", or empty when the card has none. */
internal class CardContact(val name: String, val phone: String)

internal fun noteContacts(note: String): List<CardContact> {
    if (note.substringBefore('\n') != "contact") return emptyList()
    return note.values().chunked(2).map { CardContact(it[0], it.getOrNull(1).orEmpty()) }.filter { it.name.isNotBlank() }
}

/** "geo" link for a location that has coordinates. */
internal fun noteLocation(note: String): String? {
    if (note.substringBefore('\n') != "location") return null
    val point = note.values().firstOrNull()?.takeIf { it.matches(Regex("""-?[0-9.]+,-?[0-9.]+""")) } ?: return null
    return "geo:$point?q=$point"
}

internal val MediaSpec.note: String get() = when (kind) {
    MediaKind.Photo -> "photo"
    MediaKind.Video -> "video"
    MediaKind.Voice -> "voice"
    MediaKind.Audio -> "audio"
    MediaKind.Document -> "document"
    MediaKind.Sticker -> "sticker"
}

/** What a reply shows for its original. A bare code is worded when drawn, see [quoteWords]. */
internal val Message.quotable get() = text.ifBlank { QUOTED_NOTE + noteCode }
private const val QUOTED_NOTE = "\u0002"

internal fun Resources.quoteWords(quote: String): String {
    val body = quote.substringAfter(" · ")
    return if (body.startsWith(QUOTED_NOTE)) noteWords(body.drop(1), ContactBook.Empty) else body
}

internal fun Resources.messageWords(message: Message, contacts: ContactBook, full: Boolean = false): String = when {
    message.revoked -> getString(R.string.message_deleted)
    message.media != null -> mediaWords(message.media.kind, message.media.name, message.media.caption)
    message.note.isEmpty() -> message.text
    else -> noteWords(message.note, contacts, full)
}

/** The inbox line. Media rows keep their English label in the text, so swap in the translated kind. */
internal fun Resources.summaryWords(summary: ChatSummary, contacts: ContactBook): String {
    val note = summary.lastNote.orEmpty()
    val text = summary.lastText.orEmpty()
    if (note.isEmpty()) return text
    val kind = MediaKind.entries.find { it.name.equals(note, ignoreCase = true) }
    if (kind == null || !text.startsWith(kind.label)) return noteWords(note, contacts)
    return listOf(kindName(note), text.removePrefix(kind.label).removePrefix(" · "))
        .filter { it.isNotBlank() }.joinToString(" · ")
}

/** The inbox line beside an icon that shows the kind: what was written with it, or the kind when nothing was. */
internal fun Resources.iconWords(summary: ChatSummary): String {
    val note = summary.lastNote.orEmpty()
    val text = summary.lastText.orEmpty()
    val kind = MediaKind.entries.find { it.name.equals(note, ignoreCase = true) }
    val written = if (kind != null && text.startsWith(kind.label)) text.removePrefix(kind.label).removePrefix(" · ") else noteBody(note)
    return written.ifBlank { kindName(note.substringBefore('\n')) }
}

private fun Resources.mediaWords(kind: MediaKind, name: String, caption: String) =
    listOf(kindName(kind.name.lowercase()), name.takeIf { kind == MediaKind.Document }.orEmpty(), caption)
        .filter { it.isNotBlank() }.joinToString(" · ")

internal fun Resources.kindName(code: String): String = getString(when (code) {
    "photo" -> R.string.media_photo
    "video" -> R.string.media_video
    "audio" -> R.string.media_audio
    "voice" -> R.string.media_voice
    "document" -> R.string.media_document
    "sticker" -> R.string.note_sticker
    "location" -> R.string.note_location
    "live_location" -> R.string.note_live_location
    "contact" -> R.string.note_contact
    POLL_MANY, POLL_ONE -> R.string.note_poll
    "event" -> R.string.note_event
    "invite" -> R.string.note_invite
    "call" -> R.string.note_call
    "payment" -> R.string.note_payment
    "view_once" -> R.string.note_view_once
    "scheduled" -> R.string.note_scheduled
    NOTE_WAITING -> R.string.note_waiting
    else -> R.string.note_unsupported
})

/** A note in the app language. [full] adds what only fits in the conversation, such as poll options. */
internal fun Resources.noteWords(note: String, contacts: ContactBook, full: Boolean = false): String {
    val code = note.substringBefore('\n')
    val values = note.values()
    if (code.startsWith("group_")) return groupWords(code, values, contacts)
    val head = listOf(kindName(code), noteBody(note)).filter { it.isNotBlank() }.joinToString(" · ")
    if (!full) return head
    val options = values.drop(1).filter { it.isNotBlank() }
    return when (code) {
        POLL_MANY, POLL_ONE -> (listOf(head) + options.map { "• $it" }).joinToString("\n")
        "event" -> listOfNotNull(head, values.getOrNull(1)?.toLongOrNull()?.takeIf { it in 1..MAX_EVENT_SECONDS }?.let {
            java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
                .format(java.util.Date(it * 1000))
        }).joinToString("\n")
        else -> head
    }
}
private const val MAX_EVENT_SECONDS = 253_402_300_799L // End of year 9999.

private fun Resources.groupWords(code: String, values: List<String>, contacts: ContactBook): String {
    val first = values.firstOrNull().orEmpty()
    fun people(text: Int): String {
        val names = first.split(',').filter { it.isNotBlank() }
        val total = maxOf(values.getOrNull(1)?.toIntOrNull() ?: 0, names.size)
        val shown = names.take(SHOWN_NAMES).joinToString(", ", transform = contacts::displaySender)
        val more = total - minOf(names.size, SHOWN_NAMES)
        return getString(text, if (more > 0) "$shown +$more" else shown)
    }
    return when (code) {
        "group_join" -> people(R.string.group_join)
        "group_add" -> people(R.string.group_add)
        "group_leave" -> people(R.string.group_leave)
        "group_remove" -> people(R.string.group_remove)
        "group_promote" -> people(R.string.group_promote)
        "group_demote" -> people(R.string.group_demote)
        "group_subject" -> getString(R.string.group_subject, first)
        "group_description" -> getString(R.string.group_description)
        "group_admins_send" -> getString(R.string.peer_admin_posts)
        "group_all_send" -> getString(R.string.group_all_send)
        "group_admins_edit" -> getString(R.string.peer_admin_edits)
        "group_all_edit" -> getString(R.string.group_all_edit)
        "group_timer" -> timerWords(first.toIntOrNull() ?: 0)
        else -> getString(R.string.note_unsupported)
    }
}

internal fun Resources.timerWords(seconds: Int): String =
    if (seconds <= 0) getString(R.string.timer_off) else getString(R.string.timer_on, timerLength(seconds))

internal fun Resources.timerLength(seconds: Int): String {
    val hours = (seconds + 3599) / 3600
    return if (hours % 24 == 0) (hours / 24).let { getQuantityString(R.plurals.timer_days, it, it) }
        else getQuantityString(R.plurals.timer_hours, hours, hours)
}
