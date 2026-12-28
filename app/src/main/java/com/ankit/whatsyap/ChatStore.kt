package com.ankit.whatsyap

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
abstract class ChatStore : ExtraStore() {
    @Query("SELECT * FROM AccountAppearance WHERE id = 1")
    abstract fun appearance(): Flow<AccountAppearance?>

    @Upsert
    abstract suspend fun saveAppearance(value: AccountAppearance)

    @Query("SELECT EXISTS(SELECT 1 FROM Chat) OR EXISTS(SELECT 1 FROM Status) OR EXISTS(SELECT 1 FROM AccountAppearance) OR EXISTS(SELECT 1 FROM Contact)")
    abstract suspend fun hasAccountData(): Boolean

    @Query("SELECT * FROM Contact ORDER BY saved DESC, savedName COLLATE NOCASE ASC, pushName COLLATE NOCASE ASC, id ASC")
    abstract fun contacts(): Flow<List<Contact>>

    @Query("SELECT * FROM Contact WHERE id = :id LIMIT 1")
    protected abstract suspend fun findContact(id: String): Contact?

    @Upsert
    protected abstract suspend fun upsertContact(contact: Contact)

    @Query("DELETE FROM Contact WHERE id = :id")
    protected abstract suspend fun deleteContact(id: String)

    @Query("UPDATE Contact SET alias = '' WHERE alias = :alias AND id != :keepId")
    protected abstract suspend fun clearStaleAlias(alias: String, keepId: String)

    // Ordering is applied once, after merging the account summaries.
    @Query("""
        SELECT Chat.*, m.author AS lastAuthor, m.text AS lastText, m.delivery AS latestDelivery, m.note AS lastNote
        FROM Chat LEFT JOIN Message AS m ON m.rowid = (
            SELECT rowid FROM Message WHERE chatId = Chat.id AND NOT revoked
            AND substr(note, 1, 6) != 'group_'
            ORDER BY time DESC, rowid DESC LIMIT 1)
        WHERE NOT Chat.metadataOnly OR Chat.isCommunityParent OR Chat.parentGroupId != ''
    """)
    abstract fun summaries(): Flow<List<ChatSummary>>

    @Query("SELECT * FROM Message WHERE chatId = :chatId AND NOT hidden ORDER BY time DESC, rowid DESC LIMIT :limit")
    abstract fun history(chatId: String, limit: Int): Flow<List<Message>>

    @Query("""SELECT COUNT(*) FROM Message AS m JOIN Message AS t ON t.chatId = :chatId AND t.id = :id
        WHERE m.chatId = :chatId AND NOT m.hidden AND (m.time > t.time OR (m.time = t.time AND m.rowid > t.rowid))""")
    abstract suspend fun newerThan(chatId: String, id: String): Int

    @Query("""SELECT Message.* FROM Message JOIN Chat ON Chat.id = Message.chatId
        WHERE (Message.chatId = :chat OR (:chat IS NULL AND NOT Chat.locked))
        AND NOT revoked AND substr(note, 1, 6) != 'group_'
        AND (text LIKE :a ESCAPE '!' OR text LIKE :b ESCAPE '!' OR text LIKE :c ESCAPE '!')
        ORDER BY time DESC, Message.rowid DESC LIMIT :limit""")
    protected abstract suspend fun findText(chat: String?, a: String, b: String, c: String, limit: Int): List<Message>

    /** Everyone who wrote, the latest first. */
    @Query("""SELECT author FROM Message JOIN Chat ON Chat.id = Message.chatId
        WHERE (Message.chatId = :chat OR (:chat IS NULL AND NOT Chat.locked)) AND delivery = 'Incoming'
        GROUP BY author ORDER BY MAX(time) DESC""")
    abstract suspend fun authors(chat: String?): List<String>

    @Query("""SELECT Message.* FROM Message JOIN Chat ON Chat.id = Message.chatId
        WHERE (Message.chatId = :chat OR (:chat IS NULL AND NOT Chat.locked))
        AND NOT revoked AND NOT hidden AND substr(note, 1, 6) != 'group_' AND delivery = 'Incoming' AND author IN (:authors)
        ORDER BY time DESC, Message.rowid DESC LIMIT :limit""")
    abstract suspend fun writtenBy(chat: String?, authors: List<String>, limit: Int): List<Message>

    @Query("""SELECT Message.* FROM Message JOIN Chat ON Chat.id = Message.chatId
        WHERE (Message.chatId = :chat OR (:chat IS NULL AND NOT Chat.locked))
        AND NOT revoked AND NOT hidden AND substr(note, 1, 6) != 'group_' AND text GLOB '*@[0-9][0-9][0-9][0-9][0-9]*'
        ORDER BY time DESC, Message.rowid DESC LIMIT :limit""")
    abstract suspend fun withTags(chat: String?, limit: Int): List<Message>

    @Query("""SELECT Message.* FROM Message JOIN Chat ON Chat.id = Message.chatId
        WHERE starred AND NOT revoked AND NOT hidden AND NOT Chat.locked ORDER BY time DESC, Message.rowid DESC LIMIT :limit""")
    abstract suspend fun starred(limit: Int): List<Message>

