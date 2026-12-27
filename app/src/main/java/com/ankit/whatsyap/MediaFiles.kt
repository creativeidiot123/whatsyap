package com.ankit.whatsyap

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.room.TypeConverter
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import com.ankit.whatsyap.MediaCache.mutations
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

internal const val MEDIA_LIMIT = 128L * 1024 * 1024
private const val SOUND_LIMIT = 1024L * 1024
internal const val MAX_ATTACHMENTS_BATCH = 10
internal const val CAMERA_TEMP_TTL_MS = 60L * 60 * 1000

enum class MediaKind(val code: Int, val label: String) {
    Photo(1, "Photo"), Video(2, "Video"), Document(3, "Document"), Voice(4, "Voice note"), Audio(5, "Audio"), Sticker(6, "Sticker")
}

internal enum class PhotoQuality(val maxSide: Int, val jpegQuality: Int) {
    Standard(1600, 82),
    Hd(2560, 90),
    Original(0, 100),
}

internal data class StagedAttachment(
    val id: String = UUID.randomUUID().toString(),
    val file: File,
    val spec: MediaSpec,
    val videoFallbackToDocument: Boolean = false,
    val photoQuality: PhotoQuality? = null,
)

internal fun resolveMediaKind(requested: MediaKind?, mime: String?, photoQuality: PhotoQuality): MediaKind {
    val normalized = mime?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    val effective = requested ?: when {
        normalized.startsWith("video/") -> MediaKind.Video
        normalized.startsWith("image/") -> MediaKind.Photo
        normalized.startsWith("audio/") -> MediaKind.Audio
        else -> MediaKind.Document
    }
    return if (effective == MediaKind.Photo && photoQuality == PhotoQuality.Original) {
        MediaKind.Document
    } else {
        effective
    }
}

internal fun createCameraCaptureTarget(context: Context, video: Boolean): Pair<File, Uri> {
    val dir = File(context.cacheDir, "camera-capture").apply { mkdirs() }
    val file = File.createTempFile(if (video) "cam-video-" else "cam-photo-", if (video) ".mp4" else ".jpg", dir)
    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.documents", file)
    return file to uri
}

internal fun cameraCaptureFile(context: Context, path: String?): File? {
    if (path.isNullOrBlank()) return null
    val dir = File(context.cacheDir, "camera-capture").canonicalFile
    val target = File(path).canonicalFile
    return target.takeIf { it.parentFile == dir }
}

// A ticket is opaque SDK metadata, never a URL to be opened by Android.
data class MediaSpec(val kind: MediaKind, val mime: String, val name: String, val size: Long,
                     val seconds: Int = 0, val caption: String = "", val ticket: String? = null,
                     val width: Int = 0, val height: Int = 0, val preview: String = "",
                     val extra: MediaExtra = MediaExtra()) {
    internal val previousLabel get() = if (kind == MediaKind.Voice || kind == MediaKind.Audio) "Audio message" else kind.label
    internal fun previewBytes() = runCatching { Base64.decode(preview, Base64.NO_WRAP) }.getOrDefault(byteArrayOf())
    override fun toString() = "MediaSpec($kind, $size bytes)"
    val label get() = listOfNotNull(kind.label, name.takeIf { kind == MediaKind.Document },
        caption.takeIf { it.isNotBlank() }).joinToString(" · ")
}

class MediaCodecRoom {
    @TypeConverter fun encode(item: MediaSpec?): String? = item?.let {
        JSONObject().put("k", it.kind.code).put("m", it.mime).put("n", it.name)
            .put("b", it.size).put("s", it.seconds).put("c", it.caption).put("t", it.ticket)
            .put("w", it.width).put("h", it.height).put("p", it.preview)
            .apply { it.extra.write(this) }.toString()
    }

    @TypeConverter fun decode(value: String?): MediaSpec? = value?.let {
        runCatching {
            val obj = JSONObject(it)
            MediaSpec(MediaKind.entries.first { k -> k.code == obj.getInt("k") }, obj.getString("m"),
                obj.getString("n"), obj.getLong("b"), obj.getInt("s"), obj.getString("c"),
                if (obj.has("t")) obj.getString("t") else null, obj.optInt("w"), obj.optInt("h"), obj.optString("p"),
                MediaExtra.read(obj))
        }.getOrElse {
            // A damaged attachment must never go through the ordinary text send path.
            MediaSpec(MediaKind.Document, "", "attachment", 0)
        }
    }
}

internal fun safeMediaName(name: String): String = name.filterNot {
    it.isISOControl() || it in "/\\:*?<>|\"" || Character.getType(it) == Character.FORMAT.toInt()
}.trim().trim('.').takeLast(120).ifBlank { "attachment" }

