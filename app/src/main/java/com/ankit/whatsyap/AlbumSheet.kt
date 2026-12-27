@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import android.graphics.Bitmap
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pictures already read for the groups of an open chat. A group moves to another row with each new file, and must not flash. */
internal typealias PilePictures = LruCache<String, Bitmap>

/** The group most of [ids] are in now. Deleting a picture in the middle splits a group in two, and then the newer half wins a tie. */
internal fun groupOf(albums: Map<String, List<Message>>, ids: List<String>): List<Message>? = albums.values
    .filter { album -> album.size >= PILE && album.any { it.id in ids } }
    .maxWithOrNull(compareBy({ album -> album.count { it.id in ids } }, { it.last().time }))

/** What is open over a chat: the panel of the group that has any of the files in [pile], and above it the viewer at [viewing]. */
@Composable
internal fun ChatPictures(
    model: InboxModel, key: ThreadKey, chat: Chat, contacts: ContactBook, history: List<Message>, albums: Map<String, List<Message>>,
    pile: List<String>, viewing: String?, closePile: () -> Unit, view: (String?) -> Unit, select: (List<String>) -> Unit,
) {
    if (pile.isEmpty() && viewing == null) return
    val writer = { model.linked.find(key.accountId) }
    val items = remember(albums, pile) { groupOf(albums, pile) }
    if (items != null) AlbumSheet(key.accountId, chat, contacts, items, writer, view, { model.saves.prepare(key, it) }, select, closePile)
    else if (pile.isNotEmpty()) LaunchedEffect(pile) { closePile() }
    // From the panel the viewer pages through this group only, otherwise through the whole chat.
    if (viewing != null) MediaGallery(key.accountId, chat, contacts, items?.asReversed() ?: history, viewing, writer, view) {
        model.saves.prepare(key, listOf(it))
    }
    DisposableEffect(model) {
        model.saves.over++
        onDispose { model.saves.over-- }
    }
    if (model.saves.over > 0) SaveDialog(model.saves)
}

/** "12 photos · 3 videos" */
@Composable
internal fun albumWords(items: List<Message>): String {
    val videos = items.count { it.media?.kind == MediaKind.Video }
    val photos = items.size - videos
    return listOfNotNull(
        if (photos > 0) pluralStringResource(R.plurals.album_photos, photos, photos) else null,
        if (videos > 0) pluralStringResource(R.plurals.album_videos, videos, videos) else null,
    ).joinToString(" · ")
}

/** The first files of a big group, in the space of one picture. It is one button, whatever part of it is tapped. */
@Composable
internal fun AlbumPile(account: String, items: List<Message>, pictures: PilePictures, onLongPress: () -> Unit, open: () -> Unit) {
    val context = LocalContext.current
    val files = remember(account) { MediaFiles(context.applicationContext, account) }
    val words = albumWords(items)
    val states = items.take(PILE).map { item ->
        key(item.id) { remember(files, item.id, item.media) { files.observe(item) }.collectAsStateWithLifecycle(DownloadState.Missing).value }
    }
    val loading = if (states.any { it.busy }) stringResource(R.string.album_loading) else null
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) .98f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "pile_press")
    Box(Modifier.width(260.dp).graphicsLayer { scaleX = scale.value; scaleY = scale.value }.clip(RoundedCornerShape(WhatsYapRadius.Large))
        .semantics { contentDescription = words; if (loading != null) stateDescription = loading }
        .combinedClickable(touch, LocalIndication.current, role = Role.Button, onClickLabel = stringResource(R.string.media_open),
            onLongClick = onLongPress, onClick = open)) {
        Column(Modifier.clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            for ((row, height) in listOf(items.take(2) to 128.dp, items.subList(2, PILE) to 84.dp)) {
                Row(Modifier.fillMaxWidth().height(height), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    for (item in row) Box(Modifier.weight(1f).fillMaxHeight()) {
                        // A deleted file moves the others up. Each keeps its own picture.
                        key(item.id) { PilePicture(files, item, states[items.indexOf(item)], pictures) }
                        val hidden = items.size - PILE
                        if (hidden > 0 && item === items[PILE - 1]) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .55f)), Alignment.Center) {
                            // Written from left to right everywhere, or the sign and the digits trade places.
                            Text(String.format(LocalConfiguration.current.locales[0], "+%d", hidden), color = Color.White, maxLines = 1, softWrap = false,
                                style = MaterialTheme.typography.titleLargeEmphasized.copy(textDirection = TextDirection.Ltr))
                        }
                    }
                }
            }
        }
    }
}

private val DownloadState.busy get() = this is DownloadState.Downloading || this == DownloadState.Verifying

