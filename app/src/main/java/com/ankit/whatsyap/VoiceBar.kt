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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest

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
    var leaving by remember { mutableStateOf(false) }
    KeepOrientation()
    androidx.activity.compose.BackHandler { voice.leave(); leaving = true }
    if (leaving) AlertDialog({ leaving = false }, { TextButton({ leaving = false; voice.cancel() }, shapes = ButtonDefaults.shapes()) {
        Text(stringResource(R.string.voice_discard), color = colors.error)
    } }, dismissButton = { TextButton({ leaving = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.voice_keep)) } },
        title = { Text(stringResource(R.string.voice_leave)) })
    RecordingBar(voice.mode, voice.seconds, voice.levels, drag, voice::cancel, voice::togglePause, modifier)
}

@Composable
internal fun RecordingBar(
    mode: VoiceRecorder.Mode, seconds: Int, levels: List<Int>, drag: HoldDrag,
    discard: () -> Unit, togglePause: () -> Unit, modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val held = mode == VoiceRecorder.Mode.Held
    val paused = mode == VoiceRecorder.Mode.Paused
    val away = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    // Turns to the color of a loss as the finger gets near the point where the recording is thrown away.
    Row(modifier.heightIn(min = 56.dp).clip(RoundedCornerShape(28.dp))
        .drawBehind { drawRect(lerp(colors.surfaceContainerHigh, colors.errorContainer, drag.cancel)) }
        .padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!held) IconButton(discard, shapes = IconButtonDefaults.shapes()) {
            Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.voice_discard), tint = colors.error)
        }
        val losing by remember(drag) { derivedStateOf { drag.cancel > .6f } }
        RecordedTime(seconds, paused, losing, Modifier.padding(start = if (held) 8.dp else 0.dp))
        Levels(levels, Modifier.weight(1f).height(36.dp).padding(horizontal = 4.dp)
            .graphicsLayer { alpha = if (paused) .5f else (1f - 2 * drag.cancel).coerceAtLeast(0f) })
        // Long words wrap, so some of the sound always stays in view.
        if (held) Row(Modifier.padding(end = 12.dp).widthIn(max = 148.dp).graphicsLayer {
            translationX = -drag.cancel * 40.dp.toPx() * away
            alpha = 1f - drag.cancel * .8f
        }, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, null, tint = colors.onSurfaceVariant)
            Text(stringResource(R.string.voice_slide_cancel), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        } else FilledTonalIconToggleButton(paused, { togglePause() }, shapes = IconButtonDefaults.toggleableShapes()) {
            Icon(if (paused) Icons.Rounded.Mic else Icons.Rounded.Pause,
                stringResource(if (paused) R.string.voice_resume else R.string.media_pause))
        }
    }
}

/** How long it is so far, on a red plate while the microphone is on. */
@Composable
private fun RecordedTime(seconds: Int, paused: Boolean, losing: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val fade = MaterialTheme.motionScheme.fastEffectsSpec<Color>()
    val plate by animateColorAsState(if (paused) colors.secondaryContainer else colors.errorContainer, fade, label = "record_plate")
    val ink by animateColorAsState(if (paused) colors.onSecondaryContainer else colors.onErrorContainer, fade, label = "record_ink")
    val state = stringResource(if (paused) R.string.voice_paused else R.string.peer_recording)
    Row(modifier.clip(CircleShape).background(plate).padding(horizontal = 10.dp, vertical = 6.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Box(Modifier.size(16.dp), Alignment.Center) {
            when {
                losing -> Icon(Icons.Rounded.Delete, null, Modifier.fillMaxSize(), tint = ink)
                paused -> Icon(Icons.Rounded.Pause, null, Modifier.fillMaxSize(), tint = ink)
                else -> RecordingDot(ink)
            }
        }
        Text(mediaTime(seconds), Modifier.semantics { stateDescription = state }, color = ink,
            style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"))
    }
}

@Composable
private fun RecordingDot(color: Color) {
    val pulse by rememberInfiniteTransition(label = "recording")
        .animateFloat(1f, .25f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "dot")
    Canvas(Modifier.size(10.dp)) { drawCircle(color, alpha = pulse) }
}

// Speech sits low on the recorder's scale, so a square root spreads it out.
private fun loudness(level: Int) = kotlin.math.sqrt(level / 32767f).coerceIn(0f, 1f)

/** The sound so far, newest last. It glides on as each new bar comes in. */
@Composable
private fun Levels(levels: List<Int>, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.primary
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val glide = remember { Animatable(0f) }
    // Changes together with the glide, so a new bar is never drawn before there is room for it.
    var shown by remember { mutableStateOf(levels.toList()) }
    LaunchedEffect(levels) {
        snapshotFlow { levels.toList() }.collectLatest {
            glide.snapTo(1f)
            shown = it
            glide.animateTo(0f, tween(100, easing = LinearEasing))
        }
    }
    Canvas(modifier.clipToBounds()) {
        val step = 5.dp.toPx()
        val thick = 3.dp.toPx()
        val room = (size.width / step).toInt()
        scale(if (rtl) -1f else 1f, 1f) {
            // One more than fits, for the bar that is on its way out.
            for (back in 0..room) {
                val level = shown.getOrNull(shown.lastIndex - back)
                val half = if (level == null) .5f else maxOf(.5f, (size.height * loudness(level) - thick) / 2)
                val x = size.width - (back + .5f - glide.value) * step
                val strength = if (level == null) .25f else 1f - .6f * back / room.coerceAtLeast(1)
                drawLine(color, Offset(x, center.y - half), Offset(x, center.y + half), thick, StrokeCap.Round, alpha = strength)
            }
        }
    }
}

/** A ring around the held microphone that grows with the voice, so it shows that something is heard. */
@Composable
internal fun VoiceRing(voice: VoiceRecorder, held: Boolean, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.primary
    val size = animateFloatAsState(if (held) 1f + loudness(voice.levels.lastOrNull() ?: 0) else 0f,
        MaterialTheme.motionScheme.fastSpatialSpec(), label = "voice_ring")
    Canvas(modifier) { if (size.value > 0f) drawCircle(color, this.size.minDimension / 2 * (1.2f + .35f * size.value), alpha = .2f) }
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
