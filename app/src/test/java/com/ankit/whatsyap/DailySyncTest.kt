package com.ankit.whatsyap

import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DailySyncTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AccountDatabase::class.java).build()
    private val dao = db.store()
    private val chat = "123@g.us"
    private val author = "42@lid"

    @After fun close() = db.close()

    private fun record(kind: Int, id: String, text: String = "", at: Long = 100): ChatEvent {
        val raw = ByteArrayOutputStream()
        DataOutputStream(raw).use { out ->
            out.writeInt(2)
            out.writeInt(1)
            out.writeByte(kind)
            out.writeByte(1)
            out.writeLong(at)
            out.writeLong(0)
            for (field in listOf(chat, "", id, if (text.isEmpty()) "" else author, text)) {
                val data = field.encodeToByteArray()
                out.writeInt(data.size)
                out.write(data)
            }
        }
        return requireNotNull(decodeBatch(raw.toByteArray())).single()
    }

    @Test fun historyAndReplayDoNotAlertOrSendReceipts() = runBlocking {
        val history = listOf(record(7, "old", "Photo"), record(8, "mine", "sent"), record(15, "Friends"))
        assertTrue(dao.receive(history, 1000).isEmpty())
        val fresh = record(0, "new", "hello", 200)
        assertEquals(listOf(MessageRef(chat, "new")), dao.receive(history + fresh, 1000))
        assertTrue(dao.receive(listOf(fresh), 1000).isEmpty())
        assertEquals("Friends", dao.find(chat)?.title)
        assertEquals(1, dao.find(chat)?.unread)
        assertTrue(dao.receipts().first().isEmpty())
        dao.readAll(chat)
        assertEquals("new", dao.receipts().first().single().id)
        dao.finishReceipts(chat, listOf("new"))
        assertTrue(dao.receipts().first().isEmpty())
    }

    @Test fun phoneUpdatesAndLateHistoryRespectDeletes() = runBlocking {
        dao.receive(listOf(record(9, "Name"), record(10, "true"), record(12, "9000"), record(13, "true")), 1000)
        assertTrue(dao.summaries().first().isEmpty())
        dao.receive(listOf(record(0, "m", "text"), record(15, "Old"), record(14, "m", "edited")), 1000)
        val row = dao.summaries().first().single()
        assertTrue(row.chat.pinned && row.chat.archived)
        assertEquals(9000L, row.chat.mutedUntil)
        assertEquals("Name", row.chat.title)
        assertEquals("edited", row.lastText)
        dao.receive(listOf(record(11, "true", at = 150)), 1000)
        assertEquals(0, dao.find(chat)?.unread)
        dao.receive(listOf(record(2, "m"), record(7, "m", "late")), 1000)
        assertTrue(dao.message(chat, "m")!!.revoked)
        assertTrue(dao.receipts().first().isEmpty())
    }

    @Test fun receiptQueueIsLimitedToUnreadLiveRowsAndHandlesExpiry() = runBlocking {
        val item = record(0, "exp", "text") as ChatEvent.Received
        val expiring = item.copy(message = item.message.copy(expiresAt = 200))
        dao.receive(listOf(expiring, record(7, "history", "silent")), 150)
        assertEquals(1, dao.find(chat)?.unread)
        dao.expire(201)
        assertEquals(0, dao.find(chat)?.unread)
        dao.readAll(chat)
        assertTrue(dao.receipts().first().isEmpty())
    }

    @Test fun olderSettingsCannotUndoNewerUpdates() = runBlocking {
        dao.receive(listOf(record(0, "m", "message"), record(10, "true", at = 300),
            record(12, "9000", at = 200), record(13, "true", at = 400)), 1000)
        dao.receive(listOf(record(10, "false"), record(12, "0"), record(13, "false")), 1000)
        val current = requireNotNull(dao.find(chat))
        assertTrue(current.pinned && current.archived)
        assertEquals(9000L, current.mutedUntil)
        dao.receive(listOf(record(12, "0", at = 250)), 1000)
        assertEquals(0L, dao.find(chat)?.mutedUntil)
    }

    @Test fun aReadChatQueuesEachReceiptOnceUntilItIsReadElsewhere() = runBlocking {
        dao.receive(listOf(record(0, "a", "first"), record(0, "b", "second")), 1000)
        repeat(2) { dao.readAll(chat) }
        assertEquals(0, dao.find(chat)?.unread)
        assertEquals(listOf("a", "b"), dao.receipts().first().map { it.id })
        dao.receive(listOf(record(0, "c", "third")), 1000)
        assertEquals(1, dao.find(chat)?.unread)
        dao.receive(listOf(record(11, "true", at = 200)), 1000)
        assertTrue(dao.receipts().first().isEmpty())
        assertEquals(0, dao.find(chat)?.unread)
    }

    @Test fun failedReceiptsCannotBlockLaterPages() = runBlocking {
        val ids = (1..100).map(Int::toString)
        dao.receive(ids.map { record(0, it, "first") }, 1000)
        dao.readAll(chat)
        val dm = "700@lid"
        dao.receive(listOf(ChatEvent.Received(Message(dm, "ok", 100, "second", dm,
            Delivery.Incoming), dm, false)), 1000)
        dao.readAll(dm)
        val calls = mutableListOf<String>()
        val web = object : WebConnection {
            override val store = dao
            override val state = MutableStateFlow<WebState>(WebState.Online)
            override val accountId = "web-test"
            override suspend fun start() = true
            override suspend fun network(action: Int) = false
            override suspend fun alias(chat: String): String? = null
            override suspend fun setting(key: String, value: String, photo: ByteArray): String? = null
            override suspend fun submit(key: ThreadKey, id: String) = error("No text sends")
            override suspend fun unlink() = Shutdown.Closed
            override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String): Boolean {
                assertEquals(ChatAction.Read, action)
                calls.add(chat)
                return chat == dm
            }
        }
        val job = launch { web.deliverReads() }
        try {
            withTimeout(5000) { dao.receipts(100).first { it.isEmpty() } }
            assertEquals(listOf(chat, dm), calls)
            assertEquals(100, dao.receipts().first().size)
        } finally { job.cancelAndJoin() }
    }

    @Test fun clearLeavesNewerMessagesAndBlocksOldHistory() = runBlocking {
        dao.receive(listOf(record(0, "old", "first"), record(0, "new", "second", 300)), 1000)
        dao.receive(listOf(record(16, "clear", at = 150), record(7, "old", "late")), 1000)
        assertNull(dao.message(chat, "old"))
        assertEquals("new", dao.history(chat, 10).first().single().id)
        assertEquals(1, dao.find(chat)?.unread)
        dao.receive(listOf(record(17, "delete", at = 400)), 1000)
        assertTrue(dao.summaries().first().isEmpty())
    }

    @Test fun queuedReplyCannotSilentlyBecomeAStandaloneSend() = runBlocking {
        dao.receive(listOf(record(0, "q", "private text")), 1000)
        val writer = AccountWriter(Account("web-1-a", "A"), dao, SystemClock)
        writer.send(ThreadKey(writer.account.id, chat), "reply", "q")
        val item = requireNotNull(dao.nextPending().first())
        dao.receive(listOf(record(2, "q")), 1000)
        assertNull(dao.nextPending().first())
        val failed = requireNotNull(dao.message(chat, item.id))
        assertEquals(Delivery.Failed, failed.delivery)
        assertNull(failed.quote)
        assertNull(failed.quoteId)
    }

    @Test fun quoteAndAlertIdentityStayAccountScoped() = runBlocking {
        dao.receive(listOf(record(0, "m", "text")), 1000)
        val key = ThreadKey("web-1-a", chat)
        val writer = AccountWriter(Account(key.accountId, "A"), dao, SystemClock)
        writer.send(key, "reply", "m")
        val item = dao.nextPending().first()!!
        assertEquals("m", dao.claimWebMessage(chat, item.id)?.quoteId)
        assertNotEquals(key.alertToken(), key.copy(accountId = "web-2-b").alertToken())
        assertFalse(key.alertToken().contains(chat))
    }

    @Test fun communityMetaRecordDecodesAndRejectsInvalidFlags() = runBlocking {
        fun communityBytes(flags: Int, members: Long, chatId: String = "parent@g.us", parentId: String = ""): ByteArray {
            val raw = ByteArrayOutputStream()
            DataOutputStream(raw).use { out ->
                out.writeInt(2)
                out.writeInt(1)
                out.writeByte(24)
                out.writeByte(flags)
                out.writeLong(500L)
                out.writeLong(members)
                for (field in listOf(chatId, "", parentId, "Guild", "Notes")) {
                    val data = field.encodeToByteArray()
                    out.writeInt(data.size)
                    out.write(data)
                }
            }
            return raw.toByteArray()
        }
        val decoded = requireNotNull(decodeBatch(communityBytes(1, 42))).single() as ChatEvent.CommunityMeta
        assertEquals("parent@g.us", decoded.chatId)
        assertTrue(decoded.isParent)
        assertFalse(decoded.isDefaultSubgroup)
        assertEquals("Guild", decoded.title)
        assertEquals("Notes", decoded.description)
        assertEquals(42, decoded.memberCount)
        assertNull(decodeBatch(communityBytes(4, 10)))
        assertNull(decodeBatch(communityBytes(1, -1)))
        assertNull(decodeBatch(communityBytes(0, 10, chatId = "g@g.us", parentId = "g@g.us")))
        assertNull(decodeBatch(communityBytes(1, 10, chatId = "p@g.us", parentId = "other@g.us")))
    }
}
