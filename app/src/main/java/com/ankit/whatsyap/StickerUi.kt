@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package com.ankit.whatsyap

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.os.Build
import android.widget.ImageView
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import kotlinx.coroutines.*

private enum class StickerTab(val title: Int) { All(R.string.stickers_all), Favourites(R.string.stickers_favourites), Gifs(R.string.stickers_gifs) }

@Composable
internal fun StickerSheet(account: String, writer: () -> AccountWriter?, media: MediaActions, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(StickerTab.All) }
    var making by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf(false) }
    val revision by Stickers.changes.collectAsStateWithLifecycle()
    val stickers by produceState<List<Sticker>?>(null, revision) { value = Stickers.all(context) }
    val gifs by produceState<List<Message>?>(null, account) { value = writer()?.store?.gifs().orEmpty().distinctBy { it.media?.preview } }
    val pickGif = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { media.receive(listOf(uri)); dismiss() }
    }
    /** The sheet closes when the copy is ready, because it owns the work until then. */
    fun send(copy: suspend () -> Pair<File, MediaSpec>) {
        if (busy) return
        busy = true
        problem = false
        scope.launch {
            try {
                val (file, spec) = copy()
                media.send(file, spec)
                dismiss()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { problem = true }
            finally { busy = false }
        }
    }
    if (making) return StickerMaker { making = false }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = LocalWaColors.current.elevatedBar) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                StickerTab.entries.forEachIndexed { index, item ->
                    ToggleButton(tab == item, { tab = item }, Modifier.weight(1f).semantics { role = Role.RadioButton }, shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        StickerTab.entries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }) { Text(stringResource(item.title), maxLines = 1) }
                }
            }
            if (problem) Text(stringResource(R.string.media_queue_error), color = MaterialTheme.colorScheme.error)
            val shown = stickers?.filter { tab == StickerTab.All || it.favourite }
            LazyVerticalGrid(GridCells.Adaptive(if (tab == StickerTab.Gifs) 128.dp else 80.dp), Modifier.fillMaxWidth().heightIn(min = 280.dp, max = 460.dp),
                contentPadding = PaddingValues(bottom = 28.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (tab == StickerTab.Gifs) {
                    item { AddTile(Icons.Rounded.Gif, R.string.stickers_gif_pick) { optionalWork("gif picker") { pickGif.launch(arrayOf("image/gif", "video/*")) } } }
                    items(gifs.orEmpty(), key = { it.chatId + "/" + it.id }, contentType = { "gif" }) { gif ->
                        Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(WhatsYapRadius.Large)).background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .combinedClickable(enabled = !busy, role = Role.Button, onClickLabel = stringResource(R.string.stickers_send)) {
                                send {
                                    val (file, spec) = MediaFiles(context.applicationContext, account).copyOf(requireNotNull(writer()), gif)
                                    file to spec.copy(caption = "")
                                }
                            }) { MediaThumbnail(requireNotNull(gif.media), Modifier.fillMaxSize(), ContentScale.Crop) }
                    }
                } else {
                    if (tab == StickerTab.All) item { AddTile(Icons.Rounded.Add, R.string.stickers_make) { making = true } }
                    items(shown.orEmpty(), key = { it.file.name }, contentType = { "sticker" }) { sticker ->
                        StickerCell(sticker, !busy, { scope.launch { Stickers.favourite(sticker) } }, { scope.launch { Stickers.delete(sticker) } }) {
                            send { Stickers.stage(context.applicationContext, sticker) }
                        }
                    }
                }
                val hint = when {
                    tab == StickerTab.Gifs && gifs?.isEmpty() == true -> R.string.stickers_gifs_empty
                    tab != StickerTab.Gifs && shown?.isEmpty() == true -> R.string.stickers_empty
                    else -> null
                }
                if (hint != null) item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                    Text(stringResource(hint), Modifier.fillMaxWidth().padding(24.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun AddTile(icon: ImageVector, label: Int, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick, Modifier.aspectRatio(1f), shape = RoundedCornerShape(WhatsYapRadius.Large), color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
        Column(Modifier.padding(4.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Icon(icon, null)
            Text(stringResource(label), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 2)
        }
    }
}

@Composable
private fun StickerCell(sticker: Sticker, enabled: Boolean, favourite: () -> Unit, delete: () -> Unit, send: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val name = stringResource(R.string.note_sticker)
    val more = stringResource(R.string.home_menu)
    Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(WhatsYapRadius.Large))
        .combinedClickable(enabled = enabled, role = Role.Button, onClickLabel = stringResource(R.string.stickers_send), onLongClickLabel = more,
            onLongClick = { menu = true }, onClick = send).semantics { contentDescription = name }) {
        StickerImage(sticker.file, Modifier.fillMaxSize().padding(4.dp), side = 192)
        val badge = Modifier.size(18.dp)
        if (sticker.favourite) Icon(Icons.Rounded.Star, stringResource(R.string.stickers_favourites), badge.align(Alignment.TopEnd), tint = MaterialTheme.colorScheme.primary)
        if (sticker.sound) Icon(Icons.AutoMirrored.Rounded.VolumeUp, stringResource(R.string.stickers_sound), badge.align(Alignment.BottomEnd), tint = MaterialTheme.colorScheme.primary)
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text(stringResource(if (sticker.favourite) R.string.stickers_unfavourite else R.string.stickers_favourite)) },
                { menu = false; favourite() }, leadingIcon = { Icon(if (sticker.favourite) Icons.Rounded.StarOutline else Icons.Rounded.Star, null) })
            DropdownMenuItem({ Text(stringResource(R.string.stickers_delete)) }, { menu = false; delete() }, leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null) })
        }
    }
}

