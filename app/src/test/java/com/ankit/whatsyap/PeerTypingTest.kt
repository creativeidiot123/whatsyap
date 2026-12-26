package com.ankit.whatsyap

import androidx.room.Room
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

// WhatsApp names the writer by a hidden address, while the chat is usually stored under the phone number.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PeerTypingTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AccountDatabase::class.java)
        .allowMainThreadQueries().build()
    private val account = Account("web-0-" + "a".repeat(64), "One")
    private val events = MutableSharedFlow<PeerPresence>(extraBufferCapacity = 16)
    private var communities: Any? = null
    private var asked = 0
    private val signals = object : ChatSignals {
        override val activity = events
        override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = true
        override suspend fun ask(request: JSONObject): Any? { asked++; return communities }
    }
    private val writer = AccountWriter(account, db.store(), SystemClock, signals) { if (it == "77@lid") "490777@s.whatsapp.net" else null }
    private val book = ContactBook(listOf(Contact("490151@s.whatsapp.net", "42@lid", savedName = "Ana"),
        Contact("490152@s.whatsapp.net", "43@lid", pushName = "Ben")))
    private fun row(id: String, group: Boolean = false, updated: Long = 1, author: String? = null) =
        ChatSummary(Chat(id, id, groupChat = group, updated = updated), author, "Hi", author?.let { Delivery.Incoming })
    private val rows = listOf(row("490151@s.whatsapp.net"), row("490777@s.whatsapp.net"), row("1@g.us", group = true))
    private val states = MutableStateFlow(listOf(AccountState(account, true, rows, contacts = book)))

    @After fun close() = db.close()

    private fun board(lastsMs: Long = 60_000, block: suspend CoroutineScope.(TypingBoard) -> Unit) = runBlocking {
        val work = CoroutineScope(coroutineContext + Job())
        val board = TypingBoard(work, states, { writer }, lastsMs).also { it.start() }
        try {
            withTimeout(5_000) {
                events.subscriptionCount.first { it == 1 }
                block(board)
            }
        } finally { work.cancel() }
    }

    private fun typing(chat: String, activity: PeerActivity = PeerActivity.Typing, sender: String = "") =
        assertTrue(events.tryEmit(PeerPresence(chat, activity, 0, sender)))
    private suspend fun TypingBoard.await(chat: String, vararg typists: Typist) =
        now.first { it[ThreadKey(account.id, chat)].orEmpty() == typists.toList() }

    @Test fun aHiddenAddressFindsTheChatOfItsPhoneNumber() = board { board ->
        typing("42@lid")
        board.await("490151@s.whatsapp.net", Typist("", false))
        typing("42@lid", PeerActivity.Recording)
        board.await("490151@s.whatsapp.net", Typist("", true))
        typing("42@lid", PeerActivity.Idle)
        board.await("490151@s.whatsapp.net")
        // Someone who isn't a contact is matched through the engine.
        typing("77@lid")
        board.await("490777@s.whatsapp.net", Typist("", false))
    }

    @Test fun groupsKeepEveryoneApartUntilTheirMessageArrives() = board { board ->
        typing("1@g.us", sender = "42@lid")
        typing("1@g.us", sender = "43@lid")
        val ana = Typist("490151@s.whatsapp.net", false)
        val ben = Typist("490152@s.whatsapp.net", false)
        board.await("1@g.us", ana, ben)
        states.value = listOf(states.value.single().copy(summaries = rows.dropLast(1) + row("1@g.us", true, 2, "42@lid")))
        board.await("1@g.us", ben)
        states.value = listOf(states.value.single().copy(online = false))
        board.await("1@g.us")
    }

    @Test fun typingEndsByItselfWhenTheStopNoticeIsLost() = board(lastsMs = 80) { board ->
        typing("42@lid")
        board.await("490151@s.whatsapp.net", Typist("", false))
        board.await("490151@s.whatsapp.net")
    }

    @Test fun theEnginesPayloadNamesTheWriterOnlyInGroups() = runBlocking {
        val callbacks = WebCallbacks(db.store()).apply { update(1, 0, ""); update(3, 0, "") }
        val seen = async(start = CoroutineStart.UNDISPATCHED) { callbacks.activity.take(2).toList() }
        callbacks.update(22, 0, "1@g.us\n42@lid")
        callbacks.update(22, 0, "42@lid")
        assertEquals(listOf(PeerPresence("1@g.us", PeerActivity.Typing, 0, "42@lid"), PeerPresence("42@lid", PeerActivity.Typing)),
            withTimeout(5_000) { seen.await() })
    }

    @Test fun announcingUsIsTriedAgainUntilItWorks() = runBlocking {
        var tries = 0
        val web = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(WebConnection::class.java)) { _, method, _ ->
            if (method.name == "network") ++tries > 1 else error(method.name)
        } as WebConnection
        val follower = launch { web.followVisibility(MutableStateFlow(true), 0) }
        withTimeout(10_000) { while (tries < 2) delay(50) }
        delay(100)
        assertEquals(2, tries)
        follower.cancelAndJoin()
    }

    @Test fun aNewlyJoinedCommunityIsAskedForWithoutAskingAllTheTime() = runBlocking {
        val work = CoroutineScope(coroutineContext + Job())
        var time = 0L
        val refresh = CommunityRefresh(work, { writer }) { time }
        suspend fun look() { refresh.refresh(states.value); work.coroutineContext[Job]!!.children.forEach { it.join() } }
        look()
        look()
        assertEquals(1, asked)
        time = 61_000
        communities = JSONArray("""[{"id":"9@g.us","title":"School","parent":"","announcements":false,"members":12},
            {"id":"1@g.us","title":"Class","parent":"9@g.us","announcements":true,"members":3},{"id":"bad"}]""")
        look()
        time = 200_000
        look()
        assertEquals(2, asked)
        val stored = db.store().summaries().first().associateBy { it.chat.id }
        assertTrue(stored.getValue("9@g.us").chat.isCommunityParent)
        assertEquals("9@g.us", stored.getValue("1@g.us").chat.parentGroupId)
        states.value = listOf(states.value.single().copy(summaries = rows + row("2@g.us", group = true)))
        look()
        assertEquals(3, asked)
        work.cancel()
    }

    @Test fun aCommunityIsAskedForItsGroupsOnceAnHourAndAgainSoonAfterAFailure() = runBlocking {
        val work = CoroutineScope(coroutineContext + Job())
        var time = 0L
        val refresh = CommunityRefresh(work, { writer }) { time }
        val school = ThreadKey(account.id, "9@g.us")
        suspend fun settle() = withTimeout(5_000) { work.coroutineContext[Job]!!.children.forEach { it.join() } }
        suspend fun look(key: ThreadKey = school) { refresh.list(key); settle() }
        // Nothing is listed as not joined before it is known which groups were joined.
        refresh.list(school)
        refresh.list(school)
        yield()
        assertEquals(0, asked)
        communities = JSONArray()
        refresh.refresh(states.value)
        withTimeout(5_000) { while (asked == 0) yield() }
        communities = null
        settle()
        assertEquals(2, asked)
        asked = 1
        look()
        assertEquals(1, asked)
        assertTrue(refresh.listed.value.isEmpty())
        time = 60_000
        communities = JSONArray("""[{"id":"5@g.us","title":"Chess","members":7},{"id":"5@g.us","title":"Chess"},{"id":"6@g.us","title":""},{"id":"bad","title":"x"}]""")
        look()
        assertEquals(mapOf(school to listOf(CommunityGroup("5@g.us", "Chess", 7))), refresh.listed.value)
        time += 59 * 60_000
        look()
        assertEquals(2, asked)
        // Another community has its own hour, and a failed renewal keeps the old list.
        look(ThreadKey(account.id, "8@g.us"))
        assertEquals(3, asked)
        time += 60_000
        communities = null
        look()
        assertEquals(4, asked)
        assertEquals(1, refresh.listed.value.getValue(school).size)
        // When WhatsApp asks for a pause, no community of the account is asked about until it is over.
        time += 60_000
        communities = JSONObject("""{"wait":900}""")
        look()
        assertEquals(5, asked)
        time += 899_000
        look()
        look(ThreadKey(account.id, "7@g.us"))
        refresh.refresh(states.value)
        settle()
        assertEquals(5, asked)
        time += 1_000
        look()
        assertEquals(6, asked)
        work.cancel()
    }
}
