package com.ankit.whatsyap

import android.graphics.Bitmap
import android.graphics.Color
import java.net.InetAddress
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The rules behind the features, without a database or a screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FeatureRulesTest {
    @Test fun aPollNeedsAQuestionAndDifferentOptions() {
        assertEquals("poll\nLunch?\nPizza\nSoup", pollNote(" Lunch?", listOf("Pizza", " ", "Soup"), single = false))
        assertTrue(pollNote("a\nb", listOf("x", "y"), true)!!.startsWith("poll_one\na b\n"))
        assertNull(pollNote("", listOf("x", "y"), false))
        assertNull(pollNote("q", listOf("x", " x"), false))
        assertNull(pollNote("q", listOf("x"), false))
        assertNull(pollNote("q", (1..13).map(Int::toString), false))
    }

    @Test fun placesAndContactsReadBackTheWayTheyWereWritten() {
        assertEquals("location\n52.520000,13.405000\nMy place", placeNote(52.52, 13.405, "My\nplace"))
        val people = noteContacts(contactNote(listOf("Ada" to "+491700000001", "Grace" to "+491700000002")))
        assertEquals(listOf("Ada", "Grace"), people.map { it.name })
        assertEquals(10, noteContacts(contactNote((1..12).map { "P$it" to "+4917000000$it" })).size)
    }

    @Test fun aLinkCardOnlyOpensWebPages() {
        val card = LinkCard("https://a.example/x", "Title\nmore", "", "")
        assertEquals("Title more", linkCard(card.encode())!!.title)
        assertNull(linkCard("intent://x\nTitle\n\n"))
        assertNull(linkCard("https://a.example\n\n\n"))
        assertNull(linkCard(""))
    }

    @Test fun pagesAreReadAndPrivateAddressesRefused() {
        assertEquals("https://a.example/x", typedLink("see https://a.example/x."))
        assertNull(typedLink("no link"))
        val page = parsePage("https://a.example", """<title>Plain</title><meta content='Big &amp; bold' property="og:title">
            <meta name="description" content="Words"><meta property="og:image" content="/p.jpg?a=1&amp;b=2">""")!!
        assertEquals(listOf("Big & bold", "Words", "/p.jpg?a=1&b=2"), listOf(page.title, page.description, page.picture))
        assertEquals("Plain", parsePage("u", "<title>Plain</title>")!!.title)
        assertNull(parsePage("u", "<p>nothing</p>"))
        for (home in listOf("127.0.0.1", "10.0.0.1", "192.168.1.1", "169.254.169.254", "100.64.0.1", "0.0.0.0", "::1", "fc00::1", "fe80::1", "::ffff:10.0.0.1"))
            assertFalse(home, isPublic(InetAddress.getByName(home)))
        assertTrue(isPublic(InetAddress.getByName("93.184.216.34")))
    }

    @Test(timeout = 20_000) fun aHostilePageCannotKeepThePhoneBusy() {
        for (piece in listOf("<title", "<meta ", "<meta a", "<meta a=\"", "<meta " + "a".repeat(2_900) + ">"))
            assertNull(parsePage("u", piece.repeat(512 * 1024 / piece.length)))
    }

    @Test fun onlyWhatCanBeSentCanBeForwarded() {
        fun note(text: String) = Message("c", "1", 1, noteBody(text), "Ada", Delivery.Incoming, note = text)
        assertTrue(canForwardMessage(note("contact\nAda\n+491700000001"), live = true))
        assertFalse(canForwardMessage(note("contact\nAda\n+491700000001\nBob\n"), live = true)) // Bob's card has no number.
        assertTrue(canForwardMessage(note("poll\nq\na\nb"), live = true))
        assertFalse(canForwardMessage(note("event\nParty"), live = true))
    }

    @Test fun aSoundCanBeAddedToAPictureThatIsAlreadyASticker() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val folder = java.io.File(context.cacheDir, "made").apply { mkdirs() }
        val picture = java.io.File(folder, "a").apply { writeBytes("RIFF0000WEBPVP8X".encodeToByteArray() + ByteArray(20)) }
        val sound = java.io.File(folder, "b").apply { writeText("beep") }
        Stickers.keep(context, picture)
        assertFalse(Stickers.all(context).single().sound)
        Stickers.keep(context, picture, sound)
        assertTrue(Stickers.all(context).single().sound)
        Stickers.delete(Stickers.all(context).single())
        assertTrue(java.io.File(context.filesDir, "stickers").listFiles().orEmpty().isEmpty())
    }

    private fun photo(id: String, album: String = "", author: String = "You", delivery: Delivery = Delivery.Sent, caption: String = "") =
        Message("c", id, 1, "Photo", author, delivery, media = MediaSpec(MediaKind.Photo, "image/jpeg", "a.jpg", 3, caption = caption, extra = MediaExtra(album)))

    @Test fun anAlbumIsOneBubbleThatShowsAnyProblem() {
        val page = listOf(photo("3", "A"), photo("2", "A", delivery = Delivery.Failed, caption = "Sea"), photo("1", "A"), photo("0"), photo("x", "B"))
        val albums = albumsOf(page)
        assertEquals(setOf("3"), albums.keys)
        assertEquals(listOf("1", "2", "3"), albums.getValue("3").map { it.id })
        val shown = albums.getValue("3").asOne()
        assertEquals(listOf("3", Delivery.Failed, "Sea"), listOf(shown.id, shown.delivery, shown.media!!.caption))
        // Two people can use the same album name.
        assertTrue(albumsOf(listOf(photo("1", "A", "Ada"), photo("2", "A", "Grace"))).isEmpty())
    }

    @Test fun fiveOrMorePlainPicturesInARowAreOneGroupWithoutAMark() {
        fun row(count: Int, change: (Int, Message) -> Message = { _, it -> it }) =
            (count downTo 1).map { change(it, photo("$it").copy(time = it * 60_000L)) }
        assertEquals(mapOf("15" to (1..15).map { "$it" }), albumsOf(row(15)).mapValues { (_, album) -> album.map { it.id } })
        assertEquals(setOf("5"), albumsOf(row(5)).keys)
        assertTrue(albumsOf(row(4)).isEmpty())
        // One that needs its own bubble ends the group, and so does another sender, a long pause or a real album.
        val breaks = listOf<(Message) -> Message>(
            { it.copy(media = it.media!!.copy(caption = "Sea")) }, { it.copy(quote = "You · Hi", quoteId = "0") }, { it.copy(revoked = true) },
            { it.copy(media = it.media!!.copy(extra = MediaExtra(gif = true))) }, { it.copy(media = null) }, { it.copy(author = "Ada") },
            { it.copy(media = it.media!!.copy(kind = MediaKind.Document)) }, { it.copy(media = it.media!!.copy(extra = MediaExtra("A"))) },
        )
        for ((index, change) in breaks.withIndex())
            assertEquals("Break $index", setOf("11"), albumsOf(row(11) { at, item -> if (at == 5) change(item) else item }).keys)
        assertEquals(setOf("11", "5"), albumsOf(row(11) { at, item -> if (at > 5) item.copy(time = item.time + 3_600_000) else item }).keys)
        // Midnight falls between the sixth and the seventh.
        assertEquals(setOf("11", "6"), albumsOf(row(12) { at, item -> item.copy(time = 86_400_000L + (at - 7) * 60_000) }.drop(1), java.time.ZoneOffset.UTC).keys)
        // Videos count too, and a marked album of two stays one.
        assertEquals(1, albumsOf(row(5) { at, item -> if (at % 2 == 0) item.copy(media = item.media!!.copy(kind = MediaKind.Video)) else item }).size)
        assertEquals(setOf("2"), albumsOf(listOf(photo("2", "A"), photo("1", "A"))).keys)
    }

    @Test fun aPictureInAGroupIsFoundAtTheRowOfItsGroup() {
        val page = listOf(photo("9", caption = "Later")) + (5 downTo 1).map { photo("$it") } + photo("0", caption = "Before")
        val folded = albumsOf(page).values.flatMap { it.dropLast(1) }.map { it.id }.toSet()
        assertEquals(setOf("1", "2", "3", "4"), folded)
        assertEquals(listOf(1, 1, 1, 0, 6, -1), listOf("5", "3", "1", "9", "0", "gone").map { shownRow(it, page, folded) })
    }

    @Test fun anOpenGroupIsFoundAgainAfterItChanged() {
        fun group(ids: IntRange) = ids.map { photo("$it").copy(time = it.toLong()) }
        fun found(vararg groups: IntRange) = groupOf(groups.associate { "${it.last}" to group(it) }, (1..15).map { "$it" })?.let { it.first().id to it.last().id }
        assertEquals("3" to "20", found(3..20))
        assertEquals("1" to "8", found(1..8, 10..15))
        assertEquals("9" to "15", found(1..7, 9..15))
        assertNull(found(1..4, 16..30))
    }

    @Test fun onlyTheOuterCornersOfAGridAreRound() {
        fun round(count: Int, columns: Int) = (0 until count).map { index ->
            gridCorners(index, count, columns).zip(listOf("ts", "te", "bs", "be")).filter { it.first }.joinToString("") { it.second }
        }
        assertEquals(listOf("ts", "", "te", "bs", "", "be"), round(6, 3))
        assertEquals(listOf("ts", "", "te", "", "", "be", "bs", "be"), round(8, 3))
        assertEquals(listOf("tsbs", "", "", "", "tebe"), round(5, 5))
        assertEquals(listOf("tsbs", "", "", "", "tebe"), round(5, 6))
    }

    @Test fun waveformAlwaysHasSixtyFourSteps() {
        for (peaks in listOf(listOf(5), (1..64).toList(), (1..1000).toList(), List(10) { 0 })) {
            val bars = android.util.Base64.decode(waveform(peaks), android.util.Base64.DEFAULT)
            assertEquals(64, bars.size)
            assertTrue(bars.all { it in 0..100 })
        }
        assertEquals("", waveform(emptyList()))
    }

    @Test fun onlyAnAnimatedWebpCountsAsOne() {
        fun head(tag: String, flags: Int) = "RIFF0000WEBP$tag".encodeToByteArray() + byteArrayOf(10, 0, 0, 0, flags.toByte())
        assertEquals(true, webpAnimated(head("VP8X", 2)))
        assertEquals(false, webpAnimated(head("VP8X", 16)))
        assertEquals(false, webpAnimated(head("VP8 ", 2)))
        assertNull(webpAnimated("GIF89a".encodeToByteArray()))
    }

    @Test fun gifSidesFitEveryEncoder() {
        for ((w, h) in listOf(1 to 1, 500 to 281, 4000 to 10, 480 to 480)) {
            val (a, b) = gifSize(w, h)
            assertTrue("$w x $h", a % 16 == 0 && b % 16 == 0 && a in 64..480 && b in 64..480)
        }
    }

    @Test fun aCropStaysInsideThePhotoAndKeepsItsShape() {
        val moved = Crop(.2f, .2f, .6f, .6f).drag(0, 0, 2f, -2f)
        assertEquals(listOf(.6f, 0f, 1f, .4f), listOf(moved.left, moved.top, moved.right, moved.bottom).map { Math.round(it * 100) / 100f })
        assertEquals(Crop.MIN, Crop().drag(1, 1, -5f, 0f).width, .001f)
        for (ratio in listOf(.5f, 1f, 1.8f)) for (side in listOf(-1 to -1, 1 to 1, 1 to 0, 0 to -1)) for (move in listOf(-3f, -.1f, .1f, 3f)) {
            val crop = Crop.centred(ratio).drag(side.first, side.second, move, move, ratio)
            assertEquals(ratio, crop.width / crop.height, .01f)
            assertTrue("$crop", crop.left >= -.001f && crop.top >= -.001f && crop.right <= 1.001f && crop.bottom <= 1.001f && crop.width > 0)
        }
    }

    @Test fun turningAPhotoTurnsWhatWasDrawnOnIt() {
        val edit = PhotoEdit(crop = Crop(0f, 0f, .5f, 1f), strokes = listOf(Stroke(Color.RED, .02f, listOf(Spot(.1f, .2f)))))
        val turned = edit.turned()
        assertEquals(Crop(0f, 0f, 1f, .5f), turned.crop)
        assertEquals(.8f, turned.strokes[0].points[0].x, .001f)
        val back = edit.turned().turned().turned().turned()
        assertEquals(0, back.turns)
        assertEquals(.1f, back.strokes[0].points[0].x, .001f)
        // The left half is red. After a quarter turn to the right it is the top half.
        val source = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)
        for (x in 0 until 40) for (y in 0 until 20) source.setPixel(x, y, if (x < 20) Color.RED else Color.BLUE)
        val out = PhotoEdit().turned().render(source)
        assertEquals(20 to 40, out.width to out.height)
        assertEquals(Color.RED to Color.BLUE, out.getPixel(10, 5) to out.getPixel(10, 35))
        val half = PhotoEdit(crop = Crop(.5f, 0f, 1f, 1f)).render(source)
        assertEquals(20 to Color.BLUE, half.width to half.getPixel(10, 10))
    }

    @Test fun emojiAreFoundByNameAndKeepTheirSkinTones() {
        assertTrue(EmojiCatalog.all.size > EmojiGroup.entries.size)
        assertTrue(EmojiCatalog.search("zzzz").isEmpty())
        assertEquals(5, EmojiCatalog.tones("👍").size)
        assertTrue(EmojiCatalog.tones("🍕").isEmpty())
        assertEquals(EmojiGroup.Food, EmojiCatalog.groupOf(0x1F355))
        assertEquals(EmojiGroup.Smileys, EmojiCatalog.groupOf(0x1F600))
    }

    @Test fun previewsAreOnUntilTurnedOffForOneAccount() {
        val prefs = AppPreferencesStore(RuntimeEnvironment.getApplication())
        assertTrue(prefs.previews("a"))
        prefs.setPreviews("a", false)
        assertFalse(prefs.previews("a"))
        assertTrue(prefs.previews("b"))
        prefs.setPreviews("a", true)
        assertTrue(prefs.previews("a"))
    }

    @Test fun channelAnswersAreReadSafely() {
        assertNull(channelOf("a", JSONObject("""{"id":"1@g.us"}""")))
        val channel = channelOf("a", JSONObject("""{"id":"1@newsletter","name":"","followers":5,"role":"owner?"}"""))!!
        assertEquals("1" to Channel.Role.Guest, channel.name to channel.role)
        val post = channelPost(JSONObject("""{"id":"P","server":7,"at":9,"text":"Hi","views":3,"reactions":[["👍",2],["❤️",1]],
            "media":{"mime":"video/mp4","seconds":4,"caption":"c","ticket":"dA==","preview":""}}"""))
        assertEquals(MediaKind.Video, post.media!!.kind)
        assertEquals(7L, post.server)
        val liked = post.reacted("👍")
        assertEquals(listOf("👍" to 3L, "❤️" to 1L), liked.reactions)
        assertEquals(listOf("👍" to 2L, "❤️" to 2L), liked.reacted("❤️").reactions)
        assertEquals(post.reactions, liked.reacted("").reactions)
        assertEquals(emptyList<Any>(), post.copy(reactions = listOf("😮" to 1L), mine = "😮").reacted("").reactions)
    }
}
