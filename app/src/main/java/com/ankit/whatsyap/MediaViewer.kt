package com.ankit.whatsyap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaPlayer
import android.os.Build
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

@Composable
internal fun MediaTile(
    account: String, message: Message, onLongPress: () -> Unit,
    view: () -> Unit, saveCopy: () -> Unit, writer: () -> AccountWriter?,
) {
    val spec = message.media ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val files = remember(account) { MediaFiles(context.applicationContext, account) }
    val state by remember(files, message.chatId, message.id, spec) { files.observe(message) }
        .collectAsStateWithLifecycle(DownloadState.Missing)
    var opened by remember(account, message.id, spec) { mutableStateOf<File?>(null) }
    var busy by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf(false) }
    var played by androidx.compose.runtime.saveable.rememberSaveable(account, message.id) { mutableStateOf(false) }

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
                    if (opened != null) snapshotFlow { opened }.first { it == null }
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
        confirmButton = { TextButton({ documentError = false; saveCopy() }) { Text(stringResource(R.string.media_save)) } },
        dismissButton = { TextButton({ documentError = false }) { Text(stringResource(R.string.close)) } },
    )
    val target = remember(files, message.chatId, message.id, spec) { files.file(message) }
    MediaSample(spec, target, state, error,
        onTap = {
            val show = state == DownloadState.Ready || spec.kind == MediaKind.Voice
            if (show && spec.kind.visual) view()
            else load { source, owner ->
                if (!show || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@load
                if (open == null) opened = source
                else {
                    val preview = DocumentPreview(context.applicationContext)
                    try {
                        val intent = preview.prepare(source, spec)
                        files.checkCurrent(owner, message)
                        if (owner === writer() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            reading = true
                            open.launch(intent)
                            snapshotFlow { reading }.first { !it }
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { documentError = true }
                    finally { reading = false; preview.close() }
                }
            }
        },
        onCancel = { files.cancel(message); busy?.cancel() }, onLongPress = onLongPress)
    if (error) Text(stringResource(R.string.media_fetch_error), style = MaterialTheme.typography.bodySmall)
    opened?.let { file ->
        AlertDialog(onDismissRequest = { opened = null },
            title = { Text(spec.title(context), maxLines = 3) },
            text = {
                MediaPreview(file, spec, playVoice = spec.kind == MediaKind.Voice) {
                    if (!played && spec.kind == MediaKind.Voice && !message.mine) {
                        played = true
                        scope.launch {
                            val sender = if (message.chatId.endsWith("@g.us")) message.author else ""
                            writer()?.signals?.signal(message.chatId, ChatAction.Played, sender, message.id)
                        }
                    }
                }
            },
            dismissButton = {
                TextButton({ opened = null; saveCopy() }) { Text(stringResource(R.string.media_save)) }
            },
            confirmButton = { TextButton({ opened = null }) { Text(stringResource(R.string.close)) } })
    }
}

@Composable
internal fun MediaPreview(file: File, spec: MediaSpec, playVoice: Boolean = false, onPlayed: () -> Unit) {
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
            if (image == null) LinearProgressIndicator() else {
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
        MediaKind.Video -> {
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
            TextButton({ player?.let { if (it.isPlaying) it.pause() else it.start() } }) {
                Text(stringResource(R.string.media_toggle))
            }
        }
        MediaKind.Audio, MediaKind.Voice -> VoicePlayer(file, playVoice, onPlayed) { failed = true }
        MediaKind.Document -> Text(spec.mime.ifBlank { "application/octet-stream" }, maxLines = 2)
    }
}

@Composable
private fun VoicePlayer(file: File, playVoice: Boolean, onPlayed: () -> Unit, onError: () -> Unit) {
    val player = remember(file) { MediaPlayer() }
    var duration by remember { mutableIntStateOf(0) }
    var position by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var speed by androidx.compose.runtime.saveable.rememberSaveable { mutableFloatStateOf(1f) }
    // Setting a speed also starts a paused player, so only ever touch one that is playing.
    fun applySpeed() {
        if (speed != 1f || player.playbackParams.speed != 1f)
            runCatching { player.playbackParams = player.playbackParams.setSpeed(speed) }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var startOnReady by remember(file) { mutableStateOf(playVoice) }
    DisposableEffect(player) {
        player.setOnPreparedListener {
            if (it.duration > 0) {
                duration = it.duration
                if (startOnReady && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    try {
                        it.start()
                        applySpeed()
                        playing = true
                        onPlayed()
                    } catch (_: IllegalStateException) { onError() }
                }
            } else onError()
        }
        player.setOnCompletionListener { playing = false; position = 0; it.seekTo(0) }
        player.setOnErrorListener { _, _, _ -> onError(); true }
        try {
            player.setDataSource(file.path)
            player.prepareAsync()
        } catch (_: Exception) { onError() }
        onDispose { player.release() }
    }
    fun pause() {
        if (playing) {
            playing = false
            runCatching { player.pause() }.onFailure { onError() }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { startOnReady = false; pause() }
    LaunchedEffect(playing) {
        while (playing) {
            position = runCatching { player.currentPosition }.getOrDefault(0)
            delay(250)
        }
    }
    Column {
        Slider(position.toFloat(), {
            position = it.toInt()
            runCatching { player.seekTo(position) }.onFailure { onError() }
        },
            enabled = duration > 0, valueRange = 0f..duration.coerceAtLeast(1).toFloat())
        val speedLabel = stringResource(R.string.voice_speed)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({
            if (playing) pause() else try {
                player.start()
                applySpeed()
                playing = true
                onPlayed()
            } catch (_: Exception) { onError() }
        }, enabled = duration > 0) {
            Text(stringResource(if (playing) R.string.media_pause else R.string.media_play) + " · " + mediaTime(position / 1000))
        }
        FilledTonalButton({
            speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; else -> 1f }
            if (playing) applySpeed()
        }, Modifier.semantics { contentDescription = speedLabel }) {
            Text(if (speed == 1.5f) "1.5×" else "${speed.toInt()}×")
        }
        }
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
