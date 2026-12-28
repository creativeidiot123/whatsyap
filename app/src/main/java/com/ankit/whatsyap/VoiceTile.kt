@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** What a voice note is drawn with: the colors of the bubble or page it lies on. */
@Immutable
internal class VoiceColors(val accent: Color, val onAccent: Color, val ink: Color, val quiet: Color)

internal fun WaColors.voiceColors(mine: Boolean): VoiceColors {
    val fill = if (mine) outgoingBubble else incomingBubble
    val ink = textPrimary.takeIf { contrastRatio(it, fill) >= 4.5 } ?: fill.contrastingContentColor()
    val quiet = ink.copy(alpha = .8f).compositeOver(fill).takeIf { contrastRatio(it, fill) >= 4.5 } ?: ink
    // Vibrant dark themes give the accent nearly the tone of the bubble.
    val accent = accentGreen.takeIf { contrastRatio(it, fill) >= 3.0 } ?: ink
    return VoiceColors(accent, fill, ink, quiet)
}

/** Voice notes and audio files play where they are. */
@Composable
internal fun VoiceTile(
    spec: MediaSpec, download: DownloadState, failed: Boolean, playback: Playback?, colors: VoiceColors,
    onPlay: () -> Unit, onCancel: () -> Unit, onLongPress: () -> Unit, transcript: @Composable () -> Unit = {},
) {
    val busy = download is DownloadState.Downloading || download == DownloadState.Verifying || download == DownloadState.Queued
    val playing = playback?.playing == true
    val voice = spec.kind == MediaKind.Voice
    val title = if (spec.kind == MediaKind.Audio && spec.name != "recording.m4a") spec.name else spec.kind.title()
    val duration = (playback?.duration ?: (spec.seconds * 1000)).coerceAtLeast(1)
    Column(Modifier.width(256.dp).clip(RoundedCornerShape(WhatsYapRadius.Large))
        .combinedClickable(onLongClick = onLongPress, onClick = if (busy) onCancel else onPlay)
        .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val label = stringResource(when {
                busy -> android.R.string.cancel
                failed -> R.string.media_retry
                playing -> R.string.media_pause
                else -> R.string.media_play
            })
            FilledIconToggleButton(playing, { if (busy) onCancel() else onPlay() }, shapes = IconButtonDefaults.toggleableShapes(),
                colors = IconButtonDefaults.filledIconToggleButtonColors(colors.accent, colors.onAccent,
                    checkedContainerColor = colors.accent, checkedContentColor = colors.onAccent),
                modifier = Modifier.size(48.dp).semantics { contentDescription = "$label, $title" }) {
                val percent = (download as? DownloadState.Downloading)?.percent ?: 0
                if (busy) {
                    val fraction by animateFloatAsState(percent / 100f, ProgressIndicatorDefaults.ProgressAnimationSpec, label = "voice_progress")
                    if (percent > 0) CircularProgressIndicator({ fraction }, Modifier.size(28.dp), LocalContentColor.current, 3.dp)
                    else LoadingIndicator(Modifier.size(28.dp), LocalContentColor.current)
                } else Icon(when {
                    failed -> Icons.Rounded.Refresh
                    playing -> Icons.Rounded.Pause
                    else -> Icons.Rounded.PlayArrow
                }, null, Modifier.size(28.dp))
            }
            Column(Modifier.weight(1f)) {
                val bars = remember(spec.preview) { if (voice) spec.previewBytes().takeIf { it.size == 64 } else null }
                if (!voice) Text(title, style = MaterialTheme.typography.bodyMedium, color = colors.ink, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.MiddleEllipsis)
                Wave(bars, (playback?.position ?: 0) / duration.toFloat(), title, colors, active = playback != null, playing) {
                    VoicePlayback.seek((it * duration).roundToInt())
                }
                val shown = if (playback != null) mediaTime(playback.position / 1000) + " / " + mediaTime(duration / 1000)
                    else if (spec.seconds > 0) mediaTime(spec.seconds)
                    else android.text.format.Formatter.formatShortFileSize(androidx.compose.ui.platform.LocalContext.current, spec.size)
                Text(shown, style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"), color = colors.quiet)
            }
            // The place is always taken, so the wave keeps its width when the speed appears.
            Box(Modifier.widthIn(min = 48.dp), Alignment.Center) {
                if (playback == null) Icon(if (voice) Icons.Rounded.Mic else Icons.Rounded.MusicNote, null, Modifier.size(20.dp), tint = colors.quiet)
                else {
                    val label = stringResource(R.string.voice_speed)
                    val speed = if (playback.speed == 1.5f) "1.5×" else "${playback.speed.toInt()}×"
                    FilledTonalButton(VoicePlayback::nextSpeed, shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.filledTonalButtonColors(colors.ink.copy(alpha = .08f), colors.ink),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier.widthIn(min = 48.dp).semantics { contentDescription = label; stateDescription = speed }) {
                        Text(speed, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                }
            }
        }
        transcript()
    }
}

/** As many bars as fit, each as high as the loudest moment it stands for, from 0 to 1. */
internal fun fitBars(bars: ByteArray, count: Int): List<Float> {
    val shown = count.coerceIn(1, bars.size)
    return List(shown) { index ->
        val start = index * bars.size / shown
        val end = maxOf(start + 1, (index + 1) * bars.size / shown)
        (start until end).maxOf { bars[it].toInt() }.coerceIn(0, 100) / 100f
    }
}

@Composable
private fun Wave(bars: ByteArray?, progress: Float, title: String, colors: VoiceColors, active: Boolean, playing: Boolean, seek: (Float) -> Unit) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val action by rememberUpdatedState(seek)
    // The player reports ten times a second. This fills in the frames between, and follows a finger at once.
    val shown = animateFloatAsState(progress.coerceIn(0f, 1f), if (playing) tween(100, easing = LinearEasing) else snap(), label = "voice_position")
    fun at(x: Float, width: Int) = (x / width.coerceAtLeast(1)).coerceIn(0f, 1f).let { if (rtl) 1f - it else it }
    val touch = if (!active) Modifier else Modifier
        .pointerInput(rtl) { detectTapGestures { action(at(it.x, size.width)) } }
        .pointerInput(rtl) { detectHorizontalDragGestures { change, _ -> change.consume(); action(at(change.position.x, size.width)) } }
        .semantics {
            progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
            setProgress { action(it.coerceIn(0f, 1f)); true }
        }
    val rest = colors.ink.copy(alpha = .4f)
    Box(Modifier.fillMaxWidth().height(32.dp).then(touch).semantics { contentDescription = title }, Alignment.Center) {
        if (bars == null) LinearWavyProgressIndicator({ shown.value }, Modifier.fillMaxWidth().clearAndSetSemantics {}, colors.accent, rest,
            amplitude = { if (playing) 1f else 0f })
        else Spacer(Modifier.fillMaxSize().drawWithCache {
            val step = 4.5.dp.toPx()
            val thick = 3.dp.toPx()
            val heights = fitBars(bars, (size.width / step).toInt())
            val gap = size.width / heights.size
            val handle = 4.dp.toPx()
            fun DrawScope.draw(color: Color) = heights.forEachIndexed { index, height ->
                val x = (index + .5f) * gap
                val half = maxOf(.5f, (size.height * .85f * height - thick) / 2)
                drawLine(color, Offset(x, center.y - half), Offset(x, center.y + half), thick, StrokeCap.Round)
            }
            onDrawBehind {
                scale(if (rtl) -1f else 1f, 1f) {
                    val end = size.width * shown.value
                    clipRect(left = end) { draw(rest) }
                    clipRect(right = end) { draw(colors.accent) }
                    if (active) drawRoundRect(colors.accent, Offset((end - handle / 2).coerceIn(0f, size.width - handle), 0f),
                        Size(handle, size.height), CornerRadius(handle / 2))
                }
            }
        })
    }
}

/** Offers the words of a voice note where Android can recognize speech without sending it anywhere. */
@Composable
internal fun Transcript(spec: MediaSpec, ready: Boolean, colors: VoiceColors, read: suspend () -> String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val known = spec.extra.transcript
    val available = remember { VoiceText.available(context) }
    var working by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    if (known.isNotEmpty()) {
        androidx.compose.foundation.text.selection.SelectionContainer {
            Text(known, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
        }
        return
    }
    if (!available || !ready) return
    if (working) Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        LoadingIndicator(Modifier.size(24.dp), colors.accent)
        Text(stringResource(R.string.voice_reading), style = MaterialTheme.typography.bodySmall, color = colors.quiet)
    } else TextButton({
        working = true
        problem = null
        scope.launch {
            try { if (read().isBlank()) problem = R.string.voice_text_none }
            catch (_: kotlinx.coroutines.TimeoutCancellationException) { problem = R.string.voice_text_error }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: LanguageMissing) { problem = R.string.voice_text_language }
            catch (_: Exception) { problem = R.string.voice_text_error }
            finally { working = false }
        }
    }, shapes = ButtonDefaults.shapes(), colors = ButtonDefaults.textButtonColors(contentColor = colors.accent)) { Text(stringResource(R.string.voice_show_text)) }
    problem?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = colors.ink) }
}
