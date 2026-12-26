package com.ankit.whatsyap

import android.Manifest
import android.content.Context
import android.net.Uri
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
    val voice: VoiceRecorder,
    /** Asks for the microphone when it is still missing. */
    val canRecord: () -> Boolean,
    val receive: (List<Uri>) -> Unit,
    /** Sends one finished file right away, for example a sticker. */
    val send: (File, MediaSpec) -> Unit,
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
    onQueued: (String?) -> Unit, onRecording: (Boolean) -> Unit, tools: ((ChatTool) -> Unit)? = null, writer: () -> AccountWriter?,
): MediaActions {
    val context = LocalContext.current
    val words = androidx.compose.ui.platform.LocalResources.current
    val files = remember(account.id) { MediaFiles(context.applicationContext, account.id) }
    val scope = rememberCoroutineScope()
    var picker by remember { mutableStateOf(false) }
    var photoQuality by rememberSaveable { mutableStateOf(PhotoQuality.Hd) }
    var selectedReply by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCameraPath by rememberSaveable { mutableStateOf<String?>(null) }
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

    if (staged.isNotEmpty() || busy != null) KeepOrientation()

    val latestReply by rememberUpdatedState(reply?.takeIf { it == quoted?.id && quoted.canQuoteLive() })
    val latestQueued by rememberUpdatedState(onQueued)
    suspend fun queue(file: File, spec: MediaSpec) {
        val target = requireNotNull(writer())
        check(target.account.id == account.id)
        val replyId = latestReply
        target.writeOutgoing(chat.id) { files.queue(this, chat.id, file, spec, replyId) }
        latestQueued(replyId)
    }
    val voice = remember(files) {
        VoiceRecorder(context.applicationContext, scope, onRecording, onReady = ::queue, onError = { error = R.string.media_record_error })
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { voice.leave() }

    fun isIdle(): Boolean = busy == null && staged.isEmpty() && !sending && voice.mode == VoiceRecorder.Mode.Idle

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
        // The finger is long gone by now, so the next press records.
        if (!granted) error = R.string.media_mic_error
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
            tools = tools,
            onDismiss = { picker = false },
        )
    }

    if (busy != null && staged.isEmpty()) {
        AlertDialog(
            onDismissRequest = { busy?.cancel() },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    preparing?.let { (current, total) ->
                        if (total > 1) Text(stringResource(R.string.media_preparing_progress, current, total))
                    }
                    LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton({ busy?.cancel() }, shapes = ButtonDefaults.shapes()) { Text(stringResource(android.R.string.cancel)) }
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
            onEdit = { id, edited ->
                staged = staged.map { if (it.id == id) edited(it) else it }
            },
            onDismiss = { clearStaged() },
            onSend = { captionSnapshot ->
                if (sending || staged.isEmpty()) return@AttachmentPreviewSheet
                sending = true
                val snapshot = staged.asAlbum()
                val replyId = validReply
                scope.launch {
                    val remaining = snapshot.toMutableList()
                    var queuedAny = false
                    try {
                        val target = requireNotNull(writer())
                        check(target.account.id == account.id)
                        snapshot.forEachIndexed { index, item ->
                            if (item.spec.extra.gif) muteVideo(context.applicationContext, item.file)
                            val readySpec = item.spec.copy(caption = captionSnapshot[item.id].orEmpty().trim(), size = item.file.length())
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
            confirmButton = { TextButton({ error = null }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.common_ok)) } },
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
        voice = voice,
        canRecord = {
            val granted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted && isIdle()) mic.launch(Manifest.permission.RECORD_AUDIO)
            granted && isIdle()
        },
        receive = { uris ->
            if (uris.isNotEmpty() && isIdle()) {
                selectedReply = reply
                stageUris(uris, requested = null)
            }
        },
        send = { file, spec ->
            scope.launch {
                try { queue(file, spec) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = R.string.media_queue_error }
                finally { withContext(NonCancellable + Dispatchers.IO) { file.delete(); MediaExtra.soundFile(file).delete() } }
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
