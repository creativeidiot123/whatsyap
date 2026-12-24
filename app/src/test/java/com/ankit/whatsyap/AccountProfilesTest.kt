package com.ankit.whatsyap

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class AccountProfilesTest {
    private val identity = ProfileIdentity("1234", "Test")
    private class Fake : SettingsSession {
        var calls = 0
        var gate: CompletableDeferred<Unit>? = null
        var reply: ProfileReply? = ProfileReply("Available", "", null, 0)
        override suspend fun setting(key: String, value: String, photo: ByteArray) = "ok"
        override suspend fun selfProfile(existingPhoto: String): ProfileReply? {
            calls++
            gate?.await()
            return reply
        }
    }

    @Test fun noPhotoIsCachedAndAnUnlinkedSlotCannotResurrectAnOldProfile() = runBlocking {
        var now = 0L
        val first = Fake().apply { gate = CompletableDeferred() }
        val second = Fake().apply { reply = ProfileReply("Other", "", null, 0) }
        val model = AccountSettings(this, { now }) { if (it == "web-0-first") first else second }
        val cache = model.profiles
        repeat(5) { cache.refresh("web-0-first", identity) }
        yield()
        assertEquals(1, first.calls)
        model.retainAccounts(emptyList())
        cache.refresh("web-0-second", identity)
        first.gate!!.complete(Unit)
        yield()
        assertEquals(setOf("web-0-second"), cache.state.value.keys)
        assertEquals("Other", cache.state.value["web-0-second"]?.about)
        now = 899_999
        cache.refresh("web-0-second", identity)
        yield()
        assertEquals(1, second.calls)
        now++
        cache.refresh("web-0-second", identity)
        yield()
        assertEquals(2, second.calls)
    }

    @Test fun transientErrorsKeepGoodDataAndServerBackoffWins() = runBlocking {
        var now = 0L
        val web = Fake()
        val cache = AccountProfiles(this, { now }) { web }
        cache.refresh("a", identity)
        yield()
        now = 900_000
        web.reply = ProfileReply(null, null, null, 180)
        cache.refresh("a", identity)
        yield()
        assertEquals("Available", cache.state.value["a"]?.about)
        now += 179_999
        cache.refresh("a", identity)
        yield()
        assertEquals(2, web.calls)
        now++
        web.reply = ProfileReply("", "", null, 0)
        cache.refresh("a", identity)
        yield()
        assertEquals("", cache.state.value["a"]?.about)
        assertEquals(3, web.calls)
    }

    @Test fun editWinsOverDelayedLookupAndSiblingAccountIsUnaffected() = runBlocking {
        val web = Fake().apply { gate = CompletableDeferred() }
        val other = Fake()
        val model = AccountSettings(this, { 0 }) { if (it == "a") web else other }
        val cache = model.profiles
        cache.refresh("a", identity)
        cache.refresh("b", identity)
        yield()
        model.save("a", "about", "Edited")
        yield()
        web.gate!!.complete(Unit)
        yield()
        assertEquals("Edited", cache.state.value["a"]?.about)
        assertEquals("Available", cache.state.value["b"]?.about)
        cache.refresh("b", identity)
        yield()
        assertEquals(1, other.calls)
    }

    @Test fun lateResultFromReplacedSessionIsDropped() = runBlocking {
        val old = Fake().apply { gate = CompletableDeferred() }
        var active: Fake? = old
        val cache = AccountProfiles(this, { 0 }) { active }
        cache.refresh("a", identity)
        yield()
        active = null
        old.gate!!.complete(Unit)
        yield()
        assertNull(cache.state.value["a"]?.about)
        assertFalse(cache.state.value.getValue("a").loading)
        active = Fake()
        cache.refresh("a", identity)
        yield()
        assertEquals("Available", cache.state.value["a"]?.about)
    }
}
