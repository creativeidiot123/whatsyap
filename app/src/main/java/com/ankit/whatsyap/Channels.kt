package com.ankit.whatsyap

import android.app.Application
import android.util.Base64
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

internal data class Channel(
    val account: String, val id: String, val name: String, val about: String, val followers: Long,
    val invite: String, val role: Role,
) {
    enum class Role { Admin, Follower, Guest }
    val key get() = ThreadKey(account, id)
}

internal data class ChannelPost(
    val id: String, val server: Long, val at: Long, val text: String, val note: String, val media: MediaSpec?,
    val views: Long, val reactions: List<Pair<String, Long>>, val mine: String = "",
) {
    /** The shape the file code works with. A post is never stored. */
    fun asMessage(channel: String) = Message(channel, id.ifEmpty { "post-$server" }, at, text, "", Delivery.Incoming, media = media)

    /** One person has one reaction, so a new one replaces the last. */
    fun reacted(emoji: String): ChannelPost {
        val counts = reactions.toMap(LinkedHashMap())
        if (mine.isNotEmpty()) counts[mine] = (counts[mine] ?: 1) - 1
        if (emoji.isNotEmpty()) counts[emoji] = (counts[emoji] ?: 0) + 1
        return copy(mine = emoji, reactions = counts.filterValues { it > 0 }.toList())
    }
}

internal fun channelOf(account: String, from: JSONObject): Channel? {
    val id = from.optString("id").takeIf { it.endsWith("@newsletter") } ?: return null
    return Channel(account, id, from.optString("name").ifBlank { id.substringBefore('@') }, from.optString("about"), from.optLong("followers"),
        from.optString("invite"), when (from.optString("role")) {
            "admin" -> Channel.Role.Admin
            "follower" -> Channel.Role.Follower
            else -> Channel.Role.Guest
        })
}

internal fun channelPost(from: JSONObject): ChannelPost {
    val media = from.optJSONObject("media")?.let {
        val mime = it.optString("mime")
        val kind = when {
            mime == "image/webp" -> MediaKind.Sticker
            mime.startsWith("image/") -> MediaKind.Photo
            mime.startsWith("video/") -> MediaKind.Video
            mime.startsWith("audio/") -> MediaKind.Audio
            else -> MediaKind.Document
        }
        MediaSpec(kind, mime, it.optString("name"), 0, it.optInt("seconds"), it.optString("caption"), it.optString("ticket"), preview = it.optString("preview"))
    }
    val counts = from.optJSONArray("reactions") ?: JSONArray()
    return ChannelPost(from.optString("id"), from.optLong("server"), from.optLong("at"), from.optString("text"), from.optString("note"), media,
        from.optLong("views"), (0 until counts.length()).map { i -> counts.getJSONArray(i).let { it.optString(0) to it.optLong(1) } })
}

/** An open channel. Newest post first; [before] is where the next page starts. */
internal data class Feed(val channel: Channel, val posts: List<ChannelPost> = emptyList(), val before: Long? = null,
    val loading: Boolean = true, val failed: Boolean = false)

private const val FRESH_MS = 15 * 60_000L
private const val KEEP_FILES_MS = 24 * 60 * 60_000L

/**
 * Channels are public and live on the server. The app only shows them, so nothing is stored and
 * nothing is asked for until the user looks.
 */
