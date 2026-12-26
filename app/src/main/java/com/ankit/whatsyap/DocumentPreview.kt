package com.ankit.whatsyap

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.*

class DocumentProvider : FileProvider()

// The only shared directory is a private handoff area. Neither sent files nor the received
// cache can be addressed through this provider. A fresh name prevents stale URI grants.
internal class DocumentPreview(private val context: Context) {
    private val dir = File(context.cacheDir, "open-documents")
    private var current: File? = null

    suspend fun prepare(file: File, spec: MediaSpec): Intent = withContext(Dispatchers.IO) {
        val type = spec.exportType()
        val name = spec.exportName()
        require(spec.kind == MediaKind.Document && spec.size in 1..MEDIA_LIMIT)
        require(type != "application/vnd.android.package-archive" && !name.endsWith(".apk", true))
        dir.mkdirs()
        val suffix = name.substringAfterLast('.', "").takeIf { it.matches(Regex("[a-zA-Z0-9]{1,12}")) }
        val target = File.createTempFile("view-", suffix?.let { ".$it" } ?: ".bin", dir)
        current = target
        file.inputStream().use { input ->
            target.outputStream().use { output -> check(copyLimited(input, output, spec.size) == spec.size) }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.documents", target, name)
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    suspend fun close() = withContext(Dispatchers.IO + NonCancellable) {
        current?.delete()
        current = null
    }
}
