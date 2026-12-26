package com.ankit.whatsyap

import java.security.MessageDigest

// ---- Polls. The question and the options are the note, the votes are added to the row.

internal const val MAX_VOTERS = 1024
internal const val POLL_MANY = "poll"
internal const val POLL_ONE = "poll_one"

/** Options are positions in the poll. "You" is this account. */
data class PollVote(val voter: String, val at: Long, val options: List<Int>)

internal class Poll(val question: String, val options: List<String>, val single: Boolean, val votes: List<PollVote>) {
    val mine get() = votes.find { it.voter == "You" }?.options.orEmpty()
    val voters get() = votes.count { it.options.isNotEmpty() }
    fun count(option: Int) = votes.count { option in it.options }
}

internal val Message.isPoll get() = noteCode == POLL_ONE || noteCode == POLL_MANY

internal fun Message.poll(): Poll? {
    if (!isPoll) return null
    val lines = note.split('\n').drop(1)
    val options = lines.drop(1).takeIf { it.size >= 2 } ?: return null
    return Poll(lines.first(), options, noteCode == POLL_ONE, pollVotes(votes))
}

internal fun pollNote(question: String, options: List<String>, single: Boolean): String? {
    fun clean(text: String) = text.replace('\n', ' ').replace('\r', ' ').trim()
    val names = options.map(::clean).filter { it.isNotEmpty() }
    if (clean(question).isEmpty() || names.size !in 2..12 || names.distinct().size != names.size) return null
    return (listOf(if (single) POLL_ONE else POLL_MANY, clean(question)) + names).joinToString("\n")
}

/** WhatsApp names a chosen option by the hash of its exact text. */
internal fun Message.pollPositions(hashes: List<String>): List<Int> {
    val names = note.split('\n').drop(2).map { name ->
        MessageDigest.getInstance("SHA-256").digest(name.encodeToByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
    return hashes.map(names::indexOf).filter { it >= 0 }.distinct().sorted()
}

internal fun pollVotes(raw: String): List<PollVote> = raw.lineSequence().mapNotNull { line ->
    val parts = line.split(' ')
    if (parts.size != 3) null
    else PollVote(parts[0], parts[1].toLongOrNull() ?: 0, parts[2].split(',').mapNotNull(String::toIntOrNull))
}.toList()

internal fun encodeVotes(votes: List<PollVote>) =
    votes.joinToString("\n") { "${it.voter} ${it.at} ${it.options.joinToString(",")}" }

// ---- Link previews: "url\ntitle\ndescription\nbase64 picture"

internal class LinkCard(val url: String, val title: String, val description: String, val picture: String) {
    fun encode() = listOf(url, title, description).joinToString("\n") { it.replace('\n', ' ') } + "\n" + picture
}

internal fun linkCard(raw: String): LinkCard? {
    val parts = raw.split('\n')
    if (parts.size != 4 || parts[1].isBlank()) return null
    // Only a web page may be opened from a chat.
    if (!parts[0].startsWith("https://", true) && !parts[0].startsWith("http://", true)) return null
    return LinkCard(parts[0], parts[1], parts[2], parts[3])
}

// ---- Who saw an update

internal const val MAX_VIEWERS = 5000

data class StatusViewer(val who: String, val at: Long, val emoji: String = "")

internal fun statusViewers(raw: String): List<StatusViewer> = raw.lineSequence().mapNotNull { line ->
    val parts = line.split(' ', limit = 3)
    if (parts.size != 3) null else StatusViewer(parts[0], parts[1].toLongOrNull() ?: 0, parts[2])
}.toList()

internal fun encodeViewers(viewers: List<StatusViewer>) =
    viewers.joinToString("\n") { "${it.who} ${it.at} ${it.emoji}" }

/** The shape the file code works with. It is never stored as a message. */
internal fun Status.asMessage() = Message(STATUS_CHAT, id, time, text.ifBlank { media?.label.orEmpty() }, author, delivery,
    expiresAt = expiresAt, revoked = revoked, media = media, note = media?.note.orEmpty())

/** How an answer names the update it belongs to. The engine reads the same prefix. */
internal const val STATUS_QUOTE = "$STATUS_CHAT/"
