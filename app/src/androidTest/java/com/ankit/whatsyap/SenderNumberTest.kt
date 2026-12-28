package com.ankit.whatsyap

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.View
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

/** Someone who isn't saved: the name over the start of the bubble, the number over its end. */
class SenderNumberTest {
    private val run = InstrumentationRegistry.getInstrumentation()
    private val app = run.targetContext
    private val people = ContactBook(listOf(
        Contact("4915112345678@s.whatsapp.net", "42@lid", pushName = "Ali"),
        Contact("4915112345679@s.whatsapp.net", "43@lid", pushName = "Maximiliane Konstantinopel-Schmidt"),
        Contact("4915112345670@s.whatsapp.net", "44@lid", savedName = "Grace", pushName = "Gracie", saved = true),
        Contact("45@lid", pushName = "Hidden"),
    ))

    private fun nodes(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(node)
        for (i in 0 until node.childCount) node.getChild(i)?.let { yieldAll(nodes(it)) }
    }

    @Test fun theNumberEndsWhereTheBubbleEnds() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        fun from(author: String, id: String, text: String = "", kind: MediaKind? = null) =
            Message("1@g.us", id, 1766570000000, text, author, Delivery.Incoming, media = kind?.let { MediaSpec(it, "image/webp", "", 4) })
        val long = "A longer answer that needs more than one line, so the bubble is as wide as it may be."
        val activity = run.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        // Text inside a bubble starts and ends 12 dp from its edge, and so do the name and number over it.
        fun show(name: String, message: Message, admin: Boolean = false): Pair<Map<String, Rect>, Rect?> {
            run.runOnMainSync {
                activity.setContent { WhatsYapTheme {
                    Column(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding().padding(top = 40.dp)) {
                        Bubble("a", message, group = true, first = true, last = true, contacts = people,
                            onRetry = {}, onReply = null, onQuote = {}, admin = admin) {
                            message.media?.let { Box(Modifier.width(it.kind.tileWidth).height(144.dp).background(Color.Magenta)) }
                        }
                    }
                } }
            }
            run.waitForIdleSync()
            Thread.sleep(700)
            // The screen before this one can linger in what a screen reader is told.
            if (android.os.Build.VERSION.SDK_INT >= 34) run.uiAutomation.clearCache()
            if (InstrumentationRegistry.getArguments().getString("shots") == "true")
                File(requireNotNull(app.getExternalFilesDir("shots")), "sender_$name.png").outputStream()
                    .use { run.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 90, it) }
            fun read() = nodes(requireNotNull(run.uiAutomation.rootInActiveWindow)).filter { !it.text.isNullOrEmpty() }
                .associate { it.text.toString() to Rect().also(it::getBoundsInScreen) }
            var texts = read()
            repeat(30) { if (message.text.isNotEmpty() && message.text !in texts) { Thread.sleep(100); texts = read() } }
            return texts to texts.entries.firstOrNull { Regex("\\d{1,2}:\\d{2}(\\s\\S+)?").matches(it.key) }?.value
        }
        try {
            val rtl = activity.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val large = activity.resources.configuration.fontScale > 1.3f
            fun Rect.start() = if (rtl) -right else left
            fun Rect.end() = if (rtl) -left else right
            var full = 0
            for ((name, text) in listOf("short" to "Ok", "long" to long)) for (admin in listOf(false, true)) {
                val case = if (admin) "${name}_admin" else name
                val (texts, time) = show(case, from("42@lid", case, text), admin)
                val who = requireNotNull(texts["~Ali"]) { "$case: $texts" }
                val number = requireNotNull(texts["+4915112345678"]) { "$case: $texts" }
                assertEquals("$case start", texts.getValue(text).start().toFloat(), who.start().toFloat(), 2f)
                full = maxOf(full, number.width())
                if (large) continue
                assertEquals("$case line", who.exactCenterY(), number.exactCenterY(), 6f)
                assertTrue("$case order", number.start() > who.end())
                assertEquals("$case end", requireNotNull(time).end().toFloat(), number.end().toFloat(), 2f)
            }
            // A name too long for one line with the number gives the number a line of its own.
            show("wide", from("43@lid", "wide", "Ok"), admin = true).let { (texts, time) ->
                val who = texts.getValue("~Maximiliane Konstantinopel-Schmidt")
                assertTrue("The number covers the name", texts.getValue("+4915112345679").top >= who.bottom - 2)
                assertTrue("The bubble grew for nothing", requireNotNull(time).end() < who.end())
            }
            // A picture doesn't grow, and the number over it isn't cut off either.
            for (kind in listOf(MediaKind.Photo, MediaKind.Sticker)) {
                val (texts, time) = show(kind.name.lowercase(), from("42@lid", "m", kind = kind))
                val number = requireNotNull(texts["+4915112345678"]) { "$kind: $texts" }
                assertEquals("$kind is cut off", full.toFloat(), number.width().toFloat(), 2f)
                if (kind == MediaKind.Photo && !large) assertEquals("$kind end", requireNotNull(time).end().toFloat(), number.end().toFloat(), 2f)
            }
            assertTrue(show("mine", from("You", "mine", "Ok").copy(delivery = Delivery.Read)).first.keys.none { it.startsWith("+") })
            for ((author, name) in listOf("44@lid" to "Grace", "45@lid" to "~Hidden")) {
                val texts = show(name.trim('~').lowercase(), from(author, "n", "Ok")).first
                assertTrue("$texts", name in texts)
                assertTrue("$texts", texts.keys.none { it.startsWith("+") })
            }
        } finally { run.runOnMainSync { activity.finish() } }
    }
}
