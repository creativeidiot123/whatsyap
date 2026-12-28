package com.ankit.whatsyap

import android.content.Context
import androidx.annotation.Keep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Keep
internal object WebNative {
    init { System.loadLibrary("whatsyap_web") }

    external fun open(slot: Int, root: String, callbacks: WebCallbacks): Long
    external fun start(slot: Int, handle: Long): Int
    external fun pairCode(slot: Int, handle: Long, phone: String): Int
    external fun cancelPairCode(slot: Int, handle: Long): Int
    external fun network(slot: Int, handle: Long, action: Int): Int
    external fun signal(slot: Int, handle: Long, chat: String, sender: String, ids: String, action: Int): Int
    external fun profile(slot: Int, handle: Long, jid: String, kind: Int, commonGroup: String): ProfileReply?
    external fun selfProfile(slot: Int, handle: Long, existingPhoto: String): ProfileReply?
    external fun setting(slot: Int, handle: Long, key: String, value: String, photo: ByteArray): String?
    external fun alias(slot: Int, handle: Long, chat: String): String?
    external fun close(slot: Int, handle: Long, unlink: Boolean): Int
    external fun send(slot: Int, handle: Long, chat: String, id: String, text: String,
        quote: String, author: String, body: String, mentions: String, link: String,
        timer: Int, forwarded: Int, noted: Boolean): Int
    external fun ask(slot: Int, handle: Long, request: String): String?
    external fun edit(slot: Int, handle: Long, chat: String, id: String, text: String): Int
    external fun fetch(slot: Int, handle: Long, ticket: ByteArray, path: String, chat: String,
        id: String, sender: String, mine: Boolean, gate: MediaClaim): Int
    external fun sendMedia(slot: Int, handle: Long, chat: String, id: String, path: String,
        kind: Int, mime: String, name: String, caption: String, seconds: Int, width: Int, height: Int,
        preview: ByteArray, quote: String, author: String, body: String,
        timer: Int, forwarded: Int, options: String, claim: MediaClaim): Int
    external fun retire(slot: Int, root: String): Int
}

// The slot's store was logged out or taken over. It never connects again; only retiring frees the slot.
internal class SlotBlocked : Exception()

internal enum class PairCodeIssue { Failed, Throttled, Unavailable, Expired, Interrupted }

internal sealed interface WebState {
    /** Linked, and not told to stay away. A new network may start the next attempt right now. */
    val canReconnect get() = this == Online || this == Offline || this == Restored
    object Fresh : WebState
    object Waiting : WebState
    object PairFailed : WebState
    object Restored : WebState
    // Keep pairing material out of generated toString(), logs and saved state.
    class Pairing(
        val code: String,
        val expiresAt: Long,
        val pairCode: String? = null,
        val pairCodeExpiresAt: Long = 0L,
        val pairCodeIssue: PairCodeIssue? = null,
        val qrExhausted: Boolean = false,
    ) : WebState
    object Online : WebState
    object Offline : WebState
    class Restricted(val until: Long) : WebState
    class Cooling(val until: Long, val paired: Boolean) : WebState
    class Exited(val until: Long) : WebState
    object Outdated : WebState
    object StorageFailure : WebState
    object Closed : WebState
}

// Indexed by the engine's state code.
private val LINK_EVENTS = listOf("new", "restored", "QR ready", "online", "disconnected", "paused",
    "storage failure", "paired", "pairing failed", "exited", "outdated", "pair code ready",
    "pair code error", "pair code expired", "QR codes used up", "pair code cleared")

// Each generation has a fresh callback object. Native delivery runs on a blocking worker.
// The worker reports success to the SDK only after the Room transaction returns.
@Keep
internal class WebCallbacks(store: ChatStore? = null) {
    @Volatile private var target = store
    @Volatile var owner: String? = null
        private set

