package com.ankit.whatsyap

import android.content.Intent
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Tagging and finding someone who isn't saved, by the name they gave themselves. */
class TagPeopleTest {
    private val run = InstrumentationRegistry.getInstrumentation()
    private val app = run.targetContext
    private val book = ContactBook(listOf(Contact("4915112345678@s.whatsapp.net", "4242424242@lid", pushName = "Ali Khan"),
        Contact("4915112345670@s.whatsapp.net", "44@lid", savedName = "Grace", saved = true)))

    private fun nodes(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(node)
        for (i in 0 until node.childCount) node.getChild(i)?.let { yieldAll(nodes(it)) }
    }
    private fun find(text: String) = run.uiAutomation.rootInActiveWindow?.let { root -> nodes(root).firstOrNull { it.text?.contains(text) == true && !it.isEditable } }
    private fun await(text: String, there: Boolean = true) {
        repeat(80) { if ((find(text) != null) == there) return; Thread.sleep(100) }
        fail("$text ${if (there) "never came" else "stayed"}")
    }
    private fun shoot(name: String) {
        Thread.sleep(600)
        if (InstrumentationRegistry.getArguments().getString("shots") == "true")
            File(requireNotNull(app.getExternalFilesDir("shots")), "tag_$name.png").outputStream()
                .use { run.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    @Test fun someoneUnsavedIsTaggedAndFoundByName() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        val group = Chat("1@g.us", "Garden", groupChat = true)
        val state = AccountState(Account("web-0-a", "Personal"), true, listOf(ChatSummary(group, null, null, null)), contacts = book)
        val profiles = PeerProfiles { jid, kind, _ ->
            if (jid == group.id && kind == 0) ProfileReply("4242424242@lid\t\t0\n44@lid\t\t0\n\nGarden\n", null, null, 0) else null
        }
        val text = TextFieldState()
        val query = TextFieldState()
        val asked = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val activity = run.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun type(field: TextFieldState, value: String) = run.runOnMainSync { field.setTextAndPlaceCursorAtEnd(value) }
        try {
            run.runOnMainSync { activity.setContent { WhatsYapTheme {
                CompositionLocalProvider(LocalPeerProfiles provides mapOf("web-0-a" to profiles)) {
                    Surface(Modifier.fillMaxSize()) { Column(Modifier.safeDrawingPadding().imePadding()) {
                        ChatSearch(query, book, { asked += it; listOf(Message(group.id, "m", 1, "ask @4242424242 first", "44@lid", Delivery.Incoming)) }, {}) {}
                        Spacer(Modifier.weight(1f))
                        ChatComposer(text, state, group, null, null, null, active = true, saving = false, remember { FocusRequester() }, {}, {}) {}
                    } }
                }
            } } }
            type(text, "hi @")
            await("Ali Khan"); await("+4915112345678"); await("Grace")
            shoot("all")
            type(text, "hi @ali kh")
            await("Grace", there = false)
            await("Ali Khan")
            shoot("name")
            val row = generateSequence(find("Ali Khan")) { it.parent }.first { it.isClickable }
            assertTrue(row.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await("+4915112345678", there = false)
            assertEquals("hi @4242424242 ", text.text.toString())
            shoot("picked")
            type(text, "")
            type(query, "@ali")
            // The match names the person instead of showing the number behind the tag.
            await("ask @Ali Khan first")
            assertEquals("@ali", asked.last())
            shoot("search")
        } finally { run.runOnMainSync { activity.finish() } }
    }
}
