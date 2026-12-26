@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import android.graphics.Bitmap
import android.widget.VideoView
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.*

internal val MediaKind.visual get() = this == MediaKind.Photo || this == MediaKind.Video

internal fun galleryItems(history: List<Message>, now: Long) = history.asReversed().filter {
    !it.revoked && it.media?.kind?.visual == true && (it.expiresAt ?: Long.MAX_VALUE) > now
}

@Composable
internal fun MediaGallery(
    account: String, chat: Chat, contacts: ContactBook = ContactBook.Empty, history: List<Message>?, currentId: String,
    writer: () -> AccountWriter?, select: (String?) -> Unit, save: (Message) -> Unit,
) {
    // A restored selection is valid until the first database emission proves otherwise.
    if (history == null) return
    val pages = remember(history) { galleryItems(history, SystemClock.now()) }
    val start = remember(pages, currentId) { pages.indexOfFirst { it.id == currentId } }
    if (start < 0) {
        LaunchedEffect(currentId) { select(null) }
        return
    }
    val context = LocalContext.current
    val files = remember(account) { MediaFiles(context.applicationContext, account) }
    val pager = rememberPagerState(initialPage = start) { pages.size }
    val item = pages.getOrNull(pager.currentPage) ?: pages[start]
    var controls by remember { mutableStateOf(true) }
    var zoomed by remember(item.id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    LaunchedEffect(item.id, pager.isScrollInProgress) {
        if (!pager.isScrollInProgress) select(item.id)
    }
    Dialog(onDismissRequest = { select(null) }, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
    )) {
        val shade = Color.Black.copy(alpha = .7f)
        Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            HorizontalPager(pager, Modifier.fillMaxSize(), key = { pages[it].id },
                userScrollEnabled = !zoomed) { index ->
                val row = pages[index]
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (index == pager.currentPage) {
                        GalleryPage(files, row, writer, controls, { controls = !controls }, { zoomed = it })
                    } else {
                        MediaThumbnail(requireNotNull(row.media), Modifier.fillMaxSize())
                    }
                }
            }
            AnimatedVisibility(controls, enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()), exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec())) {
                Row(Modifier.fillMaxWidth().background(shade).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ select(null) }, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.full_screen_status_viewer_back), tint = Color.White)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(when {
                            item.mine -> stringResource(R.string.nav_you)
                            chat.groupChat -> contacts.displaySender(item.author)
                            else -> contacts.displayChatTitle(chat)
                        }, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(remember(item.time) {
                            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(item.time))
                        }, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton({ save(item) }, shapes = IconButtonDefaults.shapes(), enabled = !pager.isScrollInProgress) {
                        Icon(Icons.Rounded.Download, stringResource(R.string.media_save), tint = Color.White)
                    }
                    Box {
                        IconButton({ menu = true }, shapes = IconButtonDefaults.shapes(), enabled = !pager.isScrollInProgress) {
                            Icon(Icons.Rounded.MoreVert, stringResource(R.string.home_menu), tint = Color.White)
                        }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.media_save)) },
                                onClick = { menu = false; save(item) },
                                leadingIcon = { Icon(Icons.Rounded.Download, null) },
                            )
                            val caption = item.media?.caption.orEmpty().trim()
                            if (caption.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.ui_git_hub_copy)) },
                                    onClick = {
                                        context.getSystemService(android.content.ClipboardManager::class.java)
                                            ?.setPrimaryClip(android.content.ClipData.newPlainText("WhatsYap", caption))
                                        menu = false
                                    },
                                    leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.media_info)) },
                                onClick = { menu = false; showDetails = true },
                                leadingIcon = { Icon(Icons.Rounded.Info, null) },
                            )
                        }
                    }
                }
            }
            if (showDetails) {
                val spec = item.media
                val sizeLabel = spec?.size?.let { android.text.format.Formatter.formatShortFileSize(context, it) }
                AlertDialog(
                    onDismissRequest = { showDetails = false },
                    title = { Text(stringResource(R.string.media_info)) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                when {
                                    item.mine -> stringResource(R.string.nav_you)
                                    chat.groupChat -> contacts.displaySender(item.author)
                                    else -> contacts.displayChatTitle(chat)
                                },
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(item.time)),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            if (spec != null) {
                                val meta = listOfNotNull(
                                    spec.name.takeIf { it.isNotBlank() },
                                    sizeLabel,
                                    if (spec.width > 0 && spec.height > 0) "${spec.width} × ${spec.height}" else null,
                                ).joinToString(" · ")
                                if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showDetails = false }, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.common_ok))
                        }
                    },
                )
            }
            AnimatedVisibility(controls, Modifier.align(Alignment.BottomCenter), enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()), exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec())) {
                Column(Modifier.fillMaxWidth().background(shade).padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    val caption = item.media?.caption.orEmpty()
                    if (caption.isNotBlank()) Text(caption, color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(R.string.viewer_position, pager.currentPage.coerceAtMost(pages.lastIndex) + 1, pages.size),
                        color = Color.LightGray, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun GalleryPage(
    files: MediaFiles, row: Message, writer: () -> AccountWriter?, controls: Boolean,
    toggle: () -> Unit, zoom: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val spec = requireNotNull(row.media)
    val file = remember(files, row.id, spec) { files.file(row) }
    val state by remember(files, row.id, spec) { files.observe(row) }.collectAsStateWithLifecycle(null)
    var error by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    if (state == DownloadState.Ready) {
        LaunchedEffect(file, spec) {
            try {
                MediaCache.hold(file)
                try {
                    files.checkCurrent(requireNotNull(writer()), row)
                    held = true
                    awaitCancellation()
                } finally { held = false; MediaCache.release(file) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
        }
        if (held) {
            if (spec.kind == MediaKind.Photo) ZoomPhoto(file, toggle, zoom)
            else if (spec.extra.gif) Box(contentAlignment = Alignment.Center) {
                GifPlayer(file, Modifier.aspectRatio(if (spec.width > 0 && spec.height > 0) spec.width.toFloat() / spec.height else 1f)) { error = true; held = false }
                Box(Modifier.matchParentSize().clickable(onClick = toggle))
            } else GalleryVideo(file, spec, controls, toggle)
        } else if (error) Text(stringResource(R.string.media_preview_error), color = Color.White)
    } else if (state != null) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            MediaSample(spec, file, requireNotNull(state), error, onTap = {
                error = false
                scope.launch {
                    try { files.request(requireNotNull(writer()), row) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = true }
                }
            }, onCancel = { files.cancel(row) })
            if (error) Text(stringResource(R.string.media_fetch_error), color = Color.White)
        }
    }
}

@Composable
private fun ZoomPhoto(file: File, toggle: () -> Unit, zoom: (Boolean) -> Unit) {
    var failed by remember(file) { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val side = maxOf(width, height).coerceIn(1080, 2560)
        val bitmap by produceState<Bitmap?>(null, file, side) {
            try { value = withContext(Dispatchers.IO) { decodePhoto(file, side) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
        }
        val photo = bitmap
        if (failed) Text(stringResource(R.string.media_preview_error), color = Color.White)
        else if (photo == null) LoadingIndicator()
        else ZoomablePhoto(photo, toggle, zoom)
    }
}

@Composable
internal fun ZoomablePhoto(photo: Bitmap, toggle: () -> Unit, zoom: (Boolean) -> Unit) {
    var scale by remember(photo) { mutableFloatStateOf(1f) }
    var offset by remember(photo) { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        fun transform(factor: Float, pan: Offset, focus: Offset = Offset.Unspecified) {
            val old = scale
            scale = (scale * factor).coerceIn(1f, 4f)
            zoom(scale > 1f)
            val fit = minOf(width.toFloat() / photo.width, height.toFloat() / photo.height)
            val dx = ((photo.width * fit * scale - width) / 2).coerceAtLeast(0f)
            val dy = ((photo.height * fit * scale - height) / 2).coerceAtLeast(0f)
            val center = Offset(width / 2f, height / 2f)
            val pivot = if (focus == Offset.Unspecified) Offset.Zero else focus - center
            val moved = pivot + (offset - pivot) * (scale / old) + pan
            offset = Offset(moved.x.coerceIn(-dx, dx), moved.y.coerceIn(-dy, dy))
        }
        val transform = rememberTransformableState { centroid, factor, pan, _ -> transform(factor, pan, centroid) }
        val zoomLabel = stringResource(R.string.viewer_zoom)
        Image(photo.asImageBitmap(), stringResource(R.string.media_photo), Modifier.fillMaxSize()
            .semantics {
                onClick { toggle(); true }
                customActions = listOf(CustomAccessibilityAction(zoomLabel) {
                    transform(if (scale > 1f) 1f / scale else 2f, Offset.Zero); true
                })
            }
            .pointerInput(photo) {
                detectTapGestures(onTap = { toggle() }, onDoubleTap = {
                    transform(if (scale > 1f) 1f / scale else 2f, Offset.Zero, it)
                })
            }
            .transformable(transform, canPan = { scale > 1f })
            .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y })
    }
}

@Composable
private fun GalleryVideo(file: File, spec: MediaSpec, controls: Boolean, toggle: () -> Unit) {
    var failed by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<VideoView?>(null) }
    var playing by remember { mutableStateOf(false) }
    var duration by remember { mutableIntStateOf(0) }
    var aspect by remember {
        mutableFloatStateOf(if (spec.width > 0 && spec.height > 0) spec.width.toFloat() / spec.height else 16f / 9)
    }
    var position by rememberSaveable(file.name) { mutableIntStateOf(0) }
    fun pause() {
        player?.pause()
        playing = false
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { pause() }
    LaunchedEffect(playing) {
        while (playing) {
            position = player?.currentPosition?.coerceAtLeast(0) ?: 0
            delay(250)
        }
    }
    if (failed) Text(stringResource(R.string.media_preview_error), color = Color.White)
    else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AndroidView(factory = { context ->
            VideoView(context).also { view ->
                player = view
                view.setOnPreparedListener {
                    if (it.videoWidth > 0 && it.videoHeight > 0) aspect = it.videoWidth.toFloat() / it.videoHeight
                    duration = it.duration.coerceAtLeast(0)
                    view.seekTo(position.coerceAtLeast(1))
                }
                view.setOnCompletionListener { playing = false; position = 0; view.seekTo(1) }
                view.setOnErrorListener { _, _, _ -> playing = false; failed = true; true }
                view.setVideoPath(file.path)
            }
        }, modifier = Modifier.aspectRatio(aspect), onRelease = { player = null; it.stopPlayback() })
        Box(Modifier.matchParentSize().clickable(onClick = toggle))
        if (controls) {
            FilledIconButton({
                if (playing) pause() else { player?.start(); playing = true }
            }, shapes = IconButtonDefaults.shapes(), enabled = duration > 0, modifier = Modifier.size(56.dp)) {
                Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    stringResource(if (playing) R.string.media_pause else R.string.media_play))
            }
            Slider(position.toFloat(), {
                position = it.toInt()
                player?.seekTo(position)
            }, Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = 106.dp),
                enabled = duration > 0, valueRange = 0f..duration.coerceAtLeast(1).toFloat())
        }
    }
}
