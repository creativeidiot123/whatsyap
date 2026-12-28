package com.ankit.whatsyap

import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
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

/** WhatsApp's forwarding limits, in the rule itself and in the model that sends. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ForwardLimitTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val account = previewAccounts[1]
    private val now = 1_800_000_000_000L
    private val people = (1..6).map { "p$it" }
    private val groups = (1..6).map { "g$it" }
    private var database: AccountDatabase? = null
    private val writerField = LinkSlot::class.java.getDeclaredField("writer").apply { isAccessible = true }
    private var slot: LinkSlot? = null

    @After fun cleanup() {
        slot?.let { writerField.set(it, null) }
        database?.close()
        app.deleteDatabase("preview-${account.id}.db")
    }

    private fun message(id: String, forwarded: Int) = Message("source", id, now, "text $id", "Ada", Delivery.Incoming, forwarded = forwarded)

    @Test fun theLimitFollowsHowOftenAMessageWasForwarded() {
        fun limit(vararg times: Int) = forwardLimit(times.map { message("m$it", it) }).let { it.chats to it.groups }
        assertEquals(5 to 5, limit(0))
        assertEquals(5 to 1, limit(1))
        assertEquals(5 to 1, limit(4))
        assertEquals(1 to 1, limit(5))
        assertEquals(1 to 1, limit(31))
        // One strict message in a selection makes all of it strict.
        assertEquals(5 to 1, limit(0, 1))
        assertEquals(1 to 1, limit(0, 1, 5))
        assertTrue(ForwardLimit(groups = 1).allows(5, 1))
        assertFalse(ForwardLimit(groups = 1).allows(2, 2))
        assertFalse(ForwardLimit().allows(6, 0))
    }

    /** What the app does finishes on the main thread, which is this one. Blocking it here would wait forever. */
    private fun <T> finish(work: Deferred<T>): T {
        val end = System.currentTimeMillis() + 10_000
        while (!work.isCompleted && System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertTrue("Not finished after 10 seconds", work.isCompleted)
        return runBlocking { work.await() }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun model(): Pair<InboxModel, ChatStore> {
        val linked = linkedAccounts(app)
        finish(CoroutineScope(Dispatchers.Default).async { linked.restored() })
        val store = AccountDatabase.open(app, account).also { database = it }.store()
        store.receive((people + groups).map {
            ChatEvent.Received(Message(it, "first-$it", now, "hi", "Ada", Delivery.Incoming), it, groupChat = it in groups)
        }, now)
        slot = (LinkedAccounts::class.java.getDeclaredField("slots").apply { isAccessible = true }.get(linked) as List<LinkSlot>).last()
            .also { writerField.set(it, AccountWriter(account, store, { now })) }
        return InboxModel(app) to store
    }

    private fun InboxModel.forward(to: List<String>, vararg messages: Message): Boolean {
        val done = CompletableDeferred<Boolean>()
        forwardMessages(account.id, to.map { ThreadKey(account.id, it) }, messages.toList()) { done.complete(it) }
        return finish(done)
    }

    private suspend fun ChatStore.reached(text: String) =
        (people + groups).filter { chat -> history(chat, 50).first().any { it.mine && it.text == text } }

    @Test fun theModelSendsNothingBeyondTheLimit() = runBlocking {
        val (model, store) = model()
        assertFalse(model.forward(people, message("six", 0)))
        assertFalse(model.forward(groups.take(2), message("groups", 1)))
        assertFalse(model.forward(people.take(2), message("many", 5)))
        for (id in listOf("six", "groups", "many")) assertEquals(id, emptyList<String>(), store.reached("text $id"))

        assertTrue(model.forward(groups.take(5), message("fresh", 0)))
        assertEquals(groups.take(5), store.reached("text fresh"))
        assertTrue(model.forward(people.take(4) + groups[0], message("once", 1)))
        assertEquals(people.take(4) + groups[0], store.reached("text once"))
        assertTrue(model.forward(listOf(groups[1]), message("often", 5)))
        assertEquals(6, store.history(groups[1], 50).first().single { it.text == "text often" }.forwarded)
    }

    @Test fun forwardingAndSharingKeepAnUnsentDraft() = runBlocking {
        val (model, store) = model()
        val chats = people.take(2)
        for (chat in chats) store.saveDraft(chat, "half a thought", "first-$chat")
        assertTrue(model.forward(listOf(chats[0]), message("passed on", 0)))
        model.extras.shareTo(listOf(ThreadKey(account.id, chats[1])), SharedContent("a link", emptyList()))
        val end = System.currentTimeMillis() + 10_000
        while (store.reached("a link").isEmpty() && System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertEquals(listOf(chats[1]), store.reached("a link"))
        for (chat in chats) store.find(chat)!!.let { assertEquals(chat, "half a thought" to "first-$chat", it.draft to it.replyTo) }
        // The chat's own text box still empties when its text is sent.
        finish(CoroutineScope(Dispatchers.Default).async {
            AccountWriter(account, store, { now }).send(ThreadKey(account.id, chats[0]), "half a thought", reply = null)
        })
        assertEquals("", store.find(chats[0])!!.draft)
    }

    @Test fun sharedTextReachesFiveChatsAtMost() = runBlocking {
        val (model, store) = model()
        model.extras.shareTo((people + people[0]).map { ThreadKey(account.id, it) }, SharedContent("  from a browser ", emptyList()))
        val end = System.currentTimeMillis() + 10_000
        while (store.reached("from a browser").size < 5 && System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(people.take(5), store.reached("from a browser"))
        assertEquals(1, store.history(people[0], 50).first().count { it.mine })
    }
}