internal class Channels(
    private val app: Application,
    private val scope: CoroutineScope,
    private val writer: (String) -> AccountWriter?,
    private val report: (Account, Int) -> Unit,
) {
    private val lists = MutableStateFlow(emptyMap<String, List<Channel>>())
    val followed = lists.asStateFlow()
    private val feed = MutableStateFlow<Feed?>(null)
    val open = feed.asStateFlow()
    private val working = MutableStateFlow(false)
    val busy = working.asStateFlow()
    private val loads = HashMap<String, Pair<Job, Long>>()
    private var paging: Job? = null

    private suspend fun request(account: String, request: JSONObject): Any? = writer(account)?.signals?.ask(request)

    /** Asks at most every quarter of an hour, unless [changed] names the account where the user did something. */
    fun refresh(accounts: Collection<String>, changed: String? = null) {
        lists.update { it.filterKeys(accounts::contains) }
        for (id in accounts) {
            val now = android.os.SystemClock.elapsedRealtime()
            val last = loads[id]
            if (id == changed) last?.first?.cancel() // It may still carry the old list.
            else if (last?.first?.isActive == true || id in lists.value && now - (last?.second ?: 0) < FRESH_MS) continue
            loads[id] = scope.launch {
                val found = request(id, ask("channels")) as? JSONArray ?: return@launch
                val channels = (0 until found.length()).mapNotNull { channelOf(id, found.getJSONObject(it)) }
                lists.update { it + (id to channels.sortedBy { channel -> channel.name.lowercase() }) }
            } to now
        }
    }

    fun show(channel: Channel) {
        feed.value = Feed(channel)
        load(channel, null)
    }

    fun close() {
        paging?.cancel()
        feed.value = null
    }

    fun more() {
        val now = feed.value ?: return
        if (now.loading) return
        if (now.posts.isEmpty()) load(now.channel, null) else load(now.channel, now.before ?: return)
    }

    private fun load(channel: Channel, before: Long?) {
        paging?.cancel() // An older page that lands after a fresh first one would leave a gap.
        change(channel) { it.copy(loading = true, failed = false) }
        paging = scope.launch {
            val answer = request(channel.account, ask("posts", "channel" to channel.id, "before" to before)) as? JSONObject
            val posts = answer?.optJSONArray("posts")
            change(channel) { now ->
                if (posts == null) return@change now.copy(loading = false, failed = true)
                val page = (0 until posts.length()).map { channelPost(posts.getJSONObject(it)) }
                val mine = now.posts.associate { it.server to it.mine }
                val all = (if (before == null) page else now.posts + page).distinctBy { it.server }.sortedByDescending { it.server }
                val moved = all.size > now.posts.size || before == null // A page without news is the last one.
                now.copy(posts = all.map { if (it.mine.isEmpty()) it.copy(mine = mine[it.server].orEmpty()) else it }, loading = false,
                    before = if (!moved || answer.isNull("before")) null else answer.optLong("before"))
            }
        }
    }

    /** A late answer must not land in a channel opened since. */
    private fun change(channel: Channel, how: (Feed) -> Feed) = feed.update { if (it?.channel?.key == channel.key) how(it) else it }

    private fun act(account: String, failure: Int, action: suspend AccountWriter.() -> Unit) {
        val session = writer(account) ?: return
        if (!working.compareAndSet(false, true)) return
        scope.launch {
            try { session.action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { report(session.account, failure) }
            finally { working.value = false }
        }
    }

    fun react(channel: Channel, post: ChannelPost, emoji: String) = act(channel.account, R.string.error_channel) {
        check(signals?.ask(ask("react", "channel" to channel.id, "post" to post.server, "emoji" to emoji)) == true)
        change(channel) { now -> now.copy(posts = now.posts.map { if (it.server == post.server) it.reacted(emoji) else it }) }
    }

    fun follow(channel: Channel, on: Boolean) = act(channel.account, R.string.error_channel) {
        check(signals?.ask(ask("follow", "channel" to channel.id, "on" to on)) == true)
        change(channel) { it.copy(channel = channel.copy(role = if (on) Channel.Role.Follower else Channel.Role.Guest)) }
        refresh(lists.value.keys + channel.account, channel.account)
    }

    fun find(id: String, link: String) = act(id, R.string.error_channel_find) {
        val found = signals?.ask(ask("find_channel", "link" to link.trim())) as? JSONObject
        show(checkNotNull(found?.let { channelOf(id, it) }))
    }

    /** Without an answer it may exist all the same, so the list is read again either way. */
    fun create(id: String, name: String, about: String) = act(id, R.string.error_channel_create) {
        val made = signals?.ask(ask("create_channel", "name" to name.trim(), "about" to about.trim())) as? JSONObject
        refresh(lists.value.keys + id, id)
        show(checkNotNull(made?.let { channelOf(id, it) }).copy(role = Channel.Role.Admin))
    }

    /** False means nobody knows: the post may be out, so sending it again is up to the user. */
    fun publish(channel: Channel, text: String, sent: () -> Unit) = act(channel.account, R.string.error_channel) {
        when (signals?.ask(ask("publish", "channel" to channel.id, "text" to text.trim()))) {
            true -> { sent(); load(channel, null) }
            false -> { sent(); report(account, R.string.error_channel_unsure); load(channel, null) }
            else -> error("The post was not sent")
        }
    }

    /** Channel files are public, so they share one small folder that empties itself. */
    suspend fun file(channel: Channel, post: ChannelPost): File = withContext(Dispatchers.IO) {
        val folder = File(app.cacheDir, "channels").apply { mkdirs() }
        val old = SystemClock.now() - KEEP_FILES_MS
        folder.listFiles().orEmpty().filter { it.lastModified() < old }.forEach { it.delete() }
        val name = MessageDigest.getInstance("SHA-256").digest("${channel.id}/${post.server}".encodeToByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val target = File(folder, name)
        if (target.isFile) return@withContext target
        val part = File.createTempFile("get-", ".part", folder)
        try {
            val ticket = Base64.decode(requireNotNull(post.media?.ticket), Base64.DEFAULT)
            check(writer(channel.account)?.signals?.fetch(post.asMessage(channel.id), ticket, part.path) {} == true && part.renameTo(target))
            target
        } finally { part.delete() }
    }
}
