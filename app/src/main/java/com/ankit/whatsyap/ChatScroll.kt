package com.ankit.whatsyap

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyLayoutScrollScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Keeps an open chat at its newest message. The list is bottom-up, and Compose holds on to the row that is on screen,
 * so a new message starts just below the edge and the whole chat glides up to it.
 */
@Stable
internal class LatestMessage(val list: LazyListState, private val scope: CoroutineScope) {
    private class Mark(val key: Any, val offset: Int)

    private var newest by mutableStateOf<String?>(null)
    private var newestTime = 0L
    private var mark: Mark? = null

    /** How many messages came in at the bottom while a finger was on the list. They are shown when it is gone. */
    private var waiting by mutableIntStateOf(0)
    private var missed by mutableStateOf(false)
    var gliding by mutableStateOf(false)
        private set

    /** How far below its place the chat is drawn, for rows that a new message moved without a scroll. */
    var lift by mutableFloatStateOf(0f)
        private set

    private val away: Boolean get() {
        val rows = list.layoutInfo.visibleItemsInfo
        return isFarFromNewestMessages(list.firstVisibleItemIndex - waiting, list.firstVisibleItemScrollOffset,
            list.layoutInfo.viewportSize.height, if (rows.isEmpty()) 0 else rows.sumOf { it.size } / rows.size)
    }

    /** New messages are shown by themselves, so they need no alert. */
    val reached: Boolean get() = gliding || !away

    /** The reader is further up, or a message came in that they were not taken to. */
    val offersJump: Boolean get() = !gliding && (away || (missed && waiting == 0 && !list.isScrollInProgress))

    /**
     * Follows a message that came in while the reader was at the bottom. One we sent is always shown.
     * Called before the list is laid out with the message, so the list still shows where the reader was.
     */
    fun arrived(history: List<Message>, folded: Set<Any>, searching: Boolean) {
        val message = history.firstOrNull() ?: return
        val before = newest
        if (message.id == before) return
        var under = history.indexOfFirst { it.id == before }
        // When the newest one was only removed, the reader stays where they are.
        val removed = under < 0 && message.time <= newestTime
        newest = message.id
        newestTime = message.time
        if (before == null || removed) return
        missed = true
        val follows = message.mine || reached
        mark = list.layoutInfo.visibleItemsInfo.firstOrNull { it.size > 0 && it.key !in folded }?.let { Mark(it.key, it.offset) }
        if (before in folded && list.firstVisibleItemIndex == 0) {
            // A picture joined the album at the bottom. The album takes the place its last row had.
            while (under > 0 && history[under].id in folded) under--
            list.requestScrollToItem(under, list.firstVisibleItemScrollOffset)
        }
        if (searching || !follows) return
        if (list.isScrollInProgress && !gliding && !message.mine) waiting += abs(under) else glide()
    }

    /** One glide at a time. A running one picks up messages that arrive meanwhile, and a finger on the list ends it. */
    fun glide() {
        if (gliding) return
        gliding = true
        scope.launch {
            try {
                list.glideTo { 0 }
                missed = false
            } catch (stopped: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (!away) waiting = maxOf(1, list.firstVisibleItemIndex)
            } finally { gliding = false }
        }
    }

    /** Runs as long as the chat is shown. */
    suspend fun watch() = coroutineScope {
        // Goes on once the finger is gone, unless it moved the chat away from the newest message.
        launch {
            snapshotFlow { waiting > 0 && !gliding && !list.isScrollInProgress }.collect { free ->
                if (free) {
                    val stayed = !away && !list.lastScrolledForward
                    waiting = 0
                    if (stayed) glide()
                }
            }
        }
        launch {
            snapshotFlow { missed && list.layoutInfo.visibleItemsInfo.any { it.key == newest && it.offset >= 0 } }
                .collect { shown -> if (shown) missed = false }
        }
        while (true) {
            snapshotFlow { lift != 0f }.first { it }
            var speed = 0f
            eachFrame { seconds ->
                val (left, faster) = glideStep(abs(lift), speed, seconds)
                speed = faster
                lift = if (left < .5f) 0f else if (lift < 0) -left else left
                lift != 0f
            }
        }
    }

    /**
     * Right after the list was measured. A chat that doesn't fill the screen, or a picture that joins an album, moves the
     * other rows at once. They are drawn where they were, and [watch] takes them to their new place.
     */
    fun measured() = Snapshot.withoutReadObservation {
        val from = mark ?: return@withoutReadObservation
        mark = null
        val row = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == from.key } ?: return@withoutReadObservation
        lift += row.offset - from.offset
    }
}

internal fun Modifier.risesWith(latest: LatestMessage) = clipToBounds().layout { list, constraints ->
    val rows = list.measure(constraints)
    latest.measured()
    layout(rows.width, rows.height) { rows.place(0, latest.lift.roundToInt()) }
}

/**
 * [visit] counts how often the chat was opened, and is null while another one is being opened. Opening it again, such as
 * from an alert, also shows the newest message.
 */
