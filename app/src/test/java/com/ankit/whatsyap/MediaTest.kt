package com.ankit.whatsyap

import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MediaTest {
    private val app = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
    private val dao = db.store()
    private val account = Account("web-test", "Test")
    private val files = MediaFiles(app, account.id)
    private val chat = "123@g.us"

    private val cache = File(app.cacheDir, "received-" + account.id)

    @org.junit.Before fun setFreeSpace() {
        ShadowStatFs.registerStats(cache, 524288, 262144, 262144)
    }

    @After fun close() {
        ShadowStatFs.unregisterStats(cache)
        db.close()
    }

    private fun frame(kind: Int, code: Int = 0, size: Long = 3, extra: String = ""): ByteArray {
        val raw = ByteArrayOutputStream()
        DataOutputStream(raw).use { out ->
            out.writeInt(2)
            out.writeInt(1)
            out.writeByte(code or 32)
            out.writeByte(1)
            out.writeLong(100)
            out.writeLong(0)
            for (s in listOf(chat, "", "id", "42@lid", "Photo") + (if (code >= 20) listOf("q") else emptyList()) +
                listOf("image/jpeg", "../a.png", "caption", extra)) {
                val data = s.encodeToByteArray()
                out.writeInt(data.size)
                out.write(data)
            }
            out.writeInt(2)
            out.writeInt(0) // no embedded preview
            out.writeInt(107)
            out.writeByte(kind)
            out.writeLong(size)
            out.write(ByteArray(96) { 1 })
            out.write("/v".encodeToByteArray())
        }
        return raw.toByteArray()
    }

    @Test fun liveHistoryAndQuotedRecordsStayInSync() {
        for (type in MediaKind.entries) for (code in listOf(0, 1, 7, 8, 20, 21, 22, 23)) {
            val item = decodeBatch(frame(type.code, code))!!.single() as ChatEvent.Received
            val media = requireNotNull(item.message.media)
            assertEquals(type, media.kind)
            assertEquals(3L, media.size)
            assertEquals("a.png", media.name)
            assertEquals("caption", media.caption)
            assertFalse(media.toString().contains(requireNotNull(media.ticket)))
            assertEquals(code in 7..8 || code in 22..23, item.historical)
            assertEquals(code >= 20, item.message.quoteId != null)
            assertEquals(code in listOf(1, 8, 21, 23), item.message.mine)
        }
    }

    @Test fun traitsOfAFileArriveAndUnknownOnesAreSkipped() {
        val item = decodeBatch(frame(2, extra = "gif=1\nalbum=A1\nnew=x\nsound=3,dGlja2V0"))!!.single() as ChatEvent.Received
        assertEquals(MediaExtra(album = "A1", gif = true, sound = "3,dGlja2V0"), item.message.media!!.extra)
        val row = MediaCodecRoom().let { it.decode(it.encode(item.message.media)) }
        assertEquals(item.message.media!!.extra, row!!.extra)
    }

    @Test fun invalidFramesAndFilesFailClosed() = runBlocking {
        assertNull(decodeBatch(frame(1, 2)))
        assertNull(decodeBatch(frame(7)))
        assertNull(decodeBatch(frame(2, size = MEDIA_LIMIT + 1)))
        assertNull(decodeBatch(frame(2, size = 0)))
        val valid = frame(3)
        assertNull(decodeBatch(valid.copyOf(valid.size - 1)))
        assertEquals("attachment", safeMediaName("../.."))
        assertTrue(runCatching { copyLimited(ByteArray(0).inputStream(), ByteArrayOutputStream()) }.isFailure)
        assertTrue(runCatching { copyLimited(ByteArray(7).inputStream(), ByteArrayOutputStream(), 6) }.isFailure)
    }

    @Test fun replayCanRestoreAnOldLabelWithoutDuplicateAlerts() = runBlocking {
        val event = decodeBatch(frame(4))!!.single() as ChatEvent.Received
        val old = event.message.copy(media = null, text = "Audio message")
        dao.receive(listOf(event.copy(message = old)), 101)
        assertTrue(dao.receive(listOf(event), 102).isEmpty())
        assertEquals(event.message.media, dao.message(chat, "id")?.media)
        assertEquals(1, dao.find(chat)?.unread)
        assertEquals(64, MediaSpec(MediaKind.Voice, "", "", 1, preview = waveform(listOf(0, 100, 1))).previewBytes().size)
        assertEquals(0L, MediaCodecRoom().decode("{bad")?.size)
    }

    @Test fun revocationDuringTransferDiscardsEvenACompleteDownload() = runBlocking {
        dao.receive(decodeBatch(frame(2))!!, 101)
        val item = requireNotNull(dao.message(chat, "id"))
        val owner = AccountWriter(account, dao, SystemClock, object : ChatSignals {
            override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = false
            override suspend fun fetch(message: Message, ticket: ByteArray, path: String, progress: (Long) -> Unit): Boolean {
                File(path).writeText("abc")
                dao.receive(listOf(ChatEvent.Revoked(chat, "id", 110)), 111)
                return true
            }
        })
        assertTrue(runCatching { files.obtain(owner, chat, "id") }.isFailure)
        assertFalse(files.file(item).exists())
        assertNull(dao.message(chat, "id")?.media)
    }

    @Test fun attachmentReplyKeepsTheDraftAndCannotDispatchAfterRevoke() = runBlocking {
        val event = decodeBatch(frame(1))!!.single() as ChatEvent.Received
        dao.receive(listOf(event), 101)
        dao.saveDraft(chat, "unsent", "id")
        val file = File.createTempFile("pick", ".part", app.cacheDir).apply { writeText("abc") }
        val spec = MediaSpec(MediaKind.Video, "video/mp4", "clip.mp4", 3)
        files.queue(dao, chat, file, spec, "id")
        val pending = requireNotNull(dao.nextPending().first())
        assertEquals("id", pending.quoteId)
        assertTrue(pending.quote!!.contains("caption"))
        assertEquals("unsent", dao.find(chat)?.draft)
        assertNull(dao.find(chat)?.replyTo)
        dao.receive(listOf(ChatEvent.Revoked(chat, "id", 110)), 111)
        assertNull(dao.claimWebMessage(chat, pending.id))
        assertEquals(Delivery.Failed, dao.message(chat, pending.id)?.delivery)
        assertNull(dao.message(chat, pending.id)?.quote)
        dao.receive(listOf(ChatEvent.Revoked(chat, pending.id, 120)), 121)
        files.prune(dao)
    }

    @Test fun expiredCacheIsRemovedOnceEvenWhenResumingAfterSleep() = runBlocking {
        val event = decodeBatch(frame(3))!!.single() as ChatEvent.Received
        val expiring = event.message.copy(expiresAt = 500)
        dao.receive(listOf(event.copy(message = expiring)), 101)
        val cacheFile = files.file(expiring)
        cacheFile.parentFile!!.mkdirs()
        cacheFile.writeText("abc")
        files.expire(dao, 499)
        assertTrue(cacheFile.exists())
        assertFalse(expiring.canQuoteLive())
        files.expire(dao, 500)
        files.expire(dao, 501)
        assertFalse(cacheFile.exists())
        assertNull(dao.message(chat, "id"))
    }

    @Test fun outboxSurvivesRetryAndKeepsDraftAndAccountBoundaries() = runBlocking {
        dao.initialize(listOf(Chat(chat, "Friends", draft = "unsent") to emptyList()))
        val file = File.createTempFile("pick", ".part", app.cacheDir).apply { writeText("abc") }
        val spec = MediaSpec(MediaKind.Document, "text/plain", "notes.txt", 3, caption = "notes")
        files.queue(dao, chat, file, spec)
        val item = requireNotNull(dao.nextPending().first())
        assertFalse(file.exists())
        assertEquals(spec, item.media)
        assertEquals("unsent", dao.find(chat)?.draft)
        assertFalse(MediaFiles(app, "web-other").file(item).exists())
        dao.finish(chat, item.id, Delivery.Failed)
        dao.retry(chat, item.id)
        files.prune(dao, startup = true)
        assertEquals("abc", files.file(item).readText())
        assertEquals(spec, dao.claimWebMessage(chat, item.id)?.media)
        assertNull(dao.claimWebMessage(chat, item.id))
        dao.receive(listOf(ChatEvent.Revoked(chat, item.id, 123)), 124)
        files.prune(dao)
        assertFalse(files.file(item).exists())
    }

    @Test fun onlyValidatedWifiAllowsAutomaticDownloads() {
        val wifi = android.net.NetworkCapabilities.TRANSPORT_WIFI
        val cellular = android.net.NetworkCapabilities.TRANSPORT_CELLULAR
        val valid = android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED
        val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        val shadow = org.robolectric.Shadows.shadowOf(caps)
        assertFalse(allowsAutoDownload(shadow.addTransportType(wifi)))
        assertTrue(allowsAutoDownload(shadow.addCapability(valid)))
        assertFalse(allowsAutoDownload(shadow.addTransportType(cellular)))
        assertFalse(allowsAutoDownload(shadow.removeTransportType(wifi)))
    }

    @Test fun burstQueuesOnlySixteenReferencesAndStopsOnCancellation() = runBlocking {
        withTimeout(5000) {
            val callback = WebCallbacks(dao)
            val seen = mutableListOf<String>()
            val worker = launch(start = CoroutineStart.UNDISPATCHED) {
                callback.cacheWhileOnline { ref ->
                    seen.add(ref.id)
                    if (seen.size == 1) throw CancellationException("single file cancelled")
                    if (seen.size == 2) throw java.io.IOException("no space")
                }
            }
            val offer = checkNotNull(callback.downloads)
            repeat(1000) { offer(MessageRef(chat, it.toString())) }
            yield()
            // One handoff to the waiting consumer plus sixteen buffered references.
            assertEquals((0..16).map { it.toString() }, seen)
            worker.cancelAndJoin()
            assertNull(callback.downloads)
            offer(MessageRef(chat, "late"))
            assertEquals(17, seen.size)
        }
    }

    @Test fun optionalFailureCannotRejectCommittedMedia() = runBlocking {
        val callback = WebCallbacks(dao)
        callback.downloads = { throw IllegalStateException("cache unavailable") }
        assertTrue(callback.commit(frame(3)))
        assertNotNull(dao.message(chat, "id"))
        assertTrue(callback.commit(frame(3)))
    }

    @Test fun unavailableDatabaseStopsOnlyItsSession() {
        val callback = WebCallbacks(dao)
        val other = WebCallbacks()
        db.close()
        assertFalse(callback.commit(frame(3)))
        callback.update(3, 0, "")
        assertEquals(WebState.StorageFailure, callback.state.value)
        assertEquals(WebState.Offline, other.state.value)
    }

    @Test fun newAttachmentsAreQueuedOnceAfterCommitAndOldHistoryIsNot() = runBlocking {
        val callback = WebCallbacks(dao)
        val queue = kotlinx.coroutines.channels.Channel<MessageRef>(4)
        callback.downloads = { queue.trySend(it) }
        assertTrue(callback.commit(frame(3)))
        assertTrue(callback.commit(frame(3)))
        assertEquals(MessageRef(chat, "id"), queue.tryReceive().getOrNull())
        assertTrue(queue.tryReceive().isFailure)
        val refs = mutableListOf<MessageRef>()
        val event = decodeBatch(frame(3))!!.single() as ChatEvent.Received
        dao.receive(listOf(event.copy(message = event.message.copy(id = "old"), historical = true),
            event.copy(message = event.message.copy(id = "mine", delivery = Delivery.Sent))), 100 + RECENT_MEDIA_MS, refs)
        // One we sent from another phone is missing here just like a received one.
        assertEquals(listOf(MessageRef(chat, "mine")), refs)
    }

    @Test fun retentionSurvivesReopenAndIsScopedToAccountAndChat() = runBlocking {
        val day = 86_400_000L
        val now = SystemClock.now()
        val item = (decodeBatch(frame(3))!!.single() as ChatEvent.Received).message
        val group = files.file(item)
        val direct = files.file(item.copy(chatId = "456@s.whatsapp.net"))
        val other = MediaFiles(app, "web-other").file(item)
        listOf(group, direct, other).forEach {
            it.parentFile!!.mkdirs()
            it.writeText("abc")
            assertTrue(it.setLastModified(now))
        }
        val key = MediaCache.key(account.id, chat)
        assertEquals(7, MediaCache.days(app, key))
        MediaCache.setDays(app, key, 2)
        assertEquals(2, MediaCache.days(app, key))
        assertTrue(runCatching { MediaCache.setDays(app, key, 0) }.isFailure)
        MediaCache.sweep(app, now + 2 * day - 1)
        assertTrue(group.exists())
        MediaCache.hold(group)
        try {
            MediaCache.sweep(app, now + 2 * day)
            assertTrue(group.exists())
        } finally { MediaCache.release(group) }
        MediaCache.sweep(app, now + 2 * day)
        assertFalse(MediaFiles(app, account.id).file(item).exists())
        assertTrue(direct.exists() && other.exists())
        MediaCache.sweep(app, now + 7 * day)
        assertFalse(direct.exists() || other.exists())
    }

    @Test fun manualTapSharesInFlightTransferAndCancellationReleasesSlot() = runBlocking {
        val file = File(cache, "shared")
        val finish = CompletableDeferred<Unit>()
        var count = 0
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            MediaCache.obtain(file, true) { count++; finish.await(); file }
        }
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            MediaCache.obtain(file, false) { count++; file }
        }
        finish.complete(Unit)
        assertEquals(file, first.await())
        assertEquals(file, second.await())
        assertEquals(1, count)
        val stopped = launch(start = CoroutineStart.UNDISPATCHED) {
            MediaCache.obtain(file, true) { awaitCancellation() }
        }
        stopped.cancelAndJoin()
        assertEquals(file, MediaCache.obtain(file, true) { file })
    }

    @Test fun cacheBudgetPausesAutomationOnlyAndDoesNotEvictOutgoingOrSavedCopies() = runBlocking {
        val day = 86_400_000L
        val now = SystemClock.now()
        val item = (decodeBatch(frame(3))!!.single() as ChatEvent.Received).message
        val sent = files.file(item.copy(media = item.media!!.copy(ticket = null)))
        val saved = File(app.filesDir, "exported-copy")
        val download = files.file(item)
        listOf(sent, saved, download).forEach {
            it.parentFile!!.mkdirs()
            it.writeText("abc")
            assertTrue(it.setLastModified(now))
        }
        MediaCache.sweep(app, now)
        val limit = 500L * 1024 * 1024
        assertTrue(runCatching { MediaCache.reserve(app, cache, limit, true) { Unit } }.exceptionOrNull() is CacheFull)
        MediaCache.reserve(app, cache, limit, false) { assertTrue(download.exists()) }
        MediaCache.sweep(app, now + 7 * day)
        assertFalse(download.exists())
        assertEquals("abc", sent.readText())
        assertEquals("abc", saved.readText())
    }

    @Test fun globalSettingsRespectOverridesAndDisableOnlyAutomaticTransfers() = runBlocking {
        val key = MediaCache.key(account.id, chat)
        MediaCache.setDays(app, key, 7)
        MediaCache.setDays(app, null, 2)
        assertEquals(7, MediaCache.days(app, key))
        MediaCache.setDays(app, key, null)
        assertEquals(2, MediaCache.days(app, key))
        assertTrue(runCatching { MediaCache.setLimit(app, 0) }.isFailure)
        MediaCache.setLimit(app, 250)
        assertEquals(250, MediaCache.limit(app))
        MediaCache.setWifi(app, false)
        assertEquals(0, MediaCache.automaticLimit(app).first())
        assertTrue(runCatching { MediaCache.reserve(app, cache, 3, true) { Unit } }.isFailure)
        MediaCache.reserve(app, cache, 3, false) { Unit }
        MediaCache.setWifi(app, true)
        assertEquals(MediaCache.limit(app), MediaCache.automaticLimit(app).first())
    }

    @Test fun clearCancelsOnlyMatchingTransfersAndPreservesOpenFilesAndExports() = runBlocking {
        val event = decodeBatch(frame(3))!!.single() as ChatEvent.Received
        dao.receive(listOf(event), 110)
        val item = event.message
        val group = files.file(item)
        val other = files.file(item.copy(chatId = "other"))
        val sent = files.file(item.copy(media = item.media!!.copy(ticket = null)))
        val saved = File(app.filesDir, "copy")
        for (f in listOf(group, other, sent, saved)) {
            f.parentFile!!.mkdirs()
            f.writeText("abc")
        }
        val state = AccountState(account, true, dao.summaries().first())
        val usage = readStorage(app, listOf(state), true) { AccountWriter(account, dao, SystemClock) }
        assertEquals(6L, usage.bytes)
        assertEquals(3L, usage.chats.single().bytes)
        assertEquals(3L, usage.kinds[MediaKind.Document])
        val key = MediaCache.key(account.id, chat)
        MediaCache.hold(group)
        try { assertFalse(MediaCache.clear(app, key)) } finally { MediaCache.release(group) }
        assertTrue(group.exists())
        val pending = launch(start = CoroutineStart.UNDISPATCHED) {
            MediaCache.obtain(group, true) { awaitCancellation() }
        }
        assertTrue(MediaCache.clear(app, key))
        pending.join()
        assertTrue(pending.isCancelled)
        assertFalse(group.exists())
        assertTrue(other.exists())
        assertTrue(MediaCache.clear(app, null))
        assertFalse(other.exists())
        assertTrue(sent.exists() && saved.exists())
    }

    @Test fun queuedAutomaticDownloadCanBePromotedAndProgressEndsAfterVerification() = runBlocking {
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            MediaCache.obtain(File(cache, "one"), true) { awaitCancellation() }
        }
        val file = File(cache, "two")
        val queued = launch(start = CoroutineStart.UNDISPATCHED) {
            MediaCache.obtain(file, true) { error("promoted download ran twice") }
        }
        val state = MediaCache.observe(file) { file.exists() }
        assertEquals(DownloadState.Queued, state.first())
        withTimeout(5000) {
            MediaCache.obtain(file, false) {
                MediaCache.progress(file, 1, 4)
                assertEquals(DownloadState.Downloading(25), state.first())
                MediaCache.progress(file, 4, 4)
                assertEquals(DownloadState.Verifying, state.first())
                file.parentFile!!.mkdirs()
                file.writeText("done")
                file
            }
        }
        queued.join()
        assertTrue(queued.isCancelled)
        assertEquals(DownloadState.Ready, state.first())
        first.cancelAndJoin()
    }

    @Test fun manualDownloadSurvivesItsViewAndCanBeCancelledFromAnotherView() = runBlocking {
        val event = decodeBatch(frame(3))!!.single() as ChatEvent.Received
        dao.receive(listOf(event), 110)
        val entered = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val owner = AccountWriter(account, dao, SystemClock, object : ChatSignals {
            override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = false
            override suspend fun fetch(message: Message, ticket: ByteArray, path: String, progress: (Long) -> Unit): Boolean {
                entered.complete(Unit)
                try { awaitCancellation() } finally { stopped.complete(Unit) }
            }
        }, this)
        withTimeout(5000) {
            val caller = launch { files.request(owner, event.message) }
            entered.await()
            caller.cancelAndJoin()
            assertFalse(stopped.isCompleted)
            files.cancel(event.message)
            stopped.await()
        }
        assertFalse(files.file(event.message).exists())
    }

    @Test fun openingDoesNotExtendSevenDaysAndStaleFilesAreNeverReused() = runBlocking {
        dao.receive(decodeBatch(frame(3))!!, 110)
        val item = dao.message(chat, "id")!!
        val owner = AccountWriter(account, dao, SystemClock)
        val file = files.file(item)
        file.parentFile!!.mkdirs()
        file.writeText("abc")
        val day = 86_400_000L
        assertTrue(file.setLastModified(SystemClock.now() - day))
        val completed = file.lastModified()
        assertEquals(file, files.obtain(owner, chat, "id"))
        assertEquals(completed, file.lastModified())
        assertTrue(file.setLastModified(SystemClock.now() - 7 * day))
        assertTrue(runCatching { files.obtain(owner, chat, "id") }.isFailure)
        assertFalse(file.exists())
    }

    @Test fun failedDownloadNeverPublishedAndRevokeClearsTicketAndCache() = runBlocking {
        val events = requireNotNull(decodeBatch(frame(3)))
        dao.receive(events, 110)
        val item = requireNotNull(dao.message(chat, "id"))
        var calls = 0
        val owner = AccountWriter(account, dao, SystemClock, object : ChatSignals {
            override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = false
            override suspend fun fetch(message: Message, ticket: ByteArray, path: String, progress: (Long) -> Unit): Boolean {
                File(path).writeText("abc")
                return ++calls > 1
            }
        })
        ShadowStatFs.registerStats(cache, 524288, 0, 0)
        assertTrue(runCatching { files.obtain(owner, chat, "id") }.isFailure)
        assertEquals(0, calls)
        setFreeSpace()
        assertTrue(runCatching { files.obtain(owner, chat, "id") }.isFailure)
        assertEquals(1, calls)
        assertFalse(files.file(item).exists())
        repeat(2) { assertEquals("abc", files.obtain(owner, chat, "id").readText()) }
        assertEquals(2, calls)
        dao.receive(listOf(ChatEvent.Revoked(chat, "id", 115)) + events, 120)
        files.prune(dao)
        assertFalse(files.file(item).exists())
        assertNull(dao.message(chat, "id")?.media)
        assertTrue(runCatching { files.obtain(owner, chat, "id") }.isFailure)
    }

    @Test fun resolveMediaKindHandlesGalleryTypesAndPhotoQualityModes() {
        assertEquals(MediaKind.Photo, resolveMediaKind(null, "image/jpeg", PhotoQuality.Hd))
        assertEquals(MediaKind.Photo, resolveMediaKind(null, "image/png; charset=utf-8", PhotoQuality.Standard))
        assertEquals(MediaKind.Document, resolveMediaKind(null, "image/jpeg", PhotoQuality.Original))
        assertEquals(MediaKind.Document, resolveMediaKind(MediaKind.Photo, "image/webp", PhotoQuality.Original))
        assertEquals(MediaKind.Video, resolveMediaKind(null, "video/mp4", PhotoQuality.Original))
        assertEquals(MediaKind.Audio, resolveMediaKind(null, "audio/mpeg", PhotoQuality.Original))
        assertEquals(MediaKind.Document, resolveMediaKind(null, "application/pdf", PhotoQuality.Hd))
        assertEquals(MediaKind.Document, resolveMediaKind(null, null, PhotoQuality.Hd))
        assertEquals(MediaKind.Audio, resolveMediaKind(MediaKind.Audio, "application/octet-stream", PhotoQuality.Hd))
    }

    @Test fun cameraCaptureFileRejectsPathsOutsidePrivateDirAndStartupPruneRespectsAge() = runBlocking {
        val dir = File(app.cacheDir, "camera-capture").apply { mkdirs() }
        val now = SystemClock.now()
        val fresh = File(dir, "cam-photo-fresh.jpg").apply {
            writeText("img")
            assertTrue(setLastModified(now - 60_000))
        }
        val stale = File(dir, "cam-photo-stale.jpg").apply {
            writeText("old")
            assertTrue(setLastModified(now - CAMERA_TEMP_TTL_MS - 1))
        }
        val outside = File(app.cacheDir, "escape.jpg").apply { writeText("no") }
        try {
            assertEquals(fresh.canonicalFile, cameraCaptureFile(app, fresh.path))
            assertNull(cameraCaptureFile(app, null))
            assertNull(cameraCaptureFile(app, ""))
            assertNull(cameraCaptureFile(app, outside.path))
            assertNull(cameraCaptureFile(app, File(dir, "../escape.jpg").path))

            files.prune(dao, startup = false, now = now)
            assertTrue(fresh.exists() && stale.exists())
            files.prune(dao, startup = true, now = now)
            assertTrue(fresh.exists())
            assertFalse(stale.exists())
        } finally {
            fresh.delete()
            stale.delete()
            outside.delete()
        }
    }
}
