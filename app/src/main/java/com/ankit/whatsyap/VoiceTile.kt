@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Voice notes and audio files play where they are. */
@Composable
internal fun VoiceTile(
    spec: MediaSpec, download: DownloadState, failed: Boolean, playback: Playback?,
    onPlay: () -> Unit, onCancel: () -> Unit, onLongPress: () -> Unit, transcript: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val busy = download is DownloadState.Downloading || download == DownloadState.Verifying || download == DownloadState.Queued
    val playing = playback?.playing == true
    val title = if (spec.kind == MediaKind.Audio && spec.name != "recording.m4a") spec.name else spec.kind.title()
    val duration = (playback?.duration ?: (spec.seconds * 1000)).coerceAtLeast(1)
    Column(Modifier.width(252.dp).clip(RoundedCornerShape(16.dp)).background(colors.surfaceContainerHigh)
        .combinedClickable(onLongClick = onLongPress, onClick = if (busy) onCancel else onPlay)
        .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()).padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val label = stringResource(when {
                busy -> android.R.string.cancel
                failed -> R.string.media_retry
                playing -> R.string.media_pause
                else -> R.string.media_play
            })
            FilledIconToggleButton(playing, { if (busy) onCancel() else onPlay() }, shapes = IconButtonDefaults.toggleableShapes(),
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
                }, null)
            }
            Column(Modifier.weight(1f)) {
                val bars = remember(spec.preview) { if (spec.kind == MediaKind.Voice) spec.previewBytes().takeIf { it.size == 64 } else null }
                if (bars == null) Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.MiddleEllipsis)
                Wave(bars, (playback?.position ?: 0) / duration.toFloat(), title, enabled = playback != null) {
                    VoicePlayback.seek((it * duration).roundToInt())
                }
                val shown = if (playback != null) mediaTime(playback.position / 1000) + " / " + mediaTime(duration / 1000)
                    else if (spec.seconds > 0) mediaTime(spec.seconds)
                    else android.text.format.Formatter.formatShortFileSize(androidx.compose.ui.platform.LocalContext.current, spec.size)
                Text(shown, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
            if (playback != null) {
                val label = stringResource(R.string.voice_speed)
                val speed = if (playback.speed == 1.5f) "1.5×" else "${playback.speed.toInt()}×"
                FilledTonalButton(VoicePlayback::nextSpeed, shapes = ButtonDefaults.shapes(),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.widthIn(min = 48.dp).semantics { contentDescription = label; stateDescription = speed }) { Text(speed) }
            }
        }
        transcript()
    }
}

@Composable
private fun Wave(bars: ByteArray?, progress: Float, title: String, enabled: Boolean, seek: (Float) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val played = colors.primary
    val rest = colors.outline
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val action by rememberUpdatedState(seek)
    fun at(x: Float, width: Int) = (x / width.coerceAtLeast(1)).coerceIn(0f, 1f).let { if (rtl) 1f - it else it }
    val touch = if (!enabled) Modifier else Modifier
        .pointerInput(rtl) { detectTapGestures { action(at(it.x, size.width)) } }
        .pointerInput(rtl) { detectHorizontalDragGestures { change, _ -> change.consume(); action(at(change.position.x, size.width)) } }
        .semantics {
            progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
            setProgress { action(it.coerceIn(0f, 1f)); true }
        }
    Canvas(Modifier.fillMaxWidth().height(32.dp).then(touch).semantics { contentDescription = title }) {
        val count = bars?.size ?: 32
        val step = size.width / count
        for (index in 0 until count) {
            val place = (index + .5f) * step
            val x = if (rtl) size.width - place else place
            val h = if (bars == null) 1.5.dp.toPx() else maxOf(1.dp.toPx(), size.height * bars[index].toInt().coerceIn(0, 100) / 220f)
            drawLine(if (place / size.width <= progress) played else rest, Offset(x, center.y - h), Offset(x, center.y + h),
                minOf(step * .58f, 4.dp.toPx()), StrokeCap.Round)
        }
        if (enabled) {
            val x = size.width * if (rtl) 1f - progress else progress
            drawCircle(played, 5.dp.toPx(), Offset(x.coerceIn(0f, size.width), center.y))
        }
    }
}

/** Offers the words of a voice note where Android can recognize speech without sending it anywhere. */
@Composable
internal fun Transcript(spec: MediaSpec, ready: Boolean, read: suspend () -> String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val known = spec.extra.transcript
    val available = remember { VoiceText.available(context) }
    var working by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    if (known.isNotEmpty()) {
        androidx.compose.foundation.text.selection.SelectionContainer {
            Text(known, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
        }
        return
    }
    if (!available || !ready) return
    if (working) Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        LoadingIndicator(Modifier.size(24.dp))
        Text(stringResource(R.string.voice_reading), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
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
    }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.voice_show_text)) }
    problem?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = colors.error) }
}
