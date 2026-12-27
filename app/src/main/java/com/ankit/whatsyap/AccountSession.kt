package com.ankit.whatsyap

import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

fun interface Clock {
    fun now(): Long
}

object SystemClock : Clock {
    override fun now() = System.currentTimeMillis()
}

enum class ChatAction {
    Recording, Played, Read, Typing, Paused, Pin, Unpin, Subscribe,
    Archive, Unarchive, Mute, Unmute, MarkChatRead, MarkChatUnread,
    ClearChat, DeleteChat, MuteStatus, UnmuteStatus,
    DeleteMineForMe, DeleteIncomingForMe, RevokeMessage, RevokeMemberMessage,
    StarMine, StarIncoming, UnstarMine, UnstarIncoming,
    PinMessage, UnpinMessage, ReactMessage,
    // 28 is taken by leaving a group, which has its own guarded path.
    LeaveGroup, SetTimer, Unsubscribe,
}

// "at" is when the contact was last online, 0 when they don't share it.
// "sender" is only known in groups, and so is "count", the number of members who are online.
data class PeerPresence(val chat: String, val activity: PeerActivity, val at: Long = 0, val sender: String = "", val count: Int = 0)
enum class PeerActivity { Offline, Online, Typing, Recording, Idle }

interface ChatSignals {
    fun readOnly(chatId: String): Boolean = false
    /** WhatsApp confirmed that we joined, so an earlier exit from this group no longer counts. */
    suspend fun joined(chatId: String) {}
    suspend fun fetch(message: Message, ticket: ByteArray, path: String, progress: (Long) -> Unit): Boolean = false
    val activity: Flow<PeerPresence> get() = emptyFlow()
    /** Whether WhatsApp knows that we are here. It says nothing about others before that. */
    val announced: Flow<Boolean> get() = flowOf(true)
    suspend fun signal(chat: String, action: ChatAction, sender: String = "", ids: String = ""): Boolean
    suspend fun edit(chat: String, id: String, text: String): Boolean = false
    /** A request that needs an answer. Null means it failed, or that nobody knows. */
    suspend fun ask(request: org.json.JSONObject): Any? = null
}

open class AccountWriter(
    val account: Account,
    val store: ChatStore,
    internal val clock: Clock,
    val signals: ChatSignals? = null,
    internal val downloadScope: kotlinx.coroutines.CoroutineScope? = null,
    private val alias: suspend (String) -> String? = { null },
) {
    private val writes = Mutex()

    // Keep foreground commands in order within this account. Never hold the lock during delivery.
    suspend fun write(action: suspend ChatStore.() -> Unit) = writes.withLock { store.action() }

    // Check after waiting for earlier writes. The chat can become read-only while a file is staged.
    internal suspend fun writeOutgoing(chatId: String, action: suspend ChatStore.() -> Unit) = write {
        check(signals?.readOnly(chatId) != true)
        action()
    }

    suspend fun phoneAlias(chatId: String): String? = alias(chatId)

    suspend fun openDirect(number: String): ThreadKey {
        require(account.live)
        val phone = requireNotNull(internationalNumber(number))
        val chat = Chat(phone.drop(1) + "@s.whatsapp.net", phone)
        val other = alias(chat.id)
        return ThreadKey(account.id, writes.withLock { store.openDirect(chat, other) })
    }

    suspend fun openContact(jid: String, knownAlias: String? = null): ThreadKey {
        require(jid.isNotBlank())
        val fallback = formatPhoneFromJid(jid) ?: jid
        val other = knownAlias?.takeIf { it.isNotBlank() } ?: if (account.live) alias(jid) else null
        return ThreadKey(account.id, writes.withLock { store.openDirect(Chat(jid, fallback), other) })
    }

    /** [keepDraft] is for text that did not come from the chat's own text box. */
    suspend fun send(key: ThreadKey, text: String, reply: String?, forwarded: Int = 0, link: String = "", keepDraft: Boolean = false) {
        require(key.accountId == account.id)
        require(text.isNotBlank())
        val body = text.trim()
        if (account.live) require(body.encodeToByteArray().size <= 65536)
        writeOutgoing(key.chatId) {
            enqueueMessage(Message(key.chatId, UUID.randomUUID().toString(), clock.now(),
                body, "You", Delivery.Pending, forwarded = forwarded, link = link), reply, account.live, keepDraft)
        }
    }

    /** A place, contacts or a poll, in the format [noteWords] reads. */
    suspend fun sendNote(key: ThreadKey, note: String, reply: String? = null, forwarded: Int = 0) {
        require(key.accountId == account.id && note.substringBefore('\n') in SENDABLE_NOTES)
        writeOutgoing(key.chatId) {
            enqueueMessage(Message(key.chatId, UUID.randomUUID().toString(), clock.now(), noteBody(note),
                "You", Delivery.Pending, note = note, forwarded = forwarded), reply, account.live)
        }
    }
}

internal val SENDABLE_NOTES = setOf("location", "contact", POLL_MANY, POLL_ONE)

internal val Account.live get() = id.startsWith("web-")

private val international = Regex("""\+[1-9][0-9]{6,14}""")
internal fun internationalNumber(input: String) =
    input.trim().replace(" ", "").replace("-", "").takeIf(international::matches)

// Re-arm after each removal and when a batch changes the next deadline.
internal suspend fun ChatStore.watchExpiry(clock: Clock, onDue: suspend () -> Unit) {
    nextExpiry().distinctUntilChanged().collectLatest { at ->
        if (at == null) return@collectLatest
        delay((at - clock.now()).coerceAtLeast(0))
        onDue()
    }
}
