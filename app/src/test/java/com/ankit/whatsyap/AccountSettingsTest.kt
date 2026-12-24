package com.ankit.whatsyap

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class AccountSettingsTest {
    @Test fun onlyKnownServerOptionsAreShown() {
        val settings = parsePrivacy("online=match_last_seen\nprofile=contact_blacklist\nmessages=new\nunknown=all\nreadreceipts=none")
        assertEquals(mapOf("online" to "match_last_seen", "profile" to "contact_blacklist"), settings)
        assertFalse(privacyOptions.values.flatten().contains("contact_blacklist"))
        assertTrue(parsePrivacy("defense=all\nlast=\ninvalid").isEmpty())
    }

    @Test fun duplicateSaveIsIgnoredAndRelinkingCannotRedirectIt() = runBlocking {
        val finish = CompletableDeferred<Unit>()
        var calls = 0
        var current = SettingsSession { key, value, _ ->
            assertEquals("timer", key)
            assertEquals("86400", value)
            calls++
            finish.await()
            "ok"
        }
        val model = AccountSettings(this) { current }
        model.save("a", "timer", "86400")
        model.save("a", "timer", "0")
        yield()
        assertEquals(1, calls)
        model.dismiss("a")
        assertEquals(SaveResult.Saving, model.saves.value["a"]?.result)
        current = SettingsSession { _, _, _ -> "ok" }
        finish.complete(Unit)
        yield()
        assertEquals(SaveResult.Unconfirmed, model.saves.value["a"]?.result)
        model.save("a", "timer", "0")
        yield()
        assertEquals(SaveResult.Saved, model.saves.value["a"]?.result)
    }

    @Test fun staleSessionCannotDispatchEvenIfReplacedBeforeLaunch() = runBlocking {
        var calls = 0
        var current = SettingsSession { _, _, _ -> calls++; "ok" }
        val model = AccountSettings(this) { current }
        model.save("a", "name", "Test")
        current = SettingsSession { _, _, _ -> error("wrong account") }
        yield()
        assertEquals(0, calls)
        assertEquals(SaveResult.Unconfirmed, model.saves.value["a"]?.result)
    }

    @Test fun malformedWritesNeverReachTheBridge() = runBlocking {
        var calls = 0
        val owner = SettingsSession { _, _, _ -> calls++; "ok" }
        val model = AccountSettings(this) { owner }
        for ((key, value) in listOf("privacy" to "", "timer" to "1", "unknown" to "all",
            "photo" to "", "readreceipts" to "all", "readreceipts" to "none", "last" to "contact_blacklist",
            "block" to "group@g.us", "name" to "  ", "remove_photo" to "no")) {
            model.save("a", key, value)
            yield()
            assertEquals(key, 0, calls)
        }
    }

    @Test fun onlyPrivacyWritesInvalidatePrivacyAndDismissNeverRefetches() = runBlocking {
        val owner = SettingsSession { key, _, _ -> if (key == "last") null else "ok" }
        val model = AccountSettings(this) { owner }
        model.save("a", "timer", "86400")
        yield()
        assertEquals(0, model.saves.value["a"]?.privacyVersion)
        model.save("a", "last", "none")
        yield()
        assertEquals(SaveResult.Unconfirmed, model.saves.value["a"]?.result)
        assertEquals(1, model.saves.value["a"]?.privacyVersion)
        model.dismiss("a")
        assertEquals(1, model.saves.value["a"]?.privacyVersion)
        assertTrue(validSetting("name", "\uD83D\uDE00".repeat(25)))
        assertFalse(validSetting("name", "\uD83D\uDE00".repeat(26)))
    }

    @Test fun detachedAccountDiscardsLateReadsAndSaves() = runBlocking {
        val finish = CompletableDeferred<Unit>()
        var owner: SettingsSession? = SettingsSession { key, _, _ ->
            finish.await()
            if (key == "identity") "123\nName" else "ok"
        }
        val model = AccountSettings(this) { owner }
        val read = async { model.identity("a") }
        model.save("a", "name", "Test")
        yield()
        owner = null
        model.retainAccounts(emptyList())
        finish.complete(Unit)
        assertNull(read.await())
        assertTrue(model.saves.value.isEmpty())
    }

    @Test fun nativeDataIsMappedBeforeItReachesTheUi() = runBlocking {
        val owner = SettingsSession { key, _, _ ->
            when (key) {
                "identity" -> "123\nName"
                "blocked" -> "123@lid\njunk\n123@lid\n34@g.us"
                else -> "readreceipts=none\nlast=contacts"
            }
        }
        val model = AccountSettings(this) { owner }
        assertEquals("123", model.identity("a")?.number)
        assertEquals("Name", model.identity("a")?.name)
        assertEquals(listOf("123@lid"), model.blocked("a"))
        assertEquals(mapOf("last" to "contacts"), model.privacy("a"))
    }

    @Test fun offlineChangesNeverQueue() = runBlocking {
        var calls = 0
        val model = AccountSettings(this) { id ->
            if (id == "online") SettingsSession { _, _, _ -> calls++; "ok" } else null
        }
        model.save("offline", "name", "Test")
        yield()
        assertEquals(SaveResult.Unconfirmed, model.saves.value["offline"]?.result)
        assertEquals(0, calls)
    }
}
