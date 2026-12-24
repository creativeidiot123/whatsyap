package com.ankit.whatsyap

import androidx.room.*
import java.io.File

// One person can have two chats when messages arrived under a phone number and a LID before
// WhatsApp told us they belong together. Runs before the account connects, never while receiving.
@Dao
abstract class ThreadMerge {
    data class Pair(val phone: String, val lid: String)

    @Query("""SELECT Contact.id AS phone, Contact.alias AS lid FROM Contact
        JOIN Chat AS p ON p.id = Contact.id JOIN Chat AS l ON l.id = Contact.alias
        WHERE Contact.id LIKE '%@s.whatsapp.net' AND Contact.alias LIKE '%@lid'""")
    abstract suspend fun duplicates(): List<Pair>

    @Query("SELECT * FROM Chat WHERE id = :id")
    protected abstract suspend fun chat(id: String): Chat?

    @Query("SELECT * FROM Message WHERE chatId = :chat AND media IS NOT NULL AND NOT revoked")
    abstract suspend fun media(chat: String): List<Message>

    // The same message under both ids: a deletion wins, otherwise the row already in place stays.
    @Query("""DELETE FROM Message WHERE chatId = :to AND NOT revoked AND id IN
        (SELECT id FROM Message WHERE chatId = :from AND revoked)""")
    protected abstract suspend fun yieldToDeleted(from: String, to: String)

    @Query("UPDATE OR IGNORE Message SET chatId = :to WHERE chatId = :from")
    protected abstract suspend fun move(from: String, to: String)

    @Query("DELETE FROM Message WHERE chatId = :chat")
    protected abstract suspend fun dropMessages(chat: String)

    @Query("DELETE FROM Chat WHERE id = :chat")
    protected abstract suspend fun dropChat(chat: String)

    @Query("SELECT COUNT(*) FROM Message WHERE chatId = :chat AND readState = 1")
    protected abstract suspend fun unread(chat: String): Int

    @Update
    protected abstract suspend fun save(chat: Chat)

    @Transaction
    open suspend fun merge(from: String, to: String) {
        val old = chat(from) ?: return
        val kept = chat(to) ?: return
        yieldToDeleted(from, to)
        move(from, to)
        dropMessages(from)
        dropChat(from)
        // Each setting keeps whichever side changed last.
        val archive = if (old.archiveAt > kept.archiveAt) old else kept
        val mute = if (old.muteAt > kept.muteAt) old else kept
        val timer = if (old.timerAt > kept.timerAt) old else kept
        val lock = if (old.lockAt > kept.lockAt) old else kept
        val draft = if (kept.draft.isBlank()) old else kept
        save(kept.copy(
            title = if (kept.title == kept.id && old.title != old.id) old.title else kept.title,
            pinned = if (old.pinAt == kept.pinAt) old.pinned || kept.pinned
                else (if (old.pinAt > kept.pinAt) old else kept).pinned,
            pinAt = maxOf(old.pinAt, kept.pinAt),
            unread = unread(to),
            updated = maxOf(old.updated, kept.updated),
            draft = draft.draft, replyTo = draft.replyTo,
            mutedUntil = mute.mutedUntil, muteAt = mute.muteAt,
            archived = archive.archived, archiveAt = archive.archiveAt,
            timer = timer.timer, timerAt = timer.timerAt,
            locked = lock.locked, lockAt = lock.lockAt,
            readThrough = maxOf(old.readThrough, kept.readThrough),
            clearedThrough = maxOf(old.clearedThrough, kept.clearedThrough),
            metadataOnly = old.metadataOnly && kept.metadataOnly,
        ))
    }
}

internal suspend fun ThreadMerge.mergeDuplicates(files: MediaFiles) {
    for (pair in duplicates()) {
        // Sent files are named after their chat. Copy first, so a crash never leaves a row without
        // its file. Startup cleanup removes whichever copy ends up unused.
        val sources = media(pair.lid).filter { it.media?.ticket == null }
        val ready = sources.all { item ->
            val source = files.file(item)
            val target = files.file(item.copy(chatId = pair.phone))
            !source.isFile || target.isFile || copyWhole(source, target)
        }
        if (ready) merge(pair.lid, pair.phone)
    }
}

private fun copyWhole(source: File, target: File): Boolean {
    val part = File(target.path + ".part")
    return try {
        source.copyTo(part, overwrite = true)
        part.renameTo(target)
    } catch (_: java.io.IOException) {
        false // Out of space, for example. The two chats stay apart until the next start.
    } finally {
        part.delete()
    }
}
