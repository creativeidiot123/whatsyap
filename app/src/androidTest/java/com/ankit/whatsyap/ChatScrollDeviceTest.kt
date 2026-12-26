package com.ankit.whatsyap

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock as Uptime
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

// Opens a long chat of a made-up account in the real app, on a disposable emulator. The shots argument keeps pictures.
class ChatScrollDeviceTest {
    private val run = InstrumentationRegistry.getInstrumentation()
    private val app = run.targetContext.applicationContext as android.app.Application
    private val account = Account("web-3-" + "e".repeat(64), "Local QA", 0xff6750a4.toInt())
    private val ada = "491510001@s.whatsapp.net"
    private val server = object : ChatSignals {
        override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = true
        override suspend fun ask(request: org.json.JSONObject): Any? = null
    }

    private fun nodes(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        if (node.isVisibleToUser) yield(node)
        for (i in 0 until node.childCount) node.getChild(i)?.let { yieldAll(nodes(it)) }
    }

    private fun seek(label: String) = run.uiAutomation.rootInActiveWindow?.let { root ->
        nodes(root).firstOrNull { it.text?.contains(label) == true || it.contentDescription?.contains(label) == true }
    }

    private suspend fun await(label: String): AccessibilityNodeInfo {
        repeat(80) { seek(label)?.let { return it }; delay(100) }
        shoot("failed")
        throw AssertionError("Missing $label")
    }

    private suspend fun press(label: String) {
        var node: AccessibilityNodeInfo? = await(label)
        while (node != null && !node.isClickable) node = node.parent
        assertTrue("Can't press $label", node?.performAction(ACTION_CLICK) == true)
    }