/** Only looks: what a file needs before it opens is in the panel. */
@Composable
private fun PilePicture(files: MediaFiles, item: Message, state: DownloadState, pictures: PilePictures) {
    val spec = item.media ?: return
    val ready = state == DownloadState.Ready
    val photo by produceState(pictures[item.id], files, item.id, ready) {
        if (value != null || !ready || spec.kind != MediaKind.Photo) return@produceState
        value = withContext(Dispatchers.IO) {
            try { decodePhoto(files.file(item), 400) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        }?.also { pictures.put(item.id, it) }
    }
    val shown = animateFloatAsState(if (photo == null) 0f else 1f, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "pile_reveal")
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh), Alignment.Center) {
        MediaThumbnail(spec, Modifier.fillMaxSize(), ContentScale.Crop)
        photo?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }, contentScale = ContentScale.Crop) }
        if (state.busy)
            CircularWavyProgressIndicator(Modifier.size(32.dp), Color.White, Color.White.copy(alpha = .3f))
        else if (spec.kind == MediaKind.Video) Icon(Icons.Rounded.PlayArrow, null,
            Modifier.background(Color.Black.copy(alpha = .6f), CircleShape).padding(4.dp), Color.White)
    }
}

/** The corners at the edge of the whole grid are round, those between pictures are small. */
internal fun gridCorners(index: Int, count: Int, columns: Int): List<Boolean> {
    val lastRow = (count - 1) / columns
    val row = index / columns
    val start = index % columns == 0
    val end = index % columns == columns - 1
    return listOf(row == 0 && start, row == 0 && (end || index == count - 1), row == lastRow && start,
        index == count - 1 || (end && row == lastRow - 1 && index + columns >= count))
}

/** Every file of a group. Holding one starts a choice, and what is chosen can be saved or taken to the chat's own actions. */
@Composable
internal fun AlbumSheet(
    account: String, chat: Chat, contacts: ContactBook, items: List<Message>, writer: () -> AccountWriter?,
    view: (String) -> Unit, save: (List<Message>) -> Unit, select: (List<String>) -> Unit, close: () -> Unit,
) {
    val sheet = rememberListSheet()
    val scope = rememberCoroutineScope()
    var picked by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val chosen = items.filter { it.id in picked }
    val choosing = chosen.isNotEmpty()
    fun toggle(id: String) { picked = if (id in picked) picked - id else picked + id }
    ModalBottomSheet(close, sheetState = sheet) {
        BackHandler(choosing) { picked = emptyList() }
        SheetHeading(if (choosing) stringResource(R.string.inbox_selected_count, chosen.size) else albumWords(items), chat, contacts, items.last())
        BoxWithConstraints(Modifier.weight(1f, fill = false)) {
            val columns = (maxWidth / 120.dp).toInt().coerceAtLeast(3)
            LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                    val (topStart, topEnd, bottomStart, bottomEnd) = gridCorners(index, items.size, columns)
                        .map { if (it) WhatsYapRadius.XXLarge else WhatsYapRadius.XSmall }
                    val shape = RoundedCornerShape(topStart, topEnd, bottomEnd, bottomStart)
                    Box(movingCell().aspectRatio(1f).clip(shape)) {
                        // While choosing, only the tick on top answers, also to a screen reader.
                        Box(if (choosing) Modifier.clearAndSetSemantics {} else Modifier) {
                            MediaTile(account, item, { toggle(item.id) }, { view(item.id) }, {}, Modifier.fillMaxSize(), writer)
                        }
                        if (choosing) ChoiceTile(item, item.id in picked, shape) { toggle(item.id) }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Button({ save(if (choosing) chosen else items) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                Icon(Icons.Rounded.Download, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(if (choosing) R.string.media_save else R.string.album_save_all), style = MaterialTheme.typography.titleMedium)
            }
            // Forward, star, delete and the rest live in the chat.
            if (choosing) FilledTonalIconButton({
                scope.launch { sheet.hide() }.invokeOnCompletion { if (it == null) { close(); select(chosen.map(Message::id)) } }
            }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(56.dp)) {
                Icon(Icons.Rounded.MoreVert, stringResource(R.string.home_menu))
            }
        }
    }
}

@Composable
private fun SheetHeading(title: String, chat: Chat, contacts: ContactBook, newest: Message) {
    Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 16.dp)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmallEmphasized)
        val sender = when {
            newest.mine -> stringResource(R.string.nav_you)
            chat.groupChat -> contacts.displaySender(newest.author)
            else -> contacts.displayChatTitle(chat)
        }
        val time = remember(newest.time) { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(newest.time)) }
        Text("$sender · $time", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Lies over a tile while files are being chosen, so a tap ticks it instead of opening it. */
@Composable
private fun BoxScope.ChoiceTile(item: Message, checked: Boolean, shape: Shape, toggle: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val label = requireNotNull(item.media).kind.title()
    Box(Modifier.matchParentSize().then(if (checked) Modifier.background(scheme.primary.copy(alpha = .3f)).border(3.dp, scheme.primary, shape) else Modifier)
        .semantics { contentDescription = label }
        .toggleable(checked, role = Role.Checkbox, onValueChange = { toggle() })) {
        Icon(if (checked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null, Modifier.align(Alignment.TopEnd).padding(8.dp)
            .background(if (checked) scheme.onPrimary else Color.Black.copy(alpha = .4f), CircleShape), if (checked) scheme.primary else Color.White)
    }
}
