package com.ankit.whatsyap

import android.content.Intent
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class PeerInfoTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext

    private fun find(node: AccessibilityNodeInfo, text: String, click: Boolean): AccessibilityNodeInfo? {
        if (node.isVisibleToUser && (node.text?.toString() == text || node.contentDescription?.toString() == text)) {
            if (!click) return node
            var target: AccessibilityNodeInfo? = node
            while (target != null && !target.isClickable) target = target.parent
            if (target != null) return target
        }
        for (i in 0 until node.childCount) {
            find(node.getChild(i) ?: continue, text, click)?.let { return it }
        }
        return null
    }

    private suspend fun await(text: String, click: Boolean = false) {
        withTimeoutOrNull(20_000) {
            while (true) {
                val node = instrumentation.uiAutomation.rootInActiveWindow?.let { find(it, text, click) }
                if (node != null && !click) break
                if (node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) break
                delay(120)
            }
        } ?: error("Missing label $text (click=$click)")
    }

    @Test fun restoredMediaSelectionWaitsForRoomBeforeClosingAMissingItem() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        val chat = Chat("123@g.us", "Garden", groupChat = true)
        val rows = androidx.compose.runtime.mutableStateOf<List<Message>?>(null)
        val activity = instrumentation.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val changes = ConcurrentLinkedQueue<String>()
        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    WhatsYapTheme {
                        androidx.compose.material3.Text("Restored")
                        MediaGallery("web-test-restored", chat, history = rows.value, currentId = "old", writer = { null },
                            select = { changes.add(it ?: "closed") }, save = {})
                    }
                }
            }
            await("Restored")
            instrumentation.waitForIdleSync()
            assertTrue(changes.isEmpty())
            instrumentation.runOnMainSync { rows.value = emptyList() }
            withTimeout(5000) { while (changes.isEmpty()) delay(100) }
            assertEquals(listOf("closed"), changes.toList())
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test fun directActionsShareOneRowAndDismissBeforeSearching() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        val activity = instrumentation.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val events = ConcurrentLinkedQueue<String>()
        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    WhatsYapTheme {
                        ChatInfoSheet(Chat("17@lid", "Ana"), AccountState(Account("a", "Personal"), false, emptyList()),
                            emptyList(), emptyList(), viewMedia = {}, openGroup = {}, onLeave = {},
                            caller = { CallActions({}, {}) }, message = {}, jump = {},
                            onCallVoice = { events.add("voice") }, onCallVideo = { events.add("video") },
                            onSearch = { events.add("search") }, onPin = {}, onMuteToggle = {}, onArchiveToggle = {},
                            onRetention = null, onClearChat = {}, onDeleteChat = {}, onDismiss = { events.add("dismiss") })
                    }
                }
            }
            await(app.getString(R.string.home_offline))
            val labels = listOf(R.string.chat_voice_call, R.string.chat_video_call, R.string.search_messages)
            val bounds = labels.map { res ->
                val label = app.getString(res)
                await(label)
                val root = requireNotNull(instrumentation.uiAutomation.rootInActiveWindow)
                val target = requireNotNull(find(root, label, true))
                android.graphics.Rect().also { target.getBoundsInScreen(it) }
            }
            assertTrue(bounds.all { it.height() > 0 && it.centerY() == bounds.first().centerY() })
            assertEquals(3, bounds.map { it.centerX() }.distinct().size)
            await(app.getString(R.string.search_messages), click = true)
            withTimeout(5000) { while (events.size < 2) delay(100) }
            assertEquals(listOf("dismiss", "search"), events.toList())
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test fun inboxPhotoDoesNotOpenConversationAndLeaveRequiresConfirmation() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        val chat = Chat("123@g.us", "Garden", groupChat = true)
        val row = InboxRow(Account("a", "Personal"), ChatSummary(chat, null, null, null), true)
        val events = ConcurrentLinkedQueue<String>()
        val activity = instrumentation.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    WhatsYapTheme {
                        androidx.compose.foundation.layout.Column {
                            ChatRow(row, false, false, false, androidx.compose.ui.Modifier,
                                { events.add("chat") }, { events.add("select") })
                            Bubble("a", Message(chat.id, "msg", 1, "Hello", "17@lid", Delivery.Incoming),
                                group = true, first = false, last = true,
                                contacts = ContactBook(listOf(Contact("17@lid", savedName = "Ana"))),
                                onRetry = {}, onReply = null, onQuote = {}, onSelect = { events.add("select") },
                                onSender = { events.add(it) })
                            // Nobody to open: the face stays silent.
                            Bubble("a", Message(chat.id, "msg2", 1, "Hey", "18@lid", Delivery.Incoming),
                                group = true, first = false, last = true,
                                contacts = ContactBook(listOf(Contact("18@lid", savedName = "Eve"))),
                                onRetry = {}, onReply = null, onQuote = {})
                            LeaveGroupAction(chat.id) { events.add("leave") }
                            val spec = MediaSpec(MediaKind.Video, "video/mp4", "", 4)
                            MediaRow(listOf(Message(chat.id, "clip", 1, "", "Ana", Delivery.Incoming, media = spec))) {
                                events.add(it)
                            }
                        }
                    }
                }
            }
            await("Garden", click = true)
            await(app.getString(R.string.peer_no_photo))
            await(app.getString(R.string.close), click = true)
            assertTrue(events.isEmpty())
            // The face next to a message opens the person's profile, never the photo.
            await("Ana", click = true)
            withTimeout(5000) { while (events.isEmpty()) delay(100) }
            delay(500)
            assertNull(find(requireNotNull(instrumentation.uiAutomation.rootInActiveWindow), app.getString(R.string.peer_no_photo), false))
            assertEquals("17@lid", events.poll())
            assertNull(find(requireNotNull(instrumentation.uiAutomation.rootInActiveWindow), "Eve", false))
            assertTrue(events.isEmpty())
            await(app.getString(R.string.media_video), click = true)
            await(app.getString(R.string.peer_leave), click = true)
            await(app.getString(R.string.peer_leave_confirm))
            await(app.getString(android.R.string.cancel), click = true)
            // The row and dialog button share a label. Wait for the underlying window.
            await(app.getString(R.string.media_video))
            assertEquals(listOf("clip"), events.toList())
            await(app.getString(R.string.peer_leave), click = true)
            await(app.getString(R.string.peer_leave_confirm))
            await(app.getString(R.string.peer_leave), click = true)
            withTimeout(5000) { while (events.size < 2) delay(100) }
            assertEquals(listOf("clip", "leave"), events.toList())
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test fun invalidHandleCannotReadProfiles() {
        assertEquals(0, WebNative.signal(0, -1, "123@g.us", "", "", 28))
        assertEquals(0, WebNative.signal(0, -1, "17@lid", "", "", 28))
        assertNull(WebNative.profile(0, -1, "123@g.us", 0, ""))
        assertNull(WebNative.profile(0, -1, "123@lid", 1, "123@g.us"))
    }

    @Test fun rosterPhotoAndMemberNavigation() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        val chat = Chat("123@g.us", "Old title", groupChat = true)
        val state = AccountState(Account("a", "Personal"), true, emptyList(),
            contacts = ContactBook(listOf(Contact("17@lid", savedName = "Ana"))))
        val requests = ConcurrentLinkedQueue<Pair<String, Int>>()
        val image = Bitmap.createBitmap(220, 220, Bitmap.Config.ARGB_8888)
        image.eraseColor(android.graphics.Color.BLUE)
        val bytes = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        val profiles = PeerProfiles { jid, kind, commonGroup ->
            assertEquals(if (jid == chat.id || kind == 0) "" else chat.id, commonGroup)
            requests.add(jid to kind)
            when {
                kind != 0 -> ProfileReply(null, "image", bytes, 0)
                jid == chat.id -> ProfileReply("17@lid\t\t1\n\nGarden club\nWeekend plans", null, null, 0)
                else -> ProfileReply("Member bio", null, null, 0)
            }
        }
        val activity = instrumentation.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val opened = ConcurrentLinkedQueue<ContactPickerItem>()
        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    WhatsYapTheme {
                        CompositionLocalProvider(LocalPeerProfiles provides mapOf("a" to profiles)) {
                            ChatInfoSheet(chat, state, emptyList(), emptyList(), viewMedia = {}, openGroup = {},
                                onLeave = {}, caller = { CallActions({}, {}) }, message = { opened.add(it) }, jump = {},
                                onCallVoice = null, onCallVideo = null, onSearch = {}, onPin = {}, onMuteToggle = {},
                                onArchiveToggle = {}, onRetention = null, onClearChat = {}, onDeleteChat = {}, onDismiss = {})
                        }
                    }
                }
            }
            await("Weekend plans")
            await(app.getString(R.string.search_messages))
            await("Garden club", click = true)
            withTimeout(10_000) { while (!requests.contains(chat.id to 2)) delay(100) }
            await(app.getString(R.string.close), click = true)
            await(app.getString(R.string.peer_admin))
            // A finger on the face, not on the name.
            await("Ana")
            delay(700)
            val name = android.graphics.Rect().also { requireNotNull(find(requireNotNull(instrumentation.uiAutomation.rootInActiveWindow), "Ana", false)).getBoundsInScreen(it) }
            val face = name.left - 40 * app.resources.displayMetrics.density
            val down = android.os.SystemClock.uptimeMillis()
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val touch = android.view.MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action, face, name.exactCenterY(), 0)
                touch.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                assertTrue(instrumentation.uiAutomation.injectInputEvent(touch, true))
            }
            await("Member bio")
            await(app.getString(R.string.peer_message), click = true)
            withTimeout(5000) { while (opened.isEmpty()) delay(100) }
            assertEquals("17@lid", opened.single().jid)
            assertEquals("a", opened.single().account.id)
            assertEquals(1, requests.count { it == (chat.id to 0) })
            assertEquals(1, requests.count { it == (chat.id to 1) })
            assertEquals(1, requests.count { it == ("17@lid" to 1) })
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
