package com.ankit.whatsyap

import android.annotation.SuppressLint
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Goes to another tab without sliding past the ones in between. A tap is Material's "top level" transition: the old tab
 * fades out, then the new one fades in. A back swipe to the chats looks like the one in [rememberPageMotion].
 * The pager jumps in the middle, while nothing shows. Sliding a finger over the tabs still moves the pager itself.
 */
@Stable
internal class TabSwitch(private val pager: PagerState, private val scope: CoroutineScope) {
    private class Move(val from: Int, val to: Int, val swiped: Boolean)

    private var move by mutableStateOf<Move?>(null)
    /** How far [move] is: 0 shows the old tab, 1 the new one. */
    private val way = Animatable(0f)
    /** Where [move] ends up, once that is decided. */
    private var end by mutableStateOf<Int?>(null)
    private var finishing: Job? = null
    val moving get() = move != null

    /** The tab the user is on. A swipe only changes it once it is let go. */
    val tab get() = end ?: move?.from ?: if (pager.isScrollInProgress) pager.targetPage else pager.currentPage

    fun open(tab: Int) {
        if (tab == this.tab) return
        // Whatever shows now is what fades out, from as visible as it is when another switch was still on its way.
        val start = if (moving) SWAP_AT * (1 - visible) else 0f
        move = Move(pager.currentPage, tab, swiped = false)
        finish(tab, start)
    }

    /** Follows one Back to the chats. Without a swipe, such as from a button, it is a tap on them. */
    suspend fun back(swipe: Flow<BackEventCompat>) {
        var started = false
        try {
            swipe.collect { event ->
                if (!started) {
                    started = true
                    finishing?.cancel()
                    move = Move(tab, 0, swiped = true)
                    end = null
                }
                show(event.progress)
            }
        } catch (cancelled: CancellationException) {
            if (started) move?.let { finish(it.from) }
            throw cancelled
        }
        // Not in the handler's own scope, which ends as soon as the user is on the chats.
        if (started) finish(0) else open(0)
    }

    private suspend fun show(progress: Float) {
        val move = move ?: return
        val page = if (progress < SWAP_AT) move.from else move.to
        if (pager.currentPage != page || pager.isScrollInProgress) jump(page)
        way.snapTo(progress)
    }

    private fun finish(target: Int, start: Float = way.value) {
        val from = move?.from
        end = target
        finishing?.cancel()
        finishing = scope.launch {
            way.snapTo(start)
            // A finger may still have the pager on its way to another tab.
            if (pager.currentPage != target || pager.isScrollInProgress) { fade(SWAP_AT); jump(target) }
            fade(if (target == from) 0f else 1f)
            move = null
            end = null
        }
    }

    /** Wins over a finger that still holds the pager, which would turn away an ordinary scroll and leave nothing on screen. */
    private suspend fun jump(page: Int) = pager.scroll(MutatePriority.PreventUserInput) { with(pager) { updateCurrentPage(page) } }

    private suspend fun fade(to: Float) {
        way.animateTo(to, tween((SWAP_MS * abs(to - way.value)).roundToInt(), easing = LinearEasing))
    }

    private val visible get() = way.value.let { if (it < SWAP_AT) 1 - it / SWAP_AT else (it - SWAP_AT) / (1 - SWAP_AT) }

    /** Read while drawing, so a frame of the switch recomposes nothing. */
    fun Modifier.switched() = graphicsLayer {
        val move = move ?: return@graphicsLayer
        alpha = visible
        if (move.swiped) {
            val size = swipeEasing.transform(way.value)
            scaleX = if (way.value < SWAP_AT) lerp(1f, LEAVING_SCALE, size) else lerp(ENTERING_SCALE, 1f, size)
            scaleY = scaleX
        }
    }
}

// Lint looks for collect() in the handler itself. TabSwitch.back calls it.
@SuppressLint("NoCollectCallFound")
@Composable
internal fun rememberTabSwitch(pager: PagerState, onTop: Boolean): TabSwitch {
    val scope = rememberCoroutineScope()
    val tabs = remember(pager, scope) { TabSwitch(pager, scope) }
    PredictiveBackHandler(onTop && tabs.tab != 0) { swipe -> tabs.back(swipe) }
    return tabs
}
