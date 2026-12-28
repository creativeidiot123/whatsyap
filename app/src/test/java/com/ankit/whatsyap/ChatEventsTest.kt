package com.ankit.whatsyap

import android.database.sqlite.SQLiteDatabase
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import org.json.JSONObject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatEventsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val personal = previewAccounts[0]
    private val work = previewAccounts[1]
    private val databases = mutableMapOf<Account, AccountDatabase>()
    private val group = "compose"
    private val start = 10_000_000L

    private suspend fun store(account: Account): ChatStore {
        val db = databases.getOrPut(account) { AccountDatabase.open(context, account) }
        return db.store().apply { initialize(sampleChats(account, start)) }
    }

    @After
    fun cleanup() {
        databases.values.forEach { it.close() }
        previewAccounts.forEach { context.deleteDatabase("preview-${it.id}.db") }
    }

    private suspend fun ChatStore.last(chatId: String) = summaries().first().single { it.chat.id == chatId }

    private fun incoming(id: String, time: Long, text: String, expiresAt: Long? = null, quoteId: String? = null) =
        ChatEvent.Received(Message(group, id, time, text, "Grace Hopper", Delivery.Incoming,
            quoteId?.let { "Grace Hopper · quoted" }, quoteId, expiresAt), "Compose Developers", true)

    @Test
    fun duplicateAndReorderedEventsCommitOnce() = runBlocking {
        val store = store(work)
        val before = store.find(group)!!.unread
        val newer = incoming("x2", start + 2_000, "second")
        val older = incoming("x1", start + 1_000, "first")
        store.receive(listOf(newer, older, newer), start + 3_000)
        store.receive(listOf(older), start + 3_000)

        assertEquals(before + 2, store.find(group)!!.unread)
        assertEquals("Grace Hopper" to "second", store.last(group).let { it.lastAuthor to it.lastText })
        assertEquals("first", store.message(group, "x1")!!.text)
    }

    @Test
    fun unknownChatIsCreatedFromTheEvent() = runBlocking {
        val store = store(work)
        val message = Message("new", "n1", start, "hello", "Linus", Delivery.Incoming)
        store.receive(listOf(ChatEvent.Received(message, "Linus", groupChat = false)), start)

        assertEquals("Linus", store.find("new")!!.title)
        assertEquals(1, store.find("new")!!.unread)
        assertEquals("hello", store.last("new").lastText)
    }

    @Test
    fun deletionRemovesContentQuotesAndDraftReplyAndSurvivesReplay() = runBlocking {
        val store = store(work)
        store.receive(listOf(
            incoming("d1", start + 1_000, "secret plan"),
            incoming("d2", start + 2_000, "about that", quoteId = "d1"),
        ), start + 2_000)
        store.saveDraft(group, "answer", "d1")
        store.receive(listOf(ChatEvent.Revoked(group, "d1", start + 3_000)), start + 3_000)
        // A replayed original after the delete must not bring the text back.
        store.receive(listOf(incoming("d1", start + 1_000, "secret plan")), start + 4_000)

        val gone = store.message(group, "d1")!!
        assertTrue(gone.revoked)
        assertEquals("", gone.text)
        assertNull(store.message(group, "d2")!!.quote)
        assertNull(store.find(group)!!.replyTo)
        assertEquals("answer", store.find(group)!!.draft)
        assertEquals("about that", store.last(group).lastText)
    }

    @Test
    fun deletionBeforeFirstGroupMessageSurvivesReplay() = runBlocking {
        val store = store(work)
        val chat = "123@g.us"
        val original = Message(chat, "late", start, "removed", "Sam", Delivery.Incoming)
        store.receive(listOf(ChatEvent.Revoked(chat, original.id, start + 1, groupChat = true)), start + 2)
        store.receive(listOf(ChatEvent.Received(original, chat, groupChat = true)), start + 3)
        assertTrue(store.find(chat)!!.groupChat)
        assertEquals(0, store.find(chat)!!.unread)
        assertTrue(store.message(chat, original.id)!!.revoked)
        assertNull(store.last(chat).lastText)
    }

    @Test
    fun deletionBeforeTheOriginalArrivesKeepsItDeleted() = runBlocking {
        val store = store(work)
        store.receive(listOf(ChatEvent.Revoked(group, "late", start + 1_000)), start + 1_000)
        store.receive(listOf(incoming("late", start, "too late")), start + 2_000)

        assertTrue(store.message(group, "late")!!.revoked)
        assertEquals("", store.message(group, "late")!!.text)
        assertFalse(store.last(group).lastText.orEmpty().contains("too late"))
    }

    @Test
    fun deletingTheNewestMessageNeverLeavesItsTextInTheInbox() = runBlocking {
        val store = store(work)
        store.receive(listOf(incoming("top", start + 1_000, "do not show")), start + 1_000)
        store.receive(listOf(ChatEvent.Revoked(group, "top", start + 2_000)), start + 2_000)

        assertFalse(store.last(group).lastText.orEmpty().contains("do not show"))
    }

    @Test
    fun expiryRemovesMessagesOnTimeAndRejectsExpiredReplays() = runBlocking {
        val store = store(work)
        store.receive(listOf(
            incoming("e1", start + 1_000, "vanishing", expiresAt = start + 10_000),
            incoming("e2", start + 2_000, "reply", quoteId = "e1"),
            incoming("old", start, "already gone", expiresAt = start + 500),
        ), start + 2_000)
        assertNull(store.message(group, "old"))
        assertEquals(start + 10_000, store.nextExpiry().first())

        store.expire(start + 9_999)
        assertNotNull(store.message(group, "e1"))
        store.expire(start + 10_000)
        assertNull(store.message(group, "e1"))
        assertNull(store.message(group, "e2")!!.quote)
        assertNull(store.nextExpiry().first())

        store.receive(listOf(incoming("e1", start + 1_000, "vanishing", expiresAt = start + 10_000)), start + 11_000)
        assertNull(store.message(group, "e1"))
    }

    @Test
    fun aDeletedMessageCannotBeRepliedTo() = runBlocking {
        val store = store(work)
        val session = AccountSession(work, store, { _, _ -> }, { start })
        store.receive(listOf(incoming("r1", start, "soon gone")), start)
        store.receive(listOf(ChatEvent.Revoked(group, "r1", start + 1)), start + 1)

        store.saveDraft(group, "late reply", "r1")
        assertEquals("late reply", store.find(group)!!.draft)
        assertNull(store.find(group)!!.replyTo)
        session.send(ThreadKey(work.id, group), "still sending", "r1")
        val sent = store.nextPending().first()!!
        assertNull(sent.quote)
        assertNull(sent.quoteId)
    }

    @Test
    fun onlyOneWebSendCanClaimARowAndOnlyItsEchoConfirmsIt() = runBlocking {
        val store = store(work)
        val item = Message(group, "web-id", start, "hello", "me", Delivery.Pending)
        store.append(item)
        val attempts = List(2) { async { store.claimWebMessage(group, item.id) } }.awaitAll()
        assertEquals(listOf(item), attempts.filterNotNull())

        databases.remove(work)!!.close()
        val reopened = store(work)
        assertNull(reopened.nextPending().first())
        assertNull(reopened.claimWebMessage(group, item.id))
        val echo = item.copy(delivery = Delivery.Sent)
        reopened.receive(listOf(ChatEvent.Received(echo.copy(text = "different"), group, true)), start)
        assertEquals(Delivery.Unconfirmed, reopened.message(group, item.id)!!.delivery)
        reopened.receive(listOf(ChatEvent.Received(echo, group, true)), start)
        reopened.resolveWebMessage(group, item.id, item.text, Delivery.Pending)
        assertEquals(Delivery.Sent, reopened.message(group, item.id)!!.delivery)
        assertNull(reopened.nextPending().first())
    }

    @Test
    fun aQueuedMessageDeletedBeforeSendingIsNeverSent() = runBlocking {
        val store = store(work)
        store.setConnection(Connection(online = false))
        val session = AccountSession(work, store, { _, _ -> fail("A deleted message was sent") }, { start })
        session.send(ThreadKey(work.id, group), "never mind", null)
        val queued = store.nextPending().first()!!
        session.receive(listOf(ChatEvent.Revoked(group, queued.id, start + 1)))

        assertNull(store.nextPending().first())
        store.retry(group, queued.id)
        assertNull(store.nextPending().first())
        assertTrue(store.message(group, queued.id)!!.revoked)
    }

    @Test
    fun sessionUsesItsClockForExpiry() = runBlocking {
        var now = start
        val store = store(work)
        val session = AccountSession(work, store, { _, _ -> }, { now })
        session.receive(listOf(incoming("t1", start, "brief", expiresAt = start + 5_000)))
        session.expireDue()
        assertNotNull(store.message(group, "t1"))
        now = start + 5_000
        session.expireDue()
        assertNull(store.message(group, "t1"))
    }

    @Test
    fun eventsForOneAccountNeverTouchTheOther() = runBlocking {
        val workStore = store(work)
        val personalStore = store(personal)
        val personalPreview = personalStore.last(group).lastText
        workStore.receive(listOf(ChatEvent.Revoked(group, "m0", start), incoming("w1", start + 1, "work only")),
            start + 1)

        assertTrue(workStore.message(group, "m0")!!.revoked)
        assertFalse(personalStore.message(group, "m0")!!.revoked)
        assertNull(personalStore.message(group, "w1"))
        assertEquals(personalPreview, personalStore.last(group).lastText)
    }

    // Create each previous schema, then let Room validate the full upgrade.
    @Test
    fun version7DatabaseUpgradesWithContactsTable() = verifyUpgrade(7)

    @Test
    fun version12KeepsPinsInBothListsAndMessagesWithoutARefusal() = verifyUpgrade(12)

    @Test
    fun version11DropsOnlyPlannedMessages() = verifyUpgrade(11)

    @Test
    fun version10KeepsMessagesAndUpdates() = verifyUpgrade(10)

    @Test
    fun version9KeepsMessagesAndStartsWithSafeDefaults() = verifyUpgrade(9)

    @Test
    fun version8KeepsMessages() = verifyUpgrade(8)

    @Test
    fun version6DatabaseUpgradesWithCommunityDefaults() = verifyUpgrade(6)

    @Test
    fun version5DatabaseUpgradesWithCommunityDefaults() = verifyUpgrade(5)

    @Test
    fun version4PreservesQueuedReceiptsAndRowOrder() = verifyUpgrade(4)

    @Test
    fun version3DatabaseUpgradesWithoutLosingMessages() = verifyUpgrade(3)

    @Test
    fun version1DatabaseUpgradesWithoutLosingMessages() = verifyUpgrade(1)

    @Test
    fun version2DatabaseUpgradesWithoutLosingMessages() = verifyUpgrade(2)

    private fun verifyUpgrade(version: Int) = runBlocking {
        val schema = JSONObject(File("schemas/com.ankit.whatsyap.AccountDatabase/$version.json").readText())
            .getJSONObject("database")
        val file = context.getDatabasePath("preview-${work.id}.db").apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                entity.optJSONArray("indices")?.let { indices ->
                    for (j in 0 until indices.length()) {
                        db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                    }
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.execSQL("INSERT INTO Connection (id, online) VALUES (1, 1)")
            if (version == 1) db.execSQL("INSERT INTO Chat (id, title, groupChat, pinned, unread, preview, updated, draft, replyTo) " +
                "VALUES ('c', 'Chat', 0, 0, 1, 'hi', 5, 'draft', NULL)")
            else db.execSQL("INSERT INTO Chat (id, title, groupChat, pinned, unread, updated, draft, replyTo) " +
                "VALUES ('c', 'Chat', 0, 0, 1, 5, 'draft', NULL)")
            db.execSQL("INSERT INTO Message (chatId, id, time, text, author, delivery, quote) " +
                "VALUES ('c', 'm', 5, 'hi', 'Ada', 'Incoming', NULL)")
            if (version == 12) db.execSQL("INSERT INTO Message (chatId, id, time, text, author, delivery, forwarded, link) " +
                "VALUES ('c', 'f', 6, 'not sent', 'You', 'Failed', 2, 'card')")
            if (version == 4) {
                db.execSQL("UPDATE Message SET rowid = 42, readState = 2 WHERE id = 'm'")
            }
            if (version == 11) db.execSQL("INSERT INTO Scheduled (id, chatId, text, at, repeat, started, zone, missed) " +
                "VALUES ('p', 'c', 'later', 9, 'Daily', 9, 'UTC', 0)")
            if (version >= 10) db.execSQL("INSERT INTO Status (id, author, text, background, time, expiresAt, seen, revoked) " +
                "VALUES ('s', 'Ada', 'old update', 1, 5, ${Long.MAX_VALUE}, 0, 0)")
            if (version == 7) {
                db.execSQL(
                    "INSERT INTO Chat (id, title, groupChat, pinned, unread, updated, draft, replyTo, metadataOnly) " +
                        "VALUES ('15550001111@s.whatsapp.net', 'Migrated Alice', 0, 0, 0, 0, '', NULL, 1)"
                )
            }
            if (version == 12) for ((id, pinned, parent) in listOf(Triple("in", 1, "hub"), Triple("loose", 1, ""), Triple("plain", 0, "hub")))
                db.execSQL("INSERT INTO Chat (id, title, groupChat, pinned, unread, updated, draft, parentGroupId, pinAt) " +
                    "VALUES ('$id', '$id', 1, $pinned, 0, 5, '', '$parent', 7)")
            db.version = version
        }

        val store = store(work)
        val upgraded = store.message("c", "m")!!
        assertEquals("hi", upgraded.text)
        if (version == 4) {
            val receipt = store.receipts().first().single()
            assertEquals(42L, receipt.cursor)
            assertEquals("m", receipt.id)
        }
        if (version == 12) {
            val failed = store.message("c", "f")!!
            assertEquals(listOf("not sent", Delivery.Failed, 2, "card", 0), listOf(failed.text, failed.delivery, failed.forwarded, failed.link, failed.refusal))
            store.retry("c", "f")
            store.holdBack("c", "f", HELD_BACK)
            assertEquals(HELD_BACK, store.message("c", "f")!!.refusal)
            databases.getValue(work).openHelper.writableDatabase.execSQL("DELETE FROM Message WHERE id = 'f'")
        }
        if (version == 7) {
            val contact = store.contacts().first().single()
            assertEquals("15550001111@s.whatsapp.net", contact.id)
            assertEquals("Migrated Alice", contact.savedName)
            assertTrue(contact.saved)
        }
        if (version == 12) assertEquals(listOf(true to true, true to false, false to false),
            listOf("in", "loose", "plain").map { id -> store.find(id)!!.let { it.pinned to it.communityPinned } })
        assertFalse(store.find("c")!!.run { pinned || communityPinned })
        if (version >= 10) store.status("s")!!.let {
            assertEquals(listOf("old update", 0, Delivery.Incoming, "", null), listOf(it.text, it.font, it.delivery, it.viewers, it.media))
        }
        val raw = databases.getValue(work).openHelper.readableDatabase
        raw.query("SELECT COUNT(*) FROM sqlite_master WHERE name LIKE '%Scheduled%'").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
        raw.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
        assertEquals(1, store.history("c", 10).first().size) // Nothing planned was sent on the way.
        assertEquals("" to "", upgraded.votes to upgraded.link)
        assertFalse(upgraded.revoked || upgraded.hidden)
        assertEquals("" to 0, upgraded.note to upgraded.forwarded)
        assertEquals(0, upgraded.refusal)
        assertEquals(0 to false, store.find("c")!!.let { it.timer to it.locked })
        assertNull(upgraded.expiresAt)
        assertEquals("draft", store.find("c")!!.draft)
        assertNull(store.appearance().first())
        if (version < 10) assertNull(store.nextExpiry().first())
    }
}
