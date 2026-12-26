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
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

class GroupBubbleTest {
    private val run = InstrumentationRegistry.getInstrumentation()

    // Counted on the screen itself: from the edge of the picture to the end of the bubble around it.
    @Test fun aPictureHasTheSameSpaceAboveAndOnBothSides() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        val activity = run.startActivitySync(Intent(run.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            val photo = MediaSpec(MediaKind.Photo, "image/jpeg", "", 4)
            val gif = MediaSpec(MediaKind.Video, "video/mp4", "", 4, extra = MediaExtra(gif = true))
            val sticker = MediaSpec(MediaKind.Sticker, "image/webp", "", 4)
            fun of(spec: MediaSpec) = Message("1@g.us", "p", 1766570000000, "", "42@lid", Delivery.Incoming, media = spec)
            for ((name, message) in listOf(
                "bare" to of(photo),
                "caption" to of(photo.copy(caption = "A caption that is much longer than the picture above it is wide, so it has to wrap")),
                "gif" to of(gif), "sticker" to of(sticker), "sticker_forwarded" to of(sticker).copy(forwarded = 9),
                "sticker_reply" to of(sticker).copy(quote = "43@lid · A question that is a lot wider than a sticker", quoteId = "q"),
                "sticker_error" to of(sticker),
                "sticker_mine" to of(sticker).copy(author = "You", delivery = Delivery.Read, starred = true),
            )) {
                run.runOnMainSync {
                    activity.setContent { WhatsYapTheme {
                        Column(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding().padding(top = 40.dp)) {
                            Bubble("a", message,
                                group = true, first = false, last = false, onRetry = null, onReply = null, onQuote = {}) {
                                Box(Modifier.width(message.media!!.kind.tileWidth).height(144.dp).background(Color.Magenta))
                                if (name.endsWith("error")) MediaFetchError(message.media!!.kind)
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
