package com.ankit.whatsyap

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Votes, previews and updates, against a real database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExtraStoreTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val account = previewAccounts[1]
    private val now = 1_800_000_000_000L
    private val group = "compose"
    private var database: AccountDatabase? = null

    private suspend fun store(): ChatStore {
        val db = database ?: AccountDatabase.open(context, account).also { database = it }
        return db.store().apply { initialize(sampleChats(account, now), sampleStatuses(account, now)) }
    }

    @After fun cleanup() {
        database?.close()
        context.deleteDatabase("preview-${account.id}.db")
    }

    private fun hash(text: String) = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun frame(kind: Int, flags: Int, id: String, sender: String, text: String): ByteArray {
        val raw = ByteArrayOutputStream()
        DataOutputStream(raw).use { out ->
            out.writeInt(2); out.writeInt(1); out.writeByte(kind); out.writeByte(flags); out.writeLong(now); out.writeLong(0)
            for (field in listOf(group, "", id, sender, text)) field.encodeToByteArray().let { out.writeInt(it.size); out.write(it) }
        }
        return raw.toByteArray()
    }

    @Test fun votePreviewAndSeenRecordsDecodeStrictly() {
        val vote = decodeBatch(frame(69, 1, "p", "42@lid", hash("a") + hash("b")))!!.single() as ChatEvent.Vote
        assertEquals(listOf(hash("a"), hash("b")), vote.options)
        assertEquals("You", (decodeBatch(frame(69, 3, "p", "", ""))!!.single() as ChatEvent.Vote).voter)
        assertNull(decodeBatch(frame(69, 1, "p", "42@lid", "xyz")))
        assertNull(decodeBatch(frame(69, 1, "p", "nobody", hash("a"))))
        assertTrue(decodeBatch(frame(70, 1, "m", "", "https://a.example\nT\n\n"))!!.single() is ChatEvent.Link)
        assertNull((decodeBatch(frame(71, 0, "s", "42@lid", ""))!!.single() as ChatEvent.StatusSeen).emoji)
        assertNull(decodeBatch(frame(71, 0, "s", "", "")))
    }

    @Test fun theNewestVoteOfAPersonWins() = runBlocking {
        val store = store()
        val note = pollNote("Lunch?", listOf("Pizza", "Soup"), single = true)!!
        store.receive(listOf(ChatEvent.Received(Message(group, "p", now, noteBody(note), "7@lid", Delivery.Incoming, note = note), "g", true)), now)
        fun vote(name: String?, at: Long, who: String = "42@lid") = ChatEvent.Vote(group, null, "p", who, listOfNotNull(name?.let(::hash)), at)
        suspend fun poll() = store.message(group, "p")!!.poll()!!
        store.receive(listOf(vote("Soup", now + 2), vote("Pizza", now + 1), vote("Pizza", now + 1, "You")), now + 3)
        assertEquals(1 to 1, poll().count(0) to poll().count(1))
        assertEquals(listOf(0), poll().mine)
        // Taking a vote back also beats an older one that arrives late.
        store.receive(listOf(vote(null, now + 5), vote("Pizza", now + 4), vote("Unknown", now + 6, "9@lid")), now + 6)
        assertEquals(1 to 0, poll().count(0) to poll().count(1))
        assertEquals(1, poll().voters)
    }

    @Test fun gifsFromALockedChatStayHidden() = runBlocking {
        val store = store()
        val gif = Message(group, "gif", now, "GIF", "Ada", Delivery.Incoming,
            media = MediaSpec(MediaKind.Video, "video/mp4", "g.mp4", 3, ticket = "dA==", extra = MediaExtra(gif = true)))
        store.receive(listOf(ChatEvent.Received(gif, "g", true)), now)
        assertEquals(listOf("gif"), store.gifs().map { it.id })
        store.receive(listOf(decodeBatch(frame(64, 1, "true", "", ""))!!.single()), now)
        assertTrue(store.find(group)!!.locked)
        assertTrue(store.gifs().isEmpty())
    }

    @Test fun viewsAndLikesOfOurOwnUpdateAddUp() = runBlocking {
        val store = store()
        val own = ownStatus("Hi", now = now)
        store.insertStatus(own)
        store.moveStatus(own.id, Delivery.Pending, Delivery.Unconfirmed)
        store.receive(listOf(ChatEvent.StatusSeen(own.id, "42@lid", LIKE, now + 5), ChatEvent.StatusSeen(own.id, "42@lid", null, now + 2),
            ChatEvent.StatusSeen("s1", "42@lid", null, now)), now + 6)
        val seen = store.status(own.id)!!
        assertEquals(listOf(StatusViewer("42@lid", now + 2, LIKE)), statusViewers(seen.viewers))
        assertEquals(Delivery.Sent, seen.delivery) // Someone saw it, so it is out.
        assertEquals("", store.status("s1")!!.viewers)
        store.likeStatus("s1", now, LIKE)
        assertEquals("You", statusViewers(store.status("s1")!!.viewers).single().who)
        store.likeStatus("s1", now, "")
        assertEquals("", store.status("s1")!!.viewers)
    }

    @Test fun ownUpdatesStayOutOfOtherPeoplesThreads() = runBlocking {
        val store = store()
        store.insertStatus(ownStatus("Hi", now = now))
        val state = AccountState(account, true, emptyList(), store.statuses().first())
        assertTrue(statusThreads(listOf(state)).none { it.author == OWN_STATUS })
        assertEquals("Hi", ownThread(state)!!.items.single().text)
        assertNull(ownThread(state.copy(statuses = state.statuses.filterNot { it.mine })))
    }

    private class Wire(private val answer: Any?) : ChatSignals {
        override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = true
        val asked = mutableListOf<JSONObject>()
        override suspend fun ask(request: JSONObject): Any? { asked += request; return answer }
    }

    private suspend fun posts(wire: ChatSignals, store: ChatStore, reports: MutableList<Int>): StatusPosts {
        val writer = AccountWriter(account, store, { now }, wire)
        return StatusPosts(context, CoroutineScope(Dispatchers.Unconfined), { writer }, { _, text -> reports += text })
    }

    @Test fun anAnswerToAnUpdatePointsAtItAndSurvivesCleanup() = runBlocking {
        val store = store()
        val reports = mutableListOf<Int>()
        store.receive(listOf(ChatEvent.StatusPosted(Status("up", "42@lid", "Sunset", -1, now, now + STATUS_LIFETIME))), now)
        posts(Wire(true), store, reports).reply(account, store.status("up")!!, " Nice ")!!.join()
        val sent = store.nextPending().first { it != null }!!
        assertEquals(listOf("42@lid", "Nice", STATUS_QUOTE + "up"), listOf(sent.chatId, sent.text, sent.quoteId))
        assertTrue(sent.quote!!.endsWith("Sunset"))
        assertTrue(store.holder(STATUS_CHAT, sent.quoteId!!.removePrefix(STATUS_QUOTE))!!.canQuoteLive())
        store.expire(now + 1)
        assertNotNull(store.message("42@lid", sent.id)!!.quote)
        assertTrue(reports.isEmpty())
    }

    @Test fun deletingAskesTheServerOnlyForWhatLeftThePhone() = runBlocking {
        val store = store()
        val reports = mutableListOf<Int>()
        val waiting = ownStatus("A", now = now)
        val posted = ownStatus("B", now = now).copy(delivery = Delivery.Sent)
        listOf(waiting, posted).forEach { store.insertStatus(it) }
        val wire = Wire(true)
        posts(wire, store, reports).delete(account, waiting)!!.join()
        assertNull(store.status(waiting.id))
        assertTrue(wire.asked.isEmpty())
        posts(Wire(null), store, reports).delete(account, posted)!!.join()
        assertFalse(store.status(posted.id)!!.revoked) // Nobody confirmed it, so it stays.
        assertEquals(listOf(R.string.error_status_delete), reports)
        posts(wire, store, reports).delete(account, posted)!!.join()
        assertTrue(store.status(posted.id)!!.revoked)
    }

    @Test fun aLateChannelAnswerDoesNotLandInAnotherChannel() = runBlocking {
        val store = store()
        val first = CompletableDeferred<Any?>()
        val wire = object : ChatSignals {
            override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = true
            override suspend fun ask(request: JSONObject): Any? =
                if (request.getString("channel") == "1@newsletter") kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { first.await() }
                else JSONObject("""{"posts":[{"id":"B","server":2,"at":1,"text":"two"}],"before":null}""")
        }
        val writer = AccountWriter(account, store, { now }, wire)
        val channels = Channels(context, CoroutineScope(Dispatchers.Unconfined), { writer }, { _, _ -> })
        fun channel(id: String) = Channel(account.id, "$id@newsletter", id, "", 0, "", Channel.Role.Guest)
        channels.show(channel("1"))
        channels.show(channel("2"))
        first.complete(JSONObject("""{"posts":[{"id":"A","server":1,"at":1,"text":"one"}],"before":null}"""))
        val feed = channels.open.first { it?.loading == false }!!
        assertEquals("2@newsletter" to listOf("two"), feed.channel.id to feed.posts.map { it.text })
        channels.close()
        assertNull(channels.open.value)
    }

    @Test fun aServerThatRepeatsAPageDoesNotKeepUsAsking() = runBlocking {
        val store = store()
        val wire = Wire(JSONObject("""{"posts":[{"id":"A","server":1,"at":1,"text":"one"}],"before":1}"""))
        val writer = AccountWriter(account, store, { now }, wire)
        val channels = Channels(context, CoroutineScope(Dispatchers.Unconfined), { writer }, { _, _ -> })
        channels.show(Channel(account.id, "1@newsletter", "c", "", 0, "", Channel.Role.Guest))
        repeat(5) { channels.more() }
        assertEquals(2, wire.asked.size)
        assertNull(channels.open.value!!.before)
    }
}
