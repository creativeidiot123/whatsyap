package com.ankit.whatsyap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

@Composable
internal fun MediaTile(
    account: String, message: Message, onLongPress: () -> Unit,
    view: () -> Unit, saveCopy: () -> Unit, cell: Modifier? = null, writer: () -> AccountWriter?,
) {
    val spec = message.media ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val files = remember(account) { MediaFiles(context.applicationContext, account) }
    val state by remember(files, message.chatId, message.id, spec) { files.observe(message) }
        .collectAsStateWithLifecycle(remember(files, message.chatId, message.id) { files.last(message) })
    var busy by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf(false) }

    fun load(action: suspend (File, AccountWriter) -> Unit) {
        if (busy != null) return
        error = false
        busy = scope.launch {
            try {
                val owner = requireNotNull(writer())
                check(owner.account.id == account)
                val file = files.request(owner, message)
                check(owner === writer())
                MediaCache.hold(file)
                try {
                    action(file, owner)
                } finally { MediaCache.release(file) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { busy = null }
        }
    }

    var documentError by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    val open = if (spec.kind == MediaKind.Document)
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { reading = false }
    else null
    if (documentError) AlertDialog(
        onDismissRequest = { documentError = false },
        text = { Text(stringResource(R.string.document_unavailable)) },
        confirmButton = { TextButton({ documentError = false; saveCopy() }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.media_save)) } },
        dismissButton = { TextButton({ documentError = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.close)) } },
    )
    if (spec.kind == MediaKind.Voice || spec.kind == MediaKind.Audio) {
        val key = "$account/${message.chatId}/${message.id}"
        val playback by remember(key) { VoicePlayback.state.map { it?.takeIf { p -> p.key == key } }.distinctUntilChanged() }
            .collectAsStateWithLifecycle(null)
        // Told once per listen, and only after a sound was really started.
        var played by androidx.compose.runtime.saveable.rememberSaveable(account, message.id) { mutableStateOf(false) }
        val colors = LocalWaColors.current.voiceColors(message.mine)
        VoiceTile(spec, state, error, playback, colors, onCancel = { files.cancel(message); busy?.cancel() }, onLongPress = onLongPress,
            onPlay = {
                load { source, owner ->
                    if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@load
                    VoicePlayback.toggle(context, key, spec.seconds, source) { error = true }
                    if (!played && spec.kind == MediaKind.Voice && !message.mine) {
                        played = true
                        val sender = if (message.chatId.endsWith("@g.us")) message.author else ""
                        optionalWork("played receipt") { owner.signals?.signal(message.chatId, ChatAction.Played, sender, message.id) }
                    }
                }
            }) {
            if (spec.kind == MediaKind.Voice && android.os.Build.VERSION.SDK_INT >= 33) Transcript(spec, state == DownloadState.Ready, colors) {
                val owner = requireNotNull(writer())
                val source = files.request(owner, message)
                MediaCache.hold(source)
                val text = try { VoiceText.read(context.applicationContext, source) } finally { MediaCache.release(source) }
                if (text.isNotBlank()) owner.write { saveTranscript(message.chatId, message.id, text) }
                text
            }
        }
        if (error) Text(stringResource(R.string.media_fetch_error), style = MaterialTheme.typography.bodySmall)
        return
    }
    val target = remember(files, message.chatId, message.id, spec) { files.file(message) }
    var round by remember { mutableIntStateOf(0) }
    MediaSample(spec, target, state, error, round = round,
        onTap = {
            val show = state == DownloadState.Ready
            if (show && spec.kind.visual) view()
            else load { source, owner ->
                if (spec.kind == MediaKind.Sticker) {
                    round++
                    if (spec.extra.sound.isEmpty() || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@load
                    files.sound(owner, message)?.let { sound -> VoicePlayback.toggle(context, sound.path, 0, sound) {} }
                    return@load
                }
                val reader = open ?: return@load
                if (!show || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@load
                val preview = DocumentPreview(context.applicationContext)
                try {
                    val intent = preview.prepare(source, spec)
                    files.checkCurrent(owner, message)
                    if (owner === writer() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        reading = true
                        reader.launch(intent)
                        snapshotFlow { reading }.first { !it }
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { documentError = true }
                finally { reading = false; preview.close() }
            }
        },
        onCancel = { files.cancel(message); busy?.cancel() }, onLongPress = onLongPress, cell = cell)
    if (error && cell == null) MediaFetchError(spec.kind)
}

/** No wider than a picture or sticker above it, so the space around that stays even. A sticker has no bubble behind the words. */
@Composable
internal fun MediaFetchError(kind: MediaKind) = Text(stringResource(R.string.media_fetch_error),
    when {
        kind == MediaKind.Sticker -> Modifier.padding(top = 4.dp).widthIn(max = kind.tileWidth)
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(WhatsYapRadius.Medium)).padding(horizontal = 8.dp, vertical = 4.dp)
        kind.visual -> Modifier.widthIn(max = kind.tileWidth).padding(start = 8.dp, top = 4.dp, end = 8.dp)
        else -> Modifier
    },
    color = if (kind == MediaKind.Sticker) MaterialTheme.colorScheme.onSurface else androidx.compose.ui.graphics.Color.Unspecified,
    style = MaterialTheme.typography.bodySmall)

@Composable
internal fun MediaPreview(file: File, spec: MediaSpec) {
    var failed by remember(file) { mutableStateOf(false) }
    if (failed) {
        Text(stringResource(R.string.media_preview_error))
        return
    }
    when (spec.kind) {
        MediaKind.Photo, MediaKind.Sticker -> {
            val bitmap by produceState<Bitmap?>(null, file) {
                try { value = withContext(Dispatchers.IO) { decodePhoto(file, 1920) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { failed = true }
            }
            val image = bitmap
            if (image == null) LinearWavyProgressIndicator() else {
                var scale by remember { mutableFloatStateOf(1f) }
                var offset by remember { mutableStateOf(Offset.Zero) }
                Image(image.asImageBitmap(), spec.kind.title(), Modifier.fillMaxWidth().heightIn(max = 360.dp)
                    .clipToBounds().pointerInput(file) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 4f)
                            val dx = (scale - 1) * size.width / 2
                            val dy = (scale - 1) * size.height / 2
                            offset = Offset((offset.x + pan.x).coerceIn(-dx, dx), (offset.y + pan.y).coerceIn(-dy, dy))
                        }
                    }.graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y))
            }
        }
        MediaKind.Video -> if (spec.extra.gif) GifPlayer(file, Modifier.fillMaxWidth().height(220.dp)) { failed = true } else {
            var player by remember { mutableStateOf<VideoView?>(null) }
            AndroidView(modifier = Modifier.fillMaxWidth().height(220.dp), factory = { context ->
                VideoView(context).also { view ->
                    player = view
                    view.setMediaController(MediaController(context))
                    view.setOnErrorListener { _, _, _ -> failed = true; true }
                    view.setOnPreparedListener { view.seekTo(1) }
                    view.setVideoPath(file.path)
                }
            }, onRelease = { it.stopPlayback() })
            LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player?.pause() }
            TextButton({ player?.let { if (it.isPlaying) it.pause() else it.start() } }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.media_toggle))
            }
        }
        MediaKind.Audio, MediaKind.Voice -> {
            val context = LocalContext.current
            val playback by VoicePlayback.state.collectAsStateWithLifecycle()
            DisposableEffect(file) { onDispose { if (VoicePlayback.state.value?.key == file.path) VoicePlayback.stop() } }
            val scheme = MaterialTheme.colorScheme
            Box(Modifier.background(scheme.surfaceContainerHigh, RoundedCornerShape(WhatsYapRadius.XXLarge)).padding(12.dp)) {
                VoiceTile(spec, DownloadState.Ready, false, playback?.takeIf { it.key == file.path },
                    VoiceColors(scheme.primary, scheme.onPrimary, scheme.onSurface, scheme.onSurfaceVariant),
                    onPlay = { VoicePlayback.toggle(context, file.path, spec.seconds, file) { failed = true } }, {}, {})
            }
        }
        MediaKind.Document -> Text(spec.mime.ifBlank { "application/octet-stream" }, maxLines = 2)
    }
}

internal fun decodePhoto(file: File, maxSide: Int): Bitmap {
    if (Build.VERSION.SDK_INT >= 28) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val longest = maxOf(info.size.width, info.size.height)
            val factor = minOf(1.0, maxSide.toDouble() / longest)
            decoder.setTargetSize((info.size.width * factor).toInt().coerceAtLeast(1),
                (info.size.height * factor).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    require(bounds.outWidth > 0 && bounds.outHeight > 0)
    while (maxOf(bounds.outWidth, bounds.outHeight) / bounds.inSampleSize.coerceAtLeast(1) > maxSide)
        bounds.inSampleSize = bounds.inSampleSize.coerceAtLeast(1) * 2
    bounds.inJustDecodeBounds = false
    return requireNotNull(BitmapFactory.decodeFile(file.path, bounds))
}
