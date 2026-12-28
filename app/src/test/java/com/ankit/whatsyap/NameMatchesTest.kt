package com.ankit.whatsyap

import androidx.room.Room
import java.util.concurrent.atomic.AtomicInteger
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
class NameMatchesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val databases = mutableListOf<AccountDatabase>()
    private val pn = "15551234567@s.whatsapp.net"
    private val lid = "42001234@lid"

    @After fun close() = databases.forEach { it.close() }

    /** [known] is what this account's engine has learned about who is who. */
    private inner class Fake(index: Int = 0, val known: MutableMap<String, String> = java.util.concurrent.ConcurrentHashMap()) : WebConnection {
        override val accountId = "web-$index-" + "a".repeat(64)
        override val store = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
            .also { databases.add(it) }.store()
        val callbacks = WebCallbacks(store).apply { update(1, 0, "a".repeat(64)) }
        override val state = callbacks.state
        val asked = AtomicInteger()
        override suspend fun start() = true
        override suspend fun network(action: Int) = true
        override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = true
        override suspend fun alias(chat: String): String? { asked.incrementAndGet(); return known[chat] }
        override suspend fun setting(key: String, value: String, photo: ByteArray): String? = null
        override suspend fun submit(key: ThreadKey, id: String) = Submission.Rejected
        override suspend fun unlink() = Shutdown.LocalOnly
        fun online() = callbacks.update(3, 0, "")
        suspend fun name(jid: String, name: String, at: Long = 0) = store.receive(listOf(ChatEvent.ContactSync(jid, null,
            hasSaved = false, isSaved = false, hasPush = true, hasVerified = false, at = at, savedName = "", pushName = name, verifiedName = "")), 1000)
        suspend fun sender(jid: String) = ContactBook(store.contacts().first()).displaySender(jid)
        suspend fun until(jid: String, name: String) = withTimeout(10_000) {
            store.contacts().first { ContactBook(it).displaySender(jid) == name }
        }
    }

    private fun check(block: suspend CoroutineScope.() -> Unit) = runBlocking {
        withTimeout(30_000) { coroutineScope { block(); coroutineContext.cancelChildren() } }
    }

    @Test fun aNameSavedUnderANumberShowsOnceItsHiddenAddressIsKnown() = check {
        val web = Fake()
        web.online()
        web.name(pn, "Ali")
        assertEquals("~…1234", web.sender(lid))
        launch { web.matchNames(0, 0) }
        withTimeout(5000) { while (web.asked.get() == 0) delay(5) }
        assertEquals("~…1234", web.sender(lid))
        // The engine learned it later and said nothing. The next change to any contact is the reason to look again.
        web.known[pn] = lid
        web.name("15550000009@s.whatsapp.net", "Bo")
        web.until(lid, "~Ali")
        val ali = web.store.contacts().first().single { it.id == pn }
        assertEquals(Contact(pn, alias = lid, pushName = "Ali"), ali)
    }

    @Test fun aNewConnectionLooksAgainWithoutAnyNewContact() = check {
        val web = Fake()
        web.name(pn, "Ali")
        launch { web.matchNames(0, 60_000) }
        web.online()
        withTimeout(5000) { while (web.asked.get() == 0) delay(5) }
        web.known[pn] = lid
        web.callbacks.update(4, 0, "")
        // The states are conflated, so let the drop be seen before the line is back.
        delay(100)
        web.online()
        web.until(lid, "~Ali")
    }

    @Test fun theMatchKeepsTheNameSomeoneChose() = check {
        val web = Fake()
        web.known[pn] = lid
        web.name(pn, "Ali", at = 5000)
        // What a group's roster knew about the same person, and a newer name for someone else.
        web.name(lid, "+1\u2219\u2219\u221967", at = -1)
        val other = "15557654321@s.whatsapp.net"
        val hidden = "77@lid"
        web.known[other] = hidden
        web.name(other, "Old")
        web.name(hidden, "New", at = 9000)
        web.online()
        launch { web.matchNames(0, 0) }
        web.until(lid, "~Ali")
        web.until(hidden, "~New")
        web.until(other, "~New")
        assertEquals(2, web.store.contacts().first().size)
    }

    @Test fun itStopsAskingWhenNothingChanges() = check {
        val web = Fake()
        web.known[pn] = lid
        web.name(pn, "Ali")
        web.name("15550000009@s.whatsapp.net", "Nobody knows")
        web.online()
        launch { web.matchNames(0, 0) }
        web.until(lid, "~Ali")
        delay(300)
        val asked = web.asked.get()
        val contacts = web.store.contacts().first()
        delay(300)
        assertEquals(asked, web.asked.get())
        assertEquals(contacts, web.store.contacts().first())
    }

    @Test fun lookupsGetRarerUntilSomethingMatches() = check {
        val good = Fake()
        val nobody = "15550000009@s.whatsapp.net"
        good.name(nobody, "Nobody knows")
        good.name(pn, "Ali")
        good.online()
        val times = java.util.concurrent.CopyOnWriteArrayList<Long>()
        val web = object : WebConnection by good {
            override suspend fun alias(chat: String): String? {
                if (chat == nobody) times += System.nanoTime() / 1_000_000
                return good.alias(chat)
            }
        }
        launch { web.matchNames(0, 200) }
        // Contacts keep changing the whole time, so only the pause holds the job back.
        launch { var n = 1L; while (true) { good.name(nobody, "Name $n", at = n++); delay(20) } }
        suspend fun passes(count: Int) = withTimeout(10_000) { while (times.size < count) delay(5) }
        passes(5)
        good.known[pn] = lid
        passes(7)
        val waits = times.zipWithNext { a, b -> b - a }
        listOf(200, 400, 800, 800).forEachIndexed { i, least -> assertTrue("$waits", waits[i] >= least - 5) }
        assertTrue("The pause has a limit: $waits", waits[3] < 1_500)
        assertTrue("A match starts over: $waits", waits[5] < 700)
    }

    @Test fun anotherAccountNeverLendsItsNames() = check {
        val first = Fake(0)
        val second = Fake(1)
        first.known[pn] = lid
        second.known[pn] = lid
        first.name(pn, "Ali")
        second.name("15550000009@s.whatsapp.net", "Bo")
        for (web in listOf(first, second)) { web.online(); launch { web.matchNames(0, 0) } }
        first.until(lid, "~Ali")
        withTimeout(5000) { while (second.asked.get() == 0) delay(5) }
        assertEquals("~…1234", second.sender(lid))
        assertEquals(1, second.store.contacts().first().size)
    }

    @Test fun aFailedLookupDoesNotEndTheJobAndTheNextChangeTriesAgain() = check {
        val good = Fake()
        good.known[pn] = lid
        good.name(pn, "Ali")
        good.online()
        var fail = true
        val web = object : WebConnection by good {
            override suspend fun alias(chat: String) = if (fail) { fail = false; throw IllegalStateException() } else good.alias(chat)
        }
        val job = launch { web.matchNames(0, 0) }
        withTimeout(5000) { while (fail) delay(5) }
        good.name("15550000009@s.whatsapp.net", "Bo")
        good.until(lid, "~Ali")
        assertTrue(job.isActive)
    }

    @Test fun moreNamesThanOneStepAreAllMatched() = check {
        val web = Fake()
        web.store.receive((1..250).map { n ->
            web.known["1555$n@s.whatsapp.net"] = "9$n@lid"
            ChatEvent.ContactSync("1555$n@s.whatsapp.net", null, false, false, true, false, 0, "", "P$n", "")
        }, 1000)
        web.online()
        launch { web.matchNames(0, 0) }
        withTimeout(10_000) { web.store.contacts().first { all -> all.size == 250 && all.all { it.alias == "9" + it.id.drop(4).substringBefore('@') + "@lid" } } }
    }

    /** Someone kept their address but got a new number, and a message said so before the engine did. */
    @Test fun anOlderMatchNeverReplacesTheOneAlreadyThere() = check {
        val web = Fake()
        val newer = "15557654321@s.whatsapp.net"
        web.known[pn] = lid
        web.name(pn, "Old number")
        web.store.receive(listOf(ChatEvent.ContactSync(newer, lid, false, false, true, false, 9000, "", "Ali", "")), 9000)
        val before = web.store.contacts().first()
        web.online()
        launch { web.matchNames(0, 0) }
        withTimeout(5000) { while (web.asked.get() == 0) delay(5) }
        delay(300)
        assertEquals(before, web.store.contacts().first())
        assertEquals("~Ali", web.sender(lid))
    }

    /** The real slot has to start the job, with its real waiting time. */
    @Test fun aLinkedAccountMatchesNamesByItself() = check {
        val web = Fake(2)
        web.known[pn] = lid
        web.name(pn, "Ali")
        val slot = LinkSlot(app, 2, this) { it(web) }
        slot.open(false)
        web.online()
        slot.inbox.first { it?.contacts?.displaySender(lid) == "~Ali" }
        slot.stop(true)
        slot.status.first { it.phase == LinkPhase.LocalOnly }
    }

    @Test fun unlinkingEndsTheJobBeforeItLooksAnythingUp() = check {
        val web = Fake(2)
        web.known[pn] = lid
        web.name(pn, "Ali")
        val slot = LinkSlot(app, 2, this) { it(web) }
        slot.open(false)
        web.online()
        slot.status.first { it.phase == LinkPhase.Online }
        delay(500) // The job is in its first wait now, which takes five seconds.
        slot.stop(true)
        slot.status.first { it.phase == LinkPhase.LocalOnly }
        delay(5_500)
        assertEquals(0, web.asked.get())
        assertEquals("~…1234", web.sender(lid))
    }
}
