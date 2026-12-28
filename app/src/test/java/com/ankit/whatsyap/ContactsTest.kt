package com.ankit.whatsyap

import androidx.room.Room
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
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
class ContactsTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AccountDatabase::class.java).build()
    private val dao = db.store()
    private val pn = "15551234567@s.whatsapp.net"
    private val lid = "42@lid"
    private val group = "123@g.us"

    @After fun close() = db.close()

    private fun contactBatch(
        jid: String,
        alias: String = "",
        flags: Int,
        at: Long = 0,
        savedName: String = "",
        pushName: String = "",
        verifiedName: String = "",
    ): ByteArray {
        val raw = ByteArrayOutputStream()
        DataOutputStream(raw).use { out ->
            out.writeInt(2)
            out.writeInt(1)
            out.writeByte(25)
            out.writeByte(flags)
            out.writeLong(at)
            out.writeLong(0)
            for (field in listOf(jid, alias, savedName, pushName, verifiedName)) {
                val bytes = field.encodeToByteArray()
                out.writeInt(bytes.size)
                out.write(bytes)
            }
        }
        return raw.toByteArray()
    }

    @Test
    fun batchDecoderValidatesContactFrames() {
        val decoded = requireNotNull(decodeBatch(contactBatch(pn, lid, flags = 3, at = 500, savedName = "Alice")))
        val event = decoded.single() as ChatEvent.ContactSync
        assertEquals(pn, event.jid)
        assertEquals(lid, event.alias)
        assertTrue(event.hasSaved && event.isSaved)
        assertFalse(event.hasPush || event.hasVerified)
        assertEquals("Alice", event.savedName)

        // Reject group JIDs, zero flags, and same-domain aliases.
        assertNull(decodeBatch(contactBatch(group, flags = 3, savedName = "Bad")))
        assertNull(decodeBatch(contactBatch(pn, flags = 0, savedName = "Bad")))
        assertNull(decodeBatch(contactBatch(pn, "15559999999@s.whatsapp.net", flags = 3, savedName = "Bad")))
    }

    @Test
    fun lidPushNameMergesIntoCanonicalPhoneContactAndResolvesEverywhere() = runBlocking {
        // 1. Live group message arrives from @lid with a push name before the phone mapping is known.
        val pushOnly = requireNotNull(decodeBatch(contactBatch(lid, flags = 4, at = 1000, pushName = "Ali")))
        dao.receive(pushOnly, 1000)

        var book = ContactBook(dao.contacts().first())
        assertEquals("~Ali", book.displaySender(lid))
        assertEquals(1, book.all.size)

        // 2. ContactUpdate arrives for the phone JID with the verified LID alias.
        val saved = requireNotNull(decodeBatch(contactBatch(pn, lid, flags = 3, at = 2000, savedName = "Alice")))
        dao.receive(saved, 2000)

        book = ContactBook(dao.contacts().first())
        assertEquals(1, book.all.size)
        val merged = book.all.single()
        assertEquals(pn, merged.id)
        assertEquals(lid, merged.alias)
        assertEquals("Alice", merged.savedName)
        assertEquals("Ali", merged.pushName)
        assertTrue(merged.saved)
        assertEquals("Alice", book.displaySender(lid))
        assertEquals("Alice", book.displaySender(pn))
        assertEquals(pn, book.canonicalKey(lid))

        // Saved contact with no messages stays hidden from inbox, but shows in New Chat picker.
        assertTrue(dao.summaries().first().isEmpty())
        val account = Account("web-0-a", "Personal")
        val state = AccountState(account, true, dao.summaries().first(), contacts = book)
        val picker = contactPickerItems(listOf(state), null, "ali")
        assertEquals(1, picker.size)
        assertEquals("Alice", picker.single().displayName)
        assertEquals("+15551234567", picker.single().phone)
        assertNull(picker.single().existingChatId)
    }

    @Test
    fun contactRemovalClearsSavedNameAndFallsBackToPushNameWithoutStaleResurrection() = runBlocking {
        dao.receive(decodeBatch(contactBatch(pn, lid, flags = 7, at = 1000, savedName = "Alice", pushName = "Ali"))!!, 1000)
        // Remove saved contact at t = 2000.
        dao.receive(decodeBatch(contactBatch(pn, flags = 1, at = 2000))!!, 2000)
        // Stale history InlineContact (at = 0) and older ContactUpdate (at = 1500) must not resurrect it.
        dao.receive(decodeBatch(contactBatch(pn, flags = 3, at = 0, savedName = "Old History"))!!, 2500)
        dao.receive(decodeBatch(contactBatch(pn, flags = 3, at = 1500, savedName = "Old Update"))!!, 2500)

        val book = ContactBook(dao.contacts().first())
        val contact = book.all.single()
        assertFalse(contact.saved)
        assertEquals("", contact.savedName)
        assertEquals("Ali", contact.pushName)
        assertEquals("~Ali", book.displaySender(lid))
        assertEquals("~Ali", book.displayChatTitle(Chat(lid, lid)))
    }

    @Test
    fun historyPushNameNeverOverwritesNewerLivePushName() = runBlocking {
        dao.receive(decodeBatch(contactBatch(lid, flags = 4, at = 5000, pushName = "Fresh Name"))!!, 5000)
        dao.receive(decodeBatch(contactBatch(lid, flags = 4, at = 0, pushName = "Stale History"))!!, 5100)
        assertEquals("Fresh Name", dao.contacts().first().single().pushName)
    }

    @Test
    fun existingPopulatedLidChatBeatsMetadataOnlyPhoneStub() = runBlocking {
        // Real populated LID chat exists first.
        dao.receive(listOf(ChatEvent.Received(Message(lid, "m1", 100, "hello", lid, Delivery.Incoming), lid, false)), 200)
        // A metadata-only stub under phone JID arrives before alias was known (e.g. mute setting).
        dao.receive(listOf(ChatEvent.Update(pn, null, 12, 150, "9000")), 200)
        // Now a message arrives with the verified PN/LID pair: must keep the real populated LID chat!
        dao.receive(listOf(ChatEvent.Received(Message(pn, "m2", 300, "follow up", pn, Delivery.Incoming), pn, false, alias = lid)), 350)

        val visible = dao.summaries().first()
        assertEquals(1, visible.size)
        assertEquals(lid, visible.single().chat.id)
        assertEquals("follow up", visible.single().lastText)
    }

    @Test
    fun inboxSearchStatusAndOpenContactUseResolvedContactsPerAccount() = runBlocking {
        dao.receive(listOf(
            ChatEvent.Received(Message(lid, "m1", 100, "hey", lid, Delivery.Incoming), lid, false),
            ChatEvent.StatusPosted(Status("s1", lid, "Coffee time", 0xFF1565C0.toInt(), 100, 100 + STATUS_LIFETIME)),
        ) + decodeBatch(contactBatch(pn, lid, flags = 3, at = 500, savedName = "Maya Patel"))!!, 500)

        val book = ContactBook(dao.contacts().first())
        val account = Account("web-0-a", "Personal")
        val state = AccountState(account, true, dao.summaries().first(), dao.statuses().first(), contacts = book)

        val rows = inbox(listOf(state), null)
        assertEquals("Maya Patel", rows.single().displayTitle)
        assertEquals(1, filterRows(rows, ChatFilter.All, "maya").size)
        assertEquals(1, filterRows(rows, ChatFilter.All, "5551234").size)

        val status = statusThreads(listOf(state)).single()
        assertEquals("Maya Patel", status.displayAuthor)
        assertEquals(pn, status.avatarKey)

        // New Chat picker deduplicates the saved contact with the existing LID chat.
        val picker = contactPickerItems(listOf(state), null, "")
        assertEquals(1, picker.size)
        assertEquals(lid, picker.single().existingChatId)

        // Opening a saved contact without a chat creates a 1:1 thread cleanly.
        val bobPn = "15559876543@s.whatsapp.net"
        dao.receive(decodeBatch(contactBatch(bobPn, flags = 3, at = 600, savedName = "Bob"))!!, 600)
        val writer = AccountWriter(account, dao, SystemClock)
        val opened = writer.openContact(bobPn, null)
        assertEquals(ThreadKey(account.id, bobPn), opened)
        assertNotNull(dao.find(bobPn))
        assertFalse(dao.find(bobPn)!!.metadataOnly)
        assertEquals("+15559876543", dao.find(bobPn)!!.title)
    }

    @Test
    fun lidReassignmentDetachesStaleAliasWithoutDeletingOtherContact() = runBlocking {
        val otherPn = "15559990000@s.whatsapp.net"
        dao.receive(decodeBatch(contactBatch(pn, lid, flags = 3, at = 1000, savedName = "Alice"))!!, 1000)
        // LID gets reassigned to a different phone number: Alice must NOT be deleted or merged into Bob.
        dao.receive(decodeBatch(contactBatch(otherPn, lid, flags = 3, at = 2000, savedName = "Bob"))!!, 2000)

        val contacts = dao.contacts().first().associateBy { it.id }
        assertEquals(2, contacts.size)
        assertEquals("Alice", contacts.getValue(pn).savedName)
        assertEquals("", contacts.getValue(pn).alias)
        assertEquals("Bob", contacts.getValue(otherPn).savedName)
        assertEquals(lid, contacts.getValue(otherPn).alias)
    }

    @Test
    fun timestampLessRemovalClearsMigratedContactAndUnchangedPushSkipsChurn() = runBlocking {
        // Migrated/inline contact with savedAt = 0.
        dao.receive(decodeBatch(contactBatch(pn, flags = 3, at = 0, savedName = "Migrated"))!!, 1000)
        // Removal with at = 0 must still clear it.
        dao.receive(decodeBatch(contactBatch(pn, flags = 1, at = 0))!!, 1100)
        assertFalse(dao.contacts().first().single().saved)
        assertEquals("", dao.contacts().first().single().savedName)

        // Repeated identical live push names must not churn pushAt.
        dao.receive(decodeBatch(contactBatch(pn, flags = 4, at = 2000, pushName = "Same"))!!, 2000)
        dao.receive(decodeBatch(contactBatch(pn, flags = 4, at = 9000, pushName = "Same"))!!, 9000)
        assertEquals(2000L, dao.contacts().first().single().pushAt)
    }

    @Test
    fun searchIgnoresRawJidSuffixesAndStatusMergesPnAndLid() = runBlocking {
        dao.receive(listOf(
            ChatEvent.Received(Message(lid, "m1", 100, "hi", lid, Delivery.Incoming), lid, false),
            ChatEvent.StatusPosted(Status("s1", lid, "First", 0xFF1565C0.toInt(), 100, 100 + STATUS_LIFETIME)),
            ChatEvent.StatusPosted(Status("s2", pn, "Second", 0xFF1565C0.toInt(), 200, 200 + STATUS_LIFETIME)),
        ) + decodeBatch(contactBatch(pn, lid, flags = 3, at = 500, savedName = "Maya"))!!, 500)

        val book = ContactBook(dao.contacts().first())
        val account = Account("web-0-a", "Personal")
        val state = AccountState(account, true, dao.summaries().first(), dao.statuses().first(), contacts = book)
        val rows = inbox(listOf(state), null)
        // Searching raw JID domain tokens must not falsely match DMs.
        assertTrue(filterRows(rows, ChatFilter.All, "lid").isEmpty())
        assertTrue(filterRows(rows, ChatFilter.All, "whatsapp").isEmpty())
        // Both PN and LID statuses for Maya collapse into one thread.
        val threads = statusThreads(listOf(state))
        assertEquals(1, threads.size)
        assertEquals(2, threads.single().items.size)
        assertEquals("Maya", threads.single().displayAuthor)
    }

    @Test
    fun unknownPersonNeverDisplaysRawJid() {
        val book = ContactBook.Empty
        assertEquals("+15551234567", book.displaySender(pn))
        assertEquals("+15551234567", book.displayChatTitle(Chat(pn, pn)))
        assertEquals("~…42", book.displaySender(lid))
        assertEquals("~…42", book.displayChatTitle(Chat(lid, lid)))
        // Non-JID sample authors remain unchanged.
        assertEquals("Grace Hopper", book.displaySender("Grace Hopper"))
        assertEquals("Ada Lovelace", book.displayChatTitle(Chat("ada", "Ada Lovelace")))
    }
}
