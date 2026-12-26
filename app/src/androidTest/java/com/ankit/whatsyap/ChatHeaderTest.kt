package com.ankit.whatsyap

import android.content.Intent
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ChatHeaderTest {
    private val run = InstrumentationRegistry.getInstrumentation()
    private val app = run.targetContext

    private fun roots(view: View): List<RootForTest> = listOfNotNull(view as? RootForTest) +
        ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { roots(group.getChildAt(it)) } }.orEmpty())

    private fun texts(node: SemanticsNode): List<TextLayoutResult> = buildList {
        node.config.getOrElseNullable(SemanticsActions.GetTextLayoutResult) { null }?.action?.invoke(this)
        node.children.forEach { addAll(texts(it)) }
    }

    @Test fun whatSomeoneIsDoingIsNeverCutOffAndAGroupDoesNotJump() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        val account = Account("header", "Local QA")
        val group = Chat("1@g.us", "Compose Developers", groupChat = true, memberCount = 1248)
        val person = Chat("1@s.whatsapp.net", "Linus Torvalds")
        val activity = run.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            for (scale in listOf(1f, 1.15f, 1.3f, 1.5f, 2f)) for (width in listOf(360, 393)) for (direction in LayoutDirection.entries) {
                fun height(name: String, chat: Chat, line: String?): Int {
                    var height = 0
                    run.runOnMainSync {
                        activity.setContent { WhatsYapTheme {
                            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale),
                                LocalLayoutDirection provides direction) {
                                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer).safeDrawingPadding()) {
                                    Box(Modifier.width(width.dp).onSizeChanged { height = it.height }) {
                                        ChatHeader(chat, AccountState(account, true, emptyList()), 3, line, back = {}, picker = {}, info = {},
                                            search = {}, voice = {}, video = {}, pin = {}, mute = {}, archive = {}, markUnread = {},
                                            clear = {}, delete = {}, retention = {})
                                    }
                                }
                            }
                        } }
                    }
                    run.waitForIdleSync()
                    Thread.sleep(300)
                    val label = "${name}_${scale}_${width}_$direction"
                    if (InstrumentationRegistry.getArguments().getString("shots") == "true")
                        File(requireNotNull(app.getExternalFilesDir("shots")), "header_$label.png").outputStream()
                            .use { run.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 90, it) }
                    if (line != null) run.runOnMainSync {
                        val shown = roots(activity.window.decorView).flatMap { texts(it.semanticsOwner.unmergedRootSemanticsNode) }
                            .single { line in it.layoutInput.text.text }
                        val end = shown.layoutInput.text.text.indexOf(line) + line.length
                        assertTrue("Cut off: $label", (0 until shown.lineCount).any { shown.getLineEnd(it, visibleEnd = true) >= end })
                    }
                    return height
                }
                val plain = height("group", group, null)
                assertEquals("The header jumps at $scale", plain, height("group_online", group, "112 online"))
                height("last_seen", person, "Last seen Wednesday at 10:32 PM")
            }
        } finally { run.runOnMainSync { activity.finish() } }
    }
}
