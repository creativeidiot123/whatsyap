package com.ankit.whatsyap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.Image
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import java.io.File
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun ByteArray.base64(): String = Base64.encodeToString(this, Base64.NO_WRAP)

internal fun Bitmap.thumbnail(): String {
    val scale = minOf(1f, 144f / maxOf(width, height))
    val small = this.scale((width * scale).toInt().coerceAtLeast(1),
        (height * scale).toInt().coerceAtLeast(1), true)
    val out = ByteArrayOutputStream()
    return try {
        if (small.compress(Bitmap.CompressFormat.JPEG, 56, out) && out.size() <= 8192) out.toByteArray().base64() else ""
    } finally { if (small !== this) small.recycle() }
}

internal fun waveform(peaks: List<Int>): String {
    if (peaks.isEmpty()) return ""
    val max = peaks.max().coerceAtLeast(1)
    return ByteArray(64) { index ->
        val start = index * peaks.size / 64
        val end = maxOf(start + 1, (index + 1) * peaks.size / 64)
        (peaks.subList(start, end).max() * 100 / max).toByte()
    }.base64()
}

@Composable
internal fun MediaSample(spec: MediaSpec, file: File, state: DownloadState, error: Boolean,
                         onTap: () -> Unit, onCancel: () -> Unit, onLongPress: (() -> Unit)? = null) {
    val ready = state == DownloadState.Ready
    val queued = state == DownloadState.Queued
    val busy = state is DownloadState.Downloading || state == DownloadState.Verifying
    val sticker = spec.kind == MediaKind.Sticker
    val visual = spec.kind.visual || sticker
    val progress = (state as? DownloadState.Downloading)?.percent ?: 0
    val label = stringResource(when {
        busy -> android.R.string.cancel
        error -> R.string.media_retry
        !ready -> R.string.storage_download
        spec.kind == MediaKind.Photo || sticker || spec.kind == MediaKind.Document -> R.string.media_open
        else -> R.string.media_play
    })
    val title = spec.kind.title()
    val size = android.text.format.Formatter.formatShortFileSize(LocalContext.current, spec.size)
    val time = if (spec.seconds > 0) mediaTime(spec.seconds) else ""
    val detail = when {
        queued -> stringResource(R.string.storage_queued)
        state == DownloadState.Verifying -> stringResource(R.string.storage_verify)
        progress > 0 -> stringResource(R.string.storage_progress, progress)
        time.isEmpty() -> size
        else -> "$time · $size"
    }
    val fraction by animateFloatAsState(progress / 100f, tween(180), label = "media_progress")
    val icon = when {
        busy -> Icons.Rounded.Close
        error -> Icons.Rounded.Refresh
        !ready -> Icons.Rounded.Download
        spec.kind == MediaKind.Document -> Icons.Rounded.Description
        else -> Icons.Rounded.PlayArrow
    }
    val shape = RoundedCornerShape(15.dp)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) .98f else 1f, tween(100), label = "media_press")
    val modifier = Modifier.width(if (sticker) 144.dp else 240.dp).graphicsLayer { scaleX = scale; scaleY = scale }
        .clip(shape).background(if (sticker) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHigh)
        // Say what it is, then what a tap does. The parts inside stay silent, so neither gets lost.
        .semantics { if (visual) contentDescription = title; stateDescription = detail }
        .combinedClickable(interactionSource = interaction, indication = LocalIndication.current,
            onClickLabel = label, role = Role.Button, onLongClick = onLongPress, onClick = if (busy) onCancel else onTap)
    @Composable fun control() {
        Box(Modifier.size(48.dp).background(Color.Black.copy(alpha = .60f), CircleShape),
            contentAlignment = Alignment.Center) {
            if (busy) {
                if (progress > 0) CircularProgressIndicator({ fraction }, Modifier.size(44.dp), Color.White, 3.dp)
                else CircularProgressIndicator(Modifier.size(44.dp), Color.White, 3.dp)
            }
            Icon(icon, null, tint = Color.White)
        }
    }
    if (visual) {
        val aspect = if (spec.width > 0 && spec.height > 0)
            (spec.width.toFloat() / spec.height).coerceIn(.8f, 1.8f) else 4f / 3
        Box(modifier.aspectRatio(aspect), contentAlignment = Alignment.Center) {
            MediaThumbnail(spec, Modifier.fillMaxSize(), ContentScale.Crop)
            val photo = if (ready && (spec.kind == MediaKind.Photo || sticker)) {
                val bitmap by produceState<Bitmap?>(null, file) {
                    value = withContext(Dispatchers.IO) {
                        try { decodePhoto(file, 640) }
                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                    }
                }
                bitmap
            } else null
            val opacity by animateFloatAsState(if (photo == null) 0f else 1f, tween(180), label = "media_reveal")
            if (photo != null) Image(photo.asImageBitmap(), null, Modifier.fillMaxSize().alpha(opacity),
                contentScale = if (sticker) ContentScale.Fit else ContentScale.Crop)
            else if (!ready || spec.kind == MediaKind.Video) control()
            else Icon(if (sticker) Icons.Rounded.EmojiEmotions else Icons.Rounded.Photo, null)
            if (queued) IconButton(onCancel, Modifier.align(Alignment.TopEnd).background(Color.Black.copy(.60f), CircleShape)) {
                Icon(Icons.Rounded.Close, stringResource(android.R.string.cancel), tint = Color.White)
            }
            if (!ready || spec.kind == MediaKind.Video) Text(detail, color = Color.White,
                style = MaterialTheme.typography.labelMedium, modifier = Modifier.align(Alignment.BottomStart)
                    .padding(8.dp).background(Color.Black.copy(alpha = .65f), CircleShape)
                    .padding(horizontal = 10.dp, vertical = 4.dp))
        }
    } else {
        Column(modifier.padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                control()
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    val bars = remember(spec.preview) { if (spec.kind == MediaKind.Voice) spec.previewBytes() else null }
                    val ink = MaterialTheme.colorScheme.onSurface
                    if (bars != null && bars.size == 64) Canvas(Modifier.fillMaxWidth().height(28.dp), title) {
                        val step = this.size.width / bars.size
                        bars.forEachIndexed { index, value ->
                            val x = (index + .5f) * step
                            val h = maxOf(1f, this.size.height * value.toInt().coerceIn(0, 100) / 210f)
                            drawLine(ink, Offset(x, center.y - h), Offset(x, center.y + h), step * .58f, StrokeCap.Round)
                        }
                    } else Text(if (spec.kind == MediaKind.Document) spec.name else title,
                        color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(detail, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (queued) IconButton(onCancel) { Icon(Icons.Rounded.Close, stringResource(android.R.string.cancel)) }
            }
            if (spec.kind == MediaKind.Document) Box(Modifier.fillMaxWidth().height(4.dp)) {
                if (progress > 0) LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
internal fun MediaThumbnail(spec: MediaSpec, modifier: Modifier, scale: ContentScale = ContentScale.Fit) {
    val preview by produceState<Bitmap?>(null, spec.preview) {
        value = withContext(Dispatchers.IO) {
            val data = spec.previewBytes()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            if (bounds.outMimeType == "image/jpeg" && bounds.outWidth in 1..512 && bounds.outHeight in 1..512)
                BitmapFactory.decodeByteArray(data, 0, data.size) else null
        }
    }
    preview?.let { Image(it.asImageBitmap(), null, modifier, contentScale = scale) }
}
