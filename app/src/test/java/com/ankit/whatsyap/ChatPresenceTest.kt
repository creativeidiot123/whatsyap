package com.ankit.whatsyap

import androidx.room.Room
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS")
class ChatPresenceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val ada = "49151@s.whatsapp.net"
    private fun at(day: LocalDate) = day.atTime(14, 32).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test fun lastSeenNamesTheDayTheWayPeopleDo() {
        val friday = LocalDate.of(2026, 12, 25)
        fun words(day: LocalDate) = app.lastSeenWords(at(day), friday).replace('\u202f', ' ')
        assertEquals("Last seen today at 2:32 PM", words(friday))
        assertEquals("Last seen yesterday at 2:32 PM", words(friday.minusDays(1)))
        assertEquals("Last seen Wednesday at 2:32 PM", words(friday.minusDays(2)))
        assertEquals("Last seen Saturday at 2:32 PM", words(friday.minusDays(6)))
        // Android adds the year here, because its clock starts in 1970 in this test.
        assertTrue(Regex("Last seen Dec 18(, 2026)? at 2:32 PM").matches(words(friday.minusDays(7))))
        // Another phone's clock can be ahead of ours.
        assertEquals("Last seen today at 2:32 PM", words(friday.plusDays(1)))
    }

    @Test fun anUpdateLeavesNothingOfTheOneBefore() {
        val presence = ChatPresence()
        fun words() = presence.words(app, group = false)
        assertNull(words())
        presence.heard(PeerPresence(ada, PeerActivity.Offline, at(LocalDate.now())))
        assertTrue(words()!!.startsWith("Last seen today"))
        // They may have been here again while nobody listened.
        presence.pause()
        assertNull("An old time after a pause", words())
        presence.heard(PeerPresence(ada, PeerActivity.Online))
        assertEquals("Online", words())
        presence.pause()
        assertNull("An old time from before they were online", words())
        // Someone who hides it, or stopped sharing it while the chat was open.
        presence.heard(PeerPresence(ada, PeerActivity.Offline, at(LocalDate.now())))
        presence.heard(PeerPresence(ada, PeerActivity.Offline))
        assertNull(words())
    }

    @Test fun aGroupShowsHowManyAreOnlineAndNeverALastSeen() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).allowMainThreadQueries().build()
        try {
            val callbacks = WebCallbacks(db.store()).apply { update(1, 0, ""); update(3, 0, "") }
            val heard = async(start = CoroutineStart.UNDISPATCHED) { callbacks.activity.take(3).toList() }
            callbacks.update(25, 12, "5@g.us")
            callbacks.update(25, 0, "5@g.us")
            callbacks.update(20, 1_700_000_000_000, ada)
            val events = withTimeout(5_000) { heard.await() }
            assertEquals(listOf(PeerPresence("5@g.us", PeerActivity.Online, count = 12), PeerPresence("5@g.us", PeerActivity.Online),
                PeerPresence(ada, PeerActivity.Offline, 1_700_000_000_000)), events)
            assertEquals(WebState.Online, callbacks.state.value)
            val presence = ChatPresence()
            presence.heard(events[0])
            assertEquals("12 online", presence.words(app, group = true))
            presence.heard(events[1])
            assertNull(presence.words(app, group = true))
        } finally { db.close() }
    }

    // WhatsApp ignores the question until it knows that we are here, and forgets it when we leave.
    @Test fun weAskOnlyOnceWeAreAnnouncedAndAgainAfterEachReturn() = runBlocking {
        val here = MutableStateFlow(false)
        val asked = MutableStateFlow(0)
        val signals = object : ChatSignals {
            override val announced = here
            override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String): Boolean {
                assertEquals(ada to ChatAction.Subscribe, chat to action)
                asked.value++
                return true
            }
        }
        val follower = launch { signals.follow(ada) }
        delay(800)
        assertEquals(0, asked.value)
        here.value = true
        withTimeout(5_000) { asked.first { it == 1 } }
        here.value = false
        delay(50)
        here.value = true
        withTimeout(5_000) { asked.first { it == 2 } }
        delay(700)
        assertEquals(2, asked.value)
        follower.cancelAndJoin()
    }

    @Test fun aClosedChatIsLetGoUnlessItIsOpenedAgainOrTheSettingIsOff() = runBlocking {
        val sent = mutableListOf<String>()
        val chats = FollowedChats(wait = 100) { chat, action -> sent += "$action $chat"; true }
        chats.leave(ada) { true }
        assertEquals("Nobody asked about it yet", emptyList<String>(), sent)
        for (chat in listOf(ada, "5@g.us")) {
            sent.clear()
            chats.follow(chat)
            // The phone was turned, or the chat was opened again at once.
            val closing = launch { chats.leave(chat) { true } }
            delay(20)
            chats.follow(chat)
            closing.join()
            assertEquals(listOf("Subscribe $chat", "Subscribe $chat"), sent)
            chats.leave(chat) { false }
            chats.finishLeaving { false }
            assertEquals("The setting is off", 2, sent.size)
            // Switched on later, it also counts for chats that were closed before.
            chats.finishLeaving { true }
            chats.leave(chat) { true }
            chats.finishLeaving { true }
            assertEquals("Told once", listOf("Unsubscribe $chat"), sent.drop(2))
        }
    }

    @Test fun aChatClosedOfflineIsLetGoOnTheNextConnection() = runBlocking {
        val sent = mutableListOf<String>()
        var online = true
        val chats = FollowedChats(wait = 0, pause = 0) { chat, action -> if (online) sent += "$action $chat"; online }
        for (chat in listOf(ada, "5@g.us", "6@g.us")) chats.follow(chat)
        sent.clear()
        online = false
        chats.leave(ada) { true }
        chats.leave("5@g.us") { true }
        chats.finishLeaving { true }
        assertEquals(emptyList<String>(), sent)
        online = true
        // Switched off in the meantime.
        chats.finishLeaving { false }
        assertEquals(emptyList<String>(), sent)
        // Opened again before we were back, so it stays.
        chats.follow("5@g.us")
        chats.finishLeaving { true }
        chats.finishLeaving { true }
        assertEquals(listOf("Subscribe 5@g.us", "Unsubscribe $ada"), sent)
    }

    @Test fun aRequestThatHangsHoldsUpOnlyItsOwnChat() = runBlocking {
        val stuck = CompletableDeferred<Boolean>()
        val sent = mutableListOf<String>()
        val chats = FollowedChats(wait = 0) { chat, action ->
            sent += "$action $chat"
            if (chat == ada && action == ChatAction.Unsubscribe) stuck.await() else true
        }
        chats.follow(ada)
        val closing = launch { chats.leave(ada) { true } }
        while (sent.size < 2) yield()
        withTimeout(2_000) { chats.follow("5@g.us") }
        // Opened again while the stop is still on its way: it is asked for after it, and stays open.
        val opening = launch { chats.follow(ada) }
        yield()
        stuck.complete(true)
        joinAll(closing, opening)
        assertEquals("Subscribe $ada", sent.last())
        chats.finishLeaving { true }
        assertEquals("Subscribe $ada", sent.last())
        chats.leave(ada) { true }
        assertEquals("Unsubscribe $ada", sent.last())
    }

    // The engine matches on these numbers.
    @Test fun theSessionKeepsTrackOfWhatItAskedFor() = runBlocking {
        assertEquals(5, ChatAction.Subscribe.code)
        assertEquals(30, ChatAction.Unsubscribe.code)
        val db = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).allowMainThreadQueries().build()
        try {
            val id = "web-0-" + "a".repeat(64)
            val session = WebSession::class.java.declaredConstructors.single { it.parameterCount == 7 }.apply { isAccessible = true }
                .newInstance(0, id, 1L, db.store(), WebCallbacks(db.store()), MediaFiles(app, id),
                    GroupExits(java.io.File(app.cacheDir, "presence-" + java.util.UUID.randomUUID()))) as WebSession
            // Offline, so nothing reaches the engine and the chat waits.
            session.signal(ada, ChatAction.Subscribe)
            session.followed.leave(ada) { true }
            assertEquals(setOf(ada), session.followed.waiting)
        } finally { db.close() }
    }

    @Test fun theSettingForClosedChatsStartsOnAndIsKept() {
        assertTrue(AppPreferencesStore(app).state.value.quietClosedChats)
        assertTrue(AppPreferencesStore.quietClosedChats(app))
        AppPreferencesStore(app).setQuietClosedChats(false)
        assertFalse(AppPreferencesStore(app).state.value.quietClosedChats)
        assertFalse(AppPreferencesStore.quietClosedChats(app))
    }
}