    /** SQLite only ignores case for a-z, so other letters are tried in lower, upper and title case. */
    open suspend fun search(chat: String?, term: String, limit: Int): List<Message> {
        val text = term.trim().replace("!", "!!").replace("%", "!%").replace("_", "!_")
        if (text.isEmpty()) return emptyList()
        val lower = text.lowercase()
        return findText(chat, "%$lower%", "%${text.uppercase()}%", "%${lower.replaceFirstChar { it.titlecase() }}%", limit)
    }

    @Query("SELECT * FROM Message WHERE chatId = :chatId AND media IS NOT NULL AND NOT revoked ORDER BY time DESC, rowid DESC LIMIT 90")
    abstract fun sharedMedia(chatId: String): Flow<List<Message>>

    @Query("SELECT * FROM Message WHERE chatId = :chatId AND NOT revoked AND pinnedUntil > 0 ORDER BY pinnedUntil DESC, time DESC LIMIT 10")
    abstract fun pinnedMessages(chatId: String): Flow<List<Message>>

    @Query("SELECT chatId,id FROM Message WHERE media IS NOT NULL AND NOT revoked")
    abstract suspend fun attachments(): List<MessageRef>

    @Query("""SELECT rowid AS position, chatId, id, media FROM Message
        WHERE rowid > :after AND media IS NOT NULL AND NOT revoked ORDER BY rowid LIMIT 48""")
    abstract suspend fun attachmentPage(after: Long): List<StoredAttachment>

    /** Attachments sent or received since then, newest first. The position is the time here. */
    @Query("""SELECT time AS position, chatId, id, media FROM Message
        WHERE media IS NOT NULL AND NOT revoked AND NOT hidden AND time > :since ORDER BY time DESC LIMIT 3000""")
    abstract suspend fun recentAttachments(since: Long): List<StoredAttachment>

    @Query("SELECT * FROM Connection WHERE id = 1")
    abstract fun connection(): Flow<Connection?>

    @Query("""
        SELECT MIN(at) FROM (SELECT MIN(expiresAt) AS at FROM Message
                             UNION ALL SELECT MIN(expiresAt) FROM Status)
    """)
    abstract fun nextExpiry(): Flow<Long?>

    // A message deleted while still queued is never sent. Uploads have their own lane, so a large
    // video never holds up a line of text. A reply to something still in the other lane can't
    // exist: only sent messages can be quoted.
    @Query("""SELECT * FROM Message WHERE delivery = 'Pending' AND NOT revoked
        AND (media IS NOT NULL) = :media ORDER BY rowid LIMIT 1""")
    abstract fun nextPending(media: Boolean): Flow<Message?>

    @Upsert
    abstract suspend fun setConnection(value: Connection)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    internal abstract suspend fun insertChat(chat: Chat)

    // The SDK supplies a verified PN/LID pair. Preserve the existing storage and send key.
    // Prefer a real populated chat over a metadata-only placeholder, never merge two histories.
    @Query("SELECT id FROM Chat WHERE id IN (:phone, :lid) ORDER BY metadataOnly ASC, id = :phone DESC LIMIT 1")
    protected abstract suspend fun existingThread(phone: String, lid: String): String?

    private suspend fun thread(id: String, alias: String?): String {
        if (alias == null) return id
        val phone = if (id.endsWith("@s.whatsapp.net")) id else alias
        val lid = if (phone == id) alias else id
        return existingThread(phone, lid) ?: phone
    }

