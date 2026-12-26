package com.ankit.whatsyap

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class MediaExportDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = app.contentResolver
    private val prefix = "test-${UUID.randomUUID()}"
    private val doc = MediaSpec(MediaKind.Document, "text/plain", "$prefix.txt", 3)

    @Test fun documentHandoffIsReadOnlyAndIsolated() = runBlocking {
        val source = File.createTempFile("original", ".part", app.cacheDir).apply { writeText("abc") }
        val preview = DocumentPreview(app)
        try {
            val intent = preview.prepare(source, doc)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
            assertEquals("text/plain", intent.type)
            val uri = requireNotNull(intent.data)
            assertEquals("content", uri.scheme)
            assertEquals("abc", resolver.openInputStream(uri)!!.bufferedReader().use { it.readText() })
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)!!.use {
                assertTrue(it.moveToFirst())
                assertEquals(doc.name, it.getString(0))
            }
            assertTrue(runCatching { FileProvider.getUriForFile(app, "${app.packageName}.documents", source) }.isFailure)
            preview.close()
            assertTrue(runCatching { resolver.openInputStream(uri)?.close() }.isFailure)
            assertEquals("abc", source.readText())
            assertTrue(runCatching { preview.prepare(source, doc.copy(name = "unsafe.APK")) }.isFailure)
        } finally { preview.close(); source.delete() }
    }

    @Test fun mixedOutcomeRetriesOnlyTheMissingItemAndLeavesExistingFilesAlone() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val db = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
        val account = Account("web-$prefix", "Test")
        val key = ThreadKey(account.id, "chat")
        val files = MediaFiles(app, account.id)
        val first = Message(key.chatId, "first", 101, "Document", "sender", Delivery.Incoming,
            media = doc.copy(ticket = byteArrayOf(1).base64()))
        val second = first.copy(id = "next", time = 102)
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        fun copies(): List<Uri> = resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?", arrayOf("$prefix%"), null)!!.use { cursor ->
            buildList { while (cursor.moveToNext()) add(android.content.ContentUris.withAppendedId(collection, cursor.getLong(0))) }
        }
        val owner = AccountWriter(account, db.store(), SystemClock)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val saves = MediaSaves(app, scope) { owner }
        try {
            db.store().receive(listOf(first, second).map { ChatEvent.Received(it, "Chat", false) }, 103)
            val source = files.file(first)
            source.parentFile!!.mkdirs()
            source.writeText("one")
            val original = exportCopy(app, source, doc, null) {}
            source.writeText("two")
            assertTrue(runCatching { exportCopy(app, source, doc, null) { error("revoked") } }.isFailure)
            assertEquals(listOf(original), copies())
            withContext(Dispatchers.Main) { saves.prepare(key, listOf(first, first, second)) }
            withTimeout(10000) {
                assertEquals(SaveState.Confirm(2, 6, 3), saves.state.first { it is SaveState.Confirm })
                withContext(Dispatchers.Main) { saves.save(); saves.save() }
                assertEquals(SaveState.Result(1, 1), saves.state.first { it is SaveState.Result })
                files.file(second).writeText("tri")
                withContext(Dispatchers.Main) { saves.retry() }
                assertEquals(SaveState.Confirm(1, 3, 0), saves.state.first { it is SaveState.Confirm })
                withContext(Dispatchers.Main) { saves.save() }
                assertEquals(SaveState.Result(1, 0), saves.state.first { it is SaveState.Result })
            }
            assertEquals(listOf("one", "tri", "two"), copies().map { uri ->
                resolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            }.sorted())
            assertEquals("two", source.readText())
        } finally {
            scope.cancel()
            copies().forEach { resolver.delete(it, null, null) }
            files.file(first).delete()
            files.file(second).delete()
            db.close()
        }
    }
}