@Composable
internal fun rememberLatestMessage(
    list: LazyListState, history: List<Message>, folded: Set<String>, visit: Int?, target: String?, searching: () -> Boolean,
): LatestMessage {
    val scope = rememberCoroutineScope()
    val latest = remember(list) { LatestMessage(list, scope) }
    SideEffect { latest.arrived(history, folded, searching()) }
    LaunchedEffect(latest) { latest.watch() }
    var seen by remember { mutableStateOf(visit) }
    LaunchedEffect(visit) {
        if (visit == null || seen == visit) return@LaunchedEffect
        seen = visit
        if (target != null) return@LaunchedEffect
        // After Android closed the app, the messages come later than the place the chat was left at.
        snapshotFlow { list.layoutInfo.totalItemsCount }.first { it > 0 }
        latest.glide()
    }
    return latest
}

/** How quickly a glide pulls to its end, per second. It is over in about half a second, whatever the distance. */
private const val PULL = 12f

/** The distance and speed left after [seconds] of a spring that never swings past its end. */
internal fun glideStep(left: Float, speed: Float, seconds: Float): Pair<Float, Float> {
    if (seconds == Float.MAX_VALUE) return 0f to 0f
    // Faster than this it would shoot past the end. That happens when the rows turn out shorter than expected.
    val now = speed.coerceIn(0f, PULL * left)
    val gain = PULL * left - now
    val fade = exp(-PULL * seconds)
    return (left + gain * seconds) * fade to (now + PULL * gain * seconds) * fade
}

/** Runs [step] with the seconds since the last frame until it is done. With animations off, one step covers everything. */
private suspend inline fun eachFrame(step: (Float) -> Boolean) {
    val pace = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
    // A message that has just arrived is laid out by the time the next frame starts.
    var last = withFrameNanos { it }
    do {
        val now = if (pace == 0f) last else withFrameNanos { it }
        val seconds = if (pace == 0f) Float.MAX_VALUE else ((now - last) / 1e9f / pace).coerceIn(0f, .032f)
        last = now
    } while (step(seconds))
}

/**
 * Compose's own animateScrollToItem aims once and starts over when rows have another height than expected, which shows
 * as jerks in a chat. This looks at the real distance on every frame and keeps its speed. [row] is asked every time,
 * because messages that load or arrive meanwhile give the target another place.
 */
internal suspend fun LazyListState.glideTo(row: () -> Int) = scroll {
    val rows = LazyLayoutScrollScope(this@glideTo, this)
    var speed = 0f
    var travelled = 0f
    var skipped = false
    eachFrame { seconds ->
        val index = row()
        if (index !in 0 until rows.itemCount) return@eachFrame false
        if (seconds == Float.MAX_VALUE) {
            rows.snapToItem(index, 0)
            return@eachFrame false
        }
        val page = layoutInfo.viewportSize.height
        val end = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
        val way = (end?.offset ?: rows.calculateDistanceTo(index)).toFloat()
        if (end != null && abs(way) <= 1f) {
            scrollBy(way)
            return@eachFrame false
        }
        // Not known exactly until the row is there. The guess can even be zero, so the order of the rows decides.
        val ahead = if (end != null) way > 0 else index > rows.firstVisibleItemIndex
        // The limit keeps a long way from going faster than the eye can follow.
        val left = abs(way).coerceAtMost(1.5f * page).coerceAtLeast(1f)
        val (next, faster) = glideStep(left, speed, seconds)
        val step = left - next
        speed = faster
        travelled += step
        // From far away it sets off over the messages on screen, then skips the middle at full speed. Only once: next to
        // a very long message the target is still far away after that, and it would skip to the same place forever.
        if (!skipped && end == null && abs(way) > 2.5f * page && travelled > page / 2) {
            val shown = layoutInfo.visibleItemsInfo
            val height = shown.sumOf { it.size }.coerceAtLeast(1) / shown.size.coerceAtLeast(1).toFloat()
            val short = (page / height).roundToInt().coerceAtLeast(1)
            rows.snapToItem((if (ahead) index - short else index + short).coerceIn(0, rows.itemCount - 1), 0)
            skipped = true
            true
        } else {
            scrollBy(if (ahead) step else -step)
            // The oldest messages may not reach the bottom edge. The list ends before that, and so does the glide.
            if (ahead) canScrollForward else canScrollBackward
        }
    }
}

/** Rows half a screen ahead of a scroll are prepared between frames, so a fast one doesn't wait for them. */
@OptIn(ExperimentalFoundationApi::class)
internal val ROWS_AHEAD = LazyLayoutCacheWindow(aheadFraction = .5f)

/** Rows of one kind are built alike, so a row that scrolls in can take over the views of one that left. */
internal fun Message.rowKind(folded: Set<String>): Any = when {
    id in folded -> "folded"
    system -> "notice"
    media != null && !revoked -> media.kind
    else -> "text"
}
