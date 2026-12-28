package com.ankit.whatsyap

import android.app.Application
import android.net.Uri
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal const val MAX_FORWARD_CHATS = 5
/** From here on WhatsApp calls a message "Forwarded many times". */
internal const val MANY_FORWARDS = 5
private const val OLDER_WAIT_MS = 40_000L
private const val OLDER_COOLDOWN_MS = 60_000L

/** How many chats one forward may reach, and how many of them may be groups. */
internal data class ForwardLimit(val chats: Int = MAX_FORWARD_CHATS, val groups: Int = chats) {
    fun allows(chosen: Int, chosenGroups: Int) = chosen <= chats && chosenGroups <= groups
}

/** WhatsApp's own limits. In a mixed selection the message that was forwarded most decides. */
internal fun forwardLimit(messages: List<Message>): ForwardLimit {
    val times = messages.maxOfOrNull { it.forwarded } ?: 0
    return when {
        times >= MANY_FORWARDS -> ForwardLimit(chats = 1)
        times > 0 -> ForwardLimit(groups = 1)
        else -> ForwardLimit()
    }
}

/** Text or files from another app, until the chat they are meant for has taken them. */
internal class SharedContent(val text: String, val files: List<Uri>)

/** What InboxModel offers beyond plain messages. It shares the model's scope and error line. */
internal class ChatExtras(
    private val app: Application,
    private val scope: CoroutineScope,
    private val writer: (String) -> AccountWriter?,
    private val report: (Account, Int) -> Unit,
) {
    private fun run(id: String, failure: Int, action: suspend AccountWriter.() -> Unit): Job? {
        val session = writer(id) ?: return null
        return scope.launch {
            try { session.action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { report(session.account, failure) }
        }
    }

    // ---- Undo

    /** WhatsApp unpins what is archived, so undoing that has to pin [pinned] again. */
    data class Moved(val keys: Set<ThreadKey>, val archived: Boolean, val pinned: Set<ThreadKey> = emptySet())
    private val moved = MutableStateFlow<Moved?>(null)
    val undo = moved.asStateFlow()
    fun forgetUndo() { moved.value = null }
    /** Chats of several accounts finish one after another but belong to one action. */
    fun moved(key: ThreadKey, archived: Boolean, wasPinned: Boolean = false) = moved.update {
        val same = it?.takeIf { last -> last.archived == archived } ?: Moved(emptySet(), archived)
        Moved(same.keys + key, archived, if (archived && wasPinned) same.pinned + key else same.pinned)
    }

    // ---- Polls

    private val votes = MutableStateFlow(emptySet<String>())
    val voting = votes.asStateFlow()

    fun vote(key: ThreadKey, message: Message, options: List<Int>) {
        if (message.id in votes.value) return // One vote at a time, or an older one could win.
        val names = message.poll()?.options ?: return
        val job = run(key.accountId, R.string.error_vote) {
            val at = clock.now()
            val request = ask("vote", "chat" to key.chatId, "id" to message.id,
                "creator" to if (message.mine) "" else message.author, "options" to options.mapNotNull(names::getOrNull))
            if (account.live) check(signals?.ask(request) == true)
            write { castVote(key.chatId, message.id, PollVote("You", at, options)) }
        } ?: return
        votes.update { it + message.id }
        job.invokeOnCompletion { votes.update { it - message.id } }
    }

    // ---- Older messages

    enum class Older { Asking, Quiet }
    private val asked = MutableStateFlow(emptyMap<ThreadKey, Older>())
    val older = asked.asStateFlow()
    private val askedAt = HashMap<ThreadKey, Long>()

    /** The phone answers with ordinary history, so success is an older row in the database. */
    fun loadOlder(key: ThreadKey, oldest: Message) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (asked.value[key] == Older.Asking) return
        // A quiet phone is not asked again right away.
        if (asked.value[key] == Older.Quiet && now - (askedAt[key] ?: 0) < OLDER_COOLDOWN_MS) return
        val session = writer(key.accountId) ?: return
        askedAt[key] = now
        asked.update { it + (key to Older.Asking) }
        scope.launch {
            var arrived = false
            try {
                val sent = session.signals?.ask(ask("older", "chat" to key.chatId, "id" to oldest.id,
                    "mine" to oldest.mine, "at" to oldest.time)) == true
                arrived = sent && withTimeoutOrNull(OLDER_WAIT_MS) {
                    session.store.countBefore(key.chatId, oldest.time).first { it > 0 }
                } != null
            } finally {
                asked.update { if (arrived) it - key else it + (key to Older.Quiet) }
            }
        }
    }

    /** Adds a sticker from a chat to the user's own, as a favourite. */
    fun keepSticker(key: ThreadKey, message: Message) = run(key.accountId, R.string.stickers_keep_error) {
        val files = MediaFiles(app, key.accountId)
        val file = files.request(this, message)
        val sound = try { files.sound(this, message) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        MediaCache.hold(file)
        try { Stickers.keep(app, file, sound, favourite = true) } finally { MediaCache.release(file) }
    }

    // ---- Places, contacts and polls

    fun sendNote(key: ThreadKey, note: String, reply: String?) =
        run(key.accountId, R.string.error_queue) { sendNote(key, note, reply) }

    // ---- From other apps

    private val incoming = MutableStateFlow<SharedContent?>(null)
    /** Still without a chat. It lives here so that turning the phone doesn't lose it. */
    val arrived = incoming.asStateFlow()
    fun arrive(content: SharedContent?) { incoming.value = content }

    private val waiting = MutableStateFlow<Pair<ThreadKey, SharedContent>?>(null)
    val shared = waiting.asStateFlow()
    /** One chat opens with everything filled in, so it can still be changed. */
    fun offer(key: ThreadKey, content: SharedContent) { waiting.value = key to content }
    fun taken() { waiting.value = null }

    fun shareTo(keys: List<ThreadKey>, content: SharedContent) {
        val chosen = keys.distinct().take(MAX_FORWARD_CHATS)
        if (content.files.isEmpty()) {
            if (content.text.isNotBlank()) for (key in chosen) run(key.accountId, R.string.error_queue) { send(key, content.text, reply = null, keepDraft = true) }
            return
        }
        for (key in chosen) run(key.accountId, R.string.media_queue_error) {
            val files = MediaFiles(app, account.id)
            val staged = mutableListOf<StagedAttachment>()
            try {
                for (uri in content.files.take(MAX_ATTACHMENTS_BATCH)) staged += files.stageAttachment(uri, null)
                staged.asAlbum().forEachIndexed { index, item ->
                    val spec = item.spec.copy(caption = if (index == 0) content.text.take(1024) else "")
                    writeOutgoing(key.chatId) { files.queue(this, key.chatId, item.file, spec) }
                }
            } finally { withContext(NonCancellable + Dispatchers.IO) { staged.forEach { it.file.delete() } } }
        }
    }
}

/** Only files another app really handed over. A file of our own would leak one account into another. */
internal fun android.content.Intent.sharedContent(own: String): SharedContent? {
    if (action != android.content.Intent.ACTION_SEND && action != android.content.Intent.ACTION_SEND_MULTIPLE) return null
    @Suppress("DEPRECATION")
    val files = try {
        if (action == android.content.Intent.ACTION_SEND) listOfNotNull(getParcelableExtra<Uri>(android.content.Intent.EXTRA_STREAM))
        else getParcelableArrayListExtra<Uri>(android.content.Intent.EXTRA_STREAM).orEmpty().filterNotNull()
    } catch (_: RuntimeException) { emptyList() } // A damaged parcel from another app.
    val safe = files.filter { it.scheme == "content" && it.authority?.substringAfter('@')?.startsWith(own) == false }.take(MAX_ATTACHMENTS_BATCH)
    val text = runCatching { getCharSequenceExtra(android.content.Intent.EXTRA_TEXT)?.toString() }.getOrNull().orEmpty().take(16_000)
    return if (safe.isEmpty() && text.isBlank()) null else SharedContent(text, safe)
}
