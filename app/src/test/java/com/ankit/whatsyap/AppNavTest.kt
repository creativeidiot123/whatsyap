package com.ankit.whatsyap

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/**
 * The made-up package gives this class a sandbox of its own. Compose keeps one frame dispatcher per process, and it
 * stays stuck when Robolectric drops a waiting frame between tests, so another screen test would never draw.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], instrumentedPackages = ["com.ankit.whatsyap.own.sandbox"])
class AppNavTest {
    private val one = ThreadKey("a", "1@s.whatsapp.net")
    private val two = ThreadKey("b", "2@g.us")

    private fun account(key: ThreadKey, parent: Boolean = false) = AccountState(Account(key.accountId, key.accountId), true,
        listOf(ChatSummary(Chat(key.chatId, key.chatId, isCommunityParent = parent), null, null, null)))

    @Test fun openingAChatReplacesTheOneThatWasOpenAndLeavesSettings() {
        val nav = AppNav()
        nav.openChat(one)
        nav.open(Screen.Settings)
        nav.openChat(two)
        assertEquals(listOf(Screen.Home, Screen.Chat(two)), nav.stack)
        assertEquals(two, nav.chat)
    }

    @Test fun doubleTapsNeitherStackAPageTwiceNorLeaveTwo() {
        val nav = AppNav()
        repeat(2) { nav.open(Screen.Settings) }
        nav.open(Screen.AccountPage("a"))
        assertEquals(listOf(Screen.Home, Screen.Settings, Screen.AccountPage("a")), nav.stack)
        repeat(2) { nav.leave(Screen.AccountPage("a")) }
        assertEquals(listOf(Screen.Home, Screen.Settings), nav.stack)
        nav.leave(Screen.Settings)
        nav.leave(Screen.Home)
        assertEquals(listOf(Screen.Home), nav.stack)
    }

    @Test fun pagesOfARemovedAccountAreForgotten() {
        val nav = AppNav()
        nav.openChat(one)
        nav.open(Screen.Settings)
        nav.open(Screen.AccountPage("a"))
        nav.keep(setOf("b"))
        assertEquals(listOf(Screen.Home, Screen.Settings), nav.stack)
    }

    @Test fun theStackSurvivesProcessDeath() {
        val nav = AppNav()
        nav.openChat(one)
        nav.open(Screen.Settings)
        nav.open(Screen.AccountPage("b"))
        val saved = with(AppNav.Saver) { SaverScope { true }.save(nav) }
        assertEquals(nav.stack, AppNav.Saver.restore(checkNotNull(saved))?.stack)
    }

    @Test fun aChatRemembersTheListItWasOpenedFrom() {
        fun restored(nav: AppNav) = AppNav.Saver.restore(checkNotNull(with(AppNav.Saver) { SaverScope { true }.save(nav) }))!!
        val nav = AppNav()
        nav.openChat(one, PinPlace.Communities)
        assertEquals(PinPlace.Communities, restored(nav).place)
        assertEquals(nav.stack, restored(nav).stack)
        // Another way in, such as a notification, is not the community any more.
        nav.openChat(one)
        assertEquals(PinPlace.Chats, nav.place)
        assertEquals(PinPlace.Chats, restored(nav).place)
    }

    @Test fun aPageWithNothingToShowWaits() {
        val stack = listOf(Screen.Home, Screen.Chat(one), Screen.AccountPage("b"))
        assertEquals(stack, stack.ready(listOf(account(one), account(two))))
        assertEquals(listOf(Screen.Home), stack.ready(listOf(account(one, parent = true))))
        assertEquals(listOf(Screen.Home), stack.ready(emptyList()))
    }

    @Test fun bubblesFollowTheirPane() {
        assertEquals(280.dp, bubbleMax(280.dp))
        assertEquals(340.dp, bubbleMax(400.dp))
        assertEquals(480f, bubbleMax(800.dp).value, .01f)
        assertEquals(520.dp, bubbleMax(1400.dp))
    }

    private fun root(view: View): RootForTest? = view as? RootForTest
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun SemanticsNode.all(): List<SemanticsNode> = listOf(this) + children.flatMap { it.all() }

    private fun frames(count: Int) = repeat(count) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }

    private fun ComponentActivity.texts(): Map<String, SemanticsNode> {
        frames(100) // Long enough for every page transition.
        return textsNow()
    }

    private fun ComponentActivity.textsNow(): Map<String, SemanticsNode> {
        return checkNotNull(root(window.decorView)).semanticsOwner.rootSemanticsNode.all()
            .mapNotNull { node -> node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text?.let { it to node } }.toMap()
    }

    private fun ComponentActivity.tap(x: Float, y: Float) {
        val at = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(at, SystemClock.uptimeMillis(), action, x, y, 0)
            window.decorView.dispatchTouchEvent(event)
            event.recycle()
            frames(1)
        }
    }

    /** One test and one activity for every step, because a second one in this class would never draw. */
    @OptIn(ExperimentalMaterial3Api::class)
    @Test @Config(qualifiers = "w900dp-h700dp") fun pagesAndHeadersOnScreen() {
        // Otherwise every frame starts the next one at once, and a whole animation passes in a single step.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val density = activity.resources.displayMetrics.density
        val nav = AppNav()
        var word by mutableStateOf("old")
        var width by mutableStateOf(400.dp)
        var swap by mutableStateOf<Boolean?>(null)
        var taps = 0
        val header = TopAppBarState(-44f, 0f, 0f)
        try {
            activity.setContent {
                // Read here, so a page only follows it when its entry asks for the latest content.
                val now = word
                val replaced = swap
                if (replaced == null) WhatsYapTheme { Box(Modifier.width(width)) {
                    AppPages(nav.stack, width, nav::leave, choose = { Text("choose") }, load = {}) { screen, _ ->
                        Text(when (screen) {
                            Screen.Home -> "home $now"
                            is Screen.Chat -> "chat ${screen.key.chatId} $now"
                            Screen.Settings -> "settings"
                            is Screen.AccountPage -> "account"
                        }, if (screen == Screen.Settings) Modifier.fillMaxSize().clickable { taps++ } else Modifier)
                    }
                } } else Column {
                    InPlace(replaced, Alignment.TopStart, other = { Box(Modifier.fillMaxWidth().height(20.dp)) }) { Box(Modifier.fillMaxWidth().height(90.dp)) }
                    Text("below")
                    Box(Modifier.inPlaceOf(header)) { Box(Modifier.fillMaxWidth().height(56.dp)) }
                    Text("rows")
                }
            }
            // A phone: one page at a time, always with the latest content, and Back returns.
            assertEquals(setOf("home old"), activity.texts().keys)
            nav.openChat(one)
            assertEquals(setOf("chat ${one.chatId} old"), activity.texts().keys)
            word = "new"
            assertEquals(setOf("chat ${one.chatId} new"), activity.texts().keys)
            activity.onBackPressedDispatcher.onBackPressed()
            assertEquals(setOf("home new"), activity.texts().keys)
            assertEquals(listOf(Screen.Home), nav.stack)

            // A wide window: the inbox stays beside the chat, and Back closes only the chat.
            width = 900.dp
            assertEquals(setOf("home new", "choose"), activity.texts().keys)
            nav.openChat(one)
            val both = activity.texts()
            assertEquals(setOf("home new", "chat ${one.chatId} new"), both.keys)
            assertEquals(378f, both.getValue("chat ${one.chatId} new").positionInRoot.x / density, 1f)
            nav.openChat(two)
            assertEquals(setOf("home new", "chat ${two.chatId} new"), activity.texts().keys)
            activity.onBackPressedDispatcher.onBackPressed()
            assertEquals(setOf("home new", "choose"), activity.texts().keys)
            nav.open(Screen.Settings)
            assertEquals(setOf("settings"), activity.texts().keys)
            assertFalse(activity.isFinishing)

            // Settings lies on top until its slide ends, and takes no taps by then.
            activity.tap(100 * density, 300 * density)
            assertEquals(1, taps)
            nav.leave(Screen.Settings)
            frames(4)
            assertTrue("settings" in activity.textsNow())
            activity.tap(800 * density, 300 * density)
            assertEquals(1, taps)
            assertEquals(setOf("home new", "choose"), activity.texts().keys)

            // Headers: what is below stays where it was when one replaces another.
            swap = false
            val before = activity.texts()
            val at = before.getValue("below").positionInRoot.y
            fun title(texts: Map<String, SemanticsNode>) = texts.getValue("rows").positionInRoot.y - at - texts.getValue("below").size.height
            assertEquals(90 * density, at, 1f)
            assertEquals(68 * density + 44, title(before), 1f)
            swap = true
            header.heightOffset = -44f
            val after = activity.texts()
            assertEquals(at, after.getValue("below").positionInRoot.y, 0f)
            assertEquals(68 * density, title(after), 1f)

            // A finger on the list stops the first scroll. The messages must show all the same.
            val list = LazyListState()
            var loaded by mutableStateOf<Int?>(null)
            var pinned by mutableStateOf(false)
            lateinit var space: PaddingValues
            activity.setContent {
                val placed = rememberPlaced(loaded) { list.scrollToItem(it) }
                space = rememberMessageSpace(pinned, reacting = false, placed)
                LaunchedEffect(Unit) { list.scroll(MutatePriority.UserInput) { awaitCancellation() } }
                Text(if (placed) "shown" else "waiting")
                LazyColumn(state = list) { items(99) { Text("row") } }
            }
            assertTrue("waiting" in activity.texts())
            // Before that scroll the pinned bar's space is there at once, because the scroll measures it.
            pinned = true
            frames(2)
            assertEquals(PINNED_BAR_SPACE, space.calculateTopPadding())
            loaded = 50
            assertTrue("shown" in activity.texts())
            // Later it glides.
            pinned = false
            val steps = (1..60).map { frames(1); space.calculateTopPadding().value }
            assertTrue("$steps", steps.any { it > 20f && it < 70f })
            assertEquals(18f, steps.last(), .1f)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
