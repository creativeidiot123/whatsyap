package com.ankit.whatsyap

import androidx.compose.ui.graphics.Color
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MockLookTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun words(note: String, text: String) =
        app.resources.iconWords(ChatSummary(Chat("1@g.us", "G"), "a", text, Delivery.Incoming, note))

    @Test fun anIconReplacesTheKindOnlyWhenSomethingWasWritten() {
        assertEquals("At the lake", words("photo", "Photo · At the lake"))
        assertEquals("Photo", words("photo", "Photo"))
        assertEquals("Lunch?", words(requireNotNull(pollNote("Lunch?", listOf("Pizza", "Sushi"), single = true)), ""))
        for (note in listOf("photo", "video", "voice", "document", "sticker", "call")) assertNotNull(note, previewIcon(note))
        for (note in listOf(null, "", "group_add\n1@lid", "payment")) assertNull(previewIcon(note))
    }

    @Test fun headerShowsRecentWritersThenMembersOnceEach() {
        val book = ContactBook(listOf(Contact("4915@s.whatsapp.net", "42@lid", savedName = "Ana")))
        fun from(author: String, delivery: Delivery = Delivery.Incoming) = Message("1@g.us", "m$author$delivery", 1, "Hi", author, delivery)
        val roster = listOf("4915@s.whatsapp.net", "44@lid", "45@lid", "46@lid", "47@lid").map { GroupMember(it, null, false) } +
            GroupMember("99@lid", null, admin = false, mine = true)
        assertEquals(listOf("43@lid", "4915@s.whatsapp.net", "44@lid", "45@lid", "46@lid"),
            groupFaces(listOf(from("43@lid"), from("You", Delivery.Sent), from("42@lid"), from("43@lid")), roster, book))
        assertEquals(listOf("44@lid"), groupFaces(emptyList(), listOf(roster[1], roster.last()), book))
    }

    @Test fun tagsAreMarkedForAChip() {
        val book = ContactBook(listOf(Contact("49151@s.whatsapp.net", "42424@lid", savedName = "Ana")))
        fun chips(text: String, group: Boolean) = richText(text, book, RichColors(Color.Blue, Color.Gray, Color.Gray, Color.White, group))
            .let { done -> done.getStringAnnotations("mention", 0, done.length).map { done.text.substring(it.start, it.end) } }
        assertEquals(listOf("@Ana", "@all"), chips("hi @42424 and @all", group = true))
        assertEquals(listOf("@Ana"), chips("hi @42424 and @all", group = false))
    }

    @Test fun enlargedLinesStaySharpAndInPlace() {
        // A soft vertical line, four source pixels wide.
        val w = 32
        val row = ByteArray(w) { when (it) { 13, 18 -> 128.toByte(); in 14..17 -> -1; else -> 0 } }
        val out = enlargeLines(ByteArray(w * w) { row[it % w] }, w, w, w * 4, w * 4, stride = 130)
        assertEquals(130 * w * 4, out.size)
        val line = (0 until w * 4).map { out[130 * 64 + it].toInt() and 0xFF }
        assertTrue("Blurred: $line", line.count { it in 1..254 } <= 4)
        assertEquals(20f, line.sum() / 255f, 1.5f)
        assertEquals(64f, line.indices.filter { line[it] > 127 }.average().toFloat() + 0.5f, 0.6f)
        // Flat ground stays empty however faint its noise is.
        assertTrue(enlargeLines(ByteArray(w * w) { (it % 5).toByte() }, w, w, 64, 64).all { it.toInt() == 0 })
    }

    @Test fun starredMessagesLeaveOutLockedChatsAndDeletedMessages() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
        try {
            val store = db.store()
            store.receive(listOf("1@g.us", "2@g.us").flatMap { chat -> listOf("a", "b", "c").mapIndexed { i, id ->
                ChatEvent.Received(Message(chat, id, i + 1L, id, "42@lid", Delivery.Incoming), chat, true) } }, 9)
            for (chat in listOf("1@g.us", "2@g.us")) for (id in listOf("a", "c")) store.setStarredLocal(chat, id, true)
            store.setLocked("2@g.us", true, 5)
            assertEquals(listOf("c", "a"), store.starred(10).map { it.id })
            assertEquals(listOf("c"), store.starred(1).map { it.id })
        } finally { db.close() }
    }
}