    @Transaction
    open suspend fun openDirect(chat: Chat, alias: String?): String {
        val id = thread(chat.id, alias)
        insertChat(chat.copy(id = id))
        reveal(id)
        return id
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertMessage(message: Message): Long

    @Query("UPDATE Chat SET draft = :text, replyTo = :reply WHERE id = :id AND (draft != :text OR replyTo IS NOT :reply)")
    protected abstract suspend fun writeDraft(id: String, text: String, reply: String?)

    // A draft can only reply to a message that still exists and wasn't deleted.
    @Transaction
    open suspend fun saveDraft(id: String, text: String, reply: String?) =
        writeDraft(id, text, reply?.takeIf { message(id, it)?.revoked == false })

    @Query("UPDATE Chat SET unread = 0 WHERE id = :id AND unread > 0")
    abstract suspend fun markRead(id: String)

    @Query("UPDATE Chat SET pinned = NOT pinned WHERE id = :id")
    abstract suspend fun togglePin(id: String)

    // Community pins stay local on this device: WhatsApp does not sync community parent pins.
    @Transaction
    open suspend fun toggleCommunityPin(id: String, fallbackTitle: String = "") {
        val existing = find(id)
        if (existing == null) {
            insertChat(Chat(id = id, title = fallbackTitle.ifBlank { id }, groupChat = true,
                pinned = true, isCommunityParent = true))
        } else {
            pin(id, !existing.pinned)
        }
    }

    @Query("""
        UPDATE Chat SET
            groupChat = 1,
            isCommunityParent = CASE WHEN :isParent THEN 1 ELSE isCommunityParent END,
            parentGroupId = CASE WHEN :parentGroupId != '' THEN :parentGroupId ELSE parentGroupId END,
            isDefaultSubgroup = CASE WHEN :isDefaultSubgroup THEN 1 ELSE isDefaultSubgroup END,
            description = CASE WHEN :description != '' THEN :description ELSE description END,
            memberCount = CASE WHEN :memberCount > 0 THEN :memberCount ELSE memberCount END,
            title = CASE WHEN :title != '' AND (title = id OR title = '' OR :isParent) THEN :title ELSE title END,
            updated = MAX(updated, :updated),
            metadataOnly = CASE WHEN :isParent THEN 0 ELSE metadataOnly END
        WHERE id = :id
    """)
    protected abstract suspend fun updateCommunityMeta(
        id: String,
        title: String,
        isParent: Boolean,
        parentGroupId: String,
        isDefaultSubgroup: Boolean,
        description: String,
        memberCount: Int,
        updated: Long,
    )

    @Query("UPDATE Message SET delivery = :result WHERE chatId = :chatId AND id = :id AND delivery = 'Pending'")
    abstract suspend fun finish(chatId: String, id: String, result: Delivery)

    // Reserve the intent before crossing JNI. A crash or uncertain result must not replay it.
    // The disappearing timer starts here, not while the message waits for a connection.
    @Transaction
    open suspend fun claimWebMessage(chatId: String, id: String, timer: Int = 0, now: Long = SystemClock.now()): Message? {
        val item = message(chatId, id) ?: return null
        if (item.delivery != Delivery.Pending || item.revoked || item.expiresAt != null) return null
        finish(chatId, id, Delivery.Unconfirmed)
        if (timer > 0) setExpiry(chatId, id, now + timer * 1000L)
        return item
    }

    @Query("UPDATE Message SET expiresAt = :at WHERE chatId = :chatId AND id = :id")
    protected abstract suspend fun setExpiry(chatId: String, id: String, at: Long)

    @Query("""
        UPDATE Message SET delivery = :result, expiresAt = CASE WHEN :result = 'Pending' THEN NULL ELSE expiresAt END
        WHERE chatId = :chatId AND id = :id AND delivery = 'Unconfirmed' AND NOT revoked AND text = :text
    """)
    abstract suspend fun resolveWebMessage(chatId: String, id: String, text: String, result: Delivery)

    // Late acknowledgements cannot downgrade a receipt, confirm a queued item or revive a revoke.
    @Query("""
        UPDATE Message SET delivery = :level, refusal = :refusal
        WHERE (chatId = :chat OR chatId = :alias) AND id = :id AND NOT revoked AND (
            (delivery = 'Unconfirmed' AND :level IN ('Sent', 'Delivered', 'Read', 'Failed')) OR
            (delivery = 'Sent' AND :level IN ('Delivered', 'Read')) OR
            (delivery = 'Delivered' AND :level = 'Read'))
    """)
    protected abstract suspend fun progress(chat: String, alias: String?, id: String, level: Delivery, refusal: Int = 0)

    @Query("UPDATE Message SET delivery = 'Pending', expiresAt = NULL, refusal = 0 WHERE chatId = :chatId AND id = :id AND delivery = 'Failed' AND NOT revoked")
    abstract suspend fun retry(chatId: String, id: String)

    @Query("UPDATE Message SET delivery = 'Failed', refusal = :refusal WHERE chatId = :chatId AND id = :id AND delivery = 'Pending'")
    abstract suspend fun holdBack(chatId: String, id: String, refusal: Int)

    /** Whether anything ever went back or forth in this chat, as far as this phone knows. Disappearing messages leave only their timer. */
    @Query("""SELECT EXISTS(SELECT 1 FROM Message WHERE chatId = :chat AND delivery NOT IN ('Pending','Unconfirmed','Failed'))
        OR EXISTS(SELECT 1 FROM Chat WHERE id = :chat AND (clearedThrough > 0 OR timer > 0 OR timerAt > 0))""")
    abstract suspend fun hasTalked(chat: String): Boolean

    @Query("UPDATE Chat SET metadataOnly = 0, updated = MAX(updated, :time), unread = unread + :unread WHERE id = :id")
    protected abstract suspend fun bump(id: String, time: Long, unread: Int)

    @Query("""UPDATE Message SET media = :spec, text = :label WHERE chatId = :chat AND id = :id
        AND media IS NULL AND NOT revoked AND delivery IN ('Incoming','Sent','Delivered','Read')
        AND author = :author AND text = :oldLabel""")
    protected abstract suspend fun restoreMedia(chat: String, id: String, author: String, spec: MediaSpec, label: String, oldLabel: String)

    // A revoke cannot slip between checking the original and copying its text.
    @Transaction
    open suspend fun enqueueMessage(item: Message, reply: String?, live: Boolean, keepDraft: Boolean = false) {
        val quote = reply?.let { message(item.chatId, it) }?.takeUnless { it.revoked }
        if (live && reply != null) require(quote != null && quote.canQuoteLive())
        append(item.copy(quote = quote?.let { it.author + " · " + it.quotable }, quoteId = quote?.id),
            keepDraft = keepDraft || item.media != null || item.note.isNotEmpty())
        if ((item.media != null || item.note.isNotEmpty()) && quote != null) dropDraftReply(item.chatId, quote.id)
    }

    // The local preview stores the send intent in the pending message itself.
    @Transaction
    open suspend fun append(message: Message, unread: Boolean = false, keepDraft: Boolean = false) {
        if (insertMessage(message) == -1L) return
        bump(message.chatId, message.time, if (unread && !message.mine) 1 else 0)
        if (!keepDraft && message.delivery == Delivery.Pending) writeDraft(message.chatId, "", null)
    }

    @Query("UPDATE Message SET quote = NULL, quoteId = NULL, delivery = CASE WHEN delivery = 'Pending' THEN 'Failed' ELSE delivery END WHERE chatId = :chatId AND quoteId = :id")
    protected abstract suspend fun dropQuotes(chatId: String, id: String)

    @Query("UPDATE Chat SET replyTo = NULL WHERE id = :chatId AND replyTo = :id")
    protected abstract suspend fun dropDraftReply(chatId: String, id: String)

    @Query("""
        UPDATE Message SET text = '', media = NULL, quote = NULL, quoteId = NULL, expiresAt = NULL,
            revoked = 1, readState = 0, starred = 0, pinnedUntil = 0, reactions = '',
            note = '', editedAt = 0, forwarded = 0, votes = '', link = '', refusal = 0, hidden = hidden OR :hide
        WHERE chatId = :chatId AND id = :id
    """)
    protected abstract suspend fun clear(chatId: String, id: String, hide: Boolean = false): Int

    private suspend fun forget(chatId: String, id: String) {
        dropQuotes(chatId, id)
        dropDraftReply(chatId, id)
    }

    @Query("""SELECT EXISTS(SELECT 1 FROM Message WHERE chatId = :chat AND id IN (:ids)
        AND readState = 1 AND NOT revoked AND (expiresAt IS NULL OR expiresAt > :now))""")
    abstract suspend fun anyUnread(chat: String, ids: List<String>, now: Long): Boolean

    // Newest eight, oldest first, for the message alert.
    @Query("""SELECT * FROM (SELECT *, rowid AS position FROM Message WHERE chatId = :chat AND readState = 1
        AND NOT revoked AND (expiresAt IS NULL OR expiresAt > :now) ORDER BY time DESC, rowid DESC LIMIT 8)
        ORDER BY time, position""")
    @RewriteQueriesToDropUnusedColumns
    abstract suspend fun unreadMessages(chat: String, now: Long): List<Message>

    @Query("SELECT * FROM Contact WHERE id IN (:ids) OR alias IN (:ids)")
    abstract suspend fun contactsFor(ids: List<String>): List<Contact>

    /** Connects numbers with hidden addresses that nobody has yet. A message may have named a newer number for one. */
    @Transaction
    open suspend fun connectNames(pairs: List<Pair<String, String>>, now: Long): Int {
        val connected = contactsFor(pairs.flatMap { it.toList() }).filter { it.alias.isNotEmpty() }
            .flatMapTo(HashSet()) { listOf(it.id, it.alias) }
        val free = pairs.filter { (number, address) -> number !in connected && address !in connected }
        receive(free.mapNotNull { (number, address) -> knownAs(number, address, "", "") }, now)
        return free.size
    }

    @Query("""UPDATE Chat SET unread = (SELECT COUNT(*) FROM Message WHERE chatId = :chat AND readState = 1)
        WHERE id = :chat AND unread > 0""")
    protected abstract suspend fun recountUnread(chat: String)

    // Names no messages, because older Android versions allow only 999 of them in one statement.
    @Query("UPDATE Message SET readState = 2 WHERE chatId = :chat AND readState = 1 AND NOT revoked")
    protected abstract suspend fun queueAllReceipts(chat: String)

    @Transaction
    open suspend fun readAll(chat: String) {
        queueAllReceipts(chat)
        recountUnread(chat)
    }

    @Query("""SELECT rowid AS cursor, chatId, id, author, expiresAt FROM Message
        WHERE readState = 2 AND NOT revoked AND rowid > :after ORDER BY rowid LIMIT 100""")
    abstract fun receipts(after: Long = 0): Flow<List<PendingRead>>

    @Query("UPDATE Message SET readState = 0 WHERE chatId = :chat AND id IN (:ids) AND readState = 2")
    abstract suspend fun finishReceipts(chat: String, ids: List<String>)

    @Query("UPDATE Message SET readState = 0 WHERE chatId = :chat AND time <= :at AND readState != 0")
    protected abstract suspend fun readElsewhere(chat: String, at: Long)

    @Query("UPDATE Chat SET unread = MAX(0, unread - 1) WHERE id = :chat AND EXISTS (SELECT 1 FROM Message WHERE chatId = :chat AND id = :id AND readState = 1)")
    protected abstract suspend fun subtractUnread(chat: String, id: String)

    @Query("UPDATE Chat SET metadataOnly = 0 WHERE id = :key")
    protected abstract suspend fun reveal(key: String)

    /** A group we have just joined is a chat before anyone writes in it. */
    @Transaction
    open suspend fun joinedGroup(group: ChatEvent.CommunityMeta, now: Long) {
        receive(listOf(group.copy(updated = now)), now)
        reveal(group.chatId)
    }

    @Query("UPDATE Chat SET title = :title WHERE id = :key AND (:fallback = 0 OR title = id OR title LIKE '+%')")
    protected abstract suspend fun rename(key: String, title: String, fallback: Boolean)

    @Query("UPDATE Chat SET pinned = :value WHERE id = :key")
    abstract suspend fun pin(key: String, value: Boolean)

    @Query("UPDATE Chat SET archived = :value, archiveAt = MAX(archiveAt, :at) WHERE id = :key")
    abstract suspend fun setArchivedLocal(key: String, value: Boolean, at: Long)

    @Query("UPDATE Chat SET mutedUntil = :until, muteAt = MAX(muteAt, :at) WHERE id = :key")
    abstract suspend fun setMutedLocal(key: String, until: Long, at: Long)

    @Query("UPDATE Chat SET unread = 0, readThrough = MAX(readThrough, :at) WHERE id = :key")
    protected abstract suspend fun markChatReadAt(key: String, at: Long)

    @Query("UPDATE Chat SET unread = CASE WHEN unread > 0 THEN unread ELSE 1 END, readThrough = MAX(readThrough, :at) WHERE id = :key")
    protected abstract suspend fun markChatUnreadAt(key: String, at: Long)

    @Transaction
    open suspend fun setChatReadLocal(key: String, read: Boolean, at: Long) {
        if (read) {
            readElsewhere(key, at)
            markChatReadAt(key, at)
        } else {
            markChatUnreadAt(key, at)
        }
    }

    @Transaction
    open suspend fun clearChatLocal(key: String, at: Long, deleteChat: Boolean) {
        clearThrough(key, at)
        removeMissingQuotes(key)
        if (deleteChat) writeDraft(key, "", null)
        applyClear(key, at, deleteChat)
    }

    @Transaction
    open suspend fun revokeMessageLocal(chatId: String, id: String) {
        subtractUnread(chatId, id)
        clear(chatId, id)
        forget(chatId, id)
    }

    // Deleted for this account only, so nothing stays behind in the chat.
    @Transaction
    open suspend fun hideMessageLocal(chatId: String, id: String) {
        subtractUnread(chatId, id)
        clear(chatId, id, hide = true)
        forget(chatId, id)
    }

    @Transaction
    open suspend fun editOwnMessageLocal(chatId: String, id: String, body: String) {
        val current = message(chatId, id)?.takeIf { it.mine } ?: return
        rewrite(current, body, maxOf(SystemClock.now(), current.editedAt))
    }

    @Query("""UPDATE Message SET text = :text, media = :media, note = :note, editedAt = :at, link = ''
        WHERE chatId = :chatId AND id = :id AND NOT revoked""")
    protected abstract suspend fun writeEdit(chatId: String, id: String, text: String, media: MediaSpec?, note: String, at: Long)

    private suspend fun rewrite(current: Message, body: String, at: Long) {
        if (current.revoked || at < current.editedAt) return
        val media = current.media?.copy(caption = body)
        writeEdit(current.chatId, current.id, media?.label ?: body, media, media?.note.orEmpty(), maxOf(at, 1))
    }

    @Query("UPDATE Message SET starred = :starred WHERE chatId = :chatId AND id = :id AND NOT revoked")
    abstract suspend fun setStarredLocal(chatId: String, id: String, starred: Boolean)

    @Query("UPDATE Message SET pinnedUntil = :until WHERE chatId = :chatId AND id = :id AND NOT revoked")
    abstract suspend fun setPinnedLocal(chatId: String, id: String, until: Long)

    @Query("UPDATE Message SET reactions = :reactions WHERE chatId = :chatId AND id = :id AND NOT revoked")
    protected abstract suspend fun writeReactions(chatId: String, id: String, reactions: String)

    @Transaction
    open suspend fun setReactionLocal(chatId: String, id: String, reactor: String, emoji: String) {
        val current = message(chatId, id)?.takeUnless { it.revoked } ?: return
        val updated = applyMessageReaction(current.reactions, reactor, emoji)
        if (updated != current.reactions) writeReactions(chatId, id, updated)
    }

    // SDK callbacks may finish out of order. Each setting has its own update time.
    // Community pins stay local on this device so remote chat-pin updates never wipe them.
    @Query("UPDATE Chat SET pinned = :value, pinAt = :at WHERE id = :key AND pinAt <= :at AND NOT isCommunityParent")
    protected abstract suspend fun remotePin(key: String, value: Boolean, at: Long)

    @Query("UPDATE Chat SET archived = :value, archiveAt = :at WHERE id = :key AND archiveAt <= :at")
    protected abstract suspend fun archive(key: String, value: Boolean, at: Long)

    @Query("UPDATE Chat SET mutedUntil = :until, muteAt = :at WHERE id = :key AND muteAt <= :at")
    protected abstract suspend fun mute(key: String, until: Long, at: Long)

    @Query("UPDATE Chat SET readThrough = :at, unread = CASE WHEN :read THEN MIN(unread, (SELECT COUNT(*) FROM Message WHERE chatId = :key AND readState = 1)) ELSE MAX(unread,1) END WHERE id = :key AND readThrough <= :at")
    protected abstract suspend fun remoteRead(key: String, at: Long, read: Boolean)

    @Query("UPDATE Chat SET timer = :seconds, timerAt = :at WHERE id = :key AND timerAt <= :at")
    abstract suspend fun setTimer(key: String, seconds: Int, at: Long)

    @Query("UPDATE Chat SET locked = :value, lockAt = :at WHERE id = :key AND lockAt <= :at")
    abstract suspend fun setLocked(key: String, value: Boolean, at: Long)

    @Query("DELETE FROM Message WHERE chatId = :chatId AND id = :id AND note = '$NOTE_WAITING'")
    protected abstract suspend fun dropWaiting(chatId: String, id: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertReceipt(receipt: GroupReceipt): Long

    @Query("UPDATE GroupReceipt SET readAt = :at WHERE chatId = :chatId AND id = :id AND member = :member AND readAt = 0")
    protected abstract suspend fun receiptRead(chatId: String, id: String, member: String, at: Long)

    @Query("SELECT * FROM GroupReceipt WHERE chatId = :chatId AND id = :id ORDER BY readAt = 0, readAt, deliveredAt")
    abstract fun groupReceipts(chatId: String, id: String): Flow<List<GroupReceipt>>

    @Query("SELECT COUNT(*) FROM GroupReceipt WHERE chatId = :chatId AND id = :id AND (readAt > 0 OR NOT :read)")
    protected abstract suspend fun receiptCount(chatId: String, id: String, read: Boolean): Int

    private suspend fun memberReceipt(event: ChatEvent.MemberReceipt) {
        if (message(event.chat, event.id)?.takeIf { it.mine && !it.revoked } == null) return
        insertReceipt(GroupReceipt(event.chat, event.id, event.member, event.at))
        if (event.read) receiptRead(event.chat, event.id, event.member, event.at)
        val level = when {
            event.others > 0 && receiptCount(event.chat, event.id, read = true) >= event.others -> Delivery.Read
            event.others > 0 && receiptCount(event.chat, event.id, read = false) >= event.others -> Delivery.Delivered
            else -> Delivery.Sent
        }
        progress(event.chat, null, event.id, level)
    }

    private suspend fun mayRevoke(target: Message, event: ChatEvent.Revoked) = when {
        event.sender == null || event.admin -> true
        event.mine || target.mine -> event.mine && target.mine
        event.groupChat -> samePerson(target.author, event.sender)
        else -> true // In a direct chat the only other sender is the person who wrote it.
    }

    private suspend fun revoke(key: String, event: ChatEvent.Revoked, marker: Boolean) {
        val target = message(key, event.id)
        if (target == null) {
            if (!marker) return
            // A delete can be the first event for a chat. Keep its replay marker.
            insertChat(Chat(key, key, event.groupChat))
            insertMessage(Message(key, event.id, event.time, "", "", Delivery.Incoming, revoked = true))
        } else {
            if (!mayRevoke(target, event)) return
            subtractUnread(key, event.id)
            clear(key, event.id)
        }
        forget(key, event.id)
    }

    private suspend fun edit(event: ChatEvent.Edit) {
        val current = message(thread(event.chat, event.alias), event.id) ?: return
        val allowed = if (event.mine) current.mine && current.delivery !in listOf(Delivery.Pending, Delivery.Failed)
            else !current.mine && samePerson(current.author, event.sender)
        // No text left is a removed caption. A message made of text can only be deleted.
        val meant = event.body.isNotEmpty() || current.media != null
        if (allowed && meant && !current.system) rewrite(current, event.body, event.at)
    }

    // A linked-device clear applies only to messages up to its timestamp. Keep local
    // pending sends and uncertain sends, and never let a history replay repopulate the chat.
    @Query("DELETE FROM Message WHERE chatId = :key AND time <= :at AND delivery NOT IN ('Pending','Unconfirmed','Failed')")
    protected abstract suspend fun clearThrough(key: String, at: Long)

    @Query("UPDATE Message SET quote = NULL, quoteId = NULL, delivery = CASE WHEN delivery = 'Pending' THEN 'Failed' ELSE delivery END WHERE chatId = :key AND quoteId IS NOT NULL AND quoteId NOT LIKE 'status@broadcast/%' AND NOT EXISTS (SELECT 1 FROM Message src WHERE src.chatId = :key AND src.id = Message.quoteId)")
    protected abstract suspend fun removeMissingQuotes(key: String)

    @Query("""UPDATE Chat SET clearedThrough = MAX(clearedThrough, :at),
        unread = (SELECT COUNT(*) FROM Message WHERE chatId = :key AND readState = 1),
        replyTo = CASE WHEN EXISTS (SELECT 1 FROM Message WHERE chatId = :key AND id = Chat.replyTo) THEN replyTo ELSE NULL END,
        metadataOnly = CASE WHEN :deleted AND draft = '' AND NOT EXISTS (SELECT 1 FROM Message WHERE chatId = :key) THEN 1 ELSE metadataOnly END
        WHERE id = :key""")
    protected abstract suspend fun applyClear(key: String, at: Long, deleted: Boolean)

    // Deduplicates by (chat, message ID). A late original never replaces a deletion and an
    // already expired message is never stored.
    @Transaction
    open suspend fun receive(
        events: List<ChatEvent>, now: Long, downloads: MutableList<MessageRef>? = null,
    ): List<MessageRef> {
        val alerts = mutableListOf<MessageRef>()
        for (event in events) when (event) {
            is ChatEvent.Edit -> edit(event)
            is ChatEvent.Starred -> setStarredLocal(thread(event.chat, event.alias), event.id, event.starred)
            is ChatEvent.Reaction -> setReactionLocal(thread(event.chat, event.alias), event.id, event.reactor, event.emoji)
            is ChatEvent.PinInChat -> setPinnedLocal(
                thread(event.chat, event.alias),
                event.id,
                if (event.pinned) event.until else 0L,
            )
            is ChatEvent.Update -> {
                val key = thread(event.chat, event.alias)
                insertChat(Chat(key, key, key.endsWith("@g.us"), metadataOnly = true))
                when (event.kind) {
                    9, 15 -> rename(key, event.value, event.kind == 15)
                    10 -> remotePin(key, event.value.toBooleanStrict(), event.at)
                    11 -> {
                        if (event.at < (find(key)?.readThrough ?: 0L)) continue
                        if (event.value == "true") readElsewhere(key, event.at)
                        remoteRead(key, event.at, event.value.toBooleanStrict())
                    }
                    12 -> mute(key, event.value.toLong(), event.at)
                    13 -> archive(key, event.value.toBooleanStrict(), event.at)
                    64 -> setLocked(key, event.value.toBooleanStrict(), event.at)
                    65 -> setTimer(key, event.value.toInt(), event.at)
                    16, 17 -> if (event.at in 1..now && event.at > (find(key)?.clearedThrough ?: 0L)) {
                        clearThrough(key, event.at)
                        removeMissingQuotes(key)
                        applyClear(key, event.at, event.kind == 17)
                    }
                }
            }
            is ChatEvent.HiddenHere -> {
                val key = thread(event.chat, event.alias)
                subtractUnread(key, event.id)
                if (clear(key, event.id, hide = true) == 0) {
                    insertChat(Chat(key, key, key.endsWith("@g.us"), metadataOnly = true))
                    insertMessage(Message(key, event.id, event.time, "", "", Delivery.Incoming,
                        revoked = true, hidden = true))
                }
                forget(key, event.id)
            }
            is ChatEvent.ReadHere -> {
                val key = thread(event.chat, event.alias)
                val upTo = message(key, event.id)?.time ?: continue
                readElsewhere(key, upTo)
                if (upTo >= (find(key)?.readThrough ?: 0L)) remoteRead(key, upTo, read = true)
            }
            is ChatEvent.MemberReceipt -> memberReceipt(event)
            is ChatEvent.Progress -> progress(event.chatId, event.alias, event.id, event.level, event.refusal)
            is ChatEvent.Received -> {
                val key = thread(event.message.chatId, event.alias)
                var message = if (key == event.message.chatId) event.message else event.message.copy(chatId = key)
                if (message.quoteId != null) {
                    // Render only an existing local original. Never copy a deleted or expired quoted payload.
                    // Someone may also be answering one of our updates.
                    val original = message(key, requireNotNull(message.quoteId)) ?: status(requireNotNull(message.quoteId))?.asMessage()
                    if (original != null && !original.revoked && (original.expiresAt ?: Long.MAX_VALUE) > now)
                        message = message.copy(quote = original.author + " · " + original.quotable)
                }
                if ((message.expiresAt ?: Long.MAX_VALUE) <= now) continue
                val existing = find(key)
                if (existing != null && existing.clearedThrough > 0 && message.time <= existing.clearedThrough) continue
                if (message.delivery == Delivery.Sent) {
                    resolveWebMessage(message.chatId, message.id, message.text, Delivery.Sent)
                }
                if (existing == null) insertChat(Chat(key, if (event.alias == null) event.title else key, event.groupChat))
                val unread = !event.historical && !message.mine && !message.system &&
                    message.time > (existing?.readThrough ?: 0)
                // The placeholder gives way to the message it was waiting for.
                if (message.noteCode != NOTE_WAITING && message(key, message.id)?.noteCode == NOTE_WAITING) {
                    subtractUnread(key, message.id)
                    dropWaiting(key, message.id)
                }
                if (!event.historical) message.expiresAt?.takeIf { it > message.time }?.let {
                    setTimer(key, ((it - message.time) / 1000).toInt(), message.time)
                }
                if (insertMessage(if (unread) message.copy(readState = 1) else message) != -1L) {
                    if (!message.system) bump(key, message.time, if (unread) 1 else 0)
                    if (unread && message.noteCode != NOTE_WAITING) alerts.add(MessageRef(key, message.id))
                    if (message.media?.ticket != null && (!event.historical || message.time > now - RECENT_MEDIA_MS))
                        downloads?.add(MessageRef(key, message.id))
                } else {
                    message.media?.let { restoreMedia(key, message.id, message.author, it, message.text, it.previousLabel) }
                }
            }
            is ChatEvent.Revoked -> {
                val key = thread(event.chatId, event.alias)
                revoke(key, event, marker = true)
                event.alias?.let { revoke(if (key == it) event.chatId else it, event, marker = false) }
            }
            is ChatEvent.StatusPosted -> if (event.status.expiresAt > now) insertStatus(event.status)
            is ChatEvent.StatusSeen -> statusSeenBy(event)
            is ChatEvent.Link -> setLink(thread(event.chat, event.alias), event.id, event.card)
            is ChatEvent.Vote -> {
                val key = thread(event.chat, event.alias)
                message(key, event.id)?.let {
                    castVote(key, event.id, PollVote(event.voter, event.at, it.pollPositions(event.options)))
                }
            }
            is ChatEvent.StatusRevoked -> if (clearStatus(event.id) == 0) {
                insertStatus(Status(event.id, "", "", 0, event.time, event.time + STATUS_LIFETIME, revoked = true))
            }
            is ChatEvent.CommunityMeta -> {
                val safeParent = if (event.isParent || event.parentGroupId == event.chatId) "" else event.parentGroupId
                insertChat(Chat(
                    id = event.chatId,
                    title = event.title.ifBlank { event.chatId },
                    groupChat = true,
                    updated = event.updated,
                    metadataOnly = !event.isParent,
                    isCommunityParent = event.isParent,
                    parentGroupId = safeParent,
                    isDefaultSubgroup = event.isDefaultSubgroup,
                    description = event.description,
                    memberCount = event.memberCount,
                ))
                updateCommunityMeta(
                    id = event.chatId,
                    title = event.title,
                    isParent = event.isParent,
                    parentGroupId = safeParent,
                    isDefaultSubgroup = event.isDefaultSubgroup,
                    description = event.description,
                    memberCount = event.memberCount,
                    updated = event.updated,
                )
            }
            is ChatEvent.ContactSync -> {
                // Only merge a phone row with a @lid-keyed row, never absorb a different phone row
                // that merely held a stale alias (clearStaleAlias detaches that safely instead).
                val matches = when {
                    event.alias != null -> listOfNotNull(findContact(event.jid), findContact(event.alias)).distinctBy { it.id }
                    event.jid.endsWith("@s.whatsapp.net") -> listOfNotNull(findContact(event.jid))
                    else -> findContacts(event.jid)
                }
                val merged = mergeContactSync(matches, event)
                val unchanged = matches.size == 1 && matches[0] == merged
                if (!unchanged) {
                    for (old in matches) {
                        if (old.id != merged.id) deleteContact(old.id)
                    }
                    if (merged.alias.isNotEmpty() && matches.none { it.id == merged.id && it.alias == merged.alias }) {
                        clearStaleAlias(merged.alias, merged.id)
                    }
                    upsertContact(merged)
                }
            }
        }
        return alerts
    }

    @Query("SELECT chatId, id FROM Message WHERE expiresAt <= :now")
    protected abstract suspend fun expired(now: Long): List<MessageRef>

    @Query("DELETE FROM Message WHERE expiresAt <= :now")
    protected abstract suspend fun deleteExpired(now: Long)

    @Query("SELECT id FROM Status WHERE expiresAt <= :now AND media IS NOT NULL")
    protected abstract suspend fun expiredStatusFiles(now: Long): List<String>

    @Query("DELETE FROM Status WHERE expiresAt <= :now")
    protected abstract suspend fun deleteExpiredStatuses(now: Long)

    @Transaction
    open suspend fun expire(now: Long): List<MessageRef> {
        val gone = expired(now)
        gone.forEach { subtractUnread(it.chatId, it.id) }
        deleteExpired(now)
        gone.forEach { forget(it.chatId, it.id) }
        val files = expiredStatusFiles(now).map { MessageRef(STATUS_CHAT, it) }
        deleteExpiredStatuses(now)
        return gone + files
    }

    @Query("SELECT EXISTS(SELECT 1 FROM Connection)")
    protected abstract suspend fun initialized(): Boolean

    @Transaction
    open suspend fun initialize(fixtures: List<Pair<Chat, List<Message>>>, statuses: List<Status> = emptyList()) {
        if (initialized()) return
        setConnection(Connection())
        for ((chat, messages) in fixtures) {
            insertChat(chat)
            messages.forEach { append(it) }
        }
        statuses.forEach { insertStatus(it) }
    }
}
