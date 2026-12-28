package com.ankit.whatsyap

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UnifiedInboxTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val personal = previewAccounts[0]
    private val work = previewAccounts[1]
    private val databases = mutableMapOf<Account, AccountDatabase>()
    private val group = "compose"

    private suspend fun store(account: Account): ChatStore {
        val db = databases.getOrPut(account) { AccountDatabase.open(context, account) }
        return db.store().apply { initialize(sampleChats(account, 10000000)) }
    }

    private fun restart() {
        databases.values.forEach { it.close() }
        databases.clear()
    }

    @After
    fun cleanup() {
        restart()
        previewAccounts.forEach { context.deleteDatabase("preview-${it.id}.db") }
    }

    @Test
    fun accountAppearanceSurvivesRestartWithoutChangingThreadOwnership() = runBlocking {
        val custom = parseAccountColor("#123AbC")
        assertEquals(0xFF123ABC.toInt(), custom)
        assertEquals(0xFF000000.toInt(), parseAccountColor("000000"))
        assertNull(parseAccountColor("#xyzxyz"))
        assertNull(parseAccountColor("00000"))
        assertEquals(4, (0..3).map { accountColor(Account("web-$it", "")) }.toSet().size)
        val original = store(work).message(group, "m0")
        store(work).saveAppearance(AccountAppearance(label = "Studio", color = custom))
        store(personal).saveAppearance(AccountAppearance(label = "Home", color = 0))
        restart()
        suspend fun state(owner: Account) = AccountSession(owner, store(owner), PreviewTransport).state.first()
        val w = state(work)
        val p = state(personal)
        assertEquals("Studio", w.account.label)
        assertEquals(custom, w.account.color)
        assertEquals("Home", p.account.label)
        assertNull(accountColor(p.account))
        assertEquals(original, store(work).message(group, "m0"))
        assertEquals(setOf(ThreadKey(work.id, group), ThreadKey(personal.id, group)),
            inbox(listOf(w, p), null).filter { it.chat.id == group }.map { it.key }.toSet())
        store(work).saveAppearance(AccountAppearance(label = "Studio", color = null))
        assertEquals(accountColor(work), accountColor(state(work).account))
    }

    @Test
    fun onlyAccountsAfterTheFirstGetAnAutomaticColor() {
        fun state(slot: Int, color: Int? = null) = AccountState(Account("web-$slot-a", "", color), true, emptyList())
        fun colors(vararg slots: AccountState?) = linkedInbox(slots.toList()).map { accountColor(it.account) }
        val second = accountColor(Account("web-1-a", ""))
        assertNotNull(second)
        assertEquals(listOf(null), colors(state(0), null, null, null))
        assertEquals(listOf(null, second), colors(state(0), state(1), null, null))
        // The first account was unlinked, so the one left is alone.
        assertEquals(listOf(null), colors(null, state(1), null, null))
        // A color someone picked always shows, and "No color" still hides it on a later account.
        val picked = 0xFF123ABC.toInt()
        assertEquals(listOf(androidx.compose.ui.graphics.Color(picked), null), colors(state(0, picked), state(1, 0)))
        assertTrue(colors().isEmpty())
    }

    @Test
    fun filtersPreserveDistinctThreadsWithTheSameId() = runBlocking {
        val accounts = previewAccounts.map { AccountState(it, true, store(it).summaries().first()) }
        val rows = inbox(accounts, null)
        assertEquals(11, rows.size)
        assertEquals(11, rows.map { it.key }.distinct().size)
        assertEquals(listOf("compose", "saved", "ada"), rows.take(3).map { it.chat.id })
        assertEquals(2, filterRows(rows, ChatFilter.Groups, "COMPOSE").size)
        assertEquals(work, filterRows(rows, ChatFilter.Unread, "compose").single().account)
        assertEquals(personal, filterRows(inbox(accounts, personal.id), ChatFilter.All, "ada").single().account)
        assertTrue(inbox(accounts, "missing").isEmpty())
    }

    @Test
    fun offlineWorkReplySurvivesRestartAndLeavesPersonalDraftAlone() = runBlocking {
        val sent = mutableListOf<Pair<Account, Message>>()
        val transport = Transport { account, message -> sent.add(account to message) }
        val first = store(work)
        first.setConnection(Connection(online = false))
        first.saveDraft(group, "I’ll test", "m1")
        AccountSession(work, first, transport).send(ThreadKey(work.id, group), "I’ll test", "m1")
        store(personal).saveDraft(group, "Saturday!", "m1")
        restart()

        val restored = store(work)
        val pending = restored.nextPending().first()!!
        assertEquals(Delivery.Pending, restored.summaries().first().single { it.chat.id == group }.latestDelivery)
        assertEquals("Ada Lovelace · Yes! It feels much better on a small screen.", pending.quote)
        assertFalse(restored.connection().first()!!.online)
        assertEquals("", restored.find(group)!!.draft)
        val other = store(personal)
        val worker = launch { AccountSession(work, restored, transport).deliverPending() }
        try {
            delay(150)
            assertTrue(sent.isEmpty())
            restored.setConnection(Connection())
            withTimeout(5000) { restored.nextPending().first { it == null } }
            assertEquals(listOf(work to pending), sent)
            assertEquals(Delivery.Sent, restored.message(group, pending.id)?.delivery)
            assertEquals(Delivery.Sent, restored.summaries().first().single { it.chat.id == group }.latestDelivery)
            assertEquals("Saturday!", other.find(group)?.draft)
            assertEquals("m1", other.find(group)?.replyTo)
            assertNull(other.message(group, pending.id))
            assertNull(other.nextPending().first())
        } finally { worker.cancelAndJoin() }
    }

    @Test
    fun duplicateAndLateIncomingMessagesDoNotInflateCountsOrReplaceNewerPreview() = runBlocking {
        val db = store(personal)
        val latest = Message(group, "same", 12345678, "New", "Ada", Delivery.Incoming)
        db.append(latest, unread = true)
        db.append(latest, unread = true)
        db.append(latest.copy(id = "older", time = 11000000, text = "Old"), unread = true)
        assertEquals(2, db.find(group)?.unread)
        val summary = db.summaries().first().single { it.chat.id == group }
        assertEquals("Ada" to "New", summary.lastAuthor to summary.lastText)
        db.markRead(group)
        db.togglePin(group)
        assertEquals(0, db.find(group)?.unread)
        assertTrue(db.find(group)!!.pinned)
        assertEquals(3, store(work).find(group)?.unread)
        assertNull(store(work).message(group, "same"))
    }

    @Test
    fun oneBlockedTransportDoesNotBlockAnotherAccountWithMatchingMessageIds() = runBlocking {
        val slow = store(work)
        val fast = store(personal)
        val item = Message(group, "shared-id", 11000000, "Work only", "You", Delivery.Pending)
        slow.append(item)
        fast.append(item.copy(text = "Personal only"))
        val started = CompletableDeferred<Unit>()
        val transport = Transport { account, _ ->
            if (account == work) {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        val workWorker = launch { AccountSession(work, slow, transport).deliverPending() }
        val personalWorker = launch { AccountSession(personal, fast, transport).deliverPending() }
        try {
            withTimeout(5000) {
                started.await()
                fast.nextPending().first { it == null }
            }
            assertEquals(Delivery.Sent, fast.message(group, item.id)?.delivery)
            assertEquals("Personal only", fast.message(group, item.id)?.text)
            assertEquals(item, slow.nextPending().first())
        } finally {
            workWorker.cancelAndJoin()
            personalWorker.cancelAndJoin()
        }
    }

    @Test
    fun failedDeliveryWaitsForManualRetryWithoutStoppingOtherMessages() = runBlocking {
        val db = store(work)
        val attempts = mutableListOf<String>()
        val session = AccountSession(work, db, Transport { _, message ->
            attempts += message.id
            if (attempts.size == 1) throw java.io.IOException("Simulated rejection")
        })
        val item = Message(group, "first", 12000000, "Try again", "You", Delivery.Pending)
        db.append(item)
        // A backwards wall clock must not reorder locally enqueued messages.
        db.append(item.copy(id = "second", time = 11000000))
        val worker = launch { session.deliverPending() }
        try {
            withTimeout(5000) { db.nextPending().first { it == null } }
            assertEquals(listOf("first", "second"), attempts)
            assertEquals(Delivery.Failed, db.message(group, "first")?.delivery)
            assertEquals(Delivery.Sent, db.message(group, "second")?.delivery)
            db.retry(group, "second")
            db.retry(group, "first")
            db.retry(group, "first")
            withTimeout(5000) { db.nextPending().first { it == null } }
            assertEquals(listOf("first", "second", "first"), attempts)
            assertEquals(Delivery.Sent, db.message(group, "first")?.delivery)
            assertEquals(1, db.history(group, 20).first().count { it.id == "first" })
        } finally { worker.cancelAndJoin() }
    }

    @Test
    fun disconnectDuringDeliveryRetainsPendingMessageAndNewerDraft() = runBlocking {
        val db = store(work)
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val attempts = mutableListOf<String>()
        val session = AccountSession(work, db, Transport { _, message ->
            attempts += message.id
            if (attempts.size == 1) {
                started.complete(Unit)
                try { awaitCancellation() } finally { cancelled.complete(Unit) }
            }
        })
        session.send(ThreadKey(work.id, group), "One", null)
        val original = db.nextPending().first()!!
        val worker = launch { session.deliverPending() }
        try {
            withTimeout(5000) { started.await() }
            db.saveDraft(group, "Two", "m0")
            db.setConnection(Connection(online = false))
            withTimeout(5000) { cancelled.await() }
            assertEquals(original, db.nextPending().first())
            db.setConnection(Connection())
            withTimeout(5000) { db.nextPending().first { it == null } }
            assertEquals(listOf(original.id, original.id), attempts)
            assertEquals("Two", db.find(group)?.draft)
            assertEquals("m0", db.find(group)?.replyTo)
        } finally { worker.cancelAndJoin() }
    }

    @Test
    fun wrongAccountCannotSubmit() = runBlocking {
        val db = store(work)
        val session = AccountSession(work, db, PreviewTransport)
        val failure = runCatching { session.send(ThreadKey(personal.id, group), "no", null) }
        assertTrue(failure.exceptionOrNull() is IllegalArgumentException)
        assertNull(db.nextPending().first())
    }
}
