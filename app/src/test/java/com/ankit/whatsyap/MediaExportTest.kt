package com.ankit.whatsyap

import androidx.room.Room
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MediaExportTest {
    private val app = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
    private val account = Account("web-test-export", "Test")
    private val key = ThreadKey(account.id, "chat")
    private val files = MediaFiles(app, account.id)
    private val spec = MediaSpec(MediaKind.Photo, "image/jpeg", "", 3, ticket = byteArrayOf(1).base64())
    private val row = Message(key.chatId, "a", 100, "Photo", "sender", Delivery.Incoming, media = spec)

    @After fun close() {
        files.file(row).delete()
        db.close()
    }

    @Test fun galleryOnlyIncludesLiveVisualMessagesInChronologicalOrder() {
        val video = row.copy(id = "video", media = spec.copy(kind = MediaKind.Video))
        val history = listOf(video, row.copy(id = "voice", media = spec.copy(kind = MediaKind.Voice)),
            row.copy(id = "deleted", revoked = true), row.copy(id = "expired", expiresAt = 101),
            row.copy(id = "document", media = spec.copy(kind = MediaKind.Document)), row)
        assertEquals(listOf(row, video), galleryItems(history, 101))
    }

    @Test fun summaryDeduplicatesAndExcludesOtherChatsWithoutFetching() = runBlocking {
        val saves = MediaSaves(app, this) { error("checking must stay local") }
        val file = files.file(row)
        file.parentFile!!.mkdirs()
        file.writeText("abc")
        val timestamp = file.lastModified()
        saves.prepare(key, listOf(row, row, row.copy(id = "b"), row.copy(chatId = "other"), row.copy(revoked = true)))
        saves.prepare(key, listOf(row))
        assertEquals(SaveState.Confirm(2, 6, 3), saves.state.first { it is SaveState.Confirm })
        saves.cancel()
        assertNull(saves.state.value)
        assertEquals(timestamp, file.lastModified())
    }

    @Test fun cannotDownloadSilentlyWhenCacheIsClearedAfterConfirmation() = runBlocking {
        val owner = AccountWriter(account, db.store(), SystemClock)
        db.store().receive(listOf(ChatEvent.Received(row, "Chat", false)), 101)
        val file = files.file(row)
        file.parentFile!!.mkdirs()
        file.writeText("abc")
        val saves = MediaSaves(app, this) { owner }
        saves.prepare(key, listOf(row))
        assertEquals(SaveState.Confirm(1, 3, 0), saves.state.first { it is SaveState.Confirm })
        file.delete()
        saves.save()
        assertEquals(SaveState.Result(0, 1), saves.state.first { it is SaveState.Result })
        saves.retry()
        assertEquals(SaveState.Confirm(1, 3, 3), saves.state.first { it is SaveState.Confirm })
        saves.cancel()
    }

    @Test fun cancellationStopsAnOwnedTransferAndDoesNotStartTheNext() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var attempts = 0
        val owner = AccountWriter(account, db.store(), SystemClock, object : ChatSignals {
            override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = false
            override suspend fun fetch(message: Message, ticket: ByteArray, path: String, progress: (Long) -> Unit): Boolean {
                attempts++
                started.complete(Unit)
                awaitCancellation()
            }
        })
        val rows = listOf(row, row.copy(id = "b"))
        db.store().receive(rows.map { ChatEvent.Received(it, "Chat", false) }, 101)
        val cache = files.file(row).parentFile!!
        ShadowStatFs.registerStats(cache, 524288, 262144, 262144)
        try {
            val saves = MediaSaves(app, this) { owner }
            saves.prepare(key, rows)
            saves.state.first { it is SaveState.Confirm }
            saves.save()
            saves.save()
            withTimeout(5000) { started.await() }
            saves.cancel()
            assertEquals(SaveState.Result(0, 0), saves.state.first { it is SaveState.Result })
            assertEquals(1, attempts)
            assertFalse(files.file(row).exists())
        } finally { ShadowStatFs.unregisterStats(cache) }
    }
}