/** An animated sticker moves a few times and then rests. A new [round] starts it again. */
@Composable
internal fun StickerImage(file: File, modifier: Modifier, side: Int = STICKER_SIDE, round: Int = 0) {
    val picture by produceState<Drawable?>(null, file, side) {
        value = withContext(Dispatchers.IO) {
            try {
                if (Build.VERSION.SDK_INT < 28) android.graphics.drawable.BitmapDrawable(null as android.content.res.Resources?, decodePhoto(file, side))
                else ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val factor = minOf(1f, side.toFloat() / maxOf(info.size.width, info.size.height))
                    decoder.setTargetSize((info.size.width * factor).toInt().coerceAtLeast(1), (info.size.height * factor).toInt().coerceAtLeast(1))
                }
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        }
    }
    val drawable = picture ?: return
    LaunchedEffect(drawable, round) {
        if (Build.VERSION.SDK_INT >= 28 && drawable is AnimatedImageDrawable && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            drawable.stop()
            drawable.repeatCount = 3
            drawable.start()
        }
    }
    AndroidView({ ImageView(it).apply { scaleType = ImageView.ScaleType.FIT_CENTER; importantForAccessibility = ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO } },
        modifier, update = { if (it.drawable !== drawable) it.setImageDrawable(drawable) }, onRelease = { it.setImageDrawable(null) })
}

/** A GIF plays by itself, over and over, and never touches the music that is playing. */
@Composable
internal fun GifPlayer(file: File, modifier: Modifier, onError: () -> Unit) {
    AndroidView({ context ->
        VideoView(context).also { view ->
            view.setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)
            view.setOnPreparedListener { it.isLooping = true; it.setVolume(0f, 0f); view.start() }
            view.setOnErrorListener { _, _, _ -> onError(); true }
            view.setVideoPath(file.path)
        }
    }, modifier, onRelease = { it.stopPlayback() })
}

internal const val STICKER_SOUND_MS = 5_000L

