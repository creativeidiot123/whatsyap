package com.ankit.whatsyap

import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test

class WebSessionTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun alertsRespectAccountMuteAndVisibleChat() = runBlocking {
        val manager = checkNotNull(app.getSystemService(android.app.NotificationManager::class.java))
        org.junit.Assume.assumeTrue(manager.areNotificationsEnabled())
        val db = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
        val prefs = AppPreferencesStore(app)
        val before = AppPreferencesStore.alertText(app)
        prefs.setAlertText(false)
        val key = ThreadKey("web-qa", "123@g.us")
        val tag = key.alertToken()
        val other = ThreadKey("web-qa-two", key.chatId).alertToken()
        val dao = db.store()
        suspend fun notify(events: List<ChatEvent>) {
            val alerts = MessageAlerts(app, key.accountId, 0)
            val worker = launch { alerts.consume(dao) }
            alerts.enqueue(dao.receive(events, SystemClock.now()), events)
            alerts.close()
            worker.join()
            // The system notification manager processes the request asynchronously.
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }
        suspend fun deliver(id: String) {
            val message = Message(key.chatId, id, SystemClock.now(), "hidden body", "42@lid", Delivery.Incoming)
            val events = listOf(ChatEvent.Received(message, "hidden title", true))
            notify(events)
        }
        try {
            VisibleConversation.key = key
            deliver("open")
            assertFalse(manager.activeNotifications.any { it.tag == tag })
            VisibleConversation.key = null
            deliver("fresh")
            // Posting is asynchronous, and a busy phone can take a moment.
            kotlinx.coroutines.withTimeout(5_000) {
                while (manager.activeNotifications.none { it.tag == tag }) kotlinx.coroutines.delay(50)
            }
            val shown = manager.activeNotifications.single { it.tag == tag }.notification
            assertNotNull(shown.contentIntent)
            assertFalse(shown.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString().contains("hidden"))
            assertFalse(manager.activeNotifications.any { it.tag == other })
            val mute = listOf(ChatEvent.Update(key.chatId, null, 12, 1, Long.MAX_VALUE.toString()))
            notify(mute)
            deliver("muted")
            assertFalse(manager.activeNotifications.any { it.tag == tag })
        } finally {
            VisibleConversation.key = null
            manager.cancel(tag, 2)
            prefs.setAlertText(before)
            db.close()
        }
    }

    @Test
    fun freshDeviceCannotClaimPreviousSlotOutbox() = runBlocking {
        val root = File.createTempFile("outbox", ".tmp", app.cacheDir).apply {
            check(delete() && mkdir())
        }
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext() = this
            override fun getNoBackupFilesDir() = root
            override fun getDatabasePath(name: String) = File(root, name)
        }
        val old = Account("web-0", "")
        val item = Message("123@g.us", "x", 1000, "old owner", "You", Delivery.Pending)
        try {
            val previous = AccountDatabase.open(context, old)
            try {
                previous.store().initialize(listOf(Chat(item.chatId, "Chat") to listOf(item)))
            } finally { previous.close() }
            WebSession.use(context, 0) { session ->
                assertSame(WebState.Fresh, session.state.value)
                assertNull(session.store.claimWebMessage(item.chatId, item.id))
                assertNull(session.store.find(item.chatId))
            }
            val untouched = AccountDatabase.open(context, old)
            try {
                assertEquals(item, untouched.store().message(item.chatId, item.id))
            } finally { untouched.close() }
        } finally { root.deleteRecursively() }
    }

    @Test
    fun cancellationReleasesTheSlotWithoutStartingTheSocket() = runBlocking {
        val root = File.createTempFile("cancel", ".tmp", app.cacheDir).apply {
            check(delete() && mkdir())
        }
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext() = this
            override fun getNoBackupFilesDir() = root
            override fun getDatabasePath(name: String) = File(root, name)
        }
        try {
            try {
                WebSession.use(context, 0) { session ->
                    assertEquals(Submission.Rejected, session.submit(ThreadKey("web-1", "123@g.us"), "x"))
                    throw CancellationException()
                }
            } catch (_: CancellationException) {
                // Reopen immediately. A leaked native handle would reject this open.
            }
            WebSession.use(context, 0) { session ->
                assertSame(WebState.Fresh, session.state.value)
                val chat = Chat("123@g.us", "Group", true)
                val item = Message(chat.id, "x", 1000, "offline", "", Delivery.Pending)
                session.store.initialize(listOf(chat to listOf(item)))
                assertEquals(Submission.Rejected, session.submit(ThreadKey("web-0", "123@g.us"), "x"))
                assertEquals(Delivery.Pending, session.store.message(chat.id, item.id)!!.delivery)
                assertEquals(Shutdown.LocalOnly, session.unlink())
                assertSame(WebState.Closed, session.state.value)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun twoThenFourClientsAndStaleHandles() = runBlocking {
        // Use a private test directory. Never open an installed preview account.
        val root = File.createTempFile("offline", ".tmp", app.cacheDir).apply {
            check(delete() && mkdir())
        }
        val databases = List(4) { Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build() }
        val callbacks = databases.map { WebCallbacks(it.store()) }
        val handles = LongArray(4)
        fun open(i: Int) = WebNative.open(i, root.absolutePath, callbacks[i])
        try {
            for (i in handles.indices) {
                handles[i] = open(i)
                assertTrue(handles[i] > 0)
                assertSame(WebState.Fresh, callbacks[i].state.value)
                assertTrue(File(root, "web-$i/session.db").isFile)
            }
            assertEquals(4, handles.toSet().size)
            assertEquals(4, callbacks.mapNotNull { it.owner }.toSet().size)
            assertEquals(0L, open(0))
            assertEquals(0, WebNative.close(0, handles[1], true))
            assertEquals(0, WebNative.network(0, handles[1], 2))
            assertNull(WebNative.alias(0, handles[1], "12025550101@s.whatsapp.net"))
            assertNull(WebNative.selfProfile(0, handles[1], ""))
            assertNull(WebNative.selfProfile(1, handles[1], ""))
            assertNull(WebNative.setting(0, handles[1], "identity", "", byteArrayOf()))
            assertNull(WebNative.setting(1, handles[1], "privacy", "", byteArrayOf()))
            assertEquals(0, WebNative.network(1, handles[1], 1))
            assertEquals(0, WebNative.send(1, handles[1], "123@g.us", "x", "offline", "", "", "", "", "", 0, 0, false))
            assertNull(WebNative.ask(1, handles[1], """{"do":"channels"}"""))
            assertNull(WebNative.ask(0, handles[1], """{"do":"channels"}"""))
            assertEquals(0, WebNative.send(1, handles[1], "123@g.us", "x", "offline", "q", "12@lid", "quoted", "13@lid", "", 86400, 1, false))
            val media = File(root, "sample").apply { writeText("data") }
            val ticket = java.nio.ByteBuffer.allocate(107).put(1).putLong(4).put(ByteArray(96)).put("/v".encodeToByteArray()).array()
            val gate = MediaClaim(kotlinx.coroutines.Job()) { error("Offline claim") }
            assertEquals(0, WebNative.fetch(1, handles[1], ticket, media.path, "123@g.us", "x", "12@lid", false, gate))
            assertEquals("data", media.readText())
            for (kind in 1..6) {
                assertEquals(0, WebNative.sendMedia(1, handles[1], "123@g.us", "x", media.path,
                    kind, "image/jpeg", "sample", "", 0, 0, 0, byteArrayOf(), "q", "12@lid", "quoted", 0, 0, "", gate))
            }
            for (action in 0..30) {
                assertEquals(0, WebNative.signal(1, handles[1], "123@g.us", "12@lid", "x", action))
                assertEquals(0, WebNative.signal(0, handles[1], "123@g.us", "12@lid", "x", action))
            }
            assertEquals(2, WebNative.close(0, handles[0], true))
            val retired = callbacks[0].owner
            val replacement = WebCallbacks()
            handles[0] = WebNative.open(0, root.absolutePath, replacement)
            assertTrue(handles[0] > 0)
            assertNotEquals(retired, replacement.owner)
            assertSame(WebState.Fresh, replacement.state.value)
            val old = handles[1]
            assertEquals(1, WebNative.close(1, old, false))
            handles[1] = 0
            assertEquals(0, WebNative.retire(1, root.absolutePath))
            File(root, "web-1/blocked").writeText(Long.MAX_VALUE.toString())
            assertEquals(-1L, open(1))
            assertEquals(1, WebNative.retire(1, root.absolutePath))
            assertEquals(0, WebNative.retire(1, root.absolutePath))
            handles[1] = open(1)
            assertTrue(handles[1] > 0 && handles[1] != old)
            assertEquals(0, WebNative.close(1, old, true))
            // A persisted wait keeps the real driver offline until shutdown.
            assertEquals(1, WebNative.close(2, handles[2], false))
            File(root, "web-2/blocked").writeText((SystemClock.now() + 600000).toString())
            handles[2] = open(2)
            assertEquals(1, WebNative.start(2, handles[2]))
            assertTrue(callbacks[2].state.value is WebState.Cooling)
        } finally {
            handles.forEachIndexed { index, handle ->
                if (handle > 0) assertEquals(1, WebNative.close(index, handle, false))
            }
            databases.forEach { it.close() }
            root.deleteRecursively()
        }
        Unit
    }

    private fun batch(text: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(1)
            out.writeInt(2)
            repeat(2) {
                out.writeByte(0)
                out.writeByte(1)
                out.writeLong(1000)
                out.writeLong(0)
                for (field in listOf("123@g.us", "x", "456@s.whatsapp.net", text)) {
                    val value = field.encodeToByteArray()
                    out.writeInt(value.size)
                    out.write(value)
                }
            }
        }
        return bytes.toByteArray()
    }

    @Test
    fun commitIsAtomicAndAccountScoped() = runBlocking {
        val a = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
        val b = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
        try {
            val first = WebCallbacks(a.store())
            val second = WebCallbacks(b.store())
            val frame = batch("hello 👋")
            assertFalse(first.commit(frame.copyOf(frame.size - 1)))
            assertNull(a.store().find("123@g.us"))
            assertTrue(first.commit(frame))
            assertTrue(first.commit(frame))
            assertEquals(1, a.store().find("123@g.us")!!.unread)
            first.retire()
            assertFalse(first.commit(batch("late")))
            first.update(3, 0, "")
            assertSame(WebState.Closed, first.state.value)
            assertTrue(second.commit(batch("work")))
            assertEquals("hello 👋", a.store().message("123@g.us", "x")!!.text)
            assertEquals("work", b.store().message("123@g.us", "x")!!.text)
        } finally {
            a.close()
            b.close()
        }
    }

    // The JVM tests cover every older version. This one runs the newest step on the phone's own SQLite.
    @Test fun aVersion12DatabaseUpgradesOnThePhone() = runBlocking {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 34) // DROP COLUMN needs a recent SQLite.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val account = Account("web-test-upgrade", "A")
        val name = "preview-${account.id}.db"
        context.deleteDatabase(name)
        try {
            AccountDatabase.open(context, account).run {
                store().insertChat(Chat("7@lid", "Ada", draft = "half a thought"))
                store().append(Message("7@lid", "m", 5, "not sent", "You", Delivery.Failed))
                close()
            }
            android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, 0).use {
                it.execSQL("ALTER TABLE Message DROP COLUMN refusal")
                it.execSQL("ALTER TABLE Chat DROP COLUMN communityPinned")
                it.execSQL("UPDATE room_master_table SET identity_hash = '551f42056f7acdf061397561b66f611a'")
                it.version = 12
            }
            val db = AccountDatabase.open(context, account)
            try {
                val message = db.store().message("7@lid", "m")!!
                assertEquals(listOf("not sent", Delivery.Failed, 0), listOf(message.text, message.delivery, message.refusal))
                assertEquals("half a thought", db.store().find("7@lid")!!.draft)
                assertEquals(false, db.store().find("7@lid")!!.communityPinned)
                db.store().retry("7@lid", "m")
                db.store().holdBack("7@lid", "m", HELD_BACK)
                assertEquals(HELD_BACK, db.store().message("7@lid", "m")!!.refusal)
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
        Unit
    }
}
