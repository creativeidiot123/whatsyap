package com.ankit.whatsyap

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

internal const val STICKER_SIDE = 512
private const val STICKER_LIMIT = 1024 * 1024
private const val STILL_LIMIT = 100 * 1024
private const val KEPT = 300

internal data class Sticker(val file: File, val favourite: Boolean, val sound: Boolean)

/** Animation is a flag in the extended WebP header. Null for anything that isn't a WebP file. */
internal fun webpAnimated(head: ByteArray): Boolean? {
    fun tag(at: Int) = String(head, at, 4, Charsets.ISO_8859_1)
    if (head.size < 21 || tag(0) != "RIFF" || tag(8) != "WEBP") return null
    return tag(12) == "VP8X" && head[20].toInt() and 2 != 0
}

private fun File.webp(): Boolean? = inputStream().use { input ->
    val head = ByteArray(21)
    if (java.io.DataInputStream(input).runCatching { readFully(head) }.isFailure) null else webpAnimated(head)
}

/**
 * The user's own stickers, for every account. The files are the whole truth: the name is the hash
 * of the content, and an empty ".fav" or a ".sound" file beside it holds the rest.
 */
internal object Stickers {
    private val revision = MutableStateFlow(0)
    val changes = revision.asStateFlow()

    private fun dir(context: Context) = File(context.filesDir, "stickers")
    private fun mark(file: File) = File(file.path + ".fav")

    suspend fun all(context: Context): List<Sticker> = withContext(Dispatchers.IO) {
        dir(context).listFiles().orEmpty().filter { it.extension == "webp" }
            .map { Sticker(it, mark(it).isFile, MediaExtra.soundFile(it).isFile) }
            .sortedWith(compareByDescending<Sticker> { it.favourite }.thenByDescending { it.file.lastModified() })
    }

    /** Takes a copy. The same picture is kept once, however often it is added. */
    suspend fun keep(context: Context, source: File, sound: File? = null, favourite: Boolean = false): Unit = withContext(Dispatchers.IO + NonCancellable) {
        require(source.length() in 1..STICKER_LIMIT && source.webp() != null)
        val data = source.readBytes()
        val name = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val folder = dir(context).apply { mkdirs() }
        val target = File(folder, "$name.webp")
        sound?.takeIf { it.isFile }?.copyTo(MediaExtra.soundFile(target), overwrite = true) // Also for a picture kept before.
        if (!target.isFile) {
            val part = File(folder, "$name.part")
            try {
                part.writeBytes(data)
                check(part.renameTo(target))
            } finally { part.delete() }
        }
        if (favourite) mark(target).createNewFile()
        all(context).filterNot { it.favourite }.drop(KEPT).forEach { erase(it.file) }
        revision.update { it + 1 }
    }

    suspend fun favourite(sticker: Sticker) = withContext(Dispatchers.IO) {
        if (sticker.favourite) mark(sticker.file).delete() else mark(sticker.file).createNewFile()
        revision.update { it + 1 }
    }

    suspend fun delete(sticker: Sticker) = withContext(Dispatchers.IO) {
        erase(sticker.file)
        revision.update { it + 1 }
    }

    private fun erase(file: File) {
        file.delete()
        mark(file).delete()
        MediaExtra.soundFile(file).delete()
    }

    /** A copy that the send queue may take. The newest used comes first next time. */
    suspend fun stage(context: Context, sticker: Sticker): Pair<File, MediaSpec> = withContext(Dispatchers.IO) {
        val copy = File.createTempFile("pick-", ".part", context.cacheDir)
        val sound = MediaExtra.soundFile(copy)
        try {
            sticker.file.copyTo(copy, overwrite = true)
            val seconds = MediaExtra.soundFile(sticker.file).takeIf { it.isFile }?.copyTo(sound, overwrite = true)?.let(::soundSeconds) ?: 0
            sticker.file.setLastModified(SystemClock.now())
            copy to MediaSpec(MediaKind.Sticker, "image/webp", "sticker.webp", copy.length(), width = STICKER_SIDE, height = STICKER_SIDE,
                extra = MediaExtra(animated = copy.webp() == true, sound = if (seconds > 0) seconds.toString() else ""))
        } catch (e: Throwable) {
            copy.delete()
            sound.delete()
            throw e
        }
    }

    private fun soundSeconds(file: File): Int {
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(file.path)
            val length = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            ((length + 999) / 1000).toInt()
        } catch (_: RuntimeException) { 0 } finally { reader.release() }
    }

    /** WhatsApp wants 512 by 512 and at most 100 KB for a still sticker. */
    suspend fun make(context: Context, picture: Bitmap, sound: File?): Unit = withContext(Dispatchers.IO) {
        val square = Bitmap.createScaledBitmap(picture, STICKER_SIDE, STICKER_SIDE, true)
        val file = File.createTempFile("pick-", ".part", context.cacheDir)
        @Suppress("DEPRECATION")
        val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        try {
            for (quality in listOf(90, 75, 55, 35, 15)) {
                file.outputStream().use { check(square.compress(format, quality, it)) }
                if (file.length() <= STILL_LIMIT) break
            }
            keep(context, file, sound)
        } finally {
            file.delete()
            if (square !== picture) square.recycle()
        }
    }
}
