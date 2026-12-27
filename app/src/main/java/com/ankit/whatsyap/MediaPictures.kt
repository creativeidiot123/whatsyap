package com.ankit.whatsyap

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.*
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The small pictures of messages that were on screen lately, so a row that scrolls back shows its picture in the first
 * frame instead of reading it again. Only in memory, and dropped when the app leaves the screen. A key names the
 * content: the file of one message in one account, or the preview itself. So a picture never gets old.
 */
internal object MediaPictures {
    private val kept = object : LruCache<Any, Bitmap>((Runtime.getRuntime().maxMemory() / 16).toInt()) {
        override fun sizeOf(key: Any, value: Bitmap) = value.allocationByteCount
    }

    fun peek(key: Any): Bitmap? = kept[key]

    fun keep(key: Any, picture: Bitmap) { kept.put(key, picture) }

    /** Its message was deleted, expired or cleared. */
    fun forget(file: File) = kept.snapshot().keys.forEach { if (it == file || (it as? Pair<*, *>)?.first == file) kept.remove(it) }

    fun clear() = kept.evictAll()
}

/** The picture for [key], at once when it was shown lately. Otherwise null until [read] has it, or for good if it can't. */
@Composable
internal fun rememberPicture(key: Any, read: () -> Bitmap?): Bitmap? = key(key) {
    produceState(remember { MediaPictures.peek(key) }) {
        if (value == null) value = withContext(Dispatchers.IO) {
            try { read()?.also { MediaPictures.keep(key, it) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        }
    }.value
}
