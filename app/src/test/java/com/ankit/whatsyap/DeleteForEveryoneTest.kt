package com.ankit.whatsyap

import androidx.compose.ui.graphics.compositeOver
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Who may delete what for everyone, and what the engine is asked to do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeleteForEveryoneTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val account = Account("web-0-" + "d".repeat(64), "Local QA")
    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L
    private var database: AccountDatabase? = null
    private val writerField = LinkSlot::class.java.getDeclaredField("writer").apply { isAccessible = true }
    private var slot: LinkSlot? = null
    private val asked = java.util.concurrent.CopyOnWriteArrayList<List<String>>()
    private var answer = true
    @Volatile private var gate = kotlinx.coroutines.CompletableDeferred(Unit)

    @After fun cleanup() {
        slot?.let { writerField.set(it, null) }
        database?.close()
    }

    private fun theirs(hours: Long = 1, id: String = "a") = Message("1@g.us", id, now - hours * hour, "hi", "42@lid", Delivery.Incoming)
    private fun mine(hours: Long = 1, id: String = "b") = Message("1@g.us", id, now - hours * hour, "hi", "You", Delivery.Read)

    @Test fun anAdminHasTwoDaysForTheMessagesOfOthers() {
        fun may(admin: Boolean?, vararg messages: Message) = canRevokeSelectedMessages(messages.toList(), live = true, admin = admin, now = now)
        assertTrue(may(true, theirs(), mine()))
        assertTrue(may(true, theirs(48)))
        assertFalse(may(true, theirs(49)))
        assertTrue(may(false, mine(60)))
        assertFalse(may(false, mine(61)))
        assertFalse(may(false, theirs()))
        assertFalse(may(null, theirs()))
        assertFalse(may(true, theirs().copy(author = "")))
        assertFalse(may(true, theirs().copy(revoked = true)))
        assertFalse(may(true, theirs().copy(note = "group_title\nChess")))
        assertFalse(may(true))
    }

    @Test fun theDialogSaysWhyItOnlyDeletesHere() {
        fun why(admin: Boolean?, vararg messages: Message) = revokeRefusal(messages.toList(), live = true, admin = admin, now = now)
        assertEquals(R.string.message_delete_only_own, why(false, mine(), theirs()))
        assertEquals(R.string.message_delete_too_late, why(false, mine(61)))
        assertEquals(R.string.message_delete_too_late, why(true, theirs(49)))
        assertEquals(R.string.message_delete_admin_unknown, why(null, mine(), theirs()))
        assertNull(why(null, mine()))
        assertNull(why(true, theirs()))
        assertNull(why(false, mine().copy(delivery = Delivery.Pending)))
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun model(vararg messages: Message): Pair<InboxModel, ChatStore> {
        val linked = linkedAccounts(app)
        until { CoroutineScope(Dispatchers.Default).async { linked.restored() } }
        val store = androidx.room.Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build().also { database = it }.store()
        store.receive(messages.map { ChatEvent.Received(it, "Chess", groupChat = true) }, now)
        val signals = object : ChatSignals {
            override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String): Boolean {
                asked += listOf(chat, action.name, sender, ids)
                gate.await()
                return answer
            }
        }
        slot = (LinkedAccounts::class.java.getDeclaredField("slots").apply { isAccessible = true }.get(linked) as List<LinkSlot>).last()
            .also { writerField.set(it, AccountWriter(account, store, { now }, signals)) }
        return InboxModel(app) to store
    }

    private fun <T> until(work: () -> kotlinx.coroutines.Deferred<T>) = work().let { job -> wait { job.isCompleted } }

    private fun wait(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertTrue("Not finished after 10 seconds", done())
    }

    private fun ChatStore.revoked(id: String) = runBlocking { message("1@g.us", id)!!.revoked }

    @Test fun eachMessageIsDeletedInTheRightWay() = runBlocking {
        val (model, store) = model(theirs(), mine())
        model.deleteMessages(ThreadKey(account.id, "1@g.us"), listOf(theirs(), mine()), forEveryone = true)
        wait { store.revoked("a") && store.revoked("b") }
        assertEquals(listOf(listOf("1@g.us", "RevokeMemberMessage", "42@lid", "a"), listOf("1@g.us", "RevokeMessage", "", "b")), asked.toList())
        assertFalse(store.message("1@g.us", "a")!!.hidden)
    }

    @Test fun deletingHereNamesWhoWroteIt() = runBlocking {
        val failed = mine(id = "c").copy(delivery = Delivery.Failed)
        val (model, store) = model(theirs(), mine(), failed)
        model.deleteMessages(ThreadKey(account.id, "1@g.us"), listOf(theirs(), mine(), failed), forEveryone = false)
        wait { runBlocking { store.history("1@g.us", 5).first().isEmpty() } }
        assertEquals(listOf(listOf("1@g.us", "DeleteIncomingForMe", "42@lid", "a"), listOf("1@g.us", "DeleteMineForMe", "", "b")), asked.toList())
    }

    @Test fun aDeleteIsFinishedAfterTheScreenIsGone() = runBlocking {
        val waiting = kotlinx.coroutines.CompletableDeferred<Unit>().also { gate = it }
        val (model, store) = model(theirs())
        model.deleteMessages(ThreadKey(account.id, "1@g.us"), listOf(theirs()), forEveryone = true)
        wait { asked.size == 1 }
        assertFalse(store.revoked("a"))
        androidx.lifecycle.ViewModelStore().apply { put("inbox", model) }.clear()
        waiting.complete(Unit)
        wait { store.revoked("a") }
    }

    @Test fun aRefusedDeleteLeavesTheMessage() = runBlocking {
        answer = false
        val (model, store) = model(theirs())
        model.deleteMessages(ThreadKey(account.id, "1@g.us"), listOf(theirs()), forEveryone = true)
        wait { asked.size == 1 }
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertFalse(store.revoked("a"))
        assertEquals("hi", store.history("1@g.us", 5).first().single().text)
    }

    @Test fun theEngineKnowsTheActionsByNumber() {
        assertEquals(20, ChatAction.RevokeMessage.code)
        assertEquals(31, ChatAction.RevokeMemberMessage.code)
        assertEquals(ChatAction.entries.size, ChatAction.entries.map { it.code }.toSet().size)
    }

    @Test fun aWaveKeepsItsLoudestMoments() {
        val bars = ByteArray(64) { if (it == 40) 100 else 10 }
        for (count in listOf(1, 7, 30, 64, 200)) {
            val shown = fitBars(bars, count)
            assertEquals(minOf(count, 64), shown.size)
            assertEquals("$count", 1f, shown.max())
        }
        assertEquals(.1f, fitBars(bars, 30).first())
        assertEquals(1, fitBars(bars, 0).size)
    }

    @Test fun voiceNotesCanBeReadOnAnyBubble() {
        for (fill in listOf(0xFF7B90C8, 0xFF194A36, 0xFFABF0DB, 0xFF303136, 0xFFA8CBF8).map { androidx.compose.ui.graphics.Color(it) })
            for (text in listOf(androidx.compose.ui.graphics.Color.White, androidx.compose.ui.graphics.Color.Black)) {
                val voice = WaLightColors.copy(outgoingBubble = fill, textPrimary = text).voiceColors(mine = true)
                assertTrue("$fill", contrastRatio(voice.ink, fill) >= 4.5)
                assertTrue("$fill", contrastRatio(voice.quiet.compositeOver(fill), fill) >= 4.5)
                assertTrue("$fill", contrastRatio(voice.accent, fill) >= 3.0)
            }
    }
}