/** Shows one finished picture as a sticker, in the shape and with the sound the user likes. */
@Composable
internal fun StickerFinish(picture: Bitmap, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var shape by remember { mutableStateOf(StickerShape.Square) }
    val shaped = remember(picture, shape) { shape.cut(picture) }
    var sound by remember { mutableStateOf<File?>(null) }
    var problem by remember { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    val latest by rememberUpdatedState(sound)
    DisposableEffect(Unit) { onDispose { VoicePlayback.stop(); latest?.delete() } }
    val recorder = remember {
        VoiceRecorder(context.applicationContext, scope, {}, { file, _ -> sound?.delete(); sound = file },
            { problem = R.string.media_record_error }, voice = false, limit = STICKER_SOUND_MS)
    }
    // The limit pauses it, which for a sticker means that it is done.
    LaunchedEffect(recorder.mode) { if (recorder.mode == VoiceRecorder.Mode.Paused) recorder.send() }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { recorder.leave() }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) recorder.start(held = false) else problem = R.string.media_mic_error
    }
    val recording = recorder.mode != VoiceRecorder.Mode.Idle
    ToolSheet(R.string.stickers_make, { if (!saving) dismiss() }) {
        androidx.compose.foundation.Image(shaped.asImageBitmap(), stringResource(R.string.note_sticker),
            Modifier.size(200.dp).align(Alignment.CenterHorizontally))
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
            StickerShape.entries.forEach { item ->
                val label = stringResource(item.title)
                FilledTonalIconToggleButton(shape == item, { shape = item }, modifier = Modifier.size(48.dp), shapes = IconButtonDefaults.toggleableShapes()) {
                    Icon(item.icon, label)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            FilledTonalButton({
                problem = null
                when {
                    recording -> if (!recorder.send()) problem = R.string.media_record_error
                    context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED ->
                        recorder.start(held = false)
                    else -> microphone.launch(android.Manifest.permission.RECORD_AUDIO)
                }
            }, modifier = Modifier.weight(1f).heightIn(min = 48.dp), enabled = !saving, shapes = ButtonDefaults.shapes()) {
                Icon(if (recording) Icons.Rounded.Stop else Icons.Rounded.Mic, null)
                Spacer(Modifier.width(8.dp))
                Text(if (recording) mediaTime(recorder.seconds) else stringResource(if (sound == null) R.string.stickers_sound_add else R.string.stickers_sound_again))
            }
            sound?.takeIf { !recording }?.let { file ->
                IconButton({ VoicePlayback.toggle(context, file.path, 0, file) { problem = R.string.media_preview_error } }, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Rounded.PlayArrow, stringResource(R.string.media_play))
                }
                IconButton({ VoicePlayback.stop(); file.delete(); sound = null }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.stickers_sound_remove)) }
            }
        }
        problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        SheetAction(R.string.stickers_save, !saving && !recording) {
            saving = true
            scope.launch {
                try {
                    Stickers.make(context.applicationContext, shaped, sound)
                    dismiss()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { problem = R.string.media_prepare_error }
                finally { saving = false }
            }
        }
    }
}

/** Photo, editor, then the finishing touches. */
@Composable
private fun StickerMaker(dismiss: () -> Unit) {
    KeepOrientation()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf<Bitmap?>(null) }
    var picture by remember { mutableStateOf<Bitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) dismiss() else scope.launch {
            try { source = readPicture(context.applicationContext, uri) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true }
        }
    }
    LaunchedEffect(Unit) {
        try { pick.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        catch (_: android.content.ActivityNotFoundException) { failed = true }
    }
    val loaded = source
    val done = picture
    when {
        failed -> AlertDialog(dismiss, { TextButton(dismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.common_ok)) } }, text = { Text(stringResource(R.string.media_prepare_error)) })
        done != null -> StickerFinish(done, dismiss)
        loaded != null -> PhotoEditor(loaded, square = true, dismiss) { picture = it }
    }
}

/** Keeps what is see-through, which a JPEG would lose. */
private suspend fun readPicture(context: android.content.Context, uri: android.net.Uri): Bitmap = withContext(Dispatchers.IO) {
    val copy = File.createTempFile("pick-", ".part", context.cacheDir)
    try {
        requireNotNull(context.contentResolver.openInputStream(uri)).use { input -> copy.outputStream().use { copyLimited(input, it) } }
        decodePhoto(copy, 1280)
    } finally { copy.delete() }
}
