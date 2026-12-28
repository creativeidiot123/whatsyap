package com.ankit.whatsyap

import androidx.room.Room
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
class PeopleSearchTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AccountDatabase::class.java).build()
    private val dao = db.store()
    private val group = "123@g.us"
    private val ali = "4242424242@lid"
    private val book = ContactBook(listOf(
        Contact("4915112345678@s.whatsapp.net", ali, pushName = "Ali Khan"),
        Contact("4915199999999@s.whatsapp.net", "43@lid", savedName = "Boss", pushName = "\uD83C\uDF38Mina", saved = true),
        Contact("44@lid", pushName = "Khalid"),
    ))

    @After fun close() = db.close()

    @Test fun aPersonIsFoundByAnyOfTheirNamesOrTheirNumber() {
        for (term in listOf("ali", "Ali K", "khan", "+49 151 123", "491511")) assertTrue(term, book.isCalled(ali, term))
        for (term in listOf("li", "Ali Q", "ali ok", "151", "49151123456789", "+49 151 ")) assertFalse(term, book.isCalled(ali, term))
        // The name they gave themselves still works after they were saved under another one, also behind an emoji.
        assertTrue(book.isCalled("43@lid", "boss") && book.isCalled("43@lid", "mina"))
        // A hidden address is not a number.
        assertFalse(book.isCalled("44@lid", "44"))
        assertFalse(book.isCalled("99@lid", "ali"))
        // Vowel signs belong to the word: मीना is not found by its second half.
        assertTrue("मीना".hasWord("मी") && "डॉ मीना".hasWord("मीना"))
        assertFalse("मीना".hasWord("ना"))
        // What is left of a hidden number is no name.
        assertFalse("+49\u2219\u2219\u221912".hasWord("12"))
        assertFalse("\u20264242".hasWord("4242"))
        assertTrue("Ali 7".hasWord("7"))
    }

    @Test fun tagsAreOfferedForUnsavedPeopleAndStopOnceOneIsPicked() {
        val state = AccountState(Account("a", "A"), true, emptyList(), contacts = book)
        val people = listOf(GroupMember(ali, null, false), GroupMember("43@lid", null, false), GroupMember("44@lid", null, false),
            GroupMember("45@lid", "4917000@s.whatsapp.net", false))
            .map { member -> member.contact(state).let { Taggable(member, it.displayName.removePrefix("~"), it.phone) } }
        fun offered(text: String) = mentionQuery(text, text.length)?.let { (_, term) -> people.filter { it.matches(term, book) }.map { it.name } }.orEmpty()
        assertEquals(4, offered("hi @").size)
        assertEquals(listOf("Ali Khan"), offered("hi @al"))
        assertEquals(listOf("Ali Khan"), offered("hi @Ali Kh"))
        assertEquals(listOf("Ali Khan", "Khalid"), offered("@kh"))
        assertEquals(listOf("Boss"), offered("@mina"))
        assertEquals(listOf("Ali Khan"), offered("@+49 1511"))
        assertEquals(listOf("+4917000"), offered("@4917"))
        // What picking someone leaves behind, and the words after it.
        for (text in listOf("@4242424242 ", "@4242424242 hello", "@4917000 ", "@4917000 k", "@ali how are you", "@ ")) assertEquals(text, emptyList<String>(), offered(text))
    }

    @Test fun searchingForAPersonFindsWhatTheyWroteAndWhereTheyWereTagged() = runBlocking {
        val secret = "9@g.us"
        var clock = 100L
        fun got(id: String, author: String, text: String, chat: String = group, mine: Boolean = false, note: String = "") = ChatEvent.Received(
            Message(chat, id, clock++, text, author, if (mine) Delivery.Sent else Delivery.Incoming, note = note), chat, true)
        dao.receive(listOf(
            got("a", ali, "hello"), got("b", "4915112345678@s.whatsapp.net", "from the number"), got("c", "44@lid", "ask @4242424242 or @4915199999999"),
            got("mine", "You", "thanks @4915112345678", mine = true), got("word", "44@lid", "ali is a name"), got("at", "44@lid", "mail me@ali.de"),
            got("notice", ali, "x", note = "group_subject\nx"), got("other", "44@lid", "nothing"), got("away", ali, "elsewhere", secret),
        ), 1000)
        suspend fun find(term: String, chat: String? = group) = dao.searchWithPeople(chat, term, book, 50).map { it.id }
        assertEquals(listOf("at", "mine", "c", "b", "a"), find("@Ali"))
        assertEquals(listOf("at", "mine", "c", "b", "a"), find(" @ali "))
        assertEquals(listOf("mine", "c", "b", "a"), find("@ali khan"))
        assertEquals(listOf("mine", "c", "b", "a"), find("@+4915112"))
        assertEquals(listOf("c"), find("@boss"))
        // Without the @ it stays a search for words.
        assertEquals(listOf("at", "word"), find("ali"))
        assertTrue(find("@nobody").isEmpty())
        assertEquals(2, dao.searchWithPeople(group, "@ali", book, 2).size)
        // Every chat, but not a locked one.
        assertTrue("away" in find("@ali khan", null))
        dao.receive(listOf(ChatEvent.Update(secret, null, 64, 300, "true")), 1000)
        assertFalse("away" in find("@ali khan", null))
        assertEquals(listOf("away"), find("@ali khan", secret))
        // A deleted message is gone from here too.
        dao.receive(listOf(ChatEvent.Revoked(group, "a", 200, true, null, ali, false, false)), 1000)
        assertFalse("a" in find("@ali khan"))
        Unit
    }
}
