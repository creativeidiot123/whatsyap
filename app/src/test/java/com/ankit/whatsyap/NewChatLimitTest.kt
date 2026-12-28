package com.ankit.whatsyap

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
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
class NewChatLimitTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val databases = mutableListOf<AccountDatabase>()
    private val stranger = "700@s.whatsapp.net"
    private val friend = "800@s.whatsapp.net"
    private val group = "123@g.us"
    private val far get() = SystemClock.now() + 3_600_000

    @After fun close() {
        databases.forEach { it.close() }
        for (slot in 0..1) app.deleteDatabase("preview-${name(slot)}.db")
    }

    private fun name(slot: Int) = "web-$slot-limit"

    private fun open(slot: Int) = AccountDatabase.open(app, Account(name(slot), "A")).also(databases::add)

    /** Hands every message on like the real session does. WhatsApp's answers come from [answer]. */
    private inner class Fake(slot: Int = 0) : WebConnection {
        override val accountId = name(slot)
        override val store = open(slot).store()
        val callbacks = WebCallbacks(store).apply { update(1, 0, "a".repeat(64)); update(3, 0, "") }
        override val state = callbacks.state
        override val newChatsUntil = callbacks.newChatsUntil
        val sent = MutableStateFlow(emptyList<String>())
        var other: String? = null
        override suspend fun start() = true
        override suspend fun network(action: Int) = false
        override suspend fun alias(chat: String): String? = other
        override suspend fun setting(key: String, value: String, photo: ByteArray): String? = null
        override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = true
        override suspend fun unlink() = Shutdown.Closed
        override suspend fun submit(key: ThreadKey, id: String): Submission {
            checkNotNull(store.claimWebMessage(key.chatId, id))
            sent.update { it + id }
            return Submission.Submitted
        }

        suspend fun queue(chat: String, id: String, media: MediaSpec? = null) {
            store.insertChat(Chat(chat, chat, groupChat = chat.endsWith("@g.us")))
            store.append(Message(chat, id, SystemClock.now(), id, "You", Delivery.Pending, media = media))
        }
        suspend fun hearFrom(chat: String) = store.receive(listOf(ChatEvent.Received(
            Message(chat, "in-$chat", 5, "hello", chat, Delivery.Incoming), chat, chat.endsWith("@g.us"))), 10)
        suspend fun answer(chat: String, id: String, kind: Int, code: Long = 0) = withContext(Dispatchers.IO) {
            callbacks.commit(progress(chat, id, kind, code))
        }
    }

    private fun progress(chat: String, id: String, kind: Int, code: Long = 0): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).run {
            writeInt(2); writeInt(1); writeByte(kind); writeByte(0); writeLong(0); writeLong(code)
            for (text in listOf(chat, "", id, "", "")) { writeInt(text.length); writeBytes(text) }
        }
        return out.toByteArray()
    }

    @Test fun onlyAFailedMessageMayCarryARefusal() {
        assertEquals(listOf(ChatEvent.Progress(friend, null, "a", Delivery.Failed, 463)), decodeBatch(progress(friend, "a", 6, 463)))
        assertEquals(listOf(ChatEvent.Progress(friend, null, "a", Delivery.Failed)), decodeBatch(progress(friend, "a", 6)))
        assertEquals(listOf(ChatEvent.Progress(friend, null, "a", Delivery.Sent)), decodeBatch(progress(friend, "a", 3)))
        assertNull(decodeBatch(progress(friend, "a", 3, 463)))
        assertNull(decodeBatch(progress(friend, "a", 6, -1)))
        assertNull(decodeBatch(progress(friend, "a", 6, 70_000)))
    }

    @Test fun aRefusalIsKeptOverARestartAndClearedByRetry() = runBlocking {
        val web = Fake()
        web.queue(friend, "a")
        web.submit(ThreadKey(web.accountId, friend), "a")
        assertTrue(web.answer(friend, "a", 6, 479))
        databases.removeAt(0).close()
        val again = open(0).store()
        assertEquals(Delivery.Failed to 479, again.message(friend, "a")!!.let { it.delivery to it.refusal })
        again.retry(friend, "a")
        assertEquals(Delivery.Pending to 0, again.message(friend, "a")!!.let { it.delivery to it.refusal })
    }

    @Test fun aLateRefusalChangesNothingThatArrived() = runBlocking {
        val web = Fake()
        web.queue(friend, "a")
        web.submit(ThreadKey(web.accountId, friend), "a")
        web.answer(friend, "a", 4)
        web.answer(friend, "a", 6, 463)
        assertEquals(Delivery.Delivered to 0, web.store.message(friend, "a")!!.let { it.delivery to it.refusal })
    }

    @Test fun aRestrictionHoldsFirstMessagesAndNothingElse() = runBlocking {
        val web = Fake()
        web.callbacks.update(26, far, "")
        assertEquals("The connection is not affected", WebState.Online, web.state.value)
        web.hearFrom(friend)
        val photo = MediaSpec(MediaKind.Photo, "image/jpeg", "a.jpg", 5)
        // The held ones come first, so they would block the others if they stayed in the queue.
        web.queue(stranger, "text to a stranger")
        web.queue(stranger, "photo to a stranger", photo)
        web.queue(friend, "text to a friend")
        web.queue(friend, "photo to a friend", photo)
        web.queue(group, "text to a group")
        val lanes = launch { web.deliverMessages() }
        try {
            withTimeout(10_000) { web.sent.first { it.size == 3 } }
            withTimeout(10_000) { web.store.nextPending().first { it == null } }
            assertEquals(setOf("text to a friend", "photo to a friend", "text to a group"), web.sent.value.toSet())
            for (id in listOf("text to a stranger", "photo to a stranger"))
                assertEquals(Delivery.Failed to HELD_BACK, web.store.message(stranger, id)!!.let { it.delivery to it.refusal })

            // Being allowed again sends nothing by itself.
            web.callbacks.update(26, 0, "")
            delay(300)
            assertEquals(3, web.sent.value.size)
            web.store.retry(stranger, "text to a stranger")
            withTimeout(10_000) { web.sent.first { "text to a stranger" in it } }
        } finally { lanes.cancelAndJoin() }
        assertEquals(0, web.store.message(stranger, "text to a stranger")!!.refusal)
    }

    @Test fun aRestrictionThatIsOverHoldsNothing() = runBlocking {
        val web = Fake()
        web.queue(stranger, "a")
        val item = web.store.message(stranger, "a")!!
        web.callbacks.update(26, 1_000, "")
        assertFalse(web.holdBack(item) { 1_000 })
        assertTrue(web.holdBack(item) { 999 })
    }

    @Test fun aChatThatWasClearedIsNotNewAndAnUnansweredTryDoesNotMakeItOld() = runBlocking {
        val web = Fake()
        web.queue(stranger, "a")
        web.submit(ThreadKey(web.accountId, stranger), "a")
        assertFalse("Still unconfirmed", web.store.hasTalked(stranger))
        web.answer(stranger, "a", 6, 463)
        assertFalse(web.store.hasTalked(stranger))
        web.store.insertChat(Chat(friend, friend, clearedThrough = 5))
        assertTrue(web.store.hasTalked(friend))
        // History can bring a timer without saying since when.
        web.store.insertChat(Chat("901@lid", "901@lid", timer = 86_400))
        assertTrue(web.store.hasTalked("901@lid"))
    }

    @Test fun aChatWhoseMessagesAllDisappearedIsNotNew() = runBlocking {
        val web = Fake()
        val now = SystemClock.now()
        web.callbacks.update(26, far, "")
        web.store.receive(listOf(ChatEvent.Received(Message(friend, "in", now - 90_000, "hello", friend, Delivery.Incoming,
            expiresAt = now - 90_000 + 86_400_000), friend, false)), now)
        web.store.expire(now + 86_400_000)
        assertNull(web.store.message(friend, "in"))
        web.queue(friend, "a")
        assertFalse(web.holdBack(web.store.message(friend, "a")!!))
    }

    @Test fun someoneKnownByTheirOtherAddressIsNotNew() = runBlocking {
        val web = Fake()
        web.callbacks.update(26, far, "")
        web.hearFrom("900@lid")
        web.queue(stranger, "a")
        web.other = "900@lid"
        assertFalse(web.holdBack(web.store.message(stranger, "a")!!))
        web.other = "901@lid"
        assertTrue(web.holdBack(web.store.message(stranger, "a")!!))
    }

    @Test fun oneAccountsRestrictionLeavesTheOtherAlone() = runBlocking {
        val (limited, free) = Fake(0) to Fake(1)
        limited.callbacks.update(26, far, "")
        for (web in listOf(limited, free)) web.queue(stranger, "a")
        assertTrue(limited.holdBack(limited.store.message(stranger, "a")!!))
        assertFalse(free.holdBack(free.store.message(stranger, "a")!!))
    }

    @Test fun theRestrictionEndsOnTimeWithoutAnotherNotice() = runBlocking {
        val source = MutableStateFlow(SystemClock.now() + 300)
        val seen = withTimeout(10_000) { source.untilOver().take(2).toList() }
        assertEquals(listOf(source.value, 0L), seen)
        assertEquals(0L, MutableStateFlow(5L).untilOver().first())
    }

    @Test fun theAccountRowKnowsUntilWhen() = runBlocking {
        withTimeout(15_000) {
            val web = Fake()
            val slot = LinkSlot(app, 1, this) { it(web) }
            slot.open(false)
            slot.shown.first { it.phase == LinkPhase.Online && it.until == 0L }
            val end = far
            web.callbacks.update(26, end, "")
            assertEquals(end, slot.shown.first { it.until > 0 }.until)
            assertEquals(end, slot.inbox.value?.newChatsUntil)
            web.callbacks.update(26, 0, "")
            slot.shown.first { it.phase == LinkPhase.Online && it.until == 0L }
            web.callbacks.update(5, end, "")
            assertEquals(end, slot.shown.first { it.phase == LinkPhase.Cooling }.until)
            slot.stop(true)
            slot.shown.first { it.phase == LinkPhase.Unlinked && it.until == 0L }
        }
        Unit
    }

    @Test fun anAlbumShowsTheReasonOfTheFileThatFailed() {
        fun file(id: String, delivery: Delivery, refusal: Int = 0) = Message(friend, id, 1, "", "You", delivery, refusal = refusal,
            media = MediaSpec(MediaKind.Photo, "image/jpeg", "a.jpg", 5))
        val shown = listOf(file("a", Delivery.Failed, 475), file("b", Delivery.Sent)).asOne()
        assertEquals(Delivery.Failed to 475, shown.delivery to shown.refusal)
        assertEquals(0, listOf(file("a", Delivery.Sent), file("b", Delivery.Sent)).asOne().refusal)
    }
}
