package com.ankit.whatsyap

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.*
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Makes, changes, moves, hides and deletes filters in the real chat list, over two made-up accounts. */
class FilterFlowTest {
    private val run = InstrumentationRegistry.getInstrumentation()
    private val app = run.targetContext.applicationContext as WebApp
    private val arguments = InstrumentationRegistry.getArguments()
    private val home = Account("web-0-" + "a".repeat(64), "Home")
    private val work = Account("web-1-" + "b".repeat(64), "Work")
    private fun words(id: Int, vararg values: Any) = app.getString(id, *values)

    private fun state(account: Account, vararg chats: Chat) =
        AccountState(account, true, chats.map { ChatSummary(it.copy(updated = SystemClock.now()), null, null, null) })
    private val accounts = listOf(
        state(home, Chat("1@s.whatsapp.net", "Ada", unread = 2), Chat("2@s.whatsapp.net", "Grace"), Chat("3@g.us", "Walks", groupChat = true)),
        state(work, Chat("4@g.us", "Launch", groupChat = true, unread = 1), Chat("5@g.us", "Lunch", groupChat = true)),
    )

    private fun nodes(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        if (node.isVisibleToUser) yield(node)
        for (i in 0 until node.childCount) node.getChild(i)?.let { yieldAll(nodes(it)) }
    }
    private fun seek(label: String, fits: (AccessibilityNodeInfo) -> Boolean = { true }) = run.uiAutomation.rootInActiveWindow?.let { root ->
        nodes(root).firstOrNull { (it.text?.toString() == label || it.contentDescription?.toString() == label) && fits(it) }
    }
    private fun <T : Any> wait(what: String, read: () -> T?): T {
        repeat(80) { read()?.let { return it }; Thread.sleep(100) }
        shoot("failed")
        throw AssertionError("Missing $what")
    }
    private fun await(label: String, fits: (AccessibilityNodeInfo) -> Boolean = { true }) = wait(label) { seek(label, fits) }
    private fun gone(label: String) = wait("the end of $label") { true.takeIf { seek(label) == null } }
    private fun press(label: String, action: Int = ACTION_CLICK, fits: (AccessibilityNodeInfo) -> Boolean = { true }) = wait("a way to press $label") {
        var node = seek(label, fits)
        while (node != null && node.actionList.none { it.id == action }) node = node.parent
        true.takeIf { node?.performAction(action) == true }
    }
    private fun box(label: String) = Rect().also(await(label)::getBoundsInScreen)
    private fun shoot(name: String) {
        if (arguments.getString("shots") != "true") return
        Thread.sleep(700)
        val dark = if (arguments.getString("dark") == "true") "_dark" else ""
        File(requireNotNull(app.getExternalFilesDir("shots")), "filter_$name$dark.png").outputStream().use {
            run.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 90, it)
        }
    }

    private val selected = mutableStateOf<String?>(null)

    @Composable private fun Screen() {
        val saved by app.filters.state.collectAsState()
        val actions = remember { InboxActions({}, { _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _ -> }, {}, {}, {}, { _, _, _ -> }, {}, {}) }
        val dark = arguments.getString("dark") == "true"
        WhatsYapTheme(themeMode = if (dark) WhatsYapThemeMode.AMOLED else WhatsYapThemeMode.LIGHT, hapticsEnabled = false) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
                Box(Modifier.safeDrawingPadding()) {
                    Inbox(accounts, selected.value, { selected.value = it }, {}, actions, null, {}, {}, AppPrefs(), {}, saved,
                        { edit -> app.filters.change(accounts.map { it.account.id }, edit) }, {}, { _, _ -> null })
                }
            }
        }
    }

    /** Opens the chat list with only these places, and puts back what was there before. */
    private fun withFilters(places: List<ChatFilter>, use: (MainActivity) -> Unit) {
        assumeTrue(arguments.getString("homeUi") == "true")
        val before = app.filters.state.value
        val activity = run.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            run.runOnMainSync {
                app.filters.change(accounts.map { it.account.id }) { places }
                activity.setContent { Screen() }
            }
            await("Ada")
            use(activity)
        } finally {
            run.runOnMainSync {
                app.filters.change(accounts.map { it.account.id }) { before }
                activity.finish()
            }
        }
    }

    private fun touch(action: String, x: Int, y: Int) {
        run.uiAutomation.executeShellCommand("input motionevent $action $x $y").use { java.io.FileInputStream(it.fileDescriptor).readBytes() }
    }

    @Test fun aRowHeldAtTheEdgeScrollsALongList() = withFilters(List(16) { ChatFilter("own/$it", "Filter $it") }) { activity ->
        press(words(R.string.edit_filters))
        await(words(R.string.filter_list_note))
        repeat(6) {
            if (seek("Filter 15") != null) return@repeat
            val list = nodes(requireNotNull(run.uiAutomation.rootInActiveWindow)).first { node ->
                node.isScrollable && nodes(node).any { it.text?.startsWith("Filter ") == true }
            }
            list.performAction(ACTION_SCROLL_FORWARD)
            Thread.sleep(800)
        }
        val row = box("Filter 15")
        val note = box(words(R.string.filter_list_note))
        val x = if (activity.resources.configuration.layoutDirection == 1) activity.window.decorView.width - 80 else 80
        touch("DOWN", x, row.centerY())
        touch("MOVE", x, row.centerY() - 60)
        touch("MOVE", x, (row.centerY() + note.bottom) / 2)
        touch("MOVE", x, note.bottom + 10)
        Thread.sleep(6_000)
        shoot("edge")
        touch("UP", x, note.bottom + 10)
        wait("Filter 15 in front") { true.takeIf { app.filters.state.value.first().id == "own/15" } }
        assertEquals(List(15) { "own/$it" }, app.filters.state.value.drop(1).filter { it.own }.map { it.id })
    }

    @Test fun aFilterIsMadeUsedMovedHiddenAndDeleted() = withFilters(listOf(ChatFilter.Groups, ChatFilter.People, ChatFilter.Archived)) { activity ->
        shoot("row")
        press(words(R.string.edit_filters))
        await(words(R.string.filter_list_note))
        shoot("list")

        press(words(R.string.filter_new))
        await(words(R.string.filter_need_name))
        assertNotNull(seek(words(R.string.account_save)) { !it.isEnabled || it.parent?.isEnabled == false })
        shoot("new")
        wait("the name field") {
            run.uiAutomation.rootInActiveWindow?.let { root -> nodes(root).firstOrNull { it.isEditable } }
        }.performAction(ACTION_SET_TEXT, Bundle().apply { putCharSequence(ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Close ones") })
        press(words(R.string.filter_kind_picked))
        await(words(R.string.filter_need_chat))
        press(words(R.string.nav_chats))
        press("Ada")
        press("Launch")
        shoot("pick")
        press(words(R.string.edit_done))
        await(app.resources.getQuantityString(R.plurals.filter_matches, 2, 2))
        shoot("ready")
        // Back from the chats must have kept the name.
        press(words(R.string.account_save))
        await(words(R.string.filter_list_note))
        gone(words(R.string.filter_show))
        await("Close ones")
        shoot("saved")
        assertEquals("Close ones", app.filters.state.value.first().name)

        // The first row is dragged below the second one.
        val first = box("Close ones")
        val second = box(words(R.string.home_filter_groups))
        val x = if (activity.resources.configuration.layoutDirection == 1) activity.window.decorView.width - 80 else 80
        run.uiAutomation.executeShellCommand("input swipe $x ${first.centerY()} $x ${second.centerY() + 30} 900").close()
        wait("the new order") { true.takeIf { app.filters.state.value.map { it.id }.indexOf(ChatFilter.GROUPS) == 0 } }
        shoot("moved")
        run.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        gone(words(R.string.filter_list_note))

        press("Close ones")
        gone("Grace")
        await("Ada")
        await("Launch")
        shoot("used")
        // Choosing an account the filter can't show turns the filter off.
        run.runOnMainSync { app.filters.change(accounts.map { it.account.id }) { row ->
            row.map { if (it.own) it.copy(always = it.always.filterTo(HashSet()) { key -> key.accountId == home.id }) else it } } }
        gone("Launch")
        run.runOnMainSync { selected.value = work.id }
        await("Lunch")
        run.runOnMainSync { selected.value = null }
        await("Grace")

        // An account can be hidden from its own menu.
        repeat(4) { if (seek("Home") == null) { press("Close ones", ACTION_SCROLL_FORWARD); Thread.sleep(600) } }
        press("Home", ACTION_LONG_CLICK)
        shoot("account_menu")
        press(words(R.string.filter_hide))
        gone("Home")
        await("Work")

        press(words(R.string.edit_filters))
        await(words(R.string.filter_list_note))
        press("Close ones") { it.text != null }
        await(words(R.string.filter_edit))
        // Back asks before it drops a change, and leaves the filter, not the whole sheet.
        press(words(R.string.filter_kind_all))
        run.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        press(words(R.string.edit_discard))
        await(words(R.string.filter_list_note))
        assertEquals(FilterKind.Picked, app.filters.state.value.single { it.own }.kind)
        press("Close ones") { it.text != null }
        await(words(R.string.filter_edit))
        run.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        await(words(R.string.filter_list_note))
        press("Close ones") { it.text != null }
        press(words(R.string.filter_delete))
        await(words(R.string.filter_delete_ask))
        shoot("delete")
        press(words(R.string.status_delete))
        await(words(R.string.filter_list_note))
        gone("Close ones")
        assertTrue(app.filters.state.value.none { it.own })
    }
}
