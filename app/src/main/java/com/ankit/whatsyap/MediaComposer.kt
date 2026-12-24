package com.ankit.whatsyap

import android.Manifest
import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.io.File
import kotlinx.coroutines.*

internal class MediaActions(
    val attach: () -> Unit,
    val camera: () -> Unit,
    val record: () -> Unit,
    val receive: (List<Uri>) -> Unit,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberMediaPasteReceiver(
    media: MediaActions?,
    enabled: Boolean,
): ReceiveContentListener {
    val allow by rememberUpdatedState(enabled && media != null)
    return remember(media) {
        ReceiveContentListener { transferable ->
            if (!allow || !transferable.hasMediaType(MediaType.Image)) {
                return@ReceiveContentListener transferable
            }
            val uris = mutableListOf<Uri>()
            val remaining = transferable.consume { item ->
                val uri = item.uri
                if (uri != null && uri.scheme == "content") { uris += uri; true } else false
            }
            if (uris.isNotEmpty()) media?.receive?.invoke(uris)
            remaining
        }
    }
}

@Composable
internal fun rememberMediaComposer(
    account: Account, chat: Chat, contacts: ContactBook, reply: String?, quoted: Message?,
    onQueued: (String?) -> Unit, onRecording: (Boolean) -> Unit, writer: () -> AccountWriter?,
): MediaActions {
    val context = LocalContext.current
    val words = androidx.compose.ui.platform.LocalResources.current
    val files = remember(account.id) { MediaFiles(context.applicationContext, account.id) }
    val scope = rememberCoroutineScope()
    var picker by remember { mutableStateOf(false) }
    var photoQuality by rememberSaveable { mutableStateOf(PhotoQuality.Hd) }
    var selectedReply by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCameraPath by rememberSaveable { mutableStateOf<String?>(null) }
    var recording by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<Job?>(null) }
    var preparing by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var staged by remember { mutableStateOf<List<StagedAttachment>>(emptyList()) }
    var skippedCount by remember { mutableIntStateOf(0) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }

    val latestStaged = rememberUpdatedState(staged)
    DisposableEffect(Unit) {
        onDispose { latestStaged.value.forEach { it.file.delete() } }
    }

    fun isIdle(): Boolean = busy == null && staged.isEmpty() && !sending && !recording

    fun clearStaged() {
        if (sending) return
        staged.forEach { it.file.delete() }
        staged = emptyList()
        skippedCount = 0
    }

    fun stageUris(uris: List<Uri>, requested: MediaKind?, cleanupFile: File? = null) {
        if (uris.isEmpty() || !isIdle()) {
            cleanupFile?.delete()
            return
        }
        val limited = uris.take(MAX_ATTACHMENTS_BATCH)
        val quality = photoQuality
        busy = scope.launch {
            val ready = mutableListOf<StagedAttachment>()
            var skipped = 0
            try {
                limited.forEachIndexed { index, uri ->
                    preparing = (index + 1) to limited.size
                    try {
                        ready += files.stageAttachment(uri, requested, quality)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        skipped++
                    }
                }
                if (ready.isNotEmpty()) {
                    skippedCount = skipped
                    staged = ready
                } else {
                    error = R.string.media_prepare_error
                }
            } catch (e: CancellationException) {
                ready.forEach { it.file.delete() }
                throw e
            } finally {
                cleanupFile?.delete()
                preparing = null
                busy = null
            }
        }
    }

    fun handleCameraResult(captured: Boolean, kind: MediaKind) {
        val file = cameraCaptureFile(context.applicationContext, pendingCameraPath)
        pendingCameraPath = null
        if (!captured || file == null || !file.isFile || file.length() <= 0) {
            file?.delete()
            return
        }
        val uri = try {
            androidx.core.content.FileProvider.getUriForFile(
                context.applicationContext,
                "${context.packageName}.documents",
                file,
            )
        } catch (_: Exception) {
            file.delete()
            error = R.string.media_prepare_error
            return
        }
        stageUris(listOf(uri), requested = kind, cleanupFile = file)
    }

    val pickVisualMedia = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_ATTACHMENTS_BATCH),
    ) { uris -> if (uris.isNotEmpty()) stageUris(uris, requested = null) }
    val pickDocuments = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) stageUris(uris, requested = MediaKind.Document)
    }
    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) stageUris(uris, requested = MediaKind.Audio)
    }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { captured ->
        handleCameraResult(captured, MediaKind.Photo)
    }
    val captureVideo = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { captured ->
        handleCameraResult(captured, MediaKind.Video)
    }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            if (isIdle()) recording = true
        } else {
            error = R.string.media_mic_error
        }
    }

    fun launchCamera(video: Boolean) {
        if (!isIdle()) return
        cameraCaptureFile(context.applicationContext, pendingCameraPath)?.delete()
        pendingCameraPath = null
        val (file, uri) = try {
            createCameraCaptureTarget(context.applicationContext, video)
        } catch (_: Exception) {
            error = R.string.media_camera_error
            return
        }
        pendingCameraPath = file.path
        try {
            if (video) captureVideo.launch(uri) else takePhoto.launch(uri)
        } catch (_: Exception) {
            file.delete()
            pendingCameraPath = null
            error = R.string.media_camera_error
        }
    }

    if (picker) {
        AttachmentPickerSheet(
            photoQuality = photoQuality,
            onPhotoQualityChange = { photoQuality = it },
            onGallery = {
                try {
                    pickVisualMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                } catch (_: Exception) {
                    error = R.string.media_prepare_error
                }
            },
            onTakePhoto = { launchCamera(video = false) },
            onRecordVideo = { launchCamera(video = true) },
            onDocument = {
                try {
                    pickDocuments.launch(arrayOf("*/*"))
                } catch (_: Exception) {
                    error = R.string.media_prepare_error
                }
            },
            onAudio = {
                try {
                    pickAudio.launch(arrayOf("audio/*"))
                } catch (_: Exception) {
                    error = R.string.media_prepare_error
                }
            },
            onDismiss = { picker = false },
        )
    }

    if (recording) {
        RecordingDialog(context, onRecording, onCancel = { recording = false }) { result ->
            recording = false
            if (result != null) {
                skippedCount = 0
                staged = listOf(StagedAttachment(file = result.first, spec = result.second))
            } else {
                error = R.string.media_record_error
            }
        }
    }

    if (busy != null && staged.isEmpty()) {
        AlertDialog(
            onDismissRequest = { busy?.cancel() },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    preparing?.let { (current, total) ->
                        if (total > 1) Text(stringResource(R.string.media_preparing_progress, current, total))
                    }
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton({ busy?.cancel() }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }

    if (staged.isNotEmpty()) {
        val validReply = selectedReply?.takeIf { it == quoted?.id && quoted.canQuoteLive() }
        AttachmentPreviewSheet(
            recipientTitle = contacts.displayChatTitle(chat),
            accountLabel = account.label,
            items = staged,
            skippedCount = skippedCount,
            quotedSender = validReply?.let { quoted?.author?.let(contacts::displaySender) },
            quotedText = validReply?.let { quoted?.let { words.messageWords(it, contacts) } },
            sending = sending,
            onRemove = { id ->
                if (sending) return@AttachmentPreviewSheet
                staged.find { it.id == id }?.file?.delete()
                staged = staged.filterNot { it.id == id }
                if (staged.isEmpty()) skippedCount = 0
            },
            onDismiss = { clearStaged() },
            onSend = { captionSnapshot ->
                if (sending || staged.isEmpty()) return@AttachmentPreviewSheet
                sending = true
                val snapshot = staged
                val replyId = validReply
                scope.launch {
                    val remaining = snapshot.toMutableList()
                    var queuedAny = false
                    try {
                        val target = requireNotNull(writer())
                        check(target.account.id == account.id)
                        snapshot.forEachIndexed { index, item ->
                            val readySpec = item.spec.copy(caption = captionSnapshot[item.id].orEmpty().trim())
                            val itemReply = if (index == 0) replyId else null
                            target.writeOutgoing(chat.id) { files.queue(this, chat.id, item.file, readySpec, itemReply) }
                            queuedAny = true
                            remaining.remove(item)
                            staged = remaining.toList()
                        }
                        skippedCount = 0
                        onQueued(replyId)
                    } catch (e: CancellationException) {
                        remaining.forEach { it.file.delete() }
                        throw e
                    } catch (_: Exception) {
                        remaining.forEach { it.file.delete() }
                        staged = emptyList()
                        skippedCount = 0
                        if (queuedAny) onQueued(replyId)
                        error = R.string.media_queue_error
                    } finally {
                        sending = false
                    }
                }
            },
        )
    }

    error?.let { reason ->
        AlertDialog(
            onDismissRequest = { error = null },
            text = { Text(stringResource(reason)) },
            confirmButton = { TextButton({ error = null }) { Text(stringResource(R.string.common_ok)) } },
        )
    }

    return MediaActions(
        attach = {
            if (isIdle()) {
                selectedReply = reply
                picker = true
            }
        },
        camera = {
            if (isIdle()) {
                selectedReply = reply
                launchCamera(video = false)
            }
        },
        record = {
            if (isIdle()) {
                selectedReply = reply
                mic.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        receive = { uris ->
            if (uris.isNotEmpty() && isIdle()) {
                selectedReply = reply
                stageUris(uris, requested = null)
            }
        },
    )
}

@Composable
internal fun MediaKind.title() = stringResource(when (this) {
    MediaKind.Photo -> R.string.media_photo
    MediaKind.Video -> R.string.media_video
    MediaKind.Document -> R.string.media_document
    MediaKind.Voice -> R.string.media_voice
    MediaKind.Audio -> R.string.media_audio
    MediaKind.Sticker -> R.string.note_sticker
})

@Composable
internal fun MediaSpec.title(context: Context) =
    (if (kind == MediaKind.Document) name else kind.title()) + " · " +
        Formatter.formatShortFileSize(context, size) + if (seconds > 0) " · " + mediaTime(seconds) else ""

internal fun mediaTime(seconds: Int) = "%d:%02d".format(seconds / 60, seconds % 60)

@Composable
private fun RecordingDialog(context: Context, onRecording: (Boolean) -> Unit, onCancel: () -> Unit, done: (Pair<File, MediaSpec>?) -> Unit) {
    val stop = remember { CompletableDeferred<Unit>() }
    var started by remember { mutableLongStateOf(0) }
    var seconds by remember { mutableIntStateOf(0) }
    // The recomposer can be paused while backgrounded. Stop the recorder directly.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        stop.cancel()
        onCancel()
    }
    LaunchedEffect(Unit) {
        var file: File? = null
        try {
            val result = withContext(Dispatchers.IO) {
                val tmp = File.createTempFile("voice-", ".part", context.cacheDir)
                file = tmp
                recordVoice(context, tmp, stop) { started = android.os.SystemClock.elapsedRealtime() }
            }
            done(result)
            file = null
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { done(null) }
        finally { file?.delete() }
    }
    if (started > 0) DisposableEffect(Unit) {
        onRecording(true)
        onDispose { onRecording(false) }
    }
    LaunchedEffect(started) {
        while (started > 0 && !stop.isCompleted) {
            seconds = ((android.os.SystemClock.elapsedRealtime() - started) / 1000).toInt()
            delay(200)
        }
    }
    AlertDialog(onDismissRequest = onCancel, title = { Text(stringResource(R.string.peer_recording)) },
        text = { Text(mediaTime(seconds), style = MaterialTheme.typography.headlineLarge) },
        confirmButton = {
            Button({ stop.complete(Unit) }, enabled = seconds >= 1) { Text(stringResource(R.string.media_stop)) }
        },
        dismissButton = { TextButton(onCancel) { Text(stringResource(android.R.string.cancel)) } })
}

// Called on IO. On older devices the same fallback as V1 produces a regular AAC attachment.
@Suppress("DEPRECATION")
internal suspend fun recordVoice(context: Context, file: File, stop: Deferred<Unit>, started: () -> Unit): Pair<File, MediaSpec> {
    fun start(opus: Boolean): MediaRecorder {
        val recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        try {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            if (opus && Build.VERSION.SDK_INT >= 29) {
                recorder.setOutputFormat(MediaRecorder.OutputFormat.OGG)
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            } else {
                recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            }
            recorder.setAudioChannels(1)
            recorder.setAudioSamplingRate(48000)
            recorder.setAudioEncodingBitRate(if (opus) 32000 else 64000)
            recorder.setOutputFile(file)
            recorder.prepare()
            recorder.start()
            return recorder
        } catch (e: Exception) {
            recorder.release()
            throw e
        }
    }
    var opus = Build.VERSION.SDK_INT >= 29
    val recorder = try { start(opus) } catch (e: Exception) {
        if (!opus || e is SecurityException) throw e
        opus = false
        start(false)
    }
    val since = android.os.SystemClock.elapsedRealtime()
    val peaks = ArrayList<Int>()
    try {
        started()
        withTimeoutOrNull(600_000) {
            while (!stop.isCompleted) {
                delay(100)
                if (opus) peaks.add(recorder.maxAmplitude)
            }
            stop.await() // Propagate background cancellation before publishing the clip.
        }
        recorder.stop()
    } finally { recorder.release() }
    val seconds = ((android.os.SystemClock.elapsedRealtime() - since) / 1000).toInt()
    require(seconds > 0 && file.length() in 1..MEDIA_LIMIT)
    return file to if (opus) MediaSpec(MediaKind.Voice, "audio/ogg; codecs=opus", "voice.ogg", file.length(), seconds, preview = waveform(peaks))
        else MediaSpec(MediaKind.Audio, "audio/mp4", "recording.m4a", file.length(), seconds)
}
