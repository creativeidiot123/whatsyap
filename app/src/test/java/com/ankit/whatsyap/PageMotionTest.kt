package com.ankit.whatsyap

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** The made-up package gives this class a sandbox of its own, for the reason [AppNavTest] gives. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], instrumentedPackages = ["com.ankit.whatsyap.motion.sandbox"])
class PageMotionTest {
    private val one = ThreadKey("a", "1@s.whatsapp.net")
    private val two = ThreadKey("b", "2@g.us")

    @Test fun theFirstMessagesOnlyServeTheChatTheyWereReadFor() = runBlocking {
        val page = FirstPage { key, limit -> flowOf(listOf(Message(key.chatId, "$limit", 1L, "", "", Delivery.Sent))) }
        page.load(one, 50)
        assertEquals(one.chatId, page.of(one, 50)?.single()?.chatId)
        assertNull(page.of(two, 50))
        assertNull(page.of(one, 80))
        page.drop()
        assertNull(page.of(one, 50))
    }

    private fun root(view: View): RootForTest? = view as? RootForTest
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun SemanticsNode.all(): List<SemanticsNode> = listOf(this) + children.flatMap { it.all() }

    private fun frames(count: Int) = repeat(count) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }

    /** Where every text starts, in dp from the left. */
    private fun ComponentActivity.after(count: Int): Map<String, Float> {
        frames(count)
        val root = checkNotNull(root(window.decorView))
        root.measureAndLayoutForTest() // Nothing is drawn here, and only drawing would place a moving page.
        return root.semanticsOwner.rootSemanticsNode.all().mapNotNull { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text
                ?.let { it to node.layoutInfo.coordinates.localToRoot(androidx.compose.ui.geometry.Offset.Zero).x / resources.displayMetrics.density }
        }.toMap()
    }

    private fun ComponentActivity.swipe(progress: Float, edge: Int = BackEventCompat.EDGE_LEFT) {
        onBackPressedDispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, edge))
        frames(2)
        onBackPressedDispatcher.dispatchOnBackProgressed(BackEventCompat(0f, 0f, progress, edge))
    }

    /** One test and one activity for every step, because a second one in this class would never draw. */
    @Test @Config(qualifiers = "w400dp-h700dp") fun pagesAndTabsMoveLikeMaterialPages() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val back = activity.onBackPressedDispatcher
        val nav = AppNav()
        var read = CompletableDeferred<Unit>()
        val asked = mutableListOf<ThreadKey>()
        try {
            activity.setContent { WhatsYapTheme { Box(Modifier.width(400.dp)) {
                AppPages(nav.stack, 400.dp, nav::leave, choose = {}, load = { asked += it; read.await() }) { screen, _ ->
                    Text(when (screen) { Screen.Home -> "home"; is Screen.Chat -> "chat ${screen.key.accountId}"; else -> "other" })
                }
            } } }
            assertEquals(mapOf("home" to 0f), activity.after(10))

            // A chat doesn't move before its messages are there.
            nav.openChat(one)
            assertEquals(mapOf("home" to 0f), activity.after(6))
            assertEquals(listOf(one), asked)
            read.complete(Unit)
            // Forward is a short slide of both pages to the left, not a page across the whole screen.
            val moving = activity.after(6)
            assertTrue("$moving", moving.getValue("chat a") in 1f..30f)
            assertEquals("$moving", moving.getValue("chat a") - 30, moving.getValue("home"), 1f)
            // The old page takes no taps from the new one for long.
            assertEquals(mapOf("chat a" to 0f), activity.after(24))

            // A swipe shrinks the page to 90% and brings the other one back from 110%, the same from either side.
            for (edge in listOf(BackEventCompat.EDGE_LEFT, BackEventCompat.EDGE_RIGHT)) {
                activity.swipe(.5f, edge)
                val half = activity.after(3)
                assertEquals(20 * swipeEasing.transform(.5f), half.getValue("chat a"), .5f)
                assertEquals(-20 * (1 - swipeEasing.transform(.5f)), half.getValue("home"), .5f)
                back.dispatchOnBackCancelled()
                assertEquals(mapOf("chat a" to 0f), activity.after(30))
                assertEquals(one, nav.chat)
            }
            activity.swipe(.5f)
            activity.after(3)
            back.onBackPressed()
            // It goes on from where the finger left it, instead of vanishing.
            assertTrue(activity.after(2).getValue("chat a") >= 20 * swipeEasing.transform(.5f) - .5f)
            assertEquals(mapOf("home" to 0f), activity.after(30))
            assertNull(nav.chat)

            // A database that doesn't answer only holds the chat back for a moment.
            read = CompletableDeferred()
            nav.openChat(two)
            assertTrue("chat b" !in activity.after(6))
            Thread.sleep(300) // The wait is counted in real time, which the frames here don't move on.
            assertEquals(mapOf("chat b" to 0f), activity.after(60))
            // And another chat takes its place without the inbox in between.
            nav.openChat(one)
            assertEquals(mapOf("chat b" to 0f), activity.after(6))
            Thread.sleep(300)
            assertEquals(mapOf("chat a" to 0f), activity.after(60))
            // Back takes the chat that is on its way, not the one it replaces.
            nav.openChat(two)
            activity.after(3)
            back.onBackPressed()
            assertEquals(listOf(Screen.Home), nav.stack)
            assertEquals(mapOf("home" to 0f), activity.after(60))
            nav.openChat(two)
            activity.after(3)
            back.onBackPressed()
            assertEquals(mapOf("home" to 0f), activity.after(60))
            assertFalse(activity.isFinishing)

            // Pages over the whole app, such as a channel, follow a swipe too.
            var over by mutableStateOf<Pair<String, Int>?>(null)
            var below = 0
            activity.setContent { WhatsYapTheme { Box(Modifier.width(400.dp)) {
                BackHandler { below++ }
                PageOver(over, { it.first }, close = { over = null }) { Text("over ${it.first} ${it.second}") }
            } } }
            activity.after(5)
            over = "a" to 1
            assertTrue(activity.after(6).getValue("over a 1") in 1f..30f)
            assertEquals(mapOf("over a 1" to 0f), activity.after(40))
            over = "a" to 2 // Something new on the same page doesn't move it.
            assertEquals(mapOf("over a 2" to 0f), activity.after(3))
            activity.swipe(.5f)
            assertEquals(20 * swipeEasing.transform(.5f), activity.after(3).getValue("over a 2"), .5f)
            back.dispatchOnBackCancelled()
            assertEquals(mapOf("over a 2" to 0f), activity.after(40))
            activity.swipe(.5f)
            activity.after(3)
            back.onBackPressed()
            assertTrue(activity.after(2).getValue("over a 2") >= 20 * swipeEasing.transform(.5f) - .5f)
            assertNull(over)
            assertEquals(0, below)
            back.onBackPressed() // The page that is leaving doesn't take the next Back.
            assertEquals(1, below)
            assertEquals(emptyMap<String, Float>(), activity.after(40))
            // One that opens while the last one leaves shows its own content, and a button closes it as well.
            over = "a" to 3
            activity.after(40)
            over = null
            activity.after(3)
            over = "b" to 1
            assertEquals(mapOf("over b 1" to 0f), activity.after(60))
            back.onBackPressed()
            assertEquals(emptyMap<String, Float>(), activity.after(60))

            // Tabs
            lateinit var pager: PagerState
            lateinit var tabs: TabSwitch
            var scrolled by mutableIntStateOf(-1)
            var held by mutableStateOf(false)
            var onTop by mutableStateOf(true)
            activity.setContent { WhatsYapTheme { Box(Modifier.width(400.dp)) {
                pager = rememberPagerState(3) { 4 }
                LaunchedEffect(scrolled) { if (scrolled >= 0) pager.animateScrollToPage(scrolled) }
                LaunchedEffect(held) { if (held) pager.scroll(MutatePriority.UserInput) { awaitCancellation() } }
                tabs = rememberTabSwitch(pager, onTop)
                HorizontalPager(pager, with(tabs) { Modifier.switched() }, beyondViewportPageCount = 1) { page ->
                    Text("tab $page", Modifier.fillMaxWidth())
                }
            } } }
            fun tab(wanted: Int) {
                activity.after(30)
                assertEquals(wanted, pager.currentPage)
                assertEquals(wanted, tabs.tab)
                assertFalse(tabs.moving)
                assertEquals(0f, activity.after(1).getValue("tab $wanted"), .5f)
            }
            tab(3)
            // The chats take the tab's place during the swipe, and give it back when the swipe is taken back.
            activity.swipe(.2f)
            assertEquals(20 * swipeEasing.transform(.2f), activity.after(3).getValue("tab 3"), .5f)
            assertEquals(3, pager.currentPage)
            back.dispatchOnBackProgressed(BackEventCompat(0f, 0f, .5f, BackEventCompat.EDGE_LEFT))
            assertEquals(-20 * (1 - swipeEasing.transform(.5f)), activity.after(3).getValue("tab 0"), .5f)
            assertEquals(0, pager.currentPage)
            assertEquals(3, tabs.tab) // The bar below only follows once the swipe is let go.
            back.dispatchOnBackCancelled()
            tab(3)
            // The same when a page opens on top during the swipe.
            activity.swipe(.5f)
            activity.after(3)
            onTop = false
            activity.after(3)
            back.dispatchOnBackCancelled()
            tab(3)
            onTop = true
            activity.after(2)
            // Let go, the user is on the chats at once, so the next Back is no longer for the tabs.
            activity.swipe(.2f)
            activity.after(3)
            back.onBackPressed()
            activity.after(1)
            assertEquals(0, tabs.tab)
            assertFalse(back.hasEnabledCallbacks())
            tab(0)
            // A tap jumps to a far tab without the ones in between, and the last tap wins.
            tabs.open(3)
            val seen = (1..12).map { activity.after(1); pager.currentPage }
            assertEquals("$seen", listOf(0, 3), seen.distinct())
            tabs.open(1)
            activity.after(3)
            tabs.open(2)
            assertEquals(2, tabs.tab)
            tab(2)
            tabs.open(0)
            activity.after(3)
            tabs.open(2) // Back to the tab that is still fading out.
            tab(2)
            // It also wins over a finger that has the pager on its way somewhere else.
            scrolled = 3
            activity.after(4)
            assertTrue(pager.isScrollInProgress)
            tabs.open(1)
            tab(1)
            // Even when the finger is still down and holds on to the pager.
            held = true
            activity.after(2)
            assertTrue(pager.isScrollInProgress)
            tabs.open(2)
            tab(2)
            // A button has no swipe to follow.
            back.onBackPressed()
            tab(0)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
