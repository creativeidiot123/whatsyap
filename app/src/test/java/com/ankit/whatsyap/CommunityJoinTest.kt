package com.ankit.whatsyap

import androidx.room.Room
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommunityJoinTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AccountDatabase::class.java)
        .allowMainThreadQueries().build()
    private val account = Account("web-0-" + "a".repeat(64), "One")
    private val school = ThreadKey(account.id, "9@g.us")
    private val chess = CommunityGroup("5@g.us", "Chess", 7)
    private val key = ThreadKey(account.id, chess.id)
    private val asked = mutableListOf<JSONObject>()
    private val rejoined = mutableListOf<String>()
    private var reply: suspend (String) -> Any? = { null }
    private val signals = object : ChatSignals {
        override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = true
        override suspend fun joined(chatId: String) { rejoined += chatId }
        override suspend fun ask(request: JSONObject): Any? { asked += request; return reply(request.getString("do")) }
    }
    private var writer: AccountWriter? = AccountWriter(account, db.store(), SystemClock, signals)
    private var time = 0L

    @After fun close() = db.close()

    private fun joining(block: suspend CoroutineScope.(CommunityRefresh, suspend () -> Unit) -> Unit) = runBlocking {
        val work = CoroutineScope(coroutineContext + Job())
        val refresh = CommunityRefresh(work, { writer }) { time }
        try { block(refresh) { withTimeout(5_000) { work.coroutineContext[Job]!!.children.forEach { it.join() } } } }
        finally { work.cancel() }
    }

    private suspend fun stored() = db.store().summaries().first().map { it.chat }.find { it.id == chess.id }
    private fun requests() = asked.map { it.getString("do") }

    @Test fun aJoinedGroupBecomesAChatOfItsCommunity() = joining { refresh, settle ->
        reply = { "joined" }
        refresh.join(school, chess)
        assertEquals(GroupJoin.Joining, refresh.joins.value[key])
        refresh.join(school, chess)
        settle()
        assertEquals(listOf("join_subgroup"), requests())
        assertEquals(listOf(school.chatId, chess.id, false),
            listOf("community", "group", "announcements").map(asked.single()::get))
        val chat = requireNotNull(stored())
        assertEquals(listOf("Chess", school.chatId), listOf(chat.title, chat.parentGroupId))
        // It is in Chats and can be left again before anyone writes in it.
        val state = AccountState(account, true, db.store().summaries().first())
        assertEquals(listOf(chess.id), inbox(listOf(state), null).map { it.chat.id })
        assertTrue(chat.updated > 0)
        assertEquals(listOf(chess.id), rejoined)
        assertTrue(refresh.joins.value.isEmpty())
    }

    @Test fun aGroupWithApprovalStaysOutAndIsAskedOnlyOnce() = joining { refresh, settle ->
        reply = { "pending" }
        refresh.join(school, chess)
        settle()
        refresh.seen(key)
        refresh.join(school, chess)
        settle()
        assertEquals(GroupJoin.Requested, refresh.joins.value[key])
        assertEquals(listOf("join_subgroup"), requests())
        assertNull(stored())
        assertTrue(rejoined.isEmpty())
        // The groups we are in say when an admin has let us in.
        val state = AccountState(account, true, emptyList())
        reply = { JSONArray() }
        refresh.refresh(listOf(state))
        settle()
        assertEquals(GroupJoin.Requested, refresh.joins.value[key])
        time = 3_600_001
        reply = { JSONArray("""[{"id":"5@g.us","title":"Chess","parent":"9@g.us","members":8}]""") }
        refresh.refresh(listOf(state))
        settle()
        assertTrue(refresh.joins.value.isEmpty())
    }

    @Test fun theGroupsOfACommunityAreThereAtOnceAfterARestart() = joining { refresh, settle ->
        val cache = RuntimeEnvironment.getApplication().cacheDir
        val states = listOf(AccountState(account, true, emptyList()))
        // What a new start of the app has: empty memory and the same folder.
        fun started() = CommunityRefresh(this, { writer }, SavedGroups(cache)) { time }
        suspend fun CommunityRefresh.seen() = withTimeout(5_000) { listed.first { it.isNotEmpty() } }
        reply = { if (it == "communities") JSONArray() else JSONArray("""[{"id":"5@g.us","title":"Chess","members":7,"announcements":false}]""") }
        val first = started()
        first.refresh(states)
        first.list(school)
        assertEquals(mapOf(school to listOf(chess)), first.seen())
        val file = java.io.File(cache, "groups-${account.id}/${school.chatId}")
        withTimeout(5_000) { while (!file.exists()) delay(10) }
        // Offline and without a single question.
        asked.clear()
        reply = { null }
        val second = started()
        second.restore(listOf(states.single().copy(online = false)))
        assertEquals(mapOf(school to listOf(chess)), second.seen())
        assertTrue(asked.isEmpty())
        // A new answer replaces it, also when the saved one is read late.
        reply = { if (it == "communities") JSONArray() else JSONArray("""[{"id":"6@g.us","title":"Go"}]""") }
        second.refresh(states)
        second.list(school)
        withTimeout(5_000) { second.listed.first { it[school]?.single()?.title == "Go" } }
        withTimeout(5_000) { while ("Go" !in file.readText()) delay(10) }
        // A group that was locked since stays out, and a damaged file is only missing.
        db.store().insertChat(Chat("6@g.us", "Go", groupChat = true, locked = true))
        java.io.File(file.parentFile, "8@g.us").writeText("[{")
        val third = started()
        third.restore(states)
        assertEquals(mapOf(school to emptyList<CommunityGroup>()), third.seen())
        SavedGroups.remove(cache, account.id)
        assertFalse(file.parentFile!!.exists())
    }

    @Test fun aRequestNobodyAcceptedCanBeMadeAgainLater() = joining { refresh, settle ->
        reply = { if (it == "communities") JSONArray() else """[{"id":"5@g.us","title":"Chess","members":7}]""".let(::JSONArray) }
        refresh.refresh(listOf(AccountState(account, true, emptyList())))
        refresh.list(school)
        settle()
        assertEquals(listOf(chess), refresh.listed.value[school])
        reply = { "pending" }
        refresh.join(school, chess)
        settle()
        reply = { JSONArray("""[{"id":"5@g.us","title":"Chess","members":7}]""") }
        refresh.list(school)
        settle()
        assertEquals(GroupJoin.Requested, refresh.joins.value[key])
        time = 3_600_001
        refresh.list(school)
        settle()
        assertTrue(refresh.joins.value.isEmpty())
    }

    @Test fun anApprovedReturnToALeftGroupEndsTheExit() = joining { refresh, settle ->
        val row = ChatSummary(Chat(chess.id, chess.title, groupChat = true, parentGroupId = school.chatId), null, null, null)
        val left = AccountState(account, true, listOf(row), exits = mapOf(chess.id to GroupExit.Left))
        reply = { if (it == "communities") JSONArray() else "pending" }
        refresh.join(school, chess)
        refresh.refresh(listOf(left))
        settle()
        assertTrue(rejoined.isEmpty())
        assertEquals(GroupJoin.Requested, refresh.joins.value[key])
        // An hour later an admin has let us in.
        time = 3_600_001
        reply = { JSONArray("""[{"id":"5@g.us","title":"Chess","parent":"9@g.us","members":8}]""") }
        refresh.refresh(listOf(left))
        settle()
        assertEquals(listOf(chess.id), rejoined)
        assertTrue(refresh.joins.value.isEmpty())
        // A group that was left only after the question stays left.
        rejoined.clear()
        time *= 3
        refresh.refresh(listOf(left.copy(exits = emptyMap())))
        settle()
        assertTrue(rejoined.isEmpty())
    }

    @Test fun aLostAnswerIsSettledByTheGroupsWeAreIn() = joining { refresh, settle ->
        reply = { if (it == "communities") JSONArray("""[{"id":"5@g.us","title":"Chess","parent":"9@g.us","members":8}]""") else null }
        refresh.join(school, chess)
        settle()
        assertEquals(listOf("join_subgroup", "communities"), requests())
        assertTrue(refresh.joins.value.isEmpty())
        assertEquals(school.chatId, stored()?.parentGroupId)
        assertEquals(false, stored()?.metadataOnly)
        assertEquals(listOf(chess.id), rejoined)
    }

    @Test fun aRefusalOrFailureIsShownOnceAndCanBeTriedAgain() = joining { refresh, settle ->
        // A leftover row of the group says nothing about being in it.
        db.store().insertChat(Chat(chess.id, "Chess", groupChat = true, metadataOnly = true))
        for ((answer, state) in listOf("refused" to GroupJoin.Refused, null to GroupJoin.Failed)) {
            reply = { if (it == "communities") JSONArray() else answer }
            refresh.join(school, chess)
            settle()
            assertEquals(state, refresh.joins.value[key])
            refresh.seen(key)
            assertTrue(refresh.joins.value.isEmpty())
        }
        assertEquals(4, asked.size)
        assertTrue(rejoined.isEmpty())
        writer = null
        refresh.join(school, chess)
        settle()
        assertEquals(GroupJoin.Failed, refresh.joins.value[key])
    }

    @Test fun nothingIsSentWhileWhatsAppWantsAPause() = joining { refresh, settle ->
        reply = { JSONObject("""{"wait":900}""") }
        repeat(2) {
            refresh.join(school, chess)
            settle()
            assertEquals(GroupJoin.Failed, refresh.joins.value[key])
        }
        assertEquals(listOf("join_subgroup"), requests())
        time = 900_000
        reply = { "joined" }
        refresh.join(school, chess)
        settle()
        assertNotNull(stored())
    }
}