internal suspend fun copyLimited(input: InputStream, output: OutputStream, limit: Long = MEDIA_LIMIT): Long {
    var total = 0L
    val buffer = ByteArray(64 * 1024)
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(buffer)
        if (count < 0) break
        require(count > 0 && total + count <= limit) { "Attachment exceeds 128 MiB" }
        output.write(buffer, 0, count)
        total += count
    }
    require(total > 0) { "Empty attachment" }
    return total
}

internal class MediaFiles(private val context: Context, private val account: String) {
    init { require(account.matches(Regex("web-[a-z0-9-]+"))) }
    internal val cacheDir: File get() = context.cacheDir
    private val sent = File(context.noBackupFilesDir, "sent-$account")
    private val received = File(context.cacheDir, "received-$account")
    private fun token(chat: String, id: String) = UUID.nameUUIDFromBytes("$chat\u0000$id".encodeToByteArray()).toString()
    internal fun receivedFile(chat: String, id: String) = File(received, MediaCache.key(account, chat) + "~" + token(chat, id))
    fun file(message: Message) = if (message.media?.ticket == null) File(sent, token(message.chatId, message.id))
        else receivedFile(message.chatId, message.id)

    suspend fun stageAttachment(
        uri: Uri,
        requested: MediaKind?,
        photoQuality: PhotoQuality = PhotoQuality.Hd,
    ): StagedAttachment {
        var pending: File? = null
        try {
            return withContext(Dispatchers.IO) {
                val tmp = File.createTempFile("pick-", ".part", context.cacheDir)
                pending = tmp
                prepare(uri, requested, photoQuality, tmp)
            }
        } catch (e: Throwable) {
            pending?.delete()
            throw e
        }
    }

