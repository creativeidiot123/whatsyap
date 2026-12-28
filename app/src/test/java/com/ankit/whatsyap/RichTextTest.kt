package com.ankit.whatsyap

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RichTextTest {
    private val book = ContactBook(listOf(Contact("49151@s.whatsapp.net", "42424@lid", savedName = "Ana", saved = true)))
    private val colors = RichColors(Color.Blue, Color.Gray, Color.LightGray)
    private fun plain(text: String) = text.plainStyle(book)
    private fun links(text: String) = findLinks(text).map { it.url }

    @Test fun markersStyleWholeWordsOnly() {
        val styled = richText("*bold* and _it_", book, colors)
        assertEquals("bold and it", styled.text)
        assertEquals(FontWeight.Bold, styled.spanStyles.first { it.start == 0 }.item.fontWeight)
        assertEquals(FontStyle.Italic, styled.spanStyles.first { it.start == 9 }.item.fontStyle)
        for (literal in listOf("snake_case_name", "2*3*4", "* alone", "**", "*open", "a ~ b ~ c", "`"))
            assertEquals(literal, plain(literal).replace("•  ", "* "))
        assertEquals("both", plain("*_both_*"))
        assertEquals("*x*", plain("`*x*`"))
        assertEquals("a\ncode *x*\nb", plain("a\n```code *x*```\nb"))
        assertEquals("▏ said\n•  item", plain("> said\n- item"))
    }

    @Test fun linksStopBeforePunctuationAndNeverHideTheirTarget() {
        assertEquals(listOf("https://a.org/x_(y)"), links("see (https://a.org/x_(y))."))
        assertEquals(listOf("https://www.a.org", "mailto:me@b.com", "https://c.io/q?a=1"), links("www.a.org, me@b.com c.io/q?a=1!"))
        assertTrue(links("e.g. 3.14 file.txt a..b javascript:alert(1) node.js").isEmpty())
        val shown = richText("https://a.org/a_b_c *x*", book, colors) {}
        assertEquals("https://a.org/a_b_c x", shown.text)
        assertEquals(1, shown.getLinkAnnotations(0, shown.length).size)
    }

    @Test fun mentionsUseKnownNamesOnly() {
        assertEquals("hi @Ana and @999999", plain("hi @42424 and @999999"))
        assertEquals("mail a@49151.de", plain("mail a@49151.de"))
        assertEquals(3 to "an", mentionQuery("hi @an", 6))
        // Names have spaces too, so what follows a finished tag simply fits nobody.
        assertEquals(0 to "an done", mentionQuery("@an done", 8))
        for (text in listOf("hi an", "me@an", "@ an", "@an\ndone")) assertNull(mentionQuery(text, text.length))
        val members = listOf(GroupMember("42424@lid", "49151@s.whatsapp.net", false))
        assertEquals(listOf("42424@lid"), mentionedMembers(listOf("49151", "42424", "7"), members))
    }

    @Test fun hostileTextStaysFast() {
        val start = System.nanoTime()
        for (text in listOf("*".repeat(60_000), "*a ".repeat(20_000), "a.".repeat(30_000), "@".repeat(60_000),
            "```".repeat(20_000), "_a*b~c`".repeat(8_000), "https://" + "(".repeat(50_000), "> ".repeat(30_000), "www.".repeat(15_000)))
            richText(text, book, colors) {}
        val spent = (System.nanoTime() - start) / 1_000_000
        assertTrue("Took $spent ms", spent < 5_000)
    }

    @Test fun onlyShortEmojiMessagesAreLarge() {
        for (text in listOf("😀", "👍🏽", "👨‍👩‍👧‍👦", "🇩🇪", "❤️😀😀")) assertTrue(text, isEmojiOnly(text))
        for (text in listOf("", "😀😀😀😀", "😀 a", "12", "!", "©a")) assertFalse(text, isEmojiOnly(text))
    }

    @Test fun notesAreWordedInTheAppLanguage() {
        val words = RuntimeEnvironment.getApplication().resources
        assertEquals("Poll · Lunch?\n• Pizza\n• Soup", words.noteWords("poll\nLunch?\nPizza\nSoup", book, full = true))
        assertEquals("Ana joined", words.noteWords("group_join\n42424@lid\n1", book))
        assertEquals("New messages disappear after 7 days", words.noteWords("group_timer\n604800", book))
        assertEquals("Disappearing messages are off", words.noteWords("group_timer\n0", book))
        assertEquals(words.getString(R.string.note_unsupported), words.noteWords("something_new", book))
        assertEquals("geo:1.5,-2.5?q=1.5,-2.5", noteLocation("location\n1.5,-2.5\nCafé"))
        assertNull(noteLocation("location\n1,2;evil"))
    }
}
