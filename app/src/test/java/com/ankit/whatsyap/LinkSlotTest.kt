package com.ankit.whatsyap

import androidx.room.Room
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LinkSlotTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val databases = mutableListOf<AccountDatabase>()
    private val chat = "123@g.us"

    @After fun close() = databases.forEach { it.close() }

    private inner class Fake(index: Int, override val exits: GroupExits? = null) : WebConnection {
        override val accountId = "web-$index-" + "a".repeat(64)
        override val store = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
            .also { databases.add(it) }.store()
        val callbacks = WebCallbacks(store).apply { update(0, 0, "a".repeat(64)) }
        override val state = callbacks.state
        var starts = 0
        var sends = 0
        var logouts = 0
        val pairCodes = mutableListOf<String>()
        var pairCodeCancels = 0
        var result = Submission.Unknown
        override suspend fun start(): Boolean { starts++; return true }
        override suspend fun pairCode(phone: String): Boolean { pairCodes.add(phone); return true }
        override suspend fun cancelPairCode(): Boolean { pairCodeCancels++; return true }
        val presence = mutableListOf<Int>()
        override suspend fun network(action: Int): Boolean { presence.add(action); return true }
        override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = true
        val stopped = mutableListOf<String>()
        override val followed = FollowedChats(wait = 0, pause = 0) { chat, action ->
            if (action == ChatAction.Unsubscribe && state.value == WebState.Online) stopped.add(chat) else action == ChatAction.Subscribe
        }
        override suspend fun alias(chat: String): String? = null
        override suspend fun setting(key: String, value: String, photo: ByteArray): String? = null
        override suspend fun unlink(): Shutdown { logouts++; return Shutdown.LocalOnly }
        override suspend fun submit(key: ThreadKey, id: String): Submission {
            assertEquals(ThreadKey(accountId, chat), key)
            val item = checkNotNull(store.claimWebMessage(chat, id))
            sends++
            if (result == Submission.Rejected) store.resolveWebMessage(chat, id, item.text, Delivery.Pending)
            return result
        }
        suspend fun incoming() {
            store.receive(listOf(ChatEvent.Received(
                Message(chat, "in", 1, "hello", "sender", Delivery.Incoming), "Group", true)), 2)
        }
    }

    @Test fun readOnlyGroupCannotQueueAMessageOrClearAnExistingDraft() = runBlocking {
        val exits = GroupExits(java.io.File(app.cacheDir, "group-" + java.util.UUID.randomUUID()))
        val web = Fake(0, exits)
        web.store.insertChat(Chat(chat, "Garden", groupChat = true, draft = "saved"))
        val writer = AccountWriter(Account(web.accountId, "A"), web.store, SystemClock, web)
        val key = ThreadKey(web.accountId, chat)
        val pending = CompletableDeferred<Boolean>()
        val leave = launch(start = CoroutineStart.UNDISPATCHED) { exits.leave(chat) { pending.await() } }
        suspend fun assertBlocked() {
            try {
                writer.send(key, "no", null)
                fail("Queued a message for a read-only group")
            } catch (_: IllegalStateException) { }
            assertNull(web.store.nextPending().first())
            assertEquals("saved", web.store.find(chat)?.draft)
        }
        try {
            assertBlocked()
        } finally {
            pending.complete(true)
            leave.join()
        }
        assertBlocked()
        exits.rejoined(chat)
        writer.send(key, "back", null)
        assertEquals("back", web.store.nextPending().first()?.text)
    }

    @Test fun qrIsReadableAndNeverIncludedInStateDescription() {
        val payload = "sample,public,temporary,code"
        assertFalse(WebState.Pairing(payload, 123).toString().contains(payload))
        assertNull(renderCode(""))
        val bitmap = checkNotNull(renderCode(payload))
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val src = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
        assertEquals(payload, QRCodeReader().decode(BinaryBitmap(HybridBinarizer(src))).text)
    }

    @Test fun switchGuardIgnoresStartupOfflineAndRepeatedSignals() {
        val gate = SwitchGate(1000)
        assertFalse(gate.accept(4999, true))
        assertFalse(gate.accept(5000, false))
        assertTrue(gate.accept(5000, true))
        assertFalse(gate.accept(24999, true))
        assertTrue(gate.accept(25000, true))
    }

    @Test fun visibleHostAnnouncesOncePerOnlineConnection() = runBlocking {
        val web = Fake(0)
        val host = WebHost(app, this)
        val activity = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).get()
        val observer = launch { host.observe(web, AccountWriter(Account(web.accountId, "Test"), web.store, SystemClock, web)) }
        host.onActivityStarted(activity)
        yield()
        assertTrue(web.presence.isEmpty())
        web.callbacks.update(3, 0, "")
        withTimeout(5000) { while (web.presence.size < 1) delay(10) }
        web.callbacks.update(4, 0, "")
        host.onActivityStopped(activity)
        delay(50)
        host.onActivityStarted(activity)
        web.callbacks.update(3, 0, "")
        withTimeout(5000) { while (web.presence.size < 2) delay(10) }
        observer.cancelAndJoin()
        assertEquals(listOf(1, 1), web.presence)
    }

    @Test fun aChatClosedOfflineIsLetGoOnceWeAreBackEvenInTheBackground() = runBlocking {
        val web = Fake(0)
        web.followed.follow("5@g.us")
        web.followed.leave("5@g.us") { true }
        assertEquals(setOf("5@g.us"), web.followed.waiting)
        val observer = launch { WebHost(app, this).observe(web, AccountWriter(Account(web.accountId, "Test"), web.store, SystemClock, web)) }
        yield()
        assertTrue(web.stopped.isEmpty())
        web.callbacks.update(3, 0, "")
        withTimeout(5000) { while (web.stopped.isEmpty()) delay(10) }
        observer.cancelAndJoin()
        assertEquals(listOf("5@g.us"), web.stopped)
        assertTrue(web.presence.isEmpty())
    }

    @Test fun awayWaitsAndAQuickReturnSendsNothing() = runBlocking {
        val web = Fake(0)
        val visible = MutableStateFlow(true)
        val follower = launch { web.followVisibility(visible, awayAfterMs = 300) }
        withTimeout(5000) { while (web.presence != listOf(1)) delay(10) }
        visible.value = false
        delay(50)
        visible.value = true
        delay(600)
        assertEquals(listOf(1), web.presence)
        visible.value = false
        withTimeout(5000) { while (web.presence != listOf(1, 0)) delay(10) }
        follower.cancelAndJoin()
    }

    @Test fun signedOutSlotIsRemovableAndThenLinksAgain() = runBlocking {
        withTimeout(15000) {
            val web = Fake(2)
            var blocked = true
            var retired = 0
            var allowed = false
            val slot = LinkSlot(app, 2, this, (app as WebApp).host, retire = { retired++; allowed }) { block ->
                if (blocked) throw SlotBlocked()
                block(web)
            }
            slot.open(false)
            slot.status.first { it.phase == LinkPhase.Blocked }
            slot.open(false)
            assertEquals(LinkPhase.Blocked, slot.status.value.phase)
            val filters = (app as WebApp).filters
            filters.change(emptyList()) { it.with(ChatFilter("own/gone", "Mine", always = setOf(ThreadKey(web.accountId, chat)))) }
            fun picked() = filters.state.value.single { it.id == "own/gone" }.always.size
            slot.remove()
            slot.status.first { it.phase == LinkPhase.Blocked }
            assertEquals(1, retired)
            assertEquals(1, picked())
            allowed = true
            blocked = false
            slot.remove()
            slot.remove()
            slot.status.first { it.phase == LinkPhase.Empty }
            assertEquals(2, retired)
            assertEquals(0, picked())
            slot.remove()
            assertEquals(2, retired)
            slot.open(false)
            web.callbacks.update(3, 0, "")
            slot.status.first { it.phase == LinkPhase.Online }
            assertSame(web, slot.onlineSession(web.accountId))
            assertNull(slot.onlineSession("another-account"))
            web.callbacks.update(4, 0, "")
            assertNull(slot.onlineSession(web.accountId))
            web.callbacks.update(3, 0, "")
            slot.stop(true)
            assertNull(slot.onlineSession(web.accountId))
            slot.status.first { it.phase == LinkPhase.LocalOnly }
        }
        Unit
    }

    @Test fun signedOutRestoreNeverTurnsIntoAStartupFailure() = runBlocking {
        withTimeout(10000) {
            val dir = java.io.File(app.noBackupFilesDir, "web-3").apply { mkdirs() }
            java.io.File(dir, "session.db").createNewFile()
            repeat(3) {
                val slot = LinkSlot(app, 3, this) { throw SlotBlocked() }
                slot.open(true)
                assertEquals(LinkPhase.Blocked, slot.status.first { it.phase != LinkPhase.Opening }.phase)
            }
        }
    }

    @Test fun presenceFailureDoesNotCancelVisibilityOrSwallowCancellation() = runBlocking {
        val original = Fake(0)
        val web = object : WebConnection by original {
            override suspend fun network(action: Int): Boolean {
                if (action == 1) throw SecurityException()
                return original.network(action)
            }
        }
        val visible = MutableStateFlow(true)
        val follower = launch(start = CoroutineStart.UNDISPATCHED) { web.followVisibility(visible, 0) }
        yield()
        visible.value = false
        withTimeout(5000) { while (original.presence.isEmpty()) yield() }
        follower.cancelAndJoin()
        assertEquals(listOf(0), original.presence)
        assertThrows(CancellationException::class.java) {
            optionalWork("cancel") { throw CancellationException() }
        }
        Unit
    }

    @Test fun interruptedRestoresPauseUntilManualRetryReadsTheInbox() = runBlocking {
        withTimeout(10000) {
            val dir = java.io.File(app.noBackupFilesDir, "web-2").apply { mkdirs() }
            java.io.File(dir, "session.db").createNewFile()
            var attempts = 0
            val web = Fake(2)
            web.callbacks.update(1, 0, "a".repeat(64))
            repeat(3) {
                val slot = LinkSlot(app, 2, this) { attempts++; error("startup failure") }
                slot.open(true)
                slot.status.first { it.phase == LinkPhase.Failed }
            }
            assertEquals(2, attempts)
            val retry = LinkSlot(app, 2, this) { it(web) }
            retry.open(false)
            retry.inbox.first { it != null }
            assertFalse(java.io.File(dir, "opening").exists())
            web.callbacks.update(9, 0, "")
            retry.status.first { it.phase == LinkPhase.Failed }
        }
        Unit
    }

    @Test fun oneBrokenInboxLeavesOtherAccountReceiving() = runBlocking {
        withTimeout(10000) {
            val broken = Fake(0)
            val healthy = Fake(1)
            val a = LinkSlot(app, 0, this) { it(broken) }
            val b = LinkSlot(app, 1, this) { it(healthy) }
            listOf(broken, healthy).forEach { it.callbacks.update(3, 0, "") }
            a.open(false)
            b.open(false)
            a.inbox.first { it != null }
            b.inbox.first { it != null }
            broken.callbacks.update(6, 0, "")
            a.status.first { it.phase == LinkPhase.Failed }
            assertNull(a.writer)
            assertNull(a.inbox.value)
            healthy.incoming()
            b.inbox.first { it?.summaries?.isNotEmpty() == true }
            assertEquals(1, healthy.starts)
            healthy.callbacks.update(9, 0, "")
            b.status.first { it.phase == LinkPhase.Failed }
        }
        Unit
    }

    @Test fun stoppedRunnerReopensUntilThreeSessionsInARowNeverConnect() = runBlocking {
        withTimeout(10000) {
            val first = Fake(0)
            val restored = Fake(0)
            val until = SystemClock.now() + 60000
            var opens = 0
            val slot = LinkSlot(app, 0, this) { block ->
                val web = if (++opens == 1) first else restored
                web.callbacks.update(1, 0, "a".repeat(64))
                block(web)
            }
            slot.open(false)
            slot.inbox.first { it != null }
            first.callbacks.update(9, until, "")
            slot.inbox.first { it != null && restored.starts == 1 }
            restored.callbacks.update(9, until, "")
            slot.status.first { it.phase == LinkPhase.Failed }
            assertEquals(3, opens)
        }
    }

    @Test fun aSessionThatConnectedStartsTheReopenCountAgain() = runBlocking {
        withTimeout(10000) {
            val until = SystemClock.now() + 60000
            val sessions = List(5) { Fake(0) }
            var opens = 0
            val slot = LinkSlot(app, 0, this) { block ->
                val web = sessions[opens++]
                web.callbacks.update(1, 0, "a".repeat(64))
                block(web)
            }
            slot.open(false)
            for ((index, web) in sessions.withIndex()) {
                slot.inbox.first { it != null && web.starts == 1 }
                if (index == 1) {
                    web.callbacks.update(3, 0, "")
                    slot.status.first { it.phase == LinkPhase.Online }
                }
                web.callbacks.update(9, until, "")
            }
            slot.status.first { it.phase == LinkPhase.Failed }
            assertEquals(5, opens)
        }
    }

    @Test fun aSendRefusedByADroppedConnectionGoesOutOnTheSecondTry() = runBlocking {
        withTimeout(10000) {
            val base = Fake(0)
            val web = object : WebConnection by base {
                override suspend fun submit(key: ThreadKey, id: String): Submission {
                    base.result = if (base.sends == 0) Submission.Rejected else Submission.Submitted
                    return base.submit(key, id)
                }
            }
            web.store.insertChat(Chat(chat, "Group", groupChat = true))
            base.callbacks.update(3, 0, "")
            web.store.append(Message(chat, "out", 1, "hello", "You", Delivery.Pending))
            val lanes = launch { web.deliverMessages() }
            withTimeout(8000) { while (base.sends < 2) delay(20) }
            lanes.cancelAndJoin()
            assertEquals(Delivery.Unconfirmed, web.store.message(chat, "out")?.delivery)
        }
    }

    @Test fun aNetworkThatComesBackWakesTheConnection() = runBlocking {
        val manager = app.getSystemService(android.net.ConnectivityManager::class.java)
        val shadow = org.robolectric.Shadows.shadowOf(manager)
        shadow.setDefaultNetworkActive(false)
        shadow.setActiveNetworkInfo(null) // Started in airplane mode.
        val web = Fake(0)
        val writer = AccountWriter(Account(web.accountId, "A"), web.store, SystemClock, web)
        val parent = Job(coroutineContext.job)
        val host = WebHost(app, CoroutineScope(coroutineContext + parent))
        val observer = launch { host.observe(web, writer) }
        host.watch(flowOf(listOf(AccountState(writer.account, false, emptyList()))), flowOf(false))
        withTimeout(5000) { while (shadow.networkCallbacks.isEmpty()) delay(10) }
        val callback = shadow.networkCallbacks.single()
        suspend fun appears(id: Int) {
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(30))
            callback.onAvailable(org.robolectric.shadows.ShadowNetwork.newInstance(id))
            delay(100)
        }
        // Not linked yet: a new network must not disturb pairing.
        appears(1)
        assertTrue(web.presence.isEmpty())
        web.callbacks.update(1, 0, "a".repeat(64))
        appears(2)
        web.callbacks.update(4, 0, "")
        appears(3)
        appears(3) // The same network again says nothing new.
        observer.cancelAndJoin()
        parent.cancelAndJoin()
        assertEquals(listOf(2, 2), web.presence)
    }

    @Test fun aSlowUploadDoesNotHoldUpText() = runBlocking {
        withTimeout(10000) {
            val base = Fake(0)
            val web = object : WebConnection by base {
                val order = mutableListOf<String>()
                val upload = CompletableDeferred<Unit>()
                override suspend fun submit(key: ThreadKey, id: String): Submission {
                    val item = checkNotNull(store.claimWebMessage(key.chatId, id))
                    if (item.media != null) upload.await()
                    order.add(item.id)
                    store.resolveWebMessage(key.chatId, id, item.text, Delivery.Sent)
                    return Submission.Submitted
                }
            }
            web.store.insertChat(Chat(chat, "Group", groupChat = true))
            base.callbacks.update(3, 0, "")
            fun row(id: String, media: MediaSpec? = null) =
                Message(chat, id, 1, id, "You", Delivery.Pending, media = media)
            web.store.append(row("video", MediaSpec(MediaKind.Video, "video/mp4", "v", 3)))
            web.store.append(row("first"))
            web.store.append(row("second"))
            val lanes = launch { web.deliverMessages() }
            web.store.history(chat, 10).first { rows -> rows.count { it.delivery == Delivery.Sent } == 2 }
            assertEquals(listOf("first", "second"), web.order)
            web.upload.complete(Unit)
            web.store.history(chat, 10).first { rows -> rows.all { it.delivery == Delivery.Sent } }
            lanes.cancelAndJoin()
        }
    }

    @Test fun updateRequiredSurvivesLateExitWithoutLoggingOut() = runBlocking {
        withTimeout(10000) {
            val web = Fake(0)
            val slot = LinkSlot(app, 0, this) { it(web) }
            slot.open(false)
            web.callbacks.update(10, 0, "")
            web.callbacks.update(9, Long.MAX_VALUE, "")
            slot.status.first { it.phase == LinkPhase.Outdated }
            assertEquals(0, web.logouts)
            assertNull(slot.writer)
        }
    }

    @Test fun verifiedAliasesAndOutOfOrderReceiptsShareOnlyOneAccount() = runBlocking {
        val first = Fake(0)
        val other = Fake(1)
        val phone = "12025550101@s.whatsapp.net"
        val lid = "456@lid"
        val item = Message(lid, "out", 1, "hello", "me", Delivery.Unconfirmed)
        for (web in listOf(first, other)) {
            web.store.insertChat(Chat(lid, "Test"))
            web.store.append(item)
        }
        val writer = AccountWriter(Account(first.accountId, "A"), first.store, SystemClock) { lid }
        assertEquals(lid, writer.openDirect("+12025550101").chatId)
        fun frame(kind: Int, alias: String = lid): ByteArray {
            val bytes = java.io.ByteArrayOutputStream()
            java.io.DataOutputStream(bytes).use { out ->
                out.writeInt(2)
                out.writeInt(1)
                out.writeByte(kind)
                out.writeByte(0)
                out.writeLong(0)
                out.writeLong(0)
                for (value in listOf(phone, alias, "out", "", "")) {
                    out.writeInt(value.length)
                    out.writeBytes(value)
                }
            }
            return bytes.toByteArray()
        }
        assertFalse(first.callbacks.commit(frame(3, "12@g.us")))
        for ((code, level) in listOf(3 to Delivery.Sent, 4 to Delivery.Delivered, 5 to Delivery.Read,
            4 to Delivery.Read, 3 to Delivery.Read, 6 to Delivery.Read)) {
            assertTrue(first.callbacks.commit(frame(code)))
            assertEquals(level, first.store.message(lid, "out")?.delivery)
        }
        assertEquals(item, other.store.message(lid, "out"))
        first.store.receive(listOf(ChatEvent.Received(item.copy(chatId = phone, id = "in",
            delivery = Delivery.Incoming), "sender", false, lid)), 2)
        assertEquals(lid, first.store.summaries().first().single().chat.id)
        assertNotNull(first.store.message(lid, "in"))
        first.store.receive(listOf(ChatEvent.Revoked(phone, "out", 3, alias = lid)), 3)
        assertTrue(first.store.message(lid, "out")!!.revoked)
        assertTrue(first.callbacks.commit(frame(5)))
        assertTrue(first.store.message(lid, "out")!!.text.isEmpty())
    }

    @Test fun startingDirectChatIsLocalAndIdempotent() = runBlocking {
        val web = Fake(2)
        val owner = AccountWriter(Account(web.accountId, "Test"), web.store, SystemClock)
        for (invalid in listOf("", "00123456789", "+001234567", "+12345", "+1234567890123456", "+1234@g.us")) {
            assertNull(internationalNumber(invalid))
        }
        val key = owner.openDirect("+1 202-555-0101")
        assertEquals(ThreadKey(web.accountId, "12025550101@s.whatsapp.net"), key)
        web.store.saveDraft(key.chatId, "draft", null)
        assertEquals(key, owner.openDirect("+12025550101"))
        assertEquals("draft", web.store.summaries().first().single().chat.draft)
        assertNull(web.store.nextPending().first())
        assertEquals(0, web.sends)
    }

    @Test fun startupOnlyConnectsRestoredIdentities() = runBlocking {
        withTimeout(10000) {
            val marker = java.io.File(app.noBackupFilesDir, "web-3/session.db")
            check(marker.parentFile!!.mkdirs() && marker.createNewFile())
            val web = Fake(3)
            val slot = LinkSlot(app, 3, this) { it(web) }
            slot.open(restoreOnly = true)
            slot.status.first { it.phase == LinkPhase.Empty }
            assertEquals(0, web.starts)
            assertNull(slot.writer)
            web.callbacks.update(1, 0, "a".repeat(64))
            slot.open(restoreOnly = true)
            slot.inbox.first { it?.account?.id == web.accountId }
            assertEquals(1, web.starts)
            slot.stop(false)
            assertNotNull(slot.writer)
            slot.stop(true)
            slot.status.first { it.phase == LinkPhase.LocalOnly }
        }
        Unit
    }

    @Test fun temporaryLimitKeepsInboxAndRunnerExitDoesNotHang() = runBlocking {
        withTimeout(10000) {
            val web = Fake(1)
            val slot = LinkSlot(app, 1, this) { it(web) }
            web.callbacks.update(3, 0, "")
            slot.open(false)
            slot.inbox.first { it?.online == true }
            web.callbacks.update(5, SystemClock.now() + 60000, "")
            slot.inbox.first { it?.online == false }
            assertNotNull(slot.writer)
            web.callbacks.update(3, 0, "")
            slot.inbox.first { it?.online == true }
            web.callbacks.update(9, 0, "")
            slot.status.first { it.phase == LinkPhase.Failed }
            assertNull(slot.writer)
        }
        Unit
    }

    @Test fun cancelledPairingAndExpiredCodesNeverPublishAnInbox() = runBlocking {
        withTimeout(10000) {
            val web = Fake(0)
            val slot = LinkSlot(app, 0, this) { it(web) }
            slot.open(false)
            slot.open(false)
            yield()
            web.callbacks.update(2, 100, "test")
            slot.status.first { it.phase == LinkPhase.Pairing }
            slot.stop(false)
            slot.status.first { it.phase == LinkPhase.Empty }
            assertNull(slot.status.value.qr)
            assertNull(slot.inbox.value)
            assertEquals(1, web.starts)
            assertEquals(0, web.logouts)
            slot.open(false)
            slot.status.first { it.phase == LinkPhase.Pairing }
            web.callbacks.update(8, 0, "")
            web.callbacks.update(3, 0, "")
            slot.status.first { it.phase == LinkPhase.Failed }
            assertNull(slot.writer)
        }
    }

    @Test fun pairedReconnectAndOfflineQueueRemainScopedAcrossUnlink() = runBlocking {
        withTimeout(15000) {
            val a = Fake(0)
            val b = Fake(1)
            val first = LinkSlot(app, 0, this, (app as WebApp).host) { it(a) }
            val second = LinkSlot(app, 1, this) { it(b) }
            first.open(false)
            second.open(false)
            a.callbacks.update(2, 100, "test")
            first.status.first { it.phase == LinkPhase.Pairing }
            assertNull(first.writer)
            a.callbacks.update(7, 0, "")
            a.callbacks.update(4, 0, "")
            b.callbacks.update(3, 0, "")
            a.incoming()
            b.incoming()
            first.inbox.first { it?.summaries?.size == 1 && !it.online }
            second.inbox.first { it?.summaries?.size == 1 && it.online }
            val owner = checkNotNull(first.writer)
            assertThrows(IllegalArgumentException::class.java) {
                AccountSession(owner.account, a.store, PreviewTransport)
            }
            val key = ThreadKey(a.accountId, chat)
            for ((target, body, quote) in listOf(
                Triple(key.copy(accountId = b.accountId), "wrong", null),
                Triple(key, "reply", "in"), Triple(key, "é".repeat(32769), null)
            )) {
                try { owner.send(target, body, quote); fail("Invalid send queued") }
                catch (_: IllegalArgumentException) { }
            }
            owner.send(key, "offline", null)
            val pending = checkNotNull(a.store.nextPending().first())
            assertEquals(0, a.sends)
            a.callbacks.update(3, 0, "")
            a.store.history(chat, 10).first { rows -> rows.any { it.delivery == Delivery.Unconfirmed } }
            a.callbacks.update(4, 0, "")
            first.status.first { it.phase == LinkPhase.Offline }
            a.callbacks.update(3, 0, "")
            first.status.first { it.phase == LinkPhase.Online }
            a.result = Submission.Rejected
            owner.send(key, "second", null)
            a.store.history(chat, 10).first { rows -> rows.any { it.delivery == Delivery.Failed } }
            assertEquals(3, a.sends) // Tried once more by itself before giving up.
            assertEquals(Delivery.Unconfirmed, a.store.message(chat, pending.id)?.delivery)
            assertEquals(0, b.sends)
            val filters = (app as WebApp).filters
            filters.change(emptyList()) { it.with(ChatFilter("own/test", "Mine", always = setOf(key, key.copy(accountId = b.accountId)))) }
            first.stop(true)
            first.stop(true)
            first.status.first { it.phase == LinkPhase.LocalOnly }
            assertEquals(1, a.logouts)
            assertEquals(setOf(key.copy(accountId = b.accountId)), filters.state.value.first().always)
            assertNull(first.inbox.value)
            assertNotNull(second.writer)
            b.callbacks.update(5, Long.MAX_VALUE, "")
            b.callbacks.update(3, 0, "")
            second.status.first { it.phase == LinkPhase.Blocked }
            assertNull(second.inbox.value)
        }
        Unit
    }

    @Test fun inboxModelStartsEmptyWithoutSampleAccounts() = runBlocking {
        val model = InboxModel(app)
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        val deadline = System.currentTimeMillis() + 5000
        while (model.linked.links.value.any { it.phase == LinkPhase.Opening } && System.currentTimeMillis() < deadline) {
            main.idle()
            Thread.sleep(10)
        }
        main.idle()
        val phases = model.linked.links.value
        assertEquals(4, phases.size)
        assertTrue(phases.all { it.phase == LinkPhase.Empty })
        assertTrue(model.accounts.value.isEmpty())
    }

    @Test fun pairCodeFlowPreservesCodeAcrossQrRotationsAndIgnoresPostAuthCalls() = runBlocking {
        assertEquals("12025550101", pairingPhoneDigits("+1 (202) 555-0101"))
        assertNull(pairingPhoneDigits("2025550101"))
        assertNull(pairingPhoneDigits("+01234567"))
        assertEquals("ABCD-1234", formatPairCode("ABCD1234"))
        assertFalse(WebState.Pairing("qr", 100, pairCode = "ABCD1234", pairCodeExpiresAt = 200)
            .toString().contains("ABCD1234"))

        withTimeout(10000) {
            val web = Fake(0)
            val slot = LinkSlot(app, 0, this) { it(web) }
            slot.open(restoreOnly = false, pairPhone = "12025550101")
            withTimeout(5000) { while (web.pairCodes.isEmpty()) delay(10) }
            assertEquals(listOf("12025550101"), web.pairCodes)

            web.callbacks.update(2, 100, "qr-1")
            web.callbacks.update(11, 500, "ABCD1234")
            // QR rotation must not overwrite the displayed pair code.
            web.callbacks.update(2, 200, "qr-2")
            val rotated = slot.status.first { it.qr?.code == "qr-2" }.qr!!
            assertEquals("ABCD1234", rotated.pairCode)
            assertEquals(500L, rotated.pairCodeExpiresAt)
            assertFalse(rotated.qrExhausted)

            // Non-disconnecting QR exhaustion keeps the pair code live.
            web.callbacks.update(14, 0, "")
            val qrDone = slot.status.first { it.qr?.qrExhausted == true }.qr!!
            assertEquals("", qrDone.code)
            assertEquals("ABCD1234", qrDone.pairCode)

            // Server error maps cleanly and clear resets it before retry.
            web.callbacks.update(12, 1, "")
            assertEquals(PairCodeIssue.Throttled, slot.status.first { it.qr?.pairCodeIssue == PairCodeIssue.Throttled }.qr?.pairCodeIssue)
            web.callbacks.update(12, 2, "")
            assertEquals(PairCodeIssue.Unavailable, slot.status.first { it.qr?.pairCodeIssue == PairCodeIssue.Unavailable }.qr?.pairCodeIssue)
            web.callbacks.update(13, 0, "")
            assertEquals(PairCodeIssue.Expired, slot.status.first { it.qr?.pairCodeIssue == PairCodeIssue.Expired }.qr?.pairCodeIssue)
            web.callbacks.update(15, 0, "")
            assertNull(slot.status.first { it.qr?.pairCodeIssue == null }.qr?.pairCode)

            // A socket drop after a pair code was issued must say so on reconnect instead of spinning.
            web.callbacks.update(11, 900, "WXYZ5678")
            slot.status.first { it.qr?.pairCode == "WXYZ5678" }
            web.callbacks.update(4, 0, "")
            slot.status.first { it.phase == LinkPhase.Opening }
            web.callbacks.update(2, 950, "qr-3")
            val reconnected = slot.status.first { it.qr?.code == "qr-3" }.qr!!
            assertNull(reconnected.pairCode)
            assertEquals(PairCodeIssue.Interrupted, reconnected.pairCodeIssue)

            slot.requestPairCode("12025550199")
            withTimeout(5000) { while (web.pairCodes.size < 2) delay(10) }
            assertEquals("12025550199", web.pairCodes.last())

            slot.cancelPairCode()
            withTimeout(5000) { while (web.pairCodeCancels < 1) delay(10) }

            // Once authenticated, pair-code commands are ignored and saved becomes true.
            web.callbacks.update(3, 0, "")
            assertTrue(slot.status.first { it.phase == LinkPhase.Online }.saved)
            slot.requestPairCode("12025550100")
            slot.cancelPairCode()
            delay(50)
            assertEquals(2, web.pairCodes.size)
            assertEquals(1, web.pairCodeCancels)

            slot.stop(true)
            assertFalse(slot.status.first { it.phase == LinkPhase.LocalOnly }.saved)
        }
        Unit
    }

    @Test fun earlyPairModeSwitchesBeforeSessionOpensApplyLatestChoiceAndTrackSavedState() = runBlocking {
        withTimeout(10000) {
            val gate = CompletableDeferred<Unit>()
            val web = Fake(1)
            val slot = LinkSlot(app, 1, this) { block ->
                gate.await()
                block(web)
            }
            // Start in QR mode, then switch to phone number before WebSession.use finishes opening.
            slot.open(restoreOnly = false, pairPhone = null)
            slot.requestPairCode("12025550123")
            gate.complete(Unit)
            withTimeout(5000) { while (web.pairCodes.isEmpty()) delay(10) }
            assertEquals(listOf("12025550123"), web.pairCodes)

            // Fresh pairing failure must keep saved == false so Retry opens the link dialog.
            web.callbacks.update(8, 0, "")
            val failed = slot.status.first { it.phase == LinkPhase.Failed }
            assertFalse(failed.saved)

            // Start in phone mode, then cancel to QR before opening finishes -> must not request a pair code.
            val gate2 = CompletableDeferred<Unit>()
            val web2 = Fake(1)
            val slot2 = LinkSlot(app, 1, this) { block ->
                gate2.await()
                block(web2)
            }
            slot2.open(restoreOnly = false, pairPhone = "12025550199")
            slot2.cancelPairCode()
            gate2.complete(Unit)
            withTimeout(5000) { while (web2.starts == 0) delay(10) }
            delay(50)
            assertTrue(web2.pairCodes.isEmpty())
            slot2.stop(false)
            slot2.status.first { it.phase == LinkPhase.Empty }

            // Restored account failure must keep saved == true so Retry reconnects directly.
            val dir = java.io.File(app.noBackupFilesDir, "web-1").apply { mkdirs() }
            java.io.File(dir, "session.db").createNewFile()
            val slot3 = LinkSlot(app, 1, this) { error("restore failure") }
            slot3.open(restoreOnly = true)
            assertTrue(slot3.status.first { it.phase == LinkPhase.Failed }.saved)
        }
        Unit
    }

    @Test fun phoneLinkIsHeldFromRequestUntilItFailsOrTheAccountCloses() = runBlocking {
        withTimeout(10000) {
            val web = Fake(0)
            val slot = LinkSlot(app, 0, this) { it(web) }
            assertFalse(slot.phoneLinking.value)
            slot.requestPairCode("12025550101") // Nothing is open, so nothing may stay awake.
            assertFalse(slot.phoneLinking.value)
            slot.open(restoreOnly = false, pairPhone = "12025550101")
            assertTrue(slot.phoneLinking.value)
            web.callbacks.update(11, 900, "ABCD1234")
            slot.status.first { it.qr?.pairCode == "ABCD1234" }
            assertTrue(slot.phoneLinking.value)

            // A dropped connection ends this attempt, and a retry holds again.
            web.callbacks.update(4, 0, "")
            slot.status.first { it.phase == LinkPhase.Opening }
            web.callbacks.update(2, 950, "qr")
            slot.phoneLinking.first { !it }
            slot.requestPairCode("12025550101")
            assertTrue(slot.phoneLinking.value)
            web.callbacks.update(15, 0, "")
            slot.cancelPairCode()
            assertFalse(slot.phoneLinking.value)
            slot.requestPairCode("12025550101")

            // The account appears after pairing. Letting go in between would stop the service in the background.
            web.callbacks.update(7, 0, "")
            slot.inbox.first { it != null }
            assertTrue(slot.phoneLinking.value)
            slot.stop(true)
            assertFalse(slot.phoneLinking.value)
            slot.status.first { it.phase == LinkPhase.LocalOnly }

            val qr = LinkSlot(app, 1, this) { it(Fake(1)) }
            qr.open(restoreOnly = false)
            assertFalse(qr.phoneLinking.value)
            qr.stop(false)
            qr.status.first { it.phase == LinkPhase.Empty }
        }
        Unit
    }

    @Test fun abandonedPhoneLinkLetsGoAfterItsLimit() {
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val slot = LinkSlot(app, 0, scope) { awaitCancellation() }
        slot.open(restoreOnly = false, pairPhone = "12025550101")
        main.idleFor(java.time.Duration.ofMillis(PHONE_LINK_LIMIT_MS - 1000))
        assertTrue(slot.phoneLinking.value)
        main.idleFor(java.time.Duration.ofMillis(2000))
        assertFalse(slot.phoneLinking.value)
        scope.cancel()
    }

    @Test fun serviceCoversPhoneLinkingBeforeAnyAccountAndNeverStopsMidStart() = runBlocking {
        val shadow = org.robolectric.Shadows.shadowOf(app as android.app.Application)
        while (shadow.nextStartedService != null) Unit
        while (shadow.nextStoppedService != null) Unit
        val host = WebHost(app, CoroutineScope(coroutineContext + Job()))
        val accounts = MutableStateFlow(emptyList<AccountState>())
        val linking = MutableStateFlow(false)
        fun title() = host.notification().extras.getString(android.app.Notification.EXTRA_TITLE)
        suspend fun settle() = repeat(20) { yield() }
        val activity = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).get()
        host.watch(accounts, linking)
        host.onActivityStarted(activity)
        settle()
        assertNull(shadow.nextStartedService)

        linking.value = true
        settle()
        assertEquals(WebService::class.java.name, shadow.nextStartedService?.component?.className)
        assertEquals(app.getString(R.string.link_service_pairing), title())

        // Cancelled before Android delivered the start: stop only once the service is foreground.
        linking.value = false
        settle()
        assertNull(shadow.nextStoppedService)
        host.startedService()
        assertNotNull(shadow.nextStoppedService)

        // Linking finishes while WhatsApp is in front. The same service carries on.
        linking.value = true
        settle()
        assertNotNull(shadow.nextStartedService)
        host.startedService()
        host.onActivityStopped(activity)
        accounts.value = listOf(AccountState(Account("web", "Test"), true, emptyList()))
        settle()
        linking.value = false
        settle()
        assertNull(shadow.nextStoppedService)
        assertNull(shadow.nextStartedService)
        assertEquals(app.getString(R.string.link_service), title())
        accounts.value = emptyList()
        settle()
        assertNotNull(shadow.nextStoppedService)
        coroutineContext.cancelChildren()
    }
}
