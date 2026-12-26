@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package com.ankit.whatsyap

import android.graphics.Bitmap
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.*

private const val STATUS_SHOWN_MS = 5_000

/** WhatsApp's own fonts aren't ours to ship. These are the closest every phone has. */
internal fun TextStyle.statusFont(font: Int) = when (font) {
    1 -> copy(fontWeight = FontWeight.Bold)
    2 -> copy(fontFamily = FontFamily.Cursive)
    3 -> copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
    else -> this
}

/**
 * Shows one person's updates in order. Tap the end side for next, the start side for previous,
 * and hold to pause. Each update is marked seen when it appears.
 */
@Composable
internal fun StatusViewer(
    thread: StatusThread, contacts: ContactBook, showAccount: Boolean, posts: StatusPosts,
    see: (Status) -> Unit, muteAuthor: (() -> Unit)?, close: () -> Unit,
) {
    val items = thread.items
    var index by rememberSaveable(thread.key) { mutableIntStateOf(thread.startIndex) }
    val current = items.getOrNull(index)
    // An update can expire or be deleted while open.
    if (current == null) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val progress = remember(current.id) { Animatable(0f) }
    var length by remember(current.id) { mutableIntStateOf(if (current.media == null) STATUS_SHOWN_MS else 0) } // 0 until there is something to see.
    var held by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var viewers by remember(current.id) { mutableStateOf(false) }
    var deleting by remember(current.id) { mutableStateOf(false) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val paused = held || menu || viewers || deleting || writing || lifecycle != Lifecycle.State.RESUMED
    val clipboard = LocalContext.current.getSystemService(android.content.ClipboardManager::class.java)
    val focus = LocalFocusManager.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    fun step(forward: Boolean) {
        when {
            forward && index < items.lastIndex -> index++
            forward -> close()
            index > 0 -> index--
        }
    }
    LaunchedEffect(current.id) { if (!current.seen) see(current) }
    LaunchedEffect(current.id, paused, length) {
        if (paused || length == 0) return@LaunchedEffect
        progress.animateTo(1f, tween(((1f - progress.value) * length).toInt(), easing = LinearEasing))
        step(forward = true)
    }
    BackHandler(writing) { focus.clearFocus() }
    val background = if (current.media != null) Color.Black else Color(current.background)
    val content = background.contrastingContentColor()
    val next = stringResource(R.string.status_next)
    val previous = stringResource(R.string.status_previous)
    Box(Modifier.fillMaxSize().background(background).semantics {
        customActions = listOf(CustomAccessibilityAction(next) { step(true); true }, CustomAccessibilityAction(previous) { step(false); true })
    }.pointerInput(items.size, rtl) {
        detectTapGestures(
            onPress = { held = true; tryAwaitRelease(); held = false },
            onTap = { offset -> if (writing) focus.clearFocus() else step(forward = (offset.x > size.width / 3) != rtl) },
        )
    }.safeDrawingPadding()) {
        if (current.media != null) key(current.id) {
            StatusMedia(thread.account.id, current, posts, paused, Modifier.fillMaxSize()) { if (length == 0) length = it }
        } else Text(current.text, Modifier.align(Alignment.Center).padding(32.dp), color = content,
            style = MaterialTheme.typography.headlineMedium.statusFont(current.font), textAlign = TextAlign.Center)
        val shade = if (current.media != null) Modifier.background(Color.Black.copy(alpha = .45f)) else Modifier
        Column(shade.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                items.forEachIndexed { i, _ ->
                    val filled = when { i < index -> 1f; i == index -> progress.value; else -> 0f }
                    LinearProgressIndicator({ filled }, Modifier.weight(1f).height(3.dp), color = content,
                        trackColor = content.copy(alpha = .35f), gapSize = 0.dp, drawStopIndicator = {})
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(close, shapes = IconButtonDefaults.shapes()) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.close), tint = content) }
                Avatar(thread.avatarKey, 36, accountId = thread.account.id)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (current.mine) stringResource(R.string.status_mine) else thread.displayAuthor, color = content,
                        style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(clock(current.time) + if (showAccount) " · " + thread.account.label else "",
                        color = content.copy(alpha = .8f), style = MaterialTheme.typography.bodySmall)
                }
                val words = current.text.ifBlank { current.media?.caption.orEmpty() }
                if (words.isNotBlank() || current.mine || muteAuthor != null) Box {
                    IconButton({ menu = true }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.home_menu), tint = content) }
                    DropdownMenu(menu, { menu = false }) {
                        if (words.isNotBlank()) DropdownMenuItem({ Text(stringResource(R.string.status_copy_text)) }, {
                            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("WhatsYap", words))
                            menu = false
                        }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) })
                        if (current.mine) DropdownMenuItem({ Text(stringResource(R.string.status_delete)) }, { menu = false; deleting = true },
                            leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null) })
                        else if (muteAuthor != null) DropdownMenuItem({ Text(stringResource(R.string.status_mute_author)) }, { menu = false; muteAuthor() },
                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.VolumeOff, null) })
                    }
                }
            }
        }
        Column(shade.align(Alignment.BottomCenter).fillMaxWidth().imePadding().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val caption = current.media?.caption.orEmpty()
            if (caption.isNotBlank()) Text(caption, Modifier.padding(bottom = 8.dp), color = content, maxLines = 6, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            when {
                current.mine -> OwnBar(thread.account, current, posts) { viewers = true }
                thread.account.live -> AnswerBar(thread.account, current, posts, content) { writing = it }
            }
        }
    }
    if (viewers) ViewersSheet(current, contacts) { viewers = false }
    if (deleting) AlertDialog({ deleting = false }, {
        TextButton({ deleting = false; posts.delete(thread.account, current) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.status_delete), color = MaterialTheme.colorScheme.error) }
    }, dismissButton = { TextButton({ deleting = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(android.R.string.cancel)) } },
        title = { Text(stringResource(R.string.status_delete_title)) }, text = { Text(stringResource(R.string.status_delete_text)) })
}

