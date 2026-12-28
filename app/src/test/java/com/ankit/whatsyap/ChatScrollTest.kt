package com.ankit.whatsyap

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.unit.dp
import java.time.Duration
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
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

/** A sandbox of its own and one screen test, for the reason given at AppNavTest. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], instrumentedPackages = ["com.ankit.whatsyap.scroll.sandbox"])
class ChatScrollTest {
    private var clock = 0L
    private fun message(id: String, mine: Boolean = false) = Message("1@g.us", id, ++clock, id, if (mine) "You" else "ada",
        if (mine) Delivery.Sent else Delivery.Incoming)

    private lateinit var window: View

    private fun root(view: View): RootForTest? = view as? RootForTest
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    // A phone lays the list out when it draws the frame. Nothing is drawn here, so that step is asked for.
    private fun frame() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        checkNotNull(root(window)).measureAndLayoutForTest()
    }

    @Test fun aGlideSpeedsUpSlowsDownAndNeverPassesTheEnd() {
        var left = 1000f
        var speed = 0f
        val speeds = ArrayList<Float>()
        repeat(60) {
            val (next, faster) = glideStep(left, speed, .016f)
            assertTrue(next in 0f..left)
            left = next
            speed = faster
            speeds += faster
        }
        val top = speeds.indexOf(speeds.max())
        assertEquals(speeds.take(top + 1).sorted(), speeds.take(top + 1))
        assertEquals(speeds.drop(top).sortedDescending(), speeds.drop(top))
        assertTrue("Still $left away", left < 1f)
        // The rows turned out shorter than expected: it still stops in time.
        assertTrue(glideStep(20f, 9000f, .032f).first in 0f..20f)
    }

    @Test @Config(qualifiers = "w400dp-h700dp") fun theChatStaysWithItsNewestMessage() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        var list by mutableStateOf(LazyListState())
        val heights = listOf(44, 68, 140, 44, 260, 92)
        var page by mutableStateOf(List(300) { message("m$it") }.reversed())
        var folded by mutableStateOf(emptySet<String>())
        var visit by mutableStateOf<Int?>(1)
        var target by mutableStateOf<String?>(null)
        var searching = false
        var jump by mutableStateOf<String?>(null)
        var jumps = 0
        lateinit var latest: LatestMessage
        lateinit var scope: CoroutineScope
        // The distance of a row from the bottom edge.
        fun at(id: String) = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }?.offset
        // The same as it is drawn, which must never jump.
        fun drawn(id: String) = at(id)?.minus(latest.lift.toInt())
        fun ends() = list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0
        fun settle(max: Int = 60): Int {
            frame(); frame()
            var count = 0
            while (latest.gliding) { assertTrue("Never ends", count++ < max); frame() }
            frame()
            return count
        }
        fun goTo(index: Int) {
            scope.launch { list.scrollToItem(index) }
            repeat(3) { frame() }
            assertEquals(index, list.firstVisibleItemIndex)
        }
        try {
            controller.get().setContent {
                scope = rememberCoroutineScope()
                latest = rememberLatestMessage(list, page, folded, visit, target) { searching }
                ShowHighlighted(jump, page, folded, true, list, { false }, { jumps++; jump = null }) {}
                Box(Modifier.width(400.dp).height(600.dp)) {
                    LazyColumn(Modifier.risesWith(latest), state = list, reverseLayout = true, contentPadding = PaddingValues(bottom = 12.dp), cacheWindow = ROWS_AHEAD) {
                        items(page, key = { it.id }, contentType = { it.rowKind(folded) }) {
                            if (it.id !in folded) Box(Modifier.fillMaxWidth().height(
                                if (it.id == "long") 4000.dp else if (it.id.startsWith("short")) 60.dp else if (it.id == "oldest") 583.dp
                                else heights[abs(it.id.hashCode()) % heights.size].dp))
                        }
                    }
                }
            }
            window = controller.get().window.decorView
            repeat(5) { frame() }
            assertTrue("Opens at the newest message", ends())
            assertFalse(latest.gliding)

            // To a quoted, pinned or found message, near or far, up or down: one steady move that ends exactly at it.
            fun spot() = page.take(list.firstVisibleItemIndex).sumOf { heights[abs(it.id.hashCode()) % heights.size] } + list.firstVisibleItemScrollOffset
            for ((from, to) in listOf(0 to 4, 0 to 25, 0 to 200, 200 to 170, 200 to 3, 60 to 0)) {
                goTo(from)
                val trip = scope.launch { list.glideTo { to } }
                val spots = arrayListOf(spot())
                while (trip.isActive) { frame(); spots += spot(); assertTrue("Never ends: $from to $to", spots.size < 90) }
                assertEquals("$from to $to", to to 0, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
                val moves = spots.zipWithNext { a, b -> if (to > from) b - a else a - b }
                assertTrue("Turned back: $from to $to $moves", moves.all { it >= 0 })
                // Apart from the one skip over a long middle, it never gets much faster or slower from one frame to the next.
                val pace = moves.filter { it <= 200 }
                assertTrue("Skipped twice: $moves", moves.size - pace.size <= 1)
                assertTrue("Jerked: $from to $to $moves", pace.zipWithNext().all { (a, b) -> abs(b - a) <= 45 })
            }
            goTo(0)

            // The oldest message stops 5 px short of the bottom edge, because the list ends there. So does the glide.
            val all = page
            page = page.take(8) + message("oldest")
            for (from in listOf(0, 7)) {
                goTo(from)
                val trip = scope.launch { list.glideTo { 8 } }
                repeat(90) { frame() }
                assertFalse("Never ends from $from", trip.isActive || list.isScrollInProgress)
                assertEquals(5, at("oldest"))
            }
            page = all
            goTo(0)

            // Older messages load and a new one arrives on the way to a message: it goes on, to the same message.
            page = all.take(50)
            jump = "m260"
            repeat(8) { frame() }
            val first = spot()
            frame()
            val fast = spot() - first
            page = all.take(120)
            val second = spot()
            frame(); frame()
            assertTrue("Started over: $fast then ${spot() - second}", spot() - second > fast)
            page = listOf(message("meanwhile")) + page
            repeat(60) { frame() }
            assertEquals(0, at("m260"))
            assertFalse(list.isScrollInProgress)
            // The mark stays for a moment of real time.
            fun unmarked(times: Int) { repeat(400) { if (jump != null) { Thread.sleep(10); frame() } }; assertEquals(times to null, jumps to jump) }
            unmarked(1)

            // To an older picture of an album: the row that shows the album, not the empty one above it.
            folded = setOf("m270", "m269")
            page = all
            goTo(0)
            jump = "m269"
            repeat(60) { frame() }
            assertEquals(0, at("m271"))
            unmarked(2)
            folded = emptySet()
            goTo(0)

            // A finger on the list ends the way to a message, and its mark still goes.
            jump = "m100"
            repeat(6) { frame() }
            assertTrue(list.isScrollInProgress)
            val touch = scope.launch { list.scroll(MutatePriority.UserInput) { awaitCancellation() } }
            frame()
            touch.cancel()
            unmarked(3)
            assertEquals(null, at("m100"))

            // To the message above a very long one, which alone is higher than a few screens.
            page = listOf(message("long"), message("quoted")) + all
            settle(120)
            goTo(0)
            val climb = scope.launch { list.glideTo { 1 } }
            var climbed = 0
            while (climb.isActive) { assertTrue("Never ends", climbed++ < 200); frame() }
            assertEquals(0, at("quoted"))
            page = all
            repeat(3) { frame() }
            goTo(0)

            // A message arrives at the bottom: the chat moves up to it in small steps, and it never counts as away.
            page = listOf(message("new")) + page
            val way = ArrayList<Int>()
            repeat(50) { frame(); assertTrue(latest.reached); at("m299")?.let(way::add) }
            assertTrue(ends())
            assertEquals("Starts where the chat stood", 0, way.first())
            assertEquals(way.sorted(), way)
            val steps = way.zipWithNext { a, b -> b - a }
            assertTrue("Jumped: $steps", steps.max() <= way.last() / 4)
            assertTrue("Too short: $steps", steps.count { it > 0 } >= 8)

            // More messages while it moves: it goes on without stopping or turning back.
            page = listOf(message("b1")) + page
            repeat(8) { frame() }
            assertTrue(latest.gliding)
            val before = requireNotNull(at("new"))
            page = listOf(message("b3"), message("b2")) + page
            val burst = (1..12).map { frame(); requireNotNull(at("new") ?: Int.MAX_VALUE) }
            assertEquals(burst.sorted(), burst)
            assertTrue("Stopped: $before $burst", burst.first() > before && burst.zipWithNext().take(5).all { (a, b) -> b > a })
            settle()
            assertTrue(ends())

            // Reading further up: a message from someone else moves nothing, and one of ours goes back down.
            goTo(40)
            val row = list.layoutInfo.visibleItemsInfo.first().key as String
            val place = at(row)
            page = listOf(message("away")) + page
            repeat(5) { frame() }
            assertFalse(latest.gliding || latest.reached)
            assertEquals(place, at(row))
            page = listOf(message("mine", mine = true)) + page
            settle()
            assertTrue(ends())

            // The newest one expires while reading, and the one before it is ours: nothing moves.
            page = listOf(message("expires")) + page
            settle()
            goTo(40)
            page = page.drop(1)
            repeat(5) { frame() }
            assertFalse(latest.gliding || latest.reached)

            // The button, from far up: only ever towards the newest message, and there in about half a second.
            goTo(250)
            latest.glide()
            latest.glide()
            val rows = ArrayList<Int>()
            var frames = 0
            do { frame(); rows += list.firstVisibleItemIndex; frames++ } while (latest.gliding && frames < 90)
            assertTrue("Took $frames frames", ends() && frames in 20..60)
            assertEquals(rows.sortedDescending(), rows)

            // A finger on the list stops it for good.
            goTo(30)
            latest.glide()
            repeat(6) { frame() }
            val finger = scope.launch { list.scroll(MutatePriority.UserInput) { awaitCancellation() } }
            frame()
            assertFalse(latest.gliding)
            val held = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
            repeat(5) { frame() }
            assertEquals(held, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
            finger.cancel()
            frame()

            // Opened again from an alert it goes to the newest message, but a search result keeps its own.
            target = "m1"
            visit = visit?.plus(1)
            repeat(4) { frame() }
            assertFalse(latest.gliding)
            target = null
            frame()
            visit = visit?.plus(1)
            settle()
            assertTrue(ends())

            // While searching, a new message doesn't take the found one away.
            searching = true
            page = listOf(message("found")) + page
            repeat(5) { frame() }
            assertFalse(latest.gliding)
            searching = false
            latest.glide()
            settle()

            // A second picture joins the album at the bottom: the rows above never drop, and the new row ends in its place.
            val above = page[1].id
            var last = requireNotNull(drawn(above))
            folded = setOf("found")
            // The page has a limit, so the oldest message leaves as the new one comes.
            page = listOf(message("album")) + page.dropLast(1)
            repeat(50) {
                frame()
                assertEquals("The album left a hole", 0, at("album"))
                val now = drawn(above) ?: return@repeat
                assertTrue("Fell or jumped from $last to $now", abs(now - last) <= 40)
                last = now
            }
            assertTrue(ends() && latest.lift == 0f)
            // Older messages load later: nothing of that arrival is left to move the chat.
            goTo(20)
            page = page + message("older").copy(time = 0)
            repeat(3) { frame(); assertEquals(0f, latest.lift) }
            latest.glide()
            settle()

            // A message longer than several screens.
            page = listOf(message("long")) + page
            settle(120)
            assertTrue(ends())

            // Messages arrive under a resting finger: nothing moves until it is gone, then the chat catches up.
            page = listOf(message("calm")) + page
            settle()
            fun hold(pull: Float = 0f) = scope.launch {
                list.scroll(MutatePriority.UserInput) { scrollBy(pull); awaitCancellation() }
            }.also { frame() }
            var hand = hold()
            for (id in listOf("h1", "h2", "h3", "h4")) { page = listOf(message(id)) + page; repeat(2) { frame() } }
            assertEquals(0, at("calm"))
            assertTrue("An alert would sound", latest.reached)
            hand.cancel()
            repeat(3) { frame() }
            settle()
            assertTrue(ends())
            assertFalse(latest.offersJump)

            // A tap that stops a short glide only delays it.
            page = listOf(message("tap")) + page
            repeat(6) { frame() }
            hand = hold()
            assertFalse(latest.gliding)
            hand.cancel()
            repeat(3) { frame() }
            settle()
            assertTrue(ends())

            // A finger that moves up is not fought. The button offers the message instead, and goes away once it is shown.
            hand = hold(30f)
            page = listOf(message("up")) + page
            repeat(3) { frame() }
            hand.cancel()
            repeat(5) { frame() }
            assertFalse(latest.gliding || ends())
            assertTrue(latest.offersJump)
            latest.glide()
            settle()
            assertTrue(ends() && !latest.offersJump)

            // The finger goes far up and a little back before it lets go: that reader is left alone, and alerts sound again.
            val pulls = Channel<Float>(Channel.UNLIMITED)
            hand = scope.launch { list.scroll(MutatePriority.UserInput) { for (pull in pulls) scrollBy(pull) } }
            pulls.trySend(30f)
            repeat(2) { frame() }
            page = listOf(message("far")) + page
            repeat(2) { frame() }
            assertTrue(latest.reached)
            pulls.trySend(900f)
            pulls.trySend(-20f)
            repeat(2) { frame() }
            assertFalse(latest.reached)
            hand.cancel()
            repeat(5) { frame() }
            assertFalse(latest.gliding || ends())
            assertTrue(latest.offersJump)
            latest.glide()
            settle()

            // Resting a third of the screen up still counts as being at the bottom, also past several short messages.
            page = List(16) { message("short$it") }.reversed() + page
            settle()
            scope.launch { list.scrollBy(200f) }
            repeat(3) { frame() }
            assertFalse(ends() || latest.offersJump)
            page = listOf(message("near")) + page
            settle()
            assertTrue(ends())

            // A picture joins the album under a resting finger: it shows up in place, and the rows above don't drop.
            hand = hold()
            val over = page[1].id
            val stood = requireNotNull(drawn(over))
            folded = folded + "near"
            page = listOf(message("joined")) + page
            frame()
            assertEquals(0, at("joined"))
            assertTrue("Jumped from $stood to ${drawn(over)}", abs(requireNotNull(drawn(over)) - stood) <= 20)
            hand.cancel()
            repeat(3) { frame() }
            settle()
            assertTrue(ends())

            // Two messages of the same moment, and the later one goes: that is no arrival.
            val moment = ++clock
            page = listOf(message("twin").copy(time = moment), message("twin mine", mine = true).copy(time = moment)) + page
            settle()
            goTo(40)
            page = page.drop(1)
            repeat(5) { frame() }
            assertFalse(latest.gliding || latest.reached)

            // Another chat is being opened: this one stays where it is while it leaves.
            val opened = visit
            val stays = list.layoutInfo.visibleItemsInfo.first().let { it.key to it.offset }
            visit = null
            repeat(5) { frame() }
            assertFalse(latest.gliding)
            assertEquals(stays, list.layoutInfo.visibleItemsInfo.first().let { it.key to it.offset })

            // Android closed the app while the reader was further up. Opened from an alert, it waits for the messages.
            val stored = page
            page = emptyList()
            list = LazyListState(40)
            repeat(2) { frame() }
            visit = opened?.plus(1)
            repeat(5) { frame() }
            page = stored
            repeat(3) { frame() }
            settle()
            assertTrue(ends())

            // A chat that doesn't fill the screen moves up just as smoothly.
            page = listOf(message("s2"), message("s1"))
            repeat(5) { frame() }
            var height = requireNotNull(drawn("s2"))
            assertEquals(0, height)
            page = listOf(message("s3")) + page
            val rise = (1..50).map { frame(); requireNotNull(drawn("s2")) - height.also { height = requireNotNull(drawn("s2")) } }
            assertTrue("Jumped: $rise", rise.all { it >= 0 } && rise.max() <= height / 4 && rise.count { it > 0 } >= 8)
            assertEquals(at("s2"), height)
            assertTrue(height > 0 && !latest.offersJump)

            // While searching such a chat, the new message is on screen anyway, so there is nothing to jump to.
            searching = true
            // The others still make room for it without a jump.
            fun arrives(id: String) {
                val newest = page.first().id
                val stood = requireNotNull(drawn(newest))
                page = listOf(message(id)) + page
                frame()
                assertEquals(0, at(id))
                assertTrue("Jumped from $stood to ${drawn(newest)}", abs(requireNotNull(drawn(newest)) - stood) <= at(newest)!! / 4)
                repeat(50) { frame() }
                assertEquals(at(newest), drawn(newest))
            }
            arrives("s4")
            assertFalse(latest.offersJump)
            searching = false
            hand = hold()
            arrives("s5")
            hand.cancel()
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
