package com.ankit.whatsyap

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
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

class BubbleTimeTest {
    private val run = InstrumentationRegistry.getInstrumentation()
    private val app = run.targetContext

    private fun nodes(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(node)
        for (i in 0 until node.childCount) node.getChild(i)?.let { yieldAll(nodes(it)) }
    }

    // Our own bubbles end 8 dp from the screen's edge, with 12 dp inside. That is where every time or tick has to end.
    @Test fun theTimeIsInTheBottomCornerOfEveryBubble() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        fun mine(id: String, text: String, delivery: Delivery = Delivery.Read, quote: String? = null, note: String = "") =
            Message("1@s.whatsapp.net", id, 1766570000000, text, "You", delivery, quote = quote, note = note)
        val long = "A longer answer that needs more than one line, so its last one is short."
        val cases = listOf(
            mine("short", "Ok"),
            mine("quote", "Ok", quote = "You · Are we still meeting at the station tomorrow morning?"),
            mine("quote_long", long, quote = "You · Hi"),
            mine("wrapped", long),
            mine("full", "This line leaves no room for time.", quote = "You · Hi"),
            mine("failed", "Ok", Delivery.Failed),
            mine("unconfirmed", "Ok", Delivery.Unconfirmed),
            mine("cut", "word ".repeat(700)),
            mine("place", "", note = placeNote(48.137154, 11.576124, "Marienplatz")),
        )
        val activity = run.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            for (message in cases) {
                run.runOnMainSync {
                    activity.setContent { WhatsYapTheme {
                        // Long ones are cut at the top, so the bottom is always on screen.
                        Box(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding(), androidx.compose.ui.Alignment.BottomEnd) {
                            Box(Modifier.wrapContentHeight(androidx.compose.ui.Alignment.Bottom, unbounded = true)) {
                                Bubble("a", message, group = false, first = false, last = false, onRetry = {}, onReply = null, onQuote = {})
                            }
                        }
                    } }
                }
                run.waitForIdleSync()
                Thread.sleep(700)
                val shot = run.uiAutomation.takeScreenshot()
                if (InstrumentationRegistry.getArguments().getString("shots") == "true")
                    File(requireNotNull(app.getExternalFilesDir("shots")), "time_${message.id}.png").outputStream()
                        .use { shot.compress(Bitmap.CompressFormat.PNG, 90, it) }
                val time = Regex("\\d{1,2}:\\d{2}(\\s\\S+)?")
                val receipt = app.getString(message.delivery.label)
                val all = nodes(requireNotNull(run.uiAutomation.rootInActiveWindow)).toList()
                val mark = all.lastOrNull { if (message.delivery == Delivery.Failed) it.text?.matches(time) == true else it.contentDescription == receipt }
                assertNotNull("No time in ${message.id}", mark)
                val end = Rect().also(mark!!::getBoundsInScreen)
                val density = app.resources.displayMetrics.density
                // In Arabic everything is mirrored, the time too.
                if (activity.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL)
                    assertEquals(message.id, 20 * density, end.left.toFloat(), 2f)
                else assertEquals(message.id, shot.width - 20 * density, end.right.toFloat(), 2f)
                val lowest = all.filter { !it.text.isNullOrEmpty() }.maxOf { Rect().also(it::getBoundsInScreen).bottom }
                assertTrue("Something is below the time in ${message.id}", lowest - end.bottom < 6 * density)
            }
        } finally { run.runOnMainSync { activity.finish() } }
    }
}