    private suspend fun prepare(
        uri: Uri,
        requested: MediaKind?,
        photoQuality: PhotoQuality,
        tmp: File,
    ): StagedAttachment {
        val resolver = context.contentResolver
        require(uri.scheme == "content")
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val metadata = try { resolver.query(uri, columns, null, null, null) }
            catch (_: IllegalArgumentException) { null } // Some providers only support opening the stream.
        val name = metadata?.use {
            if (!it.moveToFirst()) null else {
                val index = it.getColumnIndex(OpenableColumns.SIZE)
                if (index >= 0 && !it.isNull(index)) require(it.getLong(index) <= MEDIA_LIMIT)
                it.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { i -> i >= 0 }?.let(it::getString)
            }
        }
        var mime = resolver.getType(uri)?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.matches(Regex("[a-zA-Z0-9.+_-]+/[a-zA-Z0-9.+_-]+")) && it.length <= 128 }
            ?: "application/octet-stream"
        var kind = resolveMediaKind(requested, mime, photoQuality)
        requireNotNull(resolver.openInputStream(uri)).use { input ->
            tmp.outputStream().use { out -> copyLimited(input, out) }
        }
        var width = 0
        var height = 0
        var preview = ""
        // One that can't be played is sent as the picture it shows first.
        val gif = kind == MediaKind.Photo && mime == "image/gif" && try { gifToVideo(tmp); true }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
        if (gif) {
            kind = MediaKind.Video
            mime = "video/mp4"
        }
        if (kind == MediaKind.Photo) {
            require(mime.startsWith("image/") || mime == "application/octet-stream")
            val photo = decodePhoto(tmp, photoQuality.maxSide)
            try {
                width = photo.width
                height = photo.height
                preview = photo.thumbnail()
                tmp.outputStream().use { out ->
                    check(photo.compress(android.graphics.Bitmap.CompressFormat.JPEG, photoQuality.jpegQuality, out))
                }
            } finally { photo.recycle() }
            mime = "image/jpeg"
        }
        val duration = when (kind) {
            MediaKind.Video -> {
                require(mime.startsWith("video/") || mime == "application/octet-stream")
                try {
                    prepareVideo(context, tmp, mime)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // prepareVideo replaces the source only after a successful conversion.
                    // Present the original as a document for explicit confirmation.
                    require(tmp.length() in 1..MEDIA_LIMIT)
                    return StagedAttachment(
                        file = tmp,
                        spec = MediaSpec(MediaKind.Document, mime, safeMediaName(name ?: "video"), tmp.length()),
                        videoFallbackToDocument = true,
                    )
                }
                mime = "video/mp4"
                val reader = android.media.MediaMetadataRetriever()
                try {
                    reader.setDataSource(tmp.path)
                    require(reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes")
                    width = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    height = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    val rotation = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    if (rotation == "90" || rotation == "270") width = height.also { height = width }
                    if (android.os.Build.VERSION.SDK_INT >= 27) {
                        preview = runCatching { reader.getScaledFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 160)?.thumbnail() }.getOrNull().orEmpty()
                    }
                    ((reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) / 1000).toInt()
                } finally { reader.release() }
            }
            MediaKind.Audio -> {
                require(mime.startsWith("audio/") || mime == "application/octet-stream")
                val reader = android.media.MediaMetadataRetriever()
                try {
                    reader.setDataSource(tmp.path)
                    ((reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) / 1000).toInt()
                } catch (_: Exception) { 0 } finally { reader.release() }
            }
            else -> 0
        }
        require(tmp.length() in 1..MEDIA_LIMIT)
        val spec = MediaSpec(
            kind = kind,
            mime = mime,
            name = safeMediaName(name ?: kind.label),
            size = tmp.length(),
            seconds = duration,
            width = width,
            height = height,
            preview = preview,
            extra = MediaExtra(gif = gif),
        )
        return StagedAttachment(
            file = tmp,
            spec = spec,
            photoQuality = if (kind == MediaKind.Photo) photoQuality else null,
        )
    }

    suspend fun queue(store: ChatStore, chat: String, source: File, media: MediaSpec, reply: String? = null,
        forwarded: Int = 0) = withContext(Dispatchers.IO) {
        require(media.ticket == null && media.size in 1..MEDIA_LIMIT && source.length() == media.size)
        require(store.find(chat) != null)
        val message = Message(chat, UUID.randomUUID().toString(), SystemClock.now(), media.label,
            "You", Delivery.Pending, media = media, note = media.note, forwarded = forwarded)
        val target = file(message)

        publish(source, target) { store.enqueueMessage(message, reply, live = true) }
    }

    // Complete the insert or roll back the file, even if the screen closes.
    private suspend fun publish(source: File, target: File, insert: suspend () -> Unit) = mutations.withLock {
        withContext(NonCancellable) {
            sent.mkdirs()
            val sound = MediaExtra.soundFile(target)
            check(source.renameTo(target))
            MediaExtra.soundFile(source).renameTo(sound)
            try { insert() } catch (error: Throwable) { target.delete(); sound.delete(); throw error }
        }
    }

    /** Our own photo or video update. It is posted from the account's queue, like a message. */
    suspend fun queueStatus(store: ChatStore, source: File, media: MediaSpec) = withContext(Dispatchers.IO) {
        require(media.ticket == null && media.size in 1..MEDIA_LIMIT && source.length() == media.size)
        val status = ownStatus(media.caption, media = media)
        publish(source, file(status.asMessage())) { check(store.insertStatus(status) != -1L) }
    }

    fun last(message: Message) = MediaCache.last(receivedFile(message.chatId, message.id))

    fun observe(message: Message) = MediaCache.observe(receivedFile(message.chatId, message.id)) { cached(message) }

    suspend fun cached(message: Message) = withContext(Dispatchers.IO) {
        val target = file(message)
        mutations.withLock {
            target.isFile && target.length() == message.media?.size &&
                (message.media.ticket == null || MediaCache.valid(context, target, SystemClock.now()))
        }
    }

    /** What should be on this phone but isn't: recent files that haven't expired or been cleared by hand. */
    suspend fun wanted(store: ChatStore, now: Long = SystemClock.now()): List<MessageRef> = withContext(Dispatchers.IO) {
        store.recentAttachments(now - 30 * 86_400_000L).filter { row ->
            row.media.ticket != null && row.media.size in 1..MEDIA_LIMIT &&
                row.position > MediaCache.keptSince(context, MediaCache.key(account, row.chatId), now) &&
                !receivedFile(row.chatId, row.id).isFile
        }.map { MessageRef(it.chatId, it.id) }
    }

    fun cancel(message: Message) = MediaCache.cancel(receivedFile(message.chatId, message.id))

    // Leaving the bubble stops its open/play action, not the account's explicit transfer.
    suspend fun request(writer: AccountWriter, message: Message): File {
        val scope = writer.downloadScope ?: return obtain(writer, message.chatId, message.id)
        return scope.async(Dispatchers.IO) {
            try { Result.success(obtain(writer, message.chatId, message.id)) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { Result.failure<File>(e) }
        }.await().getOrThrow()
    }

    suspend fun checkCurrent(writer: AccountWriter, message: Message) {
        check(writer.account.id == account)
        val current = requireNotNull(writer.store.holder(message.chatId, message.id))
        check(current.media != null && current.media == message.media && !current.revoked &&
            (current.expiresAt ?: Long.MAX_VALUE) > SystemClock.now())
    }

    suspend fun obtain(writer: AccountWriter, chat: String, id: String, auto: Boolean = false): File =
        MediaCache.obtain(receivedFile(chat, id), auto) {
            withContext(Dispatchers.IO) {
                check(writer.account.id == account)
                val message = requireNotNull(writer.store.holder(chat, id))
                val spec = requireNotNull(message.media)
                check(spec.size in 1..MEDIA_LIMIT && !message.revoked && (message.expiresAt ?: Long.MAX_VALUE) > SystemClock.now())
                val target = file(message)
                if (cached(message)) target else download(writer, message, spec, target, auto)
            }
        }

    /** A copy of a message's file that the send queue may take. */
    suspend fun copyOf(writer: AccountWriter, message: Message): Pair<File, MediaSpec> {
        val media = requireNotNull(message.media)
        val source = obtain(writer, message.chatId, message.id)
        MediaCache.hold(source)
        try {
            return withContext(Dispatchers.IO) {
                val copy = File.createTempFile("fwd-", ".part", context.cacheDir)
                try { source.inputStream().use { input -> copy.outputStream().use { copyLimited(input, it) } } }
                catch (e: Throwable) { copy.delete(); throw e }
                copy to media.copy(ticket = null, size = copy.length(),
                    extra = MediaExtra(gif = media.extra.gif, animated = media.extra.animated))
            }
        } finally { MediaCache.release(source) }
    }

    /** The sound of a sticker, fetched when it is first wanted. */
    suspend fun sound(writer: AccountWriter, message: Message): File? = withContext(Dispatchers.IO) {
        val target = MediaExtra.soundFile(file(message))
        val ticket = message.media?.extra?.sound.orEmpty().substringAfter(',', "")
        if (target.isFile || ticket.isEmpty()) return@withContext target.takeIf { it.isFile }
        received.mkdirs()
        val tmp = File.createTempFile("fetch-", ".part", received)
        try {
            val done = writer.signals?.fetch(message, Base64.decode(ticket, Base64.NO_WRAP), tmp.path) { check(it <= SOUND_LIMIT) } == true
            target.takeIf { done && tmp.length() in 1..SOUND_LIMIT && tmp.renameTo(target) }
        } finally { tmp.delete() }
    }

    private suspend fun download(
        writer: AccountWriter, message: Message, spec: MediaSpec, target: File, auto: Boolean,
    ): File {
        val ticket = Base64.decode(requireNotNull(spec.ticket), Base64.NO_WRAP)
        received.mkdirs()
        return MediaCache.reserve(context, received, spec.size, auto) {
            val tmp = File.createTempFile("fetch-", ".part", received)
            try {
                check(writer.signals?.fetch(message, ticket, tmp.path) { MediaCache.progress(target, it, spec.size) } == true && tmp.length() == spec.size)
                mutations.withLock {
                    checkCurrent(writer, message)
                    currentCoroutineContext().ensureActive()
                    check(tmp.setLastModified(SystemClock.now()) && tmp.renameTo(target))
                    MediaCache.published(context, target)
                }
                target
            } finally { tmp.delete() }
        }
    }

    // Foreground catch-up and the timer can race. Only the transaction that
    // removed a row gets its key. Serialize cleanup with file publication.
    suspend fun expire(store: ChatStore, now: Long) = withContext(Dispatchers.IO + NonCancellable) {
        mutations.withLock {
            for (row in store.expire(now)) {
                val name = token(row.chatId, row.id)
                MediaCache.remove(receivedFile(row.chatId, row.id))
                MediaExtra.soundFile(receivedFile(row.chatId, row.id)).delete()
                File(received, name).delete()
                File(sent, name).delete()
                MediaExtra.soundFile(File(sent, name)).delete()
            }
        }
    }

    suspend fun prune(store: ChatStore, startup: Boolean = false, now: Long = SystemClock.now()) = withContext(Dispatchers.IO) {
        mutations.withLock {
            if (startup) {
                File(context.cacheDir, "camera-capture").listFiles().orEmpty()
                    .filter { now - it.lastModified() >= CAMERA_TEMP_TTL_MS }
                    .forEach { it.delete() }
            }
            val files = sent.listFiles().orEmpty().toList() + received.listFiles().orEmpty().toList()
            if (files.isEmpty()) return@withContext
            val live = (store.attachments() + store.statusFiles().map { MessageRef(STATUS_CHAT, it) })
                .associateBy { token(it.chatId, it.id) }
            for (f in files) {
                if (f.extension == "sound") {
                    if (f.nameWithoutExtension.substringAfter('~') !in live) f.delete()
                    continue
                }
                if (f.extension.isNotEmpty()) {
                    if (startup && f.extension in listOf("part", "upload")) f.delete()
                    continue
                }
                val row = live[f.name.substringAfter('~')]
                if (f.parentFile == sent) {
                    if (row == null) f.delete()
                } else if (row == null) MediaCache.remove(f)
                else if ('~' !in f.name) {
                    // Upgrade legacy cache entries without changing their original timestamp.
                    val target = receivedFile(row.chatId, row.id)
                    if (target.exists()) MediaCache.remove(f) else f.renameTo(target)
                }
            }
        }
    }
}
