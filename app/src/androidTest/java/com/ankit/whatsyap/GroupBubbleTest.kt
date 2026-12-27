package com.ankit.whatsyap

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class GroupBubbleTest {
    private val run = InstrumentationRegistry.getInstrumentation()

    private fun shoot(activity: MainActivity, name: String, message: Message): Bitmap {
        run.runOnMainSync {
            activity.setContent { WhatsYapTheme {
                Column(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding().padding(top = 40.dp)) {
                    Bubble("a", message,
                        group = true, first = false, last = false, onRetry = {}, onReply = null, onQuote = {}) {
                        Box(Modifier.width(requireNotNull(message.media).kind.tileWidth).height(144.dp).background(Color.Magenta))
                        if (name.endsWith("error")) MediaFetchError(message.media.kind)
                    }
                }
            } }
        }
        run.waitForIdleSync()
        Thread.sleep(1_200)
        val shot = run.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        if (InstrumentationRegistry.getArguments().getString("shots") == "true")
            File(requireNotNull(run.targetContext.getExternalFilesDir("shots")), "picture_$name.png").outputStream()
                .use { shot.compress(Bitmap.CompressFormat.PNG, 90, it) }
        return shot
    }

    // The page behind it is white, so any other colour beside the sticker would be a bubble.
    @Test fun aStickerHasNoBubbleAroundIt() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        val activity = run.startActivitySync(Intent(run.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            val sticker = Message("1@g.us", "p", 1766570000000, "", "42@lid", Delivery.Incoming,
                media = MediaSpec(MediaKind.Sticker, "image/webp", "", 4))
            val mine = sticker.copy(author = "You", delivery = Delivery.Read)
            for ((name, message) in listOf(
                "sticker" to sticker, "sticker_forwarded" to sticker.copy(forwarded = 9),
                "sticker_reply" to sticker.copy(quote = "43@lid · A question that is a lot wider than a sticker", quoteId = "q"),
                "sticker_error" to sticker, "sticker_mine" to mine.copy(starred = true),
                "sticker_failed" to mine.copy(delivery = Delivery.Failed),
                "sticker_unconfirmed" to mine.copy(delivery = Delivery.Unconfirmed),
            )) {
                val shot = shoot(activity, name, message)
                val pink = Color.Magenta.value.shr(32).toInt()
                val white = android.graphics.Color.WHITE
                val rows = (0 until shot.height).filter { y -> (0 until shot.width step 8).any { shot.getPixel(it, y) == pink } }
                for (y in rows.first() + 4..rows.last() - 4 step 8) for (x in 0 until shot.width) {
                    val color = shot.getPixel(x, y)
                    assertTrue("$name has a bubble at $x, $y", color == pink || color == white)
                }
                val below = (rows.last() + 1 until shot.height).any { y -> (0 until shot.width step 4).any { shot.getPixel(it, y) != white } }
                assertTrue("$name lost its time", below)
                if (message.mine) {
                    // However wide the words below it are, an own sticker stays 8 + 4 dp from the screen's edge.
                    val y = rows[rows.size / 2]
                    val gap = if (activity.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL)
                        (0 until shot.width).first { shot.getPixel(it, y) == pink }
                    else shot.width - 1 - (shot.width - 1 downTo 0).first { shot.getPixel(it, y) == pink }
                    assertEquals(name, 12 * run.targetContext.resources.displayMetrics.density, gap.toFloat(), 1.5f)
                }
            }
        } finally { run.runOnMainSync { activity.finish() } }
    }

    // Counted on the screen itself: from the edge of the picture to the end of the bubble around it.
    @Test fun aPictureHasTheSameSpaceAboveAndOnBothSides() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        val activity = run.startActivitySync(Intent(run.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            val photo = MediaSpec(MediaKind.Photo, "image/jpeg", "", 4)
            val gif = MediaSpec(MediaKind.Video, "video/mp4", "", 4, extra = MediaExtra(gif = true))
            fun of(spec: MediaSpec) = Message("1@g.us", "p", 1766570000000, "", "42@lid", Delivery.Incoming, media = spec)
            for ((name, message) in listOf(
                "bare" to of(photo),
                "caption" to of(photo.copy(caption = "A caption that is much longer than the picture above it is wide, so it has to wrap")),
                "gif" to of(gif),
            )) {
                val shot = shoot(activity, name, message)
                val pink = Color.Magenta.value.shr(32).toInt()
                val white = android.graphics.Color.WHITE
                val x = (shot.width - 1 downTo 0).first { column -> (0 until shot.height step 8).any { shot.getPixel(column, it) == pink } } - 40
                val top = (0 until shot.height).first { shot.getPixel(x, it) == pink }
                val y = top + 100
                val left = (0 until shot.width).first { shot.getPixel(it, y) == pink }
                val right = (shot.width - 1 downTo 0).first { shot.getPixel(it, y) == pink }
                // What stands above the picture, such as a quote, is not the edge of the bubble.
                val above = if (message.forwarded > 0 || message.quote != null) emptyList()
                    else listOf(generateSequence(top - 1) { it - 1 }.takeWhile { shot.getPixel(x, it) != white }.count())
                val gaps = above + listOf(
                    generateSequence(left - 1) { it - 1 }.takeWhile { shot.getPixel(it, y) != white }.count(),
                    generateSequence(right + 1) { it + 1 }.takeWhile { shot.getPixel(it, y) != white }.count())
                val wanted = 4 * run.targetContext.resources.displayMetrics.density
                for (gap in gaps) assertEquals("$name $gaps", wanted, gap.toFloat(), 1.5f)
            }
        } finally { run.runOnMainSync { activity.finish() } }
    }
}
