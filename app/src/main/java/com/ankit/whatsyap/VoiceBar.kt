@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

private const val HOLD_MS = 220L

/** How far a held finger has moved: 0 at rest, 1 where it cancels or locks. */
internal class HoldDrag {
    var cancel by mutableFloatStateOf(0f)
    var lock by mutableFloatStateOf(0f)
    fun reset() { cancel = 0f; lock = 0f }
}

/** Hold records, sliding back throws it away, sliding up locks. A plain tap starts a locked recording. */
@Composable
internal fun Modifier.holdToRecord(voice: VoiceRecorder, drag: HoldDrag, allowed: () -> Boolean, tooShort: () -> Unit): Modifier {
    val haptics = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val permitted by rememberUpdatedState(allowed)
    val short by rememberUpdatedState(tooShort)
    return pointerInput(voice, rtl) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            if (voice.mode != VoiceRecorder.Mode.Idle || !permitted()) return@awaitEachGesture
            val tapped = try {
                withTimeout(HOLD_MS) {
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (change.changedToUp()) break
                    }
                }
                true
            } catch (_: PointerEventTimeoutCancellationException) { false }
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            voice.start(held = !tapped)
            if (tapped) return@awaitEachGesture
            drag.reset()
            try {
                while (voice.mode == VoiceRecorder.Mode.Held) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    if (change == null) {
                        voice.lock() // The system took the gesture. Nothing recorded is lost.
                        break
                    }
                    val moved = change.position - down.position
                    drag.cancel = ((if (rtl) moved.x else -moved.x) / 120.dp.toPx()).coerceIn(0f, 1f)
                    drag.lock = (-moved.y / 96.dp.toPx()).coerceIn(0f, 1f)
                    val up = change.changedToUp()
                    change.consume()
                    when {
                        drag.cancel >= 1f -> { haptics.performHapticFeedback(HapticFeedbackType.Reject); voice.cancel(); break }
                        drag.lock >= 1f -> { haptics.performHapticFeedback(HapticFeedbackType.Confirm); voice.lock() }
                        up -> { if (!voice.send()) short(); break }
                    }
                }
            } finally { drag.reset() }
        }
    }
}

// A recording can hand over to its sending, so two may overlap and end in any order.
private var orientationHolders = 0

/** Turning the phone rebuilds the screen, and that would throw a recording or a drawing away. */
@Composable
internal fun KeepOrientation() {
    val activity = androidx.activity.compose.LocalActivity.current
    DisposableEffect(activity) {
        orientationHolders++
        activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED
        onDispose {
            if (--orientationHolders == 0) activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}

/** Replaces the text field while a voice note is recorded. */
@Composable
internal fun VoiceBar(voice: VoiceRecorder, drag: HoldDrag, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val held = voice.mode == VoiceRecorder.Mode.Held
    val paused = voice.mode == VoiceRecorder.Mode.Paused
    var leaving by remember { mutableStateOf(false) }
    KeepOrientation()
    androidx.activity.compose.BackHandler { voice.leave(); leaving = true }
    if (leaving) AlertDialog({ leaving = false }, { TextButton({ leaving = false; voice.cancel() }, shapes = ButtonDefaults.shapes()) {
        Text(stringResource(R.string.voice_discard), color = colors.error)
    } }, dismissButton = { TextButton({ leaving = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.voice_keep)) } },
        title = { Text(stringResource(R.string.voice_leave)) })
    Row(modifier.heightIn(min = 56.dp).clip(RoundedCornerShape(28.dp)).background(colors.surfaceContainerHigh)
        .padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (held) RecordingDot(Modifier.padding(start = 16.dp, end = 4.dp))
        else IconButton(voice::cancel, shapes = IconButtonDefaults.shapes()) {
            Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.voice_discard), tint = colors.error)
        }
        val away = if (androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
        val state = stringResource(if (paused) R.string.voice_paused else R.string.peer_recording)
        Text(mediaTime(voice.seconds), Modifier.semantics { stateDescription = state },
            style = MaterialTheme.typography.titleMediumEmphasized)
        if (held) Row(Modifier.weight(1f).graphicsLayer {
            translationX = -drag.cancel * 40.dp.toPx() * away
            alpha = 1f - drag.cancel * .8f
        }, Arrangement.Center, Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, null, tint = colors.onSurfaceVariant)
            Text(stringResource(R.string.voice_slide_cancel), color = colors.onSurfaceVariant, maxLines = 1)
        } else {
            Levels(voice.levels, Modifier.weight(1f).height(32.dp).padding(horizontal = 8.dp).alpha(if (paused) .5f else 1f))
            FilledTonalIconButton(voice::togglePause, shapes = IconButtonDefaults.shapes()) {
                Icon(if (paused) Icons.Rounded.Mic else Icons.Rounded.Pause,
                    stringResource(if (paused) R.string.voice_resume else R.string.media_pause))
            }
        }
    }
}

@Composable
private fun RecordingDot(modifier: Modifier) {
    val pulse by rememberInfiniteTransition(label = "recording")
        .animateFloat(1f, .25f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "dot")
    val color = MaterialTheme.colorScheme.error
    Canvas(modifier.size(10.dp)) { drawCircle(color, alpha = pulse) }
}

@Composable
private fun Levels(levels: List<Int>, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.primary
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier) {
        val step = size.width / VoiceRecorder.SHOWN_LEVELS
        val start = VoiceRecorder.SHOWN_LEVELS - levels.size
        levels.forEachIndexed { index, level ->
            val x = (start + index + .5f) * step
            // Speech sits low on the recorder's scale, so a square root spreads it out.
            val h = maxOf(1.5f, size.height / 2 * kotlin.math.sqrt(level / 32767f).coerceIn(0f, 1f))
            val at = if (rtl) size.width - x else x
            drawLine(color, Offset(at, center.y - h), Offset(at, center.y + h), step * .55f, StrokeCap.Round)
        }
    }
}

/** Floats above the microphone while it is held, and fills as the finger comes near. */
@Composable
internal fun LockHint(visible: MutableTransitionState<Boolean>, drag: HoldDrag, modifier: Modifier = Modifier) {
    val motion = MaterialTheme.motionScheme
    val colors = MaterialTheme.colorScheme
    AnimatedVisibility(visible, modifier, enter = scaleIn(motion.fastSpatialSpec(), .6f) + fadeIn(motion.fastEffectsSpec()),
        exit = scaleOut(motion.fastSpatialSpec(), .6f) + fadeOut(motion.fastEffectsSpec())) {
        val label = stringResource(R.string.voice_slide_lock)
        Column(Modifier.graphicsLayer { translationY = -drag.lock * 16.dp.toPx() }.width(48.dp).clip(CircleShape)
            .background(colors.tertiaryContainer).padding(vertical = 12.dp).semantics { contentDescription = label },
            horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(if (drag.lock > .6f) Icons.Rounded.Lock else Icons.Rounded.LockOpen, null, tint = colors.onTertiaryContainer)
            Icon(Icons.Rounded.KeyboardArrowUp, null, tint = colors.onTertiaryContainer)
        }
    }
}
