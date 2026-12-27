package com.ankit.whatsyap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.Image
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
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

/** How wide this is in a message. Words in the same bubble must not be wider, or the space around it gets uneven. */
internal val MediaKind.tileWidth get() = if (this == MediaKind.Sticker) 144.dp else 240.dp

@Composable
internal fun MediaSample(spec: MediaSpec, file: File, state: DownloadState, error: Boolean,
                         onTap: () -> Unit, onCancel: () -> Unit, onLongPress: (() -> Unit)? = null, cell: Modifier? = null, round: Int = 0) {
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
        ready && cell != null -> time // A small tile has no room for more.
        else -> "$time · $size"
    }.let { if (spec.extra.gif && !busy) stringResource(R.string.note_gif) + " · " + it else it }
    val fraction by animateFloatAsState(progress / 100f, ProgressIndicatorDefaults.ProgressAnimationSpec, label = "media_progress")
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
    val scale by animateFloatAsState(if (pressed) .98f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "media_press")
    val modifier = (cell ?: Modifier.width(spec.kind.tileWidth)).graphicsLayer { scaleX = scale; scaleY = scale }
        .clip(if (cell == null) shape else RoundedCornerShape(3.dp)).background(if (sticker) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHigh)
        // Say what it is, then what a tap does. The parts inside stay silent, so neither gets lost.
        .semantics { if (visual) contentDescription = title; stateDescription = detail }
        .combinedClickable(interactionSource = interaction, indication = LocalIndication.current,
            onClickLabel = label, role = Role.Button, onLongClick = onLongPress, onClick = if (busy) onCancel else onTap)
    @Composable fun control() {
        Box(Modifier.size(48.dp).background(Color.Black.copy(alpha = .60f), CircleShape),
            contentAlignment = Alignment.Center) {
            if (busy) {
                if (progress > 0) CircularWavyProgressIndicator({ fraction }, Modifier.size(44.dp), Color.White, Color.White.copy(alpha = .3f))
                else CircularWavyProgressIndicator(Modifier.size(44.dp), Color.White, Color.White.copy(alpha = .3f))
            }
            Icon(icon, null, tint = Color.White)
        }
    }
    if (visual) {
        val aspect = if (spec.width > 0 && spec.height > 0)
            (spec.width.toFloat() / spec.height).coerceIn(.8f, 1.8f) else 4f / 3
        Box(if (cell == null) modifier.aspectRatio(aspect) else modifier, contentAlignment = Alignment.Center) {
            MediaThumbnail(spec, Modifier.fillMaxSize(), ContentScale.Crop)
            val photo = if (ready && spec.kind == MediaKind.Photo) {
                val bitmap by produceState<Bitmap?>(null, file) {
                    value = withContext(Dispatchers.IO) {
                        try { decodePhoto(file, 640) }
                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                    }
                }
                bitmap
            } else null
            val opacity by animateFloatAsState(if (photo == null) 0f else 1f, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "media_reveal")
            if (photo != null) Image(photo.asImageBitmap(), null, Modifier.fillMaxSize().alpha(opacity), contentScale = ContentScale.Crop)
            else if (sticker && ready) StickerImage(file, Modifier.fillMaxSize(), round = round)
            else if (!ready || spec.kind == MediaKind.Video) control()
            else Icon(Icons.Rounded.Photo, null)
            if (sticker && spec.extra.sound.isNotEmpty()) Icon(Icons.AutoMirrored.Rounded.VolumeUp, stringResource(R.string.stickers_sound),
                Modifier.align(Alignment.BottomEnd).padding(4.dp).size(20.dp), tint = MaterialTheme.colorScheme.primary)
            if (queued) IconButton(onCancel, shapes = IconButtonDefaults.shapes(), modifier = Modifier.align(Alignment.TopEnd).background(Color.Black.copy(.60f), CircleShape)) {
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
                    Text(spec.name, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(detail, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (queued) IconButton(onCancel, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Close, stringResource(android.R.string.cancel)) }
            }
            Box(Modifier.fillMaxWidth().height(4.dp)) {
                if (progress > 0) LinearWavyProgressIndicator({ fraction }, Modifier.fillMaxWidth().requiredHeight(10.dp)) // The wave needs more than the line has.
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
