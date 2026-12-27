package com.ankit.whatsyap

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

private val mimePattern = Regex("[a-z0-9.+_-]+/[a-z0-9.+_-]+")
internal fun MediaSpec.exportType(): String {
    val type = mime.substringBefore(';').trim().lowercase()
    if (type.length <= 128 && type.matches(mimePattern) && type != "application/octet-stream") return type
    return if (kind == MediaKind.Document)
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(safeMediaName(name).substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
    else "application/octet-stream"
}

internal fun MediaSpec.exportName(): String {
    if (kind == MediaKind.Document) return safeMediaName(name)
    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(exportType())
    return "WhatsYap-${UUID.randomUUID()}" + (extension?.let { ".$it" } ?: "")
}

// Always allocate a new item. Public media stays pending until the entire copy is verified.
internal suspend fun exportCopy(
    context: Context, source: File, spec: MediaSpec, tree: Uri?, verify: suspend () -> Unit,
): Uri = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val mime = spec.exportType()
    val name = spec.exportName()
    val uri = if (Build.VERSION.SDK_INT >= 29) {
        val (collection, folder) = when (spec.kind) {
            MediaKind.Photo, MediaKind.Sticker -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_PICTURES
            MediaKind.Video -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MOVIES
            else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_DOWNLOADS
        }
        requireNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/WhatsYap")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
    } else {
        require(tree != null && tree.scheme == "content" && DocumentsContract.isTreeUri(tree))
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        requireNotNull(DocumentsContract.createDocument(resolver, parent, mime, name))
    }
    var committed = false
    try {
        source.inputStream().use { input ->
            requireNotNull(resolver.openOutputStream(uri)).use { output ->
                check(copyLimited(input, output, spec.size) == spec.size)
            }
        }
        verify()
        ensureActive()
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, values, null, null) == 1)
        }
        committed = true
        uri
    } finally {
        if (!committed) runCatching {
            if (Build.VERSION.SDK_INT >= 29) resolver.delete(uri, null, null)
            else DocumentsContract.deleteDocument(resolver, uri)
        }
    }
}

internal sealed interface SaveState {
    data object Checking : SaveState
    data class Confirm(val count: Int, val bytes: Long, val download: Long) : SaveState
    data class Saving(val index: Int, val count: Int) : SaveState
    data class Result(val saved: Int, val failed: Int) : SaveState
}

// One user-initiated batch per inbox. The ViewModel survives rotation, never restarts a write
// after process death, and only keeps the unsuccessful items for an explicit retry.
internal class MediaSaves(
    private val context: Context, private val scope: CoroutineScope,
    private val writer: (String) -> AccountWriter?,
) {
    private val mutable = MutableStateFlow<SaveState?>(null)
    val state = mutable.asStateFlow()
    /** How many screens in a window of their own are open. The dialog has to come after them, or it hides behind. */
    var over by mutableIntStateOf(0)
    private var job: Job? = null
    private var pending = emptyList<Message>()
    private var key: ThreadKey? = null
    private var missing = emptySet<String>()

    fun prepare(thread: ThreadKey, rows: List<Message>) {
        if (mutable.value != null || !thread.accountId.startsWith("web-")) return
        val items = rows.filter { it.chatId == thread.chatId && it.media != null && !it.revoked }.distinctBy { it.id }
        if (items.isEmpty()) return
        key = thread
        pending = items
        mutable.value = SaveState.Checking
        job = scope.launch {
            try {
                val files = MediaFiles(context, thread.accountId)
                val needed = withContext(Dispatchers.IO) {
                    items.filter { it.media?.ticket != null && !files.cached(it) }
                }
                missing = needed.mapTo(mutableSetOf()) { it.id }
                mutable.value = SaveState.Confirm(items.size, items.sumOf { it.media!!.size }, needed.sumOf { it.media!!.size })
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { mutable.value = SaveState.Result(0, items.size) }
        }
    }

    fun save(tree: Uri? = null) {
        if (mutable.value !is SaveState.Confirm) return
        val thread = key ?: return
        val items = pending
        val owner = writer(thread.accountId)
        mutable.value = SaveState.Saving(1, items.size)
        job = scope.launch {
            val failed = mutableListOf<Message>()
            var saved = 0
            try {
                val files = MediaFiles(context, thread.accountId)
                for ((i, row) in items.withIndex()) {
                    ensureActive()
                    mutable.value = SaveState.Saving(i + 1, items.size)
                    try {
                        check(owner != null && owner === writer(thread.accountId))
                        files.checkCurrent(owner, row)
                        // Never start an unannounced download if a file vanished after confirmation.
                        val file = if (row.id in missing) files.obtain(owner, row.chatId, row.id)
                            else files.file(row).also { check(files.cached(row)) }
                        MediaCache.hold(file)
                        try {
                            exportCopy(context, file, row.media!!, tree) {
                                files.checkCurrent(owner, row)
                                withContext(Dispatchers.Main.immediate) { check(owner === writer(thread.accountId)) }
                            }
                            saved++
                        } finally { MediaCache.release(file) }
                    } catch (e: CancellationException) {
                        ensureActive()
                        failed.add(row) // A shared transfer was cancelled separately.
                    } catch (_: Exception) { failed.add(row) }
                }
            } finally {
                pending = failed
                mutable.value = SaveState.Result(saved, failed.size)
            }
        }
    }

    fun retry() {
        val thread = key ?: return
        if (mutable.value !is SaveState.Result) return
        val items = pending
        cancel()
        prepare(thread, items)
    }

    fun cancel() {
        job?.cancel()
        if (mutable.value is SaveState.Saving) return
        pending = emptyList()
        missing = emptySet()
        key = null
        mutable.value = null
    }
}
