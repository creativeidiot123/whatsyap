package com.ankit.whatsyap

import android.content.Context
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** How far back a message from the chat history is still fetched by itself. */
internal const val RECENT_MEDIA_MS = 7 * 86_400_000L

// Only received files live here. The completion timestamp never changes on access.
internal object MediaCache {
    private const val DEFAULT_DAYS = 7
    private const val DAY = 86_400_000L
    val limits = listOf(250, 500, 1024, 2048)
    private val policyRevision = MutableStateFlow(0)
    private val invalidation = MutableStateFlow(0)
    private class Transfer(val job: Job, val auto: Boolean) {
        val result = CompletableDeferred<File>()
        val state = MutableStateFlow<DownloadState>(DownloadState.Queued)
    }
    private val wakeAt = MutableStateFlow(0L)
    val mutations = Mutex()
    private val transfers = Semaphore(2)
    private val automatic = Semaphore(1) // leave one slot available to a tap
    private val active = MutableStateFlow<Map<File, Transfer>>(emptyMap())
    private val readers = mutableMapOf<File, Int>()
    /** Files that were there at the last look, so a row that scrolls back doesn't show them as missing first. */
    private val found: MutableSet<File> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private var reserved = 0L
    private var receivedBytes: Long? = null

    fun key(account: String, chat: String) =
        UUID.nameUUIDFromBytes("$account\u0000$chat".encodeToByteArray()).toString()

    private fun prefs(context: Context) = context.getSharedPreferences("media-days", Context.MODE_PRIVATE)

    fun defaultDays(context: Context) = prefs(context).getInt("default", DEFAULT_DAYS).coerceIn(1, 30)
    fun limit(context: Context) = prefs(context).getInt("limit", 500).takeIf { it in limits } ?: 500
    fun wifi(context: Context) = prefs(context).getBoolean("wifi", true)
    /** How much may be fetched by itself, in MB. Zero is off, and raising it starts another look at what is missing. */
    fun automaticLimit(context: Context) = policyRevision.map { if (wifi(context)) limit(context) else 0 }.distinctUntilChanged()
    fun overrideDays(context: Context, key: String) = prefs(context).getInt(key, 0).takeIf { it in 1..30 }
    fun days(context: Context, key: String) = overrideDays(context, key) ?: defaultDays(context)

    /** Older messages of a chat stay out of the cache: their files have expired, or somebody cleared them. */
    fun keptSince(context: Context, key: String, now: Long): Long = maxOf(now - days(context, key) * DAY,
        prefs(context).getLong("cleared", 0), prefs(context).getLong("cleared-$key", 0))

    private suspend fun change(context: Context, apply: android.content.SharedPreferences.Editor.() -> Unit) =
        withContext(Dispatchers.IO) {
            mutations.withLock {
                check(prefs(context).edit().apply(apply).commit())
                policyRevision.value++
                wakeAt.value = 0
            }
        }

    suspend fun setDays(context: Context, key: String?, days: Int?) {
        require(days in 1..30 || days == null && key != null)
        change(context) {
            if (days == null) remove(requireNotNull(key)) else putInt(key ?: "default", days)
        }
    }

    suspend fun setLimit(context: Context, mb: Int) {
        require(mb in limits)
        change(context) { putInt("limit", mb) }
    }

    suspend fun setWifi(context: Context, enabled: Boolean) = change(context) { putBoolean("wifi", enabled) }

    private fun deadline(context: Context, file: File) =
        file.lastModified() + days(context, file.name.substringBefore('~')) * DAY

    fun valid(context: Context, file: File, now: Long): Boolean {
        if (deadline(context, file) > now) return true
        if (!inUse(file)) remove(file)
        return false
    }

    private fun inUse(file: File) = synchronized(readers) { file in readers }

    suspend fun hold(file: File) = mutations.withLock {
        withContext(Dispatchers.IO) { check(file.isFile) }
        synchronized(readers) { readers[file] = (readers[file] ?: 0) + 1 }
    }

    fun release(file: File) = synchronized(readers) {
        val count = readers.getValue(file)
        if (count == 1) readers.remove(file) else readers[file] = count - 1
    }

    private fun gone(file: File) {
        found -= file
        MediaPictures.forget(file)
    }

    // Called with mutations held. Reconcile Android cache evictions on each sweep.
    fun remove(file: File) {
        val size = file.length()
        if (file.delete()) {
            gone(file)
            receivedBytes = receivedBytes?.let { (it - size).coerceAtLeast(0) }
            invalidation.value++
        }
    }

    fun published(context: Context, file: File) {
        receivedBytes = receivedBytes?.plus(file.length())
        wakeAt.value = minOf(wakeAt.value, deadline(context, file))
    }