    private var alerts: MessageAlerts? = null
    @Volatile var downloads: ((MessageRef) -> Unit)? = null
    fun attach(store: ChatStore, notifications: MessageAlerts? = null) {
        alerts = notifications
        check(target == null)
        target = store
    }

    val activity = kotlinx.coroutines.flow.MutableSharedFlow<PeerPresence>(extraBufferCapacity = 64)
    private val current = MutableStateFlow<WebState>(WebState.Offline)
    val state = current.asStateFlow()
    private val noNewChats = MutableStateFlow(0L)
    /** Until when WhatsApp lets this account write to nobody new, 0 when it isn't restricted. */
    val newChatsUntil = noNewChats.asStateFlow()
    private val commits = Mutex()
    private var pairCodeInterrupted = false

    @Synchronized
    fun update(code: Int, deadline: Long, payload: String) {
        val previous = current.value
        if (previous == WebState.Closed || previous == WebState.StorageFailure ||
            previous is WebState.Restricted || previous == WebState.PairFailed ||
            previous == WebState.Outdated || previous is WebState.Exited) return
        // The engine usually asks for it again, so it may still arrive. If it doesn't, nothing else shows that it is missing.
        if (code == 27) {
            android.util.Log.w("WhatsYap", if (deadline == 1L) "A status came without its content" else "A status could not be opened yet")
            return
        }
        if (code in 20..25) {
            val event = when (code) {
                20 -> PeerActivity.Offline
                21, 25 -> PeerActivity.Online
                22 -> PeerActivity.Typing
                23 -> PeerActivity.Recording
                else -> PeerActivity.Idle
            }
            // 25 carries how many members of a group are online where the others carry a time.
            val count = if (code == 25) deadline.coerceIn(0, Int.MAX_VALUE.toLong()).toInt() else 0
            if (previous == WebState.Online) activity.tryEmit(PeerPresence(payload.substringBefore('\n'), event,
                if (code == 25) 0 else deadline.coerceAtLeast(0), payload.substringAfter('\n', ""), count))
            return
        }
        if (code == 26) {
            if (noNewChats.value != deadline) android.util.Log.i("WhatsYap", if (deadline > 0) "New chats restricted" else "New chats allowed")
            noNewChats.value = deadline
            return
        }
        // Never log the payload: it can hold a QR code, a pairing code or an identity.
        val reason = if (code == 12) " (reason $deadline)" else ""
        android.util.Log.i("WhatsYap", "Link event: ${LINK_EVENTS.getOrNull(code) ?: "unknown $code"}$reason")
        val unpaired = previous == WebState.Fresh || previous == WebState.Waiting ||
            previous is WebState.Pairing || (previous is WebState.Cooling && !previous.paired)
        if (code == 0 || code == 1) {
            owner = payload.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
        }
        val prevPairing = previous as? WebState.Pairing
        if (code == 4 && unpaired && prevPairing?.pairCode != null) {
            pairCodeInterrupted = true
        } else if (code in intArrayOf(0, 1, 3, 7, 11, 12, 13, 15)) {
            pairCodeInterrupted = false
        }
        current.value = when (code) {
            0 -> WebState.Fresh
            1 -> WebState.Restored
            2 -> if (unpaired) {
                val issue = if (pairCodeInterrupted) {
                    pairCodeInterrupted = false
                    PairCodeIssue.Interrupted
                } else prevPairing?.pairCodeIssue
                WebState.Pairing(
                    code = payload,
                    expiresAt = deadline,
                    pairCode = prevPairing?.pairCode,
                    pairCodeExpiresAt = prevPairing?.pairCodeExpiresAt ?: 0L,
                    pairCodeIssue = issue,
                    qrExhausted = false,
                )
            } else WebState.PairFailed
            3 -> WebState.Online
            4 -> if (unpaired) WebState.Waiting else WebState.Offline
            5 -> if (deadline in 1 until Long.MAX_VALUE) WebState.Cooling(deadline, !unpaired)
                else WebState.Restricted(deadline)
            7 -> WebState.Restored
            8 -> WebState.PairFailed
            9 -> WebState.Exited(deadline)
            10 -> WebState.Outdated
            11 -> if (unpaired) WebState.Pairing(
                code = prevPairing?.code.orEmpty(),
                expiresAt = prevPairing?.expiresAt ?: 0L,
                pairCode = payload,
                pairCodeExpiresAt = deadline,
                pairCodeIssue = null,
                qrExhausted = prevPairing?.qrExhausted == true,
            ) else previous
            12 -> if (unpaired) {
                val issue = when (deadline) {
                    1L -> PairCodeIssue.Throttled
                    2L -> PairCodeIssue.Unavailable
                    else -> PairCodeIssue.Failed
                }
                WebState.Pairing(
                    code = prevPairing?.code.orEmpty(),
                    expiresAt = prevPairing?.expiresAt ?: 0L,
                    pairCode = null,
                    pairCodeExpiresAt = 0L,
                    pairCodeIssue = issue,
                    qrExhausted = prevPairing?.qrExhausted == true,
                )
            } else previous
            13 -> if (unpaired) WebState.Pairing(
                code = prevPairing?.code.orEmpty(),
                expiresAt = prevPairing?.expiresAt ?: 0L,
                pairCode = null,
                pairCodeExpiresAt = 0L,
                pairCodeIssue = PairCodeIssue.Expired,
                qrExhausted = prevPairing?.qrExhausted == true,
            ) else previous
            14 -> if (unpaired) WebState.Pairing(
                code = "",
                expiresAt = 0L,
                pairCode = prevPairing?.pairCode,
                pairCodeExpiresAt = prevPairing?.pairCodeExpiresAt ?: 0L,
                pairCodeIssue = prevPairing?.pairCodeIssue,
                qrExhausted = true,
            ) else previous
            15 -> if (unpaired && prevPairing != null) WebState.Pairing(
                code = prevPairing.code,
                expiresAt = prevPairing.expiresAt,
                pairCode = null,
                pairCodeExpiresAt = 0L,
                pairCodeIssue = null,
                qrExhausted = prevPairing.qrExhausted,
            ) else previous
            else -> WebState.StorageFailure
        }
    }

