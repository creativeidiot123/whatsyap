package com.ankit.whatsyap


import androidx.compose.animation.core.animate
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.material.icons.automirrored.rounded.Reply

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Swipe a message toward the middle of the screen to reply: the row follows the finger with
 * some resistance, a light tick plays when it's far enough, and it glides back without bouncing.
 *
 * Mirrored for right-to-left languages. The drag only updates drawing, not the message itself,
 * so dragging stays smooth on slow phones.
 */
@Composable
fun SwipeToReplyBox(
    onReply: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    if (onReply == null) return content()
    val colors = LocalWaColors.current
    val latestReply by rememberUpdatedState(onReply)
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val thresholdPx = with(density) { SWIPE_REPLY_THRESHOLD_DP.dp.toPx() }
    val maxDragPx = with(density) { SWIPE_REPLY_MAX_DP.dp.toPx() }
    // Finger moving right is "forward" in left-to-right languages, left in Arabic.
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f

    var offsetX by remember { mutableFloatStateOf(0f) }
    var isSwiping by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .pointerInput(forward, thresholdPx, maxDragPx) {
                var triggered = false
                var returning: Job? = null
                fun reset() {
                    if (!isSwiping) return
                    returning = scope.launch {
                        animate(offsetX, 0f, animationSpec = SwipeReplySnapBack) { value, _ ->
                            offsetX = value
                        }
                        isSwiping = false
                    }
                }
                detectHorizontalDragGestures(
                    onDragStart = {
                        returning?.cancel()
                        triggered = false
                    },
                    onDragEnd = {
                        if (triggered) latestReply()
                        reset()
                    },
                    onDragCancel = ::reset
                ) { change, dragAmount ->
                    val forwardDrag = dragAmount * forward
                    if (offsetX > 0f || forwardDrag > 0f) {
                        change.consume()
                        isSwiping = true
                        // Process every delta even when several events arrive in one frame.
                        offsetX = swipeReplyNextOffset(offsetX, forwardDrag, maxDragPx)
                        if (!triggered && offsetX >= thresholdPx) {
                            triggered = true
                            haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                        }
                    }
                }
            }
    ) {
        if (isSwiping) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 14.dp)
                    .size(34.dp)
                    .graphicsLayer {
                        val progress = (offsetX / thresholdPx).coerceIn(0f, 1f)
                        val shown = if (progress > 0.05f) progress else 0f
                        alpha = shown
                        scaleX = 0.6f + 0.4f * shown
                        scaleY = scaleX
                    }
                    .background(colors.elevatedBar.copy(alpha = 0.9f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Reply,
                    contentDescription = "Reply",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Box(modifier = Modifier.graphicsLayer { translationX = offsetX * forward }) {
            content()
        }
    }
}

internal const val SWIPE_REPLY_THRESHOLD_DP = 56
internal const val SWIPE_REPLY_MAX_DP = 78

/** The row moves a bit slower than the finger. */
internal const val SWIPE_REPLY_RESISTANCE = 0.55f

/** Glide back with no bounce. */
private val SwipeReplySnapBack = spring<Float>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMedium
)

/** Next row offset (always >= 0, in the "forward" direction) after the finger moved [forwardDragPx]. */
internal fun swipeReplyNextOffset(currentPx: Float, forwardDragPx: Float, maxPx: Float): Float =
    (currentPx + forwardDragPx * SWIPE_REPLY_RESISTANCE).coerceIn(0f, maxPx)