    suspend fun sweep(context: Context, now: Long): Long = mutations.withLock {
        var next = Long.MAX_VALUE
        var total = 0L
        for (dir in context.cacheDir.listFiles().orEmpty()) {
            if (!dir.name.startsWith("received-web-") || !dir.isDirectory) continue
            for (file in dir.listFiles().orEmpty()) {
                if (file.extension.isNotEmpty() || !file.isFile) continue
                val end = deadline(context, file)
                if (end <= now && !inUse(file) && file.delete()) { gone(file); continue }
                total += file.length()
                next = minOf(next, if (end <= now) now + 60_000 else end)
            }
        }
        if (receivedBytes != total) invalidation.value++
        receivedBytes = total
        wakeAt.value = next
        next
    }

    suspend fun maintain(context: Context) {
        while (currentCoroutineContext().isActive) {
            val next = wakeAt.value
            val remaining = next - SystemClock.now()
            if (remaining <= 0) sweep(context, SystemClock.now())
            else withTimeoutOrNull(remaining) { wakeAt.first { it != next } }
        }
    }

    suspend fun <T> reserve(context: Context, dir: File, bytes: Long, auto: Boolean, block: suspend () -> T): T {
        if (auto && mutations.withLock { receivedBytes == null }) {
            sweep(context, SystemClock.now())
        }
        mutations.withLock {
            check(!auto || wifi(context))
            if (auto && (receivedBytes ?: 0) + bytes > limit(context) * 1024L * 1024 ||
                android.os.StatFs(dir.path).availableBytes < reserved + bytes + 8L * 1024 * 1024) throw CacheFull()
            reserved += bytes
        }
        try { return block() }
        finally { withContext(NonCancellable) { mutations.withLock { reserved -= bytes } } }
    }

    suspend fun clear(context: Context, chatKey: String?): Boolean = withContext(Dispatchers.IO) {
        fun matches(file: File) = chatKey == null || file.name.startsWith("$chatKey~")
        mutations.withLock {
            prefs(context).edit().putLong(if (chatKey == null) "cleared" else "cleared-$chatKey", SystemClock.now()).apply()
            active.value.forEach { (file, transfer) -> if (matches(file)) transfer.job.cancel() }
            var complete = true
            for (dir in context.cacheDir.listFiles().orEmpty()) {
                if (!dir.name.startsWith("received-web-") || !dir.isDirectory) continue
                for (file in dir.listFiles().orEmpty()) {
                    if (!matches(file) || !file.isFile || file.extension.isNotEmpty()) continue
                    if (!inUse(file)) remove(file)
                    if (file.exists()) complete = false
                }
            }
            wakeAt.value = 0
            complete
        }
    }

    fun cancel(file: File) { active.value[file]?.job?.cancel() }

    fun progress(file: File, bytes: Long, size: Long) {
        val transfer = active.value[file] ?: return
        transfer.state.value = if (bytes >= size) DownloadState.Verifying
            else DownloadState.Downloading((bytes.coerceAtLeast(0) * 100 / size).toInt())
    }

    /** The state to start with. [observe] has the real one a moment later. */
    fun last(file: File): DownloadState = active.value[file]?.state?.value
        ?: if (file in found) DownloadState.Ready else DownloadState.Missing

    fun observe(file: File, available: suspend () -> Boolean): Flow<DownloadState> = channelFlow {
        combine(active, invalidation) { items, revision -> items[file] to revision }
            .distinctUntilChanged().collectLatest { (transfer, _) ->
                if (transfer == null) {
                    val there = available()
                    if (there) found += file else found -= file
                    send(if (there) DownloadState.Ready else DownloadState.Missing)
                } else transfer.state.collect { send(it) }
            }
    }.flowOn(Dispatchers.IO)

    // Register before waiting for a slot. A tap can replace an automatic request still queued.
    suspend fun obtain(file: File, auto: Boolean, work: suspend () -> File): File = coroutineScope {
        val request = Transfer(currentCoroutineContext().job, auto)
        val pending = synchronized(active) {
            val existing = active.value[file]
            if (existing != null && !(!auto && existing.auto && existing.state.value == DownloadState.Queued)) existing
            else {
                active.value = active.value + (file to request)
                existing?.job?.cancel()
                null
            }
        }
        if (pending != null) return@coroutineScope pending.result.await()
        suspend fun runTransfer() = transfers.withPermit {
            synchronized(active) {
                request.job.ensureActive()
                request.state.value = DownloadState.Downloading(0)
            }
            work()
        }
        try {
            val result = if (auto) automatic.withPermit { runTransfer() } else runTransfer()
            request.result.complete(result)
            result
        } catch (error: Throwable) {
            request.result.completeExceptionally(error)
            throw error
        } finally {
            synchronized(active) { if (active.value[file] === request) active.value = active.value - file }
        }
    }
}

internal class CacheFull : IllegalStateException("No room for this file")

internal sealed interface DownloadState {
    data object Missing : DownloadState
    data object Queued : DownloadState
    data class Downloading(val percent: Int) : DownloadState
    data object Verifying : DownloadState
    data object Ready : DownloadState
}