    fun commit(bytes: ByteArray): Boolean = runBlocking {
        commits.withLock {
            if (state.value == WebState.Closed || state.value == WebState.StorageFailure) return@withLock false
            val events = decodeBatch(bytes)
            if (events == null) {
                android.util.Log.e("WhatsYap", "Refused an unreadable batch of ${bytes.size} bytes")
                return@withLock false
            }
            val store = target ?: return@withLock false
            val queue = downloads
            val media = if (queue != null) mutableListOf<MessageRef>() else null
            val fresh = storeWithRetry { media?.clear(); store.receive(events, SystemClock.now(), media) }
            if (fresh == null) {
                update(6, 0, "")
                return@withLock false
            }
            for (event in events) if (event is ChatEvent.Progress && event.level == Delivery.Failed)
                android.util.Log.w("WhatsYap", "WhatsApp refused a message: ${event.refusal}")
            // Optional work cannot reverse a durable Room commit.
            if (queue != null) optionalWork("media queue") { media?.forEach(queue) }
            optionalWork("notifications") { alerts?.enqueue(fresh, events) }
            true
        }
    }

    // A busy or briefly full disk recovers by itself. The transaction rolled back, so trying again
    // is safe, and the SDK keeps the messages until this returns.
    private suspend fun <T> storeWithRetry(write: suspend () -> T): T? {
        for (wait in longArrayOf(100, 500, 0)) {
            try {
                return write()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: RuntimeException) {
                // The class only. A database message can quote its data.
                android.util.Log.w("WhatsYap", "Could not store a batch: ${error.javaClass.simpleName}")
                if (wait > 0) delay(wait)
            }
        }
        return null
    }