    private fun shoot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("shots") != "true") return
        File(requireNotNull(app.getExternalFilesDir("shots")), "scroll_$name.png").outputStream().use {
            run.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 90, it)
        }
    }

    /** Pulls the messages down with a finger, towards older ones. */
    private fun pull(times: Int) = repeat(times) {
        val screen = app.resources.displayMetrics
        val down = Uptime.uptimeMillis()
        fun touch(action: Int, y: Float) = MotionEvent.obtain(down, Uptime.uptimeMillis(), action, screen.widthPixels / 2f, y, 0).let {
            it.source = InputDevice.SOURCE_TOUCHSCREEN
            run.uiAutomation.injectInputEvent(it, true)
            it.recycle()
        }
        val from = screen.heightPixels * .35f
        touch(MotionEvent.ACTION_DOWN, from)
        for (step in 1..12) { Thread.sleep(8); touch(MotionEvent.ACTION_MOVE, from + screen.heightPixels * .35f * step / 12) }
        touch(MotionEvent.ACTION_UP, from + screen.heightPixels * .35f)
    }

    @Suppress("UNCHECKED_CAST")
    private fun slot() = LinkedAccounts::class.java.getDeclaredField("slots").apply { isAccessible = true }
        .get(linkedAccounts(app)).let { (it as List<LinkSlot>).last() }

    @Test fun theNewestMessageIsAlwaysOnScreenUnlessTheReaderIsFurtherUp() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        val db = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
        val store = db.store()
        val start = SystemClock.now() - 3_600_000
        var count = 0
        suspend fun got(text: String, mine: Boolean = false, chat: String = ada, name: String = "Ada Lovelace") = store.receive(listOf(ChatEvent.Received(
            Message(chat, "m${++count}", start + count * 5_000L, text, if (mine) "You" else chat, if (mine) Delivery.Read else Delivery.Incoming),
            name, false)), SystemClock.now())
        suspend fun unread(count: Int) {
            repeat(50) { if (store.find(ada)!!.unread == count) return; delay(100) }
            assertEquals(count, store.find(ada)!!.unread)
        }
        val bob = "491510002@s.whatsapp.net"
        got("Hello from Bob", chat = bob, name = "Bob")
        repeat(120) { got("Line $it. " + "Some more words to fill the bubble. ".repeat(it % 5), mine = it % 3 == 0) }
        got("The newest so far")
        val slot = slot()
        linkedAccounts(app).restored()
        assertNull("This device has a linked account", slot.writer)
        val field = LinkSlot::class.java.getDeclaredField("writer").apply { isAccessible = true }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        run.runOnMainSync {
            field.set(slot, AccountWriter(account, store, SystemClock, server))
            scope.launch {
                combine(store.summaries(), store.contacts()) { rows, people -> AccountState(account, true, rows, contacts = ContactBook(people)) }
                    .collect { slot.inbox.value = it }
            }
        }
        var alert by mutableStateOf<String?>(null)
        val activity = run.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val jump = app.getString(R.string.chat_scroll_to_latest_message)
        try {
            run.runOnMainSync { activity.setContent { WhatsYapApp(alert = alert, consumed = { alert = null }) } }
            press("The newest so far")
            await(app.getString(R.string.chat_input_placeholder))
            await("The newest so far")
            delay(600)
            assertNull("Opened further up", seek(jump))
            shoot("open")
            unread(0)
            assertEquals("Not every message sends its receipt", 81, store.receipts().first().size)
            val key = ThreadKey(account.id, ada)
            assertEquals("Alerts for the open chat", key, VisibleConversation.key)

            got("Are you there?")
            for (frame in 1..4) { delay(60); shoot("arriving_$frame") }
            await("Are you there?")
            repeat(4) { got("Quick message $it") }
            await("Quick message 3")
            delay(600)
            assertNull(seek(jump))
            shoot("arrived")
            unread(0)
            val box = Rect().also(await(app.getString(R.string.chat_input_placeholder))::getBoundsInScreen)
            val last = Rect().also(await("Quick message 3")::getBoundsInScreen)
            assertTrue("The newest message is cut off", last.bottom <= box.top)

            pull(5)
            await(jump)
            delay(1_500)
            got("While reading further up")
            delay(800)
            assertNull("The reader was pulled away", seek("While reading further up"))
            shoot("reading")
            unread(1)
            assertNull("No alerts further up", VisibleConversation.key)
            press(jump)
            await("While reading further up")
            delay(700)
            assertNull(seek(jump))
            shoot("jumped")
            unread(0)

            pull(5)
            await(jump)
            got("From the alert")
            alert = key.alertToken()
            await("From the alert")
            delay(700)
            assertNull(seek(jump))

            // A chat that doesn't fill the screen, opened while the long one is still shown.
            alert = ThreadKey(account.id, bob).alertToken()
            await("Hello from Bob")
            delay(700)
            val before = Rect().also(await("Hello from Bob")::getBoundsInScreen)
            got("A second one from Bob", chat = bob, name = "Bob")
            for (frame in 1..4) { delay(60); shoot("short_$frame") }
            delay(700)
            shoot("short")
            val after = Rect().also(await("Hello from Bob")::getBoundsInScreen)
            val second = Rect().also(await("A second one from Bob")::getBoundsInScreen)
            assertTrue("No room was made", after.top < before.top && second.top >= after.bottom)
            assertNull(seek(jump))

            // Opened at a search result, far from the unread ones: they are read too.
            run.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            repeat(2) { got("Not seen yet $it") }
            unread(2)
            press(app.getString(R.string.ui_home_appearance_search))
            delay(600)
            val input = nodes(run.uiAutomation.rootInActiveWindow).first { it.isEditable }
            input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Line 7.")
            })
            press("Line 7. ")
            await(app.getString(R.string.chat_input_placeholder))
            await(jump)
            unread(0)
            await("Line 7. ")
            shoot("found")
        } finally {
            run.runOnMainSync {
                activity.finish()
                scope.cancel()
                slot.inbox.value = null
                field.set(slot, null)
            }
            db.close()
        }
    }
}
