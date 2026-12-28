package com.ankit.whatsyap

import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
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
import java.util.concurrent.CopyOnWriteArrayList

/** Chats and Communities have their own pins, and WhatsApp has no part in either. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PinPlacesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val account = Account("web-pins", "Work")
    private val old = "1@g.us"
    private val new = "2@g.us"
    private val sent = CopyOnWriteArrayList<ChatAction>()
    private var database: AccountDatabase? = null
    private val writerField = LinkSlot::class.java.getDeclaredField("writer").apply { isAccessible = true }
    private var slot: LinkSlot? = null

    @After fun cleanup() {
        slot?.let { writerField.set(it, null) }
        database?.close()
        app.deleteDatabase("preview-${account.id}.db")
    }

    // The model works on the main thread, which is this one, so it must not be blocked.
    private fun <T> finish(work: Deferred<T>): T {
        until { work.isCompleted }
        return runBlocking { work.await() }
    }

    private fun until(done: suspend () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!runBlocking { done() }) {
            assertTrue("Not finished after 10 seconds", System.currentTimeMillis() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun open() = AccountDatabase.open(app, account).also { database = it }.store()

    @Suppress("UNCHECKED_CAST")
    private fun model(): Pair<InboxModel, ChatStore> {
        val linked = linkedAccounts(app)
        finish(CoroutineScope(Dispatchers.Default).async { linked.restored() })
        val store = open()
        runBlocking {
            store.receive(listOf(
                ChatEvent.CommunityMeta("9@g.us", "School", true, "", false, "", 3),
                ChatEvent.Received(Message(old, "a", 100, "hi", "Ada", Delivery.Incoming), "Old", true),
                ChatEvent.Received(Message(new, "b", 200, "hi", "Ada", Delivery.Incoming), "New", true),
            ) + listOf(old, new).map { ChatEvent.CommunityMeta(it, it, false, "9@g.us", false, "", 3) }, 1000)
        }
        val signals = object : ChatSignals {
            override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String): Boolean { sent += action; return true }
        }
        slot = (LinkedAccounts::class.java.getDeclaredField("slots").apply { isAccessible = true }.get(linked) as List<LinkSlot>).last()
            .also { writerField.set(it, AccountWriter(account, store, { 1000 }, signals)) }
        return InboxModel(app) to store
    }

    private suspend fun ChatStore.order(): Pair<List<String>, List<String>> {
        val states = listOf(AccountState(account, true, summaries().first()))
        return inbox(states, null).map { it.chat.id } to communities(states, null).single().groups.map { it.chat.id }
    }

    private val key = ThreadKey(account.id, old)

    @Test fun eachListKeepsItsOwnPinsAndWhatsAppIsNotTold() = runBlocking {
        val (model, store) = model()
        assertEquals(listOf(new, old) to listOf(new, old), store.order())

        model.pin(listOf(key), true, PinPlace.Communities)
        until { store.find(old)!!.communityPinned }
        assertEquals(listOf(new, old) to listOf(old, new), store.order())
        assertFalse(store.find(old)!!.pinned)

        model.pin(listOf(key), true, PinPlace.Chats)
        until { store.find(old)!!.pinned }
        model.pin(listOf(key), false, PinPlace.Communities)
        until { !store.find(old)!!.communityPinned }
        assertEquals(listOf(old, new) to listOf(new, old), store.order())

        // A second tap that says the same changes nothing, and a restart keeps it.
        repeat(2) { model.pin(listOf(key), true, PinPlace.Communities) }
        model.pin(listOf(ThreadKey(account.id, "9@g.us")), true, PinPlace.Communities) // Written last, so both taps are done.
        until { store.find("9@g.us")!!.communityPinned }
        database!!.close()
        assertEquals(listOf(old, new) to listOf(old, new), open().order())
        assertEquals(emptyList<ChatAction>(), sent.toList())
    }

    @Test fun pinsMadeInWhatsAppChangeNothingHere() = runBlocking {
        val (_, store) = model()
        store.pin(old, true)
        store.receive(listOf(ChatEvent.Update(old, null, 10, 900, "false"), ChatEvent.Update(new, null, 10, 900, "true")), 1000)
        assertTrue(store.find(old)!!.pinned)
        assertFalse(store.find(new)!!.run { pinned || communityPinned })
    }

    @Test fun archivingAndUndoLeaveThePinsAlone() = runBlocking {
        val (model, store) = model()
        store.pin(old, true)
        model.archiveAll(listOf(key), true)
        until { model.extras.undo.value != null }
        assertTrue(store.find(old)!!.run { archived && pinned })
        model.undoArchive()
        until { !store.find(old)!!.archived }
        assertTrue(store.find(old)!!.pinned)
        assertEquals(listOf(ChatAction.Archive, ChatAction.Unarchive), sent.toList())
    }

    @Test fun joiningTwoChatsOfOnePersonKeepsThePin() = runBlocking {
        val (_, store) = model()
        // The chat pinned here last must win over what WhatsApp said about the other one long ago.
        store.insertChat(Chat("5@lid", "Ana", pinAt = 900))
        store.insertChat(Chat("5@s.whatsapp.net", "Ana", pinned = true))
        database!!.threads().merge("5@lid", "5@s.whatsapp.net")
        assertTrue(store.find("5@s.whatsapp.net")!!.pinned)
        assertNull(store.find("5@lid"))
    }
}