@Composable
private fun OwnBar(account: Account, status: Status, posts: StatusPosts, viewers: () -> Unit) {
    val busy by posts.busy.collectAsStateWithLifecycle()
    when (status.delivery) {
        Delivery.Failed -> Button({ posts.retry(account, status) }, enabled = status.id !in busy, shapes = ButtonDefaults.shapes()) {
            Icon(Icons.Rounded.Refresh, null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.status_failed))
        }
        Delivery.Pending -> StatusNote(R.string.status_posting)
        Delivery.Unconfirmed -> StatusNote(R.string.status_unsure)
        else -> {
            val count = remember(status.viewers) { statusViewers(status.viewers).size }
            FilledTonalButton(viewers, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Rounded.Visibility, null)
                Spacer(Modifier.width(8.dp))
                Text(pluralStringResource(R.plurals.status_views, count, count))
            }
        }
    }
}

@Composable
private fun StatusNote(text: Int) = Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
    Text(stringResource(text), Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun AnswerBar(account: Account, status: Status, posts: StatusPosts, ink: Color, writing: (Boolean) -> Unit) {
    val busy by posts.busy.collectAsStateWithLifecycle()
    val field = remember(status.id) { androidx.compose.foundation.text.input.TextFieldState() }
    val focus = LocalFocusManager.current
    val liked = status.viewers.isNotEmpty()
    fun send() {
        if (field.text.isBlank()) return
        posts.reply(account, status, field.text.toString())
        field.clearText()
        focus.clearFocus()
    }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        OutlinedTextField(field, Modifier.weight(1f).onFocusChanged { writing(it.isFocused) }, placeholder = { Text(stringResource(R.string.status_reply)) },
            shape = CircleShape, lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
            colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedBorderColor = Color.Transparent),
            trailingIcon = { if (field.text.isNotBlank()) IconButton(::send, shapes = IconButtonDefaults.shapes()) { Icon(Icons.AutoMirrored.Rounded.Send, stringResource(R.string.status_reply_send)) } })
        FilledTonalIconToggleButton(liked, { posts.like(account, status, !liked) }, enabled = status.id !in busy, modifier = Modifier.size(56.dp),
            shapes = IconButtonDefaults.toggleableShapes()) {
            Icon(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, stringResource(R.string.status_like))
        }
    }
}

@Composable
private fun ViewersSheet(status: Status, contacts: ContactBook, dismiss: () -> Unit) {
    // People who liked it come first, then the latest.
    val people = remember(status.viewers) { statusViewers(status.viewers).sortedWith(compareByDescending<StatusViewer> { it.emoji.isNotEmpty() }.thenByDescending { it.at }) }
    ModalBottomSheet(dismiss, containerColor = LocalWaColors.current.elevatedBar) {
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
            item { Text(pluralStringResource(R.plurals.status_views, people.size, people.size), Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.headlineSmallEmphasized) }
            if (people.isEmpty()) item { Text(stringResource(R.string.status_views_none), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(people, key = { it.who }) { PersonRow(it.who, contacts, momentText(it.at), it.emoji) }
        }
    }
}

/** Fetches the file when needed and says how long it should be on screen. */
@Composable
private fun StatusMedia(account: String, status: Status, posts: StatusPosts, paused: Boolean, modifier: Modifier, ready: (Int) -> Unit) {
    val spec = status.media ?: return
    val files = remember(account) { posts.files(account) }
    var file by remember { mutableStateOf<java.io.File?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        failed = false
        try {
            val found = files.request(requireNotNull(posts.session(account)), status.asMessage())
            MediaCache.hold(found)
            try { file = found; awaitCancellation() } finally { file = null; MediaCache.release(found) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    Box(modifier, Alignment.Center) {
        val source = file
        when {
            failed -> FilledTonalButton({ attempt++ }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Rounded.Refresh, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.media_retry))
            }
            source == null -> {
                MediaThumbnail(spec, Modifier.fillMaxSize())
                ContainedLoadingIndicator()
            }
            spec.kind == MediaKind.Video -> {
                var player by remember { mutableStateOf<VideoView?>(null) }
                var prepared by remember { mutableStateOf(false) }
                LaunchedEffect(paused, prepared) { if (prepared) player?.let { if (paused) it.pause() else it.start() } }
                AndroidView({ context ->
                    VideoView(context).also { view ->
                        player = view
                        view.setOnPreparedListener {
                            prepared = true
                            ready(it.duration.coerceIn(1_000, STATUS_VIDEO_SECONDS * 1000))
                        }
                        view.setOnErrorListener { _, _, _ -> failed = true; true }
                        view.setVideoPath(source.path)
                    }
                }, Modifier.aspectRatio(if (spec.width > 0 && spec.height > 0) spec.width.toFloat() / spec.height else 9f / 16), onRelease = { it.stopPlayback() })
            }
            spec.kind == MediaKind.Photo -> {
                val photo by produceState<Bitmap?>(null, source) {
                    try {
                        value = withContext(Dispatchers.IO) { decodePhoto(source, 1920) }
                        ready(STATUS_SHOWN_MS)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { failed = true }
                }
                photo?.let { Image(it.asImageBitmap(), stringResource(R.string.media_photo), Modifier.fillMaxSize()) }
            }
            else -> LaunchedEffect(Unit) { ready(STATUS_SHOWN_MS) }.also { Text(spec.kind.title(), color = Color.White) }
        }
    }
}
