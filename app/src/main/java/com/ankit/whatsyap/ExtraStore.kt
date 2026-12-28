package com.ankit.whatsyap

import androidx.room.*
import kotlinx.coroutines.flow.Flow

internal const val STATUS_CHAT = "status@broadcast"

/** Everything that adds to a message or lives beside one: votes, previews and updates. */
abstract class ExtraStore {
    @Query("SELECT * FROM Message WHERE chatId = :chatId AND id = :id")
    abstract suspend fun message(chatId: String, id: String): Message?

    @Query("SELECT * FROM Contact WHERE id = :id OR alias = :id LIMIT 2")
    protected abstract suspend fun findContacts(id: String): List<Contact>

    /** Numbers that have a name but not the hidden address groups use for the same person. */
    @Query("""SELECT id FROM Contact WHERE alias = '' AND id LIKE '%@s.whatsapp.net'
        AND (savedName != '' OR pushName != '' OR verifiedName != '')""")
    abstract fun namesWithoutAddress(): Flow<List<String>>

    // The same person can appear by phone number in one record and by LID in another.
    protected suspend fun samePerson(a: String, b: String) = a == b ||
        findContacts(a).any { it.id == b || it.alias == b }

    private suspend fun addresses(person: String) =
        findContacts(person).flatMapTo(mutableSetOf(person)) { listOf(it.id, it.alias) }

    @Query("SELECT COUNT(*) FROM Message WHERE chatId = :chatId AND time < :time AND NOT hidden")
    abstract fun countBefore(chatId: String, time: Long): Flow<Int>

    // ---- Votes and previews

    @Query("UPDATE Message SET votes = :votes WHERE chatId = :chatId AND id = :id AND NOT revoked")
    protected abstract suspend fun writeVotes(chatId: String, id: String, votes: String)

    /** The newest vote of each person wins, however late an older one arrives. */
    @Transaction
    open suspend fun castVote(chatId: String, id: String, vote: PollVote) {
        val poll = message(chatId, id)?.takeUnless { it.revoked || !it.isPoll } ?: return
        val same = addresses(vote.voter)
        val (old, others) = pollVotes(poll.votes).partition { it.voter in same }
        if (old.any { it.at > vote.at }) return
        if (others.size >= MAX_VOTERS) return
        // An emptied vote stays, so an older one can't come back.
        writeVotes(chatId, id, encodeVotes(others + vote))
    }

    @Query("UPDATE Message SET link = :link WHERE chatId = :chatId AND id = :id AND NOT revoked AND link = ''")
    protected abstract suspend fun setLink(chatId: String, id: String, link: String)

    @Query("UPDATE Message SET media = :media WHERE chatId = :chatId AND id = :id AND media IS NOT NULL AND NOT revoked")
    protected abstract suspend fun writeMedia(chatId: String, id: String, media: MediaSpec)

    @Transaction
    open suspend fun saveTranscript(chatId: String, id: String, text: String) {
        val media = message(chatId, id)?.media ?: return
        writeMedia(chatId, id, media.copy(extra = media.extra.copy(transcript = text.take(8000))))
    }

    /** GIFs from every chat that isn't locked, to send again. */
    @Query("SELECT * FROM Message WHERE media IS NOT NULL AND media LIKE '%\"g\":true%' AND NOT revoked AND expiresAt IS NULL AND chatId NOT IN (SELECT id FROM Chat WHERE locked) ORDER BY time DESC LIMIT 60")
    abstract suspend fun gifs(): List<Message>

    // ---- Status

    /** WhatsApp shows an update to saved contacts, then applies the phone's own exceptions. */
    @Query("SELECT id FROM Contact WHERE saved = 1 AND (id LIKE '%@s.whatsapp.net' OR id LIKE '%@lid') LIMIT 5000")
    abstract suspend fun statusAudience(): List<String>

    @Query("SELECT * FROM Status WHERE NOT revoked ORDER BY time")
    abstract fun statuses(): Flow<List<Status>>

    @Query("SELECT * FROM Status WHERE id = :id")
    abstract suspend fun status(id: String): Status?

    @Query("UPDATE Status SET seen = 1 WHERE id = :id AND NOT seen")
    abstract suspend fun markStatusSeen(id: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    internal abstract suspend fun insertStatus(status: Status): Long

    @Query("UPDATE Status SET text = '', media = NULL, viewers = '', revoked = 1 WHERE id = :id")
    abstract suspend fun clearStatus(id: String): Int

    @Query("DELETE FROM Status WHERE id = :id AND delivery IN ('Pending', 'Failed')")
    abstract suspend fun dropUnsentStatus(id: String): Int

    @Query("SELECT * FROM Status WHERE delivery = 'Pending' AND NOT revoked ORDER BY time, rowid LIMIT 1")
    abstract fun nextStatus(): Flow<Status?>

    @Query("UPDATE Status SET delivery = :to WHERE id = :id AND delivery = :from AND NOT revoked")
    abstract suspend fun moveStatus(id: String, from: Delivery, to: Delivery): Int

    @Query("UPDATE Status SET viewers = :viewers WHERE id = :id")
    protected abstract suspend fun writeViewers(id: String, viewers: String)

    /** Our own like of someone's update is kept where viewers of ours are. */
    @Transaction
    open suspend fun likeStatus(id: String, at: Long, emoji: String) {
        if (status(id)?.mine == false) writeViewers(id, if (emoji.isEmpty()) "" else encodeViewers(listOf(StatusViewer("You", at, emoji))))
    }

    /** Only our own updates count. A view and a like can come in either order. */
    protected suspend fun statusSeenBy(event: ChatEvent.StatusSeen) {
        val status = status(event.id)?.takeIf { it.mine && !it.revoked } ?: return
        val same = addresses(event.by)
        val (old, others) = statusViewers(status.viewers).partition { it.who in same }
        if (old.isEmpty() && others.size >= MAX_VIEWERS) return
        val known = old.firstOrNull()
        val viewer = StatusViewer(known?.who ?: event.by, minOf(known?.at ?: event.at, event.at),
            event.emoji ?: known?.emoji.orEmpty())
        writeViewers(event.id, encodeViewers(others + viewer))
        // Someone saw it, so it was posted.
        moveStatus(event.id, Delivery.Unconfirmed, Delivery.Sent)
    }

    @Query("SELECT id FROM Status WHERE media IS NOT NULL AND NOT revoked")
    abstract suspend fun statusFiles(): List<String>

    /** A file belongs to a message or to an update. Both are fetched and kept the same way. */
    suspend fun holder(chatId: String, id: String): Message? =
        if (chatId == STATUS_CHAT) status(id)?.asMessage() else message(chatId, id)

    @Query("SELECT * FROM Chat WHERE id = :id")
    abstract suspend fun find(id: String): Chat?
}