    private val tries = HashMap<MessageRef, Int>()

    /**
     * Fetches what arrives, and in between what [backlog] says is still missing, newest first. A file that fails
     * twice waits for the next start of the app, or for a tap. A lost connection or a full cache isn't its fault.
     */
    suspend fun cacheWhileOnline(backlog: suspend () -> List<MessageRef> = { emptyList() }, fetch: suspend (MessageRef) -> Unit) {
        // Only one automatic transfer can run globally. Queue references, never waiting jobs.
        val queue = Channel<MessageRef>(16)
        var behind = true
        var full = false
        var missing = ArrayDeque<MessageRef>()
        downloads = { if (queue.trySend(it).isFailure) behind = true }
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                var ref = queue.tryReceive().getOrNull()
                if (ref == null && missing.isEmpty() && behind) {
                    behind = false
                    missing = ArrayDeque(backlog())
                }
                if (ref == null) ref = missing.removeFirstOrNull() ?: queue.receive().also {
                    // There may be room again for what didn't fit earlier.
                    behind = behind || full
                    full = false
                }
                val tried = tries[ref] ?: 0
                if (tried >= 2) continue
                try {
                    fetch(ref)
                } catch (_: CacheFull) {
                    full = true
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    tries[ref] = 2 // Somebody stopped just this file.
                } catch (_: Exception) {
                    if (state.value == WebState.Online) tries[ref] = tried + 1
                }
            }
        } finally {
            downloads = null
            queue.cancel()
        }
    }

    suspend fun retire() = commits.withLock {
        synchronized(this) { current.value = WebState.Closed }
        alerts = null
        target = null
    }
}

// Native calls back on its IO thread after the retryable upload, before sending.
@Keep
internal class MediaClaim(private val job: kotlinx.coroutines.Job, private val onProgress: (Long) -> Unit = {},
    private val open: () -> Boolean = { true }, private val action: suspend () -> Boolean = { false }) {
    fun active(): Boolean = job.isActive && open()
    fun progress(bytes: Long): Boolean {
        if (!active()) return false
        onProgress(bytes)
        return true
    }
    fun claim(): Boolean = active() && runBlocking { action() }
}

// The numbers engine/src/jni_api.rs matches on. Listed, so reordering the enum can't change them.
internal val ChatAction.code: Int get() = when (this) {
    ChatAction.Read -> 0
    ChatAction.Typing -> 1
    ChatAction.Paused -> 2
    ChatAction.Pin -> 3
    ChatAction.Unpin -> 4
    ChatAction.Subscribe -> 5
    ChatAction.Played -> 6
    ChatAction.Recording -> 7
    ChatAction.Archive -> 8
    ChatAction.Unarchive -> 9
    ChatAction.Mute -> 10
    ChatAction.Unmute -> 11
    ChatAction.MarkChatRead -> 12
    ChatAction.MarkChatUnread -> 13
    ChatAction.ClearChat -> 14
    ChatAction.DeleteChat -> 15
    ChatAction.MuteStatus -> 16
    ChatAction.UnmuteStatus -> 17
    ChatAction.DeleteMineForMe -> 18
    ChatAction.DeleteIncomingForMe -> 19
    ChatAction.RevokeMessage -> 20
    ChatAction.StarMine -> 21
    ChatAction.StarIncoming -> 22
    ChatAction.UnstarMine -> 23
    ChatAction.UnstarIncoming -> 24
    ChatAction.PinMessage -> 25
    ChatAction.UnpinMessage -> 26
    ChatAction.ReactMessage -> 27
    ChatAction.LeaveGroup -> 28
    ChatAction.SetTimer -> 29
    ChatAction.Unsubscribe -> 30
    ChatAction.RevokeMemberMessage -> 31
}

internal enum class Submission { Rejected, Submitted, Unknown }
internal enum class Shutdown { Closed, LocalOnly, Failed }

