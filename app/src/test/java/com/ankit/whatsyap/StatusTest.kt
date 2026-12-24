package com.ankit.whatsyap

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
class StatusTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val personal = previewAccounts[0]
    private val work = previewAccounts[1]
    private val databases = mutableMapOf<Account, AccountDatabase>()
    private val now = 100_000_000L

    private suspend fun store(account: Account): ChatStore {
        val db = databases.getOrPut(account) { AccountDatabase.open(context, account) }
        return db.store().apply { initialize(sampleChats(account, now), sampleStatuses(account, now)) }
    }

    @After
    fun cleanup() {
        databases.values.forEach { it.close() }
        previewAccounts.forEach { context.deleteDatabase("preview-${it.id}.db") }
    }

    private fun posted(id: String, time: Long = now, author: String = "Linus") =
        ChatEvent.StatusPosted(Status(id, author, "update $id", 0xFF000000.toInt(), time, time + STATUS_LIFETIME))

    private suspend fun states() = previewAccounts.map { AccountState(it, true, emptyList(), store(it).statuses().first()) }

    @Test
    fun threadsKeepAccountsApartAndPutUnseenFirst() = runBlocking {
        val threads = statusThreads(states())

        // Ada posts in both accounts and stays two separate threads.
        assertEquals(setOf(personal, work), threads.filter { it.author == "Ada Lovelace" }.map { it.account }.toSet())
        assertEquals(threads.size, threads.map { it.key }.distinct().size)
        assertTrue(threads.takeWhile { it.unseen }.size == threads.count { it.unseen })
        val grace = threads.single { it.author == "Grace Hopper" }
        assertEquals(listOf("s1", "s2"), grace.items.map { it.id })
        assertEquals(0, grace.startIndex)
        assertFalse(threads.single { it.author == "Ada Lovelace" && it.account == work }.unseen)
    }

    @Test
    fun seeingAnUpdateOnlyAffectsThatAccount() = runBlocking {
        // Both sample accounts use the id "s1" for different people.
        store(work).markStatusSeen("s1")

        assertTrue(store(work).statuses().first().single { it.id == "s1" }.seen)
        assertFalse(store(personal).statuses().first().single { it.id == "s1" }.seen)
        val grace = statusThreads(states()).single { it.author == "Grace Hopper" }
        assertEquals(1, grace.startIndex)
    }

    @Test
    fun duplicatesAndExpiredPostsAreIgnored() = runBlocking {
        val store = store(work)
        val before = store.statuses().first().size
        store.receive(listOf(posted("n1"), posted("n1"), posted("old", time = now - STATUS_LIFETIME)), now)

        assertEquals(before + 1, store.statuses().first().size)
        assertNull(store.statuses().first().find { it.id == "old" })
    }

    @Test
    fun deletedUpdatesDisappearAndStayDeleted() = runBlocking {
        val store = store(work)
        store.receive(listOf(posted("d1"), ChatEvent.StatusRevoked("d1", now + 1)), now + 1)
        // Deleted before it arrived, then the original turns up.
        store.receive(listOf(ChatEvent.StatusRevoked("late", now), posted("late")), now + 2)
        store.receive(listOf(posted("d1")), now + 3)

        val ids = store.statuses().first().map { it.id }
        assertFalse("d1" in ids)
        assertFalse("late" in ids)
    }

    @Test
    fun updatesExpireAfterADay() = runBlocking {
        val store = store(personal)
        val first = store.statuses().first().minBy { it.expiresAt }
        assertEquals(first.expiresAt, store.nextExpiry().first())

        store.expire(first.expiresAt - 1)
        assertTrue(store.statuses().first().any { it.id == first.id })
        store.expire(first.expiresAt)
        assertFalse(store.statuses().first().any { it.id == first.id })
        assertEquals(store.statuses().first().minOf { it.expiresAt }, store.nextExpiry().first())
    }

    @Test
    fun previewStatusMatchesViewerStartingUpdate() = runBlocking {
        val before = statusThreads(states()).single { it.author == "Grace Hopper" }
        assertEquals("s1", before.previewStatus()?.id)

        store(work).markStatusSeen("s1")
        val afterFirst = statusThreads(states()).single { it.author == "Grace Hopper" }
        assertEquals("s2", afterFirst.previewStatus()?.id)

        store(work).markStatusSeen("s2")
        val allSeen = statusThreads(states()).single { it.author == "Grace Hopper" }
        assertEquals("s1", allSeen.previewStatus()?.id)
    }
}
