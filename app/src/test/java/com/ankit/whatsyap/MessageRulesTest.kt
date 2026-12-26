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

/** Who may change which message, and what the other devices of this account decide. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MessageRulesTest {
    private val app = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
    private val dao = db.store()
    private val group = "123@g.us"
    private val ana = "42@lid"
    private val ben = "43@lid"

    @After fun close() = db.close()

    private fun received(id: String, author: String = ana, chat: String = group, time: Long = 100, mine: Boolean = false,
        note: String = "", text: String = "text $id", expiresAt: Long? = null) = ChatEvent.Received(
        Message(chat, id, time, text, author, if (mine) Delivery.Sent else Delivery.Incoming, note = note,
            expiresAt = expiresAt), chat, chat.endsWith("@g.us"))

    private suspend fun take(vararg events: ChatEvent, now: Long = 1000) = dao.receive(events.toList(), now)
    private suspend fun row(id: String, chat: String = group) = dao.message(chat, id)
    private suspend fun revoke(id: String, sender: String, mine: Boolean = false, admin: Boolean = false) =
        take(ChatEvent.Revoked(group, id, 200, true, null, sender, mine, admin))

    private fun frame(kind: Int, flags: Int, at: Long, expiry: Long, vararg fields: String): ByteArray {
        val raw = ByteArrayOutputStream()
        DataOutputStream(raw).use { out ->
            out.writeInt(2); out.writeInt(1); out.writeByte(kind); out.writeByte(flags)
            out.writeLong(at); out.writeLong(expiry)
            for (field in fields) field.encodeToByteArray().let { out.writeInt(it.size); out.write(it) }
        }
        return raw.toByteArray()
    }

    @Test fun onlyTheAuthorOrAnAdminCanDeleteForEveryone() = runBlocking {
        take(received("a"), received("b"), received("own", "me@lid", mine = true), received("c"))
        revoke("a", ben)
        assertFalse(row("a")!!.revoked)
        revoke("own", ben)
        assertFalse(row("own")!!.revoked)
        revoke("a", ana)
        revoke("b", ben, admin = true)
        revoke("own", "me@lid", mine = true)
        assertTrue(row("a")!!.revoked && row("b")!!.revoked && row("own")!!.revoked)
        // The same person under the phone number we know for that LID.
        take(ChatEvent.ContactSync("49151@s.whatsapp.net", ana, true, true, false, false, 1, "Ana", "", ""))
        revoke("c", "49151@s.whatsapp.net")
        assertTrue(row("c")!!.revoked)
    }

    @Test fun aDeleteInTheAccountsOwnHistoryNeedsNoName() = runBlocking {
        take(received("a"), received("own", "me@lid", mine = true))
        for (id in listOf("a", "own")) {
            val event = decodeBatch(frame(2, 1, 100, 0, group, "", id, "", ""))!!.single()
            assertNull((event as ChatEvent.Revoked).sender)
            take(event)
            assertTrue(row(id)!!.revoked)
        }
    }

    @Test fun editsNeedTheAuthorAndTheNewestOneWins() = runBlocking {
        take(received("a"), received("own", "me@lid", mine = true))
        take(ChatEvent.Edit(group, null, "a", "forged", ben, 300))
        assertEquals("text a", row("a")!!.text)
        take(ChatEvent.Edit(group, null, "a", "newer", ana, 400), ChatEvent.Edit(group, null, "a", "older", ana, 300))
        assertEquals("newer" to 400L, row("a")!!.let { it.text to it.editedAt })
        take(ChatEvent.Edit(group, null, "own", "from my phone", "me@lid", 500, mine = true))
        assertEquals("from my phone", row("own")!!.text)
    }

    @Test fun editingACaptionKeepsTheMedia() = runBlocking {
        val spec = MediaSpec(MediaKind.Photo, "image/jpeg", "", 3, caption = "old")
        val event = received("p", text = spec.label)
        take(event.copy(message = event.message.copy(media = spec, note = spec.note)))
        take(ChatEvent.Edit(group, null, "p", "new", ana, 300))
        assertEquals("new" to "Photo · new", row("p")!!.let { it.media?.caption to it.text })
        // Removing the caption arrives as an edit without text. A text message can't become empty.
        take(received("t"))
        for ((id, at) in listOf("p" to 400L, "t" to 400L))
            take(decodeBatch(frame(14, 1, at, 0, group, "", id, ana, ""))!!.single())
        assertEquals("" to "Photo", row("p")!!.let { it.media?.caption to it.text })
        assertEquals("text t" to 0L, row("t")!!.let { it.text to it.editedAt })
    }

    @Test fun markAsReadCoversEveryUnreadMessageHoweverMany() = runBlocking {
        val ids = (1..1200).map { "m$it" }
        ids.chunked(200).forEach { part -> take(*part.map { received(it) }.toTypedArray()) }
        take(received("other", chat = "9@g.us"))
        assertEquals(1200, dao.find(group)!!.unread)
        dao.readAll(group)
        assertEquals(0, dao.find(group)!!.unread)
        assertTrue(dao.unreadMessages(group, 0).isEmpty())
        assertEquals("m1", dao.receipts().first().first().id)
        assertEquals(1, dao.find("9@g.us")!!.unread)
    }

    @Test fun deletedForMeDisappearsAndAReplayCannotBringItBack() = runBlocking {
        take(received("a"), received("b"))
        assertEquals(2, dao.find(group)!!.unread)
        take(ChatEvent.HiddenHere(group, null, "a", 100))
        dao.hideMessageLocal(group, "b")
        take(received("a"), ChatEvent.HiddenHere(group, null, "later", 100), received("later"))
        assertTrue(dao.history(group, 10).first().isEmpty())
        assertEquals(0, dao.find(group)!!.unread)
    }

    @Test fun readingOnAnotherDeviceClearsOnlyUpToThatMessage() = runBlocking {
        take(received("a", time = 100), received("b", time = 200), received("c", time = 300))
        take(ChatEvent.ReadHere(group, null, "b"), ChatEvent.ReadHere(group, null, "unknown"))
        assertEquals(1, dao.find(group)!!.unread)
        assertEquals(listOf("c"), dao.unreadMessages(group, 0).map { it.id })
        assertTrue(dao.receipts().first().isEmpty())
    }

    @Test fun ticksTurnOnlyWhenEveryMemberHasTheMessage() = runBlocking {
        take(received("own", "me@lid", mine = true), received("a"))
        fun receipt(member: String, read: Boolean, id: String = "own") = ChatEvent.MemberReceipt(group, id, member, read, 500, 2)
        take(receipt(ana, read = true), receipt(ana, read = true))
        assertEquals(Delivery.Sent, row("own")!!.delivery)
        take(receipt(ben, read = false))
        assertEquals(Delivery.Delivered, row("own")!!.delivery)
        take(receipt(ben, read = true), receipt(ben, read = false))
        assertEquals(Delivery.Read, row("own")!!.delivery)
        assertEquals(listOf(500L, 500L), dao.groupReceipts(group, "own").first().map { it.readAt })
        take(receipt(ben, read = true, id = "a")) // Someone else's message has no ticks.
        assertTrue(dao.groupReceipts(group, "a").first().isEmpty())
    }

    @Test fun aWaitingPlaceholderGivesWayToItsMessage() = runBlocking {
        assertTrue(take(received("a", note = NOTE_WAITING, text = "")).isEmpty())
        assertEquals(1, dao.find(group)!!.unread)
        assertEquals(1, take(received("a")).size)
        assertEquals("text a" to "", row("a")!!.let { it.text to it.note })
        assertEquals(1, dao.find(group)!!.unread)
        take(received("a", note = NOTE_WAITING, text = "")) // A late placeholder changes nothing.
        assertEquals("text a", row("a")!!.text)
    }

    @Test fun groupNoticesAreShownButNeverCountAsMessages() = runBlocking {
        take(received("a", time = 100))
        assertTrue(take(received("n", time = 900, note = "group_join\n$ben\n1", text = "")).isEmpty())
        val summary = dao.summaries().first().single()
        assertEquals("text a" to 100L, summary.lastText to summary.chat.updated)
        assertEquals(1, summary.chat.unread)
        assertEquals(listOf("n", "a"), dao.history(group, 10).first().map { it.id })
        val notice = row("n")!!
        assertFalse(canForwardMessage(notice, true) || canReactOrPinMessage(notice, true) || notice.canQuoteLive(1000))
    }

    @Test fun theDisappearingTimerStartsWhenTheMessageIsSent() = runBlocking {
        dao.insertChat(Chat(group, "G", true))
        dao.append(Message(group, "m", 100, "hi", "You", Delivery.Pending))
        assertNotNull(dao.claimWebMessage(group, "m", timer = 60, now = 5_000))
        assertEquals(65_000L, row("m")!!.expiresAt)
        assertNull(dao.claimWebMessage(group, "m", timer = 60, now = 6_000))
        dao.resolveWebMessage(group, "m", "hi", Delivery.Pending)
        assertNull(row("m")!!.expiresAt)
    }

    @Test fun timerAndLockFollowTheNewestDecision() = runBlocking {
        take(received("a"), ChatEvent.Update(group, null, 65, 300, "604800"), ChatEvent.Update(group, null, 64, 300, "true"))
        take(ChatEvent.Update(group, null, 65, 200, "0"), ChatEvent.Update(group, null, 64, 200, "false"))
        assertEquals(604800 to true, dao.find(group)!!.let { it.timer to it.locked })
        val state = AccountState(Account("a", "A"), true, dao.summaries().first())
        assertTrue(inbox(listOf(state), null).isEmpty())
        assertEquals(1, inbox(listOf(state), null, locked = true).size)
        assertEquals(0, state.unread)
    }

    @Test fun searchCoversOldMessagesButNotLockedChats() = runBlocking {
        val direct = "9@lid"
        take(received("a", text = "Écoute 100% ça"), received("b", text = "other"), received("d", ben, direct, text = "écoute aussi"),
            received("n", note = "group_subject\nécoute", text = "écoute"))
        assertEquals(listOf("a"), dao.search(group, "écoute", 10).map { it.id })
        assertEquals(setOf("a", "d"), dao.search(null, "ÉCOUTE", 10).map { it.id }.toSet())
        assertEquals(listOf("a"), dao.search(null, "100%", 10).map { it.id })
        assertTrue(dao.search(null, "1_0", 10).isEmpty())
        take(ChatEvent.Update(direct, null, 64, 300, "true"))
        assertEquals(listOf("a"), dao.search(null, "écoute", 10).map { it.id })
        assertEquals(listOf("d"), dao.search(direct, "écoute", 10).map { it.id })
        assertEquals(1, dao.newerThan(group, "b").also { assertEquals(2, dao.newerThan(group, "a")) })
    }

    @Test fun twoChatsOfOnePersonBecomeOne() = runBlocking {
        val phone = "49151@s.whatsapp.net"
        take(received("a", phone, phone), received("b", ana, ana, time = 200), received("gone", ana, ana),
            received("gone", phone, phone))
        dao.revokeMessageLocal(ana, "gone")
        dao.saveDraft(ana, "half a thought", "b")
        take(ChatEvent.Update(ana, null, 65, 300, "86400"))
        take(ChatEvent.ContactSync(phone, ana, true, true, false, false, 1, "Ana", "", ""))
        val threads = db.threads()
        assertEquals(1, threads.duplicates().size)
        threads.mergeDuplicates(MediaFiles(app, "web-1-a"))
        assertNull(dao.find(ana))
        val chat = dao.find(phone)!!
        assertEquals("half a thought" to "b", chat.draft to chat.replyTo)
        assertEquals(listOf(2, 86400), listOf(chat.unread, chat.timer))
        assertTrue(dao.message(phone, "gone")!!.revoked)
        assertEquals(200L, chat.updated)
        assertTrue(threads.duplicates().isEmpty())
    }

    @Test fun decoderReadsTheNewRecordsAndRejectsBrokenOnes() {
        val note = decodeBatch(frame(0, 1 or 2 or (3 shl 3), 100, 0, group, "", "p", ana, "poll\nLunch?\nPizza"))!!
            .single() as ChatEvent.Received
        assertEquals(listOf("Lunch?", "poll", 3), listOf(note.message.text, note.message.noteCode, note.message.forwarded))
        val revoked = decodeBatch(frame(2, 1 or 4, 100, 0, group, "", "p", ana, ""))!!.single() as ChatEvent.Revoked
        assertTrue(revoked.admin && !revoked.mine)
        assertEquals(ChatEvent.HiddenHere(group, null, "p", 100), decodeBatch(frame(66, 1, 100, 0, group, "", "p", "", ""))!!.single())
        assertEquals(ChatEvent.ReadHere(group, null, "p"), decodeBatch(frame(67, 1, 100, 0, group, "", "p", "", ""))!!.single())
        assertEquals(ChatEvent.MemberReceipt(group, "p", ana, true, 100, 2),
            decodeBatch(frame(68, 3, 100, 2, group, "", "p", ana, ""))!!.single())
        for (broken in listOf(
            frame(0, 1 or 4, 100, 0, group, "", "p", ana, "text"), // Reserved flag.
            frame(64, 1, 100, 0, group, "", "maybe", "", ""), frame(65, 1, 100, 0, group, "", "-1", "", ""),
            frame(68, 0, 100, 2, ana, "", "p", ana, ""), frame(68, 1, 100, 2, group, "", "p", "", ""),
            frame(69, 1, 100, 0, group, "", "p", "", ""),
        )) assertNull(decodeBatch(broken))
    }
}