internal interface WebConnection : ChatSignals, SettingsSession {
    val accountId: String
    val peerProfiles: PeerProfiles? get() = null
    val exits: GroupExits? get() = null
    val followed: FollowedChats? get() = null
    override fun readOnly(chatId: String) = exits?.readOnly(chatId) == true
    override suspend fun joined(chatId: String) { withContext(Dispatchers.IO) { exits?.rejoined(chatId) } }
    suspend fun leaveGroup(jid: String) = Unit
    val store: ChatStore
    val state: kotlinx.coroutines.flow.StateFlow<WebState>
    val newChatsUntil: kotlinx.coroutines.flow.StateFlow<Long> get() = NO_LIMIT
    suspend fun start(): Boolean
    suspend fun pairCode(phone: String): Boolean = false
    suspend fun cancelPairCode(): Boolean = false
    suspend fun network(action: Int): Boolean
    suspend fun alias(chat: String): String?
    suspend fun submit(key: ThreadKey, id: String): Submission
    suspend fun post(status: Status): Submission = Submission.Rejected
    suspend fun cacheIncoming(writer: AccountWriter) = Unit
    suspend fun unlink(): Shutdown
}

internal class WebSession private constructor(
    private val slot: Int,
    override val accountId: String,
    private val handle: Long,
    override val store: ChatStore,
    private val callbacks: WebCallbacks,
    private val files: MediaFiles,
    override val exits: GroupExits,
) : WebConnection {
    override val state = callbacks.state
    override val newChatsUntil = callbacks.newChatsUntil
    override val activity = callbacks.activity
    private val present = MutableStateFlow(false)
    override val announced = combine(present, callbacks.state) { here, link -> here && link == WebState.Online }
    override val followed = FollowedChats { chat, action -> push(chat, action, "", "") }
    private val commands = Mutex()
    private var shutdown: Shutdown? = null

    override suspend fun start() = withContext(Dispatchers.IO) {
        commands.withLock { shutdown == null && WebNative.start(slot, handle) == 1 }
    }

    override suspend fun pairCode(phone: String) = withContext(Dispatchers.IO) {
        commands.withLock { shutdown == null && WebNative.pairCode(slot, handle, phone) == 1 }
    }

    override suspend fun cancelPairCode() = withContext(Dispatchers.IO) {
        commands.withLock { shutdown == null && WebNative.cancelPairCode(slot, handle) == 1 }
    }

    override suspend fun network(action: Int) = withContext(Dispatchers.IO) {
        val allowed = if (action == 2) state.value.canReconnect else state.value == WebState.Online
        // Ours to say again after every new connection, so an earlier announcement no longer counts.
        if (action == 1) present.value = false
        val done = allowed && WebNative.network(slot, handle, action) == 1
        if (done && action != 2) present.value = action == 1
        done
    }

    override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = withContext(Dispatchers.IO) {
        if (readOnly(chat) && action in setOf(ChatAction.Typing, ChatAction.Recording, ChatAction.Paused, ChatAction.Subscribe,
                ChatAction.ReactMessage, ChatAction.PinMessage, ChatAction.UnpinMessage, ChatAction.RevokeMessage,
                ChatAction.RevokeMemberMessage, ChatAction.SetTimer)) {
            return@withContext false
        }
        if (action == ChatAction.Subscribe) followed.follow(chat) else push(chat, action, sender, ids)
    }

    private suspend fun push(chat: String, action: ChatAction, sender: String, ids: String) = withContext(Dispatchers.IO) {
        state.value == WebState.Online && WebNative.signal(slot, handle, chat, sender, ids, action.code) == 1
    }

    override suspend fun edit(chat: String, id: String, text: String) = withContext(Dispatchers.IO) {
        !readOnly(chat) && state.value == WebState.Online && WebNative.edit(slot, handle, chat, id, text) == 1
    }

    override suspend fun cacheIncoming(writer: AccountWriter) = callbacks.cacheWhileOnline({ files.wanted(writer.store) }) { ref ->
        files.obtain(writer, ref.chatId, ref.id, auto = true)
    }

    override suspend fun fetch(message: Message, ticket: ByteArray, path: String, progress: (Long) -> Unit) = withContext(Dispatchers.IO) {
        val gate = MediaClaim(currentCoroutineContext().job, progress) {
            // Validate again before asking the primary device to renew an expired link.
            val current = store.holder(message.chatId, message.id)
            state.value == WebState.Online && current != null && !current.revoked &&
                current.media == message.media && (current.expiresAt ?: Long.MAX_VALUE) > SystemClock.now()
        }
        state.value == WebState.Online && WebNative.fetch(slot, handle, ticket, path,
            message.chatId, message.id, message.author, message.mine, gate) == 1
    }

    override suspend fun leaveGroup(jid: String) = withContext(Dispatchers.IO) {
        exits.leave(jid) {
            commands.withLock {
                if (shutdown != null || state.value != WebState.Online) return@withLock false
                val acknowledged = WebNative.signal(slot, handle, jid, "", "", ChatAction.LeaveGroup.code) == 1
                if (acknowledged) peerProfiles.forgetGroup(jid)
                acknowledged
            }
        }
    }

    // Only a number that belongs to someone in the group is a mention. Anything else stays text.
    private suspend fun mentioned(message: Message): List<String> {
        if (!message.chatId.endsWith("@g.us") || message.note.isNotEmpty()) return emptyList()
        val everyone = if (message.forwarded == 0 && EVERYONE.containsMatchIn(message.text)) listOf("everyone") else emptyList()
        val numbers = MENTION.findAll(message.text).map { it.groupValues[1] }.distinct().take(50).toList()
        if (numbers.isEmpty()) return everyone
        return everyone + mentionedMembers(numbers, peerProfiles.details(message.chatId)?.members.orEmpty())
    }

    override val peerProfiles = PeerProfiles(exits = exits, link = callbacks.state,
        faces = SavedFaces.of(files.cacheDir, accountId), learn = { people ->
            // In small steps, so messages can be stored in between. An account that is being removed must stay empty.
            people.chunked(100).all { some ->
                (state.value == WebState.Online).also { if (it) store.receive(some, SystemClock.now()) }
            }
        }) { jid, kind, commonGroup ->
        if (state.value != WebState.Online) null else try {
            WebNative.profile(slot, handle, jid, kind, commonGroup)
        } catch (_: UnsatisfiedLinkError) {
            null
        }
    }

    override suspend fun selfProfile(existingPhoto: String) = withContext(Dispatchers.IO) {
        if (state.value != WebState.Online) return@withContext null
        try {
            WebNative.selfProfile(slot, handle, existingPhoto)
        } catch (_: UnsatisfiedLinkError) {
            null
        }
    }

    // Independent reads do not queue writes. AccountSettings admits one save per account.
    override suspend fun setting(key: String, value: String, photo: ByteArray) = withContext(Dispatchers.IO) {
        if (state.value != WebState.Online) return@withContext null
        try {
            WebNative.setting(slot, handle, key, value, photo)
        } catch (_: UnsatisfiedLinkError) {
            // An older packaged engine may lack this entry point.
            null
        }
    }

    override suspend fun ask(request: org.json.JSONObject) = withContext(Dispatchers.IO) {
        if (state.value != WebState.Online || !admit()) return@withContext null
        try {
            WebNative.ask(slot, handle, request.toString())?.let { org.json.JSONTokener(it).nextValue() }
        } catch (_: UnsatisfiedLinkError) {
            null
        } catch (_: org.json.JSONException) {
            null
        } finally { inFlight.update { it - 1 } }
    }

    // Posting has its own steps, but the claim before the send and the three outcomes are the same.
    override suspend fun post(status: Status): Submission = withContext(Dispatchers.IO) {
        if (state.value != WebState.Online || !admit()) return@withContext Submission.Rejected
        try { postStatus(status) } finally { inFlight.update { it - 1 } }
    }

    private suspend fun postStatus(status: Status): Submission {
        val audience = store.statusAudience()
        val claim: suspend () -> Boolean = {
            state.value == WebState.Online && store.moveStatus(status.id, Delivery.Pending, Delivery.Unconfirmed) == 1
        }
        val media = status.media
        val result = if (media == null) {
            if (!claim()) return Submission.Rejected
            val request = ask("post_status", "id" to status.id, "text" to status.text,
                "background" to (status.background.toLong() and 0xffffffffL), "font" to status.font, "contacts" to audience)
            when (WebNative.ask(slot, handle, request.toString())) {
                "true" -> 1
                "\"refused\"" -> 0 // Nobody may see it, or the phone uses a list this app can't read.
                else -> 2
            }
        } else {
            val file = files.file(status.asMessage())
            if (media.ticket != null || file.length() != media.size) return Submission.Rejected
            WebNative.sendMedia(slot, handle, STATUS_CHAT, status.id, file.path, media.kind.code, media.mime,
                media.name, media.caption, media.seconds, media.width, media.height, media.previewBytes(),
                "", "", "", 0, 0, org.json.JSONObject(media.extra.options(file).ifEmpty { "{}" }).put("audience", org.json.JSONArray(audience)).toString(),
                MediaClaim(currentCoroutineContext().job, open = { !closing }, action = claim))
        }
        return when (result) {
            1 -> Submission.Submitted
            0 -> Submission.Rejected
            else -> Submission.Unknown
        }
    }

    override suspend fun alias(chat: String) = withContext(Dispatchers.IO) {
        WebNative.alias(slot, handle, chat)?.takeIf { validPair(chat, it) }
    }

    // Sends run side by side with commands. Closing waits for them, so none outlives its handle.
    private val inFlight = MutableStateFlow(0)
    @Volatile private var closing = false

    private suspend fun admit() = commands.withLock {
        (shutdown == null && !closing).also { if (it) inFlight.update { n -> n + 1 } }
    }

    // The preview's simulator treats any return as sent. Never connect this API to that queue.
    override suspend fun submit(key: ThreadKey, id: String) = withContext(Dispatchers.IO) {
        if (key.accountId != accountId || !admit()) return@withContext Submission.Rejected
        try { deliver(key, id) } finally { inFlight.update { it - 1 } }
    }

    private suspend fun deliver(key: ThreadKey, id: String): Submission {
        if (readOnly(key.chatId) || state.value != WebState.Online) return Submission.Rejected
        val message = store.message(key.chatId, id) ?: return Submission.Rejected
        val media = message.media
        val original = message.quoteId?.let { quoteId ->
            val found = if (quoteId.startsWith(STATUS_QUOTE)) store.holder(STATUS_CHAT, quoteId.removePrefix(STATUS_QUOTE))?.copy(id = quoteId)
                else store.message(key.chatId, quoteId)
            found?.takeIf { it.canQuoteLive() } ?: return Submission.Rejected
        }
        val author = original?.takeUnless { it.mine }?.author.orEmpty()
        val timer = store.find(key.chatId)?.timer ?: 0
        val result = if (media != null) {
            val file = files.file(message)
            if (message.delivery != Delivery.Pending || message.revoked || message.expiresAt != null ||
                media.ticket != null || media.size !in 1..MEDIA_LIMIT || file.length() != media.size)
                return Submission.Rejected
            val job = currentCoroutineContext().job
            WebNative.sendMedia(slot, handle, key.chatId, id, file.path, media.kind.code,
                media.mime, media.name, media.caption, media.seconds, media.width, media.height,
                media.previewBytes(), original?.id.orEmpty(), author, original?.text.orEmpty(),
                timer, message.forwarded, media.extra.options(file), MediaClaim(job, open = { !closing }) {
                    state.value == WebState.Online && store.claimWebMessage(key.chatId, id, timer) != null
                })
        } else if (store.claimWebMessage(key.chatId, id, timer) == null) {
            return Submission.Rejected
        } else {
            WebNative.send(slot, handle, key.chatId, message.id, message.text, original?.id.orEmpty(), author,
                original?.text.orEmpty(), mentioned(message).joinToString("\n"), message.link, timer, message.forwarded, message.note.isNotEmpty())
        }
        return when (result) {
            1 -> Submission.Submitted
            0 -> {
                // Only zero guarantees the SDK send never started.
                store.resolveWebMessage(key.chatId, message.id, message.text, Delivery.Pending)
                Submission.Rejected
            }
            else -> Submission.Unknown
        }
    }

    override suspend fun unlink() = close(unlink = true)

    private suspend fun close(unlink: Boolean): Shutdown = withContext(NonCancellable + Dispatchers.IO) {
        commands.withLock {
            shutdown?.let { return@withLock it }
            closing = true // Uploads notice within a second. A text send already has a deadline.
            inFlight.first { it == 0 }
            if (unlink) callbacks.retire()
            val result = WebNative.close(slot, handle, unlink)
            callbacks.retire()
            if (unlink) {
                SavedFaces.remove(files.cacheDir, accountId)
                SavedGroups.remove(files.cacheDir, accountId)
                MediaPictures.clear()
            }
            when (result) {
                1 -> Shutdown.Closed
                2 -> Shutdown.LocalOnly
                else -> Shutdown.Failed
            }.also { shutdown = it }
        }
    }

    companion object {
        // Opening restores local state only. Starting the Web socket is a separate decision.
        suspend fun <T> use(context: Context, slot: Int, action: suspend (WebSession) -> T): T =
            withContext(Dispatchers.IO) {
                require(slot in 0..3)
                val app = context.applicationContext
                // Open does not start the socket. Resolve ownership before exposing a DAO
                // or accepting callbacks. Leave old slot-only files intact for recovery.
                val callbacks = WebCallbacks()
                val handle = WebNative.open(slot, app.noBackupFilesDir.absolutePath, callbacks)
                if (handle == -1L) throw SlotBlocked()
                check(handle > 0)
                var session: WebSession? = null
                var database: AccountDatabase? = null
                try {
                    val owner = checkNotNull(callbacks.owner)
                    val accountId = "web-$slot-$owner"
                    val db = AccountDatabase.open(app, Account(accountId, ""))
                    database = db
                    val store = db.store()
                    check(callbacks.state.value == WebState.Restored || !store.hasAccountData())
                    val exits = GroupExits(java.io.File(app.noBackupFilesDir, "web-$slot/left-$owner"))
                    val alerts = MessageAlerts(app, accountId, slot) { exits.readOnly(it) }
                    callbacks.attach(store, alerts)
                    val files = MediaFiles(app, accountId)
                    val active = WebSession(slot, accountId, handle, store, callbacks, files, exits)
                    session = active
                    store.expire(SystemClock.now())
                    optionalWork("chat merge") { db.threads().mergeDuplicates(files) }
                    optionalWork("media cleanup") { files.prune(store, startup = true) }
                    coroutineScope {
                        launch { alerts.consume(store) }
                        val expiry = launch {
                            store.watchExpiry(SystemClock) {
                                files.expire(store, SystemClock.now())
                            }
                        }
                        try { action(active) } finally {
                            alerts.close()
                            expiry.cancel()
                        }
                    }
                } finally {
                    try {
                        val active = session
                        if (active == null) {
                            withContext(NonCancellable) {
                                callbacks.retire()
                                check(WebNative.close(slot, handle, false) == 1)
                            }
                        } else check(active.close(unlink = false) != Shutdown.Failed)
                    } finally {
                        database?.close()
                    }
                }
            }
    }
}
