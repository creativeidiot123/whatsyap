@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import kotlinx.coroutines.*

/** The heading above the channels, with the two ways to get another one. */
@Composable
internal fun ChannelsHeading(accounts: List<Account>, channels: Channels) {
    var menu by remember { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf<Boolean?>(null) } // True creates one, false looks one up.
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.channels), Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleLargeEmphasized)
        Box {
            FilledTonalIconButton({ menu = true }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Add, stringResource(R.string.channels_add)) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(stringResource(R.string.channels_find)) }, { menu = false; adding = false }, leadingIcon = { Icon(Icons.Rounded.Link, null) })
                DropdownMenuItem({ Text(stringResource(R.string.channels_create)) }, { menu = false; adding = true }, leadingIcon = { Icon(Icons.Rounded.Campaign, null) })
            }
        }
    }
    adding?.let { create -> AddChannel(accounts, create, channels) { adding = null } }
}

@Composable
private fun AddChannel(accounts: List<Account>, create: Boolean, channels: Channels, dismiss: () -> Unit) {
    val first = rememberTextFieldState()
    val about = rememberTextFieldState()
    var account by rememberSaveable { mutableStateOf(accounts.first().id) }
    ToolSheet(if (create) R.string.channels_create else R.string.channels_find, dismiss) {
        if (accounts.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            accounts.forEach { FilterChip(it.id == account, { account = it.id }, { Text(it.label) }) }
        }
        OutlinedTextField(first, Modifier.fillMaxWidth(), label = { Text(stringResource(if (create) R.string.channels_name else R.string.channels_link)) },
            lineLimits = TextFieldLineLimits.SingleLine, inputTransformation = InputTransformation.maxLengthReject(if (create) 100 else 300),
            shape = RoundedCornerShape(WhatsYapRadius.Large))
        if (create) {
            OutlinedTextField(about, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.channels_about)) },
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5), inputTransformation = InputTransformation.maxLengthReject(2048),
                shape = RoundedCornerShape(WhatsYapRadius.Large))
            Text(stringResource(R.string.channels_public), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SheetAction(if (create) R.string.channels_create else R.string.channels_open, first.text.isNotBlank()) {
            val value = first.text.toString()
            if (create) channels.create(account, value, about.text.toString()) else channels.find(account, value)
            dismiss()
        }
    }
}

@Composable
internal fun ChannelRow(channel: Channel, account: String?, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(WhatsYapRadius.XLarge)).background(colors.surfaceContainer)
        .clickable(role = Role.Button, onClick = open).padding(12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        ChannelIcon()
        Column(Modifier.weight(1f)) {
            Text(channel.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(followers(channel) + account?.let { " · $it" }.orEmpty(), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (channel.role == Channel.Role.Admin) Icon(Icons.Rounded.Edit, stringResource(R.string.channels_yours), Modifier.size(20.dp), tint = colors.primary)
    }
}

@Composable
private fun ChannelIcon() = Surface(Modifier.size(44.dp), shape = MaterialShapes.Cookie9Sided.toShape(), color = MaterialTheme.colorScheme.secondaryContainer) {
    Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Campaign, null, tint = MaterialTheme.colorScheme.onSecondaryContainer) }
}

@Composable
private fun followers(channel: Channel) = pluralStringResource(R.plurals.channels_followers,
    channel.followers.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), short(channel.followers))

/** 1.2K, 3M: written the way the phone's language does. */
@Composable
private fun short(count: Long): String {
    val locale = LocalResources.current.configuration.locales[0]
    return if (android.os.Build.VERSION.SDK_INT >= 30) android.icu.number.NumberFormatter.withLocale(locale)
        .notation(android.icu.number.Notation.compactShort()).format(count).toString()
    else java.text.NumberFormat.getIntegerInstance(locale).format(count)
}

@Composable
internal fun ChannelPage(feed: Feed, channels: Channels) {
    val channel = feed.channel
    val colors = MaterialTheme.colorScheme
    val busy by channels.busy.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    var reacting by remember { mutableStateOf<ChannelPost?>(null) }
    var about by rememberSaveable { mutableStateOf(false) }
    // Older posts come when the reader gets near the end.
    val nearEnd by remember(list) { derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.layoutInfo.totalItemsCount - 4 } }
    LaunchedEffect(nearEnd, feed.before, feed.loading) { if (nearEnd && feed.before != null && !feed.failed) channels.more() }
    Surface(Modifier.fillMaxSize(), color = colors.surfaceContainer) {
        Column(Modifier.safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                IconButton(channels::close, shapes = IconButtonDefaults.shapes()) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.close)) }
                Row(Modifier.weight(1f).clip(RoundedCornerShape(WhatsYapRadius.Large)).clickable { about = !about }, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    ChannelIcon()
                    Column {
                        Text(channel.name, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(followers(channel), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
                if (channel.role != Channel.Role.Admin) {
                    val following = channel.role == Channel.Role.Follower
                    ToggleButton(following, { channels.follow(channel, !following) }, enabled = !busy) {
                        Text(stringResource(if (following) R.string.channels_following else R.string.channels_follow))
                    }
                }
            }
            AnimatedVisibility(about && channel.about.isNotBlank(), enter = unfold(), exit = fold()) { Text(channel.about, Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 12, overflow = TextOverflow.Ellipsis) }
            LazyColumn(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(colors.surface),
                list, contentPadding = PaddingValues(16.dp), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(feed.posts, key = { it.server }, contentType = { "post" }) { post -> PostCard(channel, post, channels, !busy) { reacting = post } }
                item(key = "end") {
                    Box(Modifier.fillMaxWidth().padding(16.dp), Alignment.Center) {
                        when {
                            feed.loading -> LoadingIndicator()
                            feed.failed -> FilledTonalButton(channels::more, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.link_retry)) }
                            feed.posts.isEmpty() -> Text(stringResource(R.string.channels_empty), color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
            if (channel.role == Channel.Role.Admin) PostField(channel, channels, busy)
        }
    }
    reacting?.let { post ->
        EmojiSheet(post.mine.ifEmpty { null }, { reacting = null }) {
            reacting = null
            channels.react(channel, post, if (it == post.mine) "" else it)
        }
    }
}

/** WhatsApp only takes words from a linked device here, so there is no button for photos. */
@Composable
private fun PostField(channel: Channel, channels: Channels, busy: Boolean) {
    val field = rememberTextFieldState()
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        OutlinedTextField(field, Modifier.weight(1f), placeholder = { Text(stringResource(R.string.channels_write)) }, shape = RoundedCornerShape(28.dp),
            inputTransformation = InputTransformation.maxLengthReject(20_000), lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6))
        FilledIconButton({ channels.publish(channel, field.text.toString()) { field.clearText() } }, enabled = !busy && field.text.isNotBlank(),
            modifier = Modifier.size(56.dp), shapes = IconButtonDefaults.shapes()) {
            Icon(Icons.AutoMirrored.Rounded.Send, stringResource(R.string.status_post))
        }
    }
}

@Composable
private fun PostCard(channel: Channel, post: ChannelPost, channels: Channels, enabled: Boolean, react: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val words = LocalResources.current
    val context = LocalContext.current
    Surface(Modifier.readable(560.dp), shape = RoundedCornerShape(WhatsYapRadius.XLarge), color = colors.surfaceContainerLow) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (post.media != null) PostMedia(channel, post, channels)
            val text = post.text.ifEmpty { post.media?.caption.orEmpty() }.ifEmpty { if (post.media == null) words.noteWords(post.note, ContactBook.Empty) else "" }
            val body = remember(text, colors) {
                richText(text, ContactBook.Empty, RichColors(colors.primary, colors.onSurfaceVariant, colors.surfaceContainerHighest)) { openLink(context, it) }
            }
            if (text.isNotEmpty()) androidx.compose.foundation.text.selection.SelectionContainer { Text(body, style = MaterialTheme.typography.bodyLarge) }
            val own = channel.role != Channel.Role.Guest
            if (post.reactions.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                post.reactions.sortedByDescending { it.second }.take(5).forEach { (emoji, count) ->
                    FilterChip(emoji == post.mine, { channels.react(channel, post, if (emoji == post.mine) "" else emoji) }, { Text(emoji + " " + short(count)) }, enabled = enabled && own)
                }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                val views = post.views.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
                Text((if (views > 0) pluralStringResource(R.plurals.status_views, views, views) + " · " else "") + momentText(post.at),
                    Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                if (own) FilledTonalIconButton(react, enabled = enabled, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Rounded.AddReaction, stringResource(R.string.channels_react))
                }
            }
        }
    }
}

@Composable
private fun PostMedia(channel: Channel, post: ChannelPost, channels: Channels) {
    val spec = post.media ?: return
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var path by rememberSaveable(post.server) { mutableStateOf<String?>(null) } // Still there after scrolling away.
    var loading by remember(post.server) { mutableStateOf(false) }
    var failed by remember(post.server) { mutableStateOf(false) }
    val shape = RoundedCornerShape(WhatsYapRadius.Medium)
    val ready = remember(path) { path?.let(::File)?.takeIf { it.isFile } }
    suspend fun show(file: File) {
        if (spec.kind != MediaKind.Document) path = file.path
        else context.startActivity(DocumentPreview(context.applicationContext).prepare(file, spec.copy(size = file.length())))
    }
    if (ready != null) {
        if (spec.kind == MediaKind.Photo || spec.kind == MediaKind.Sticker) ChannelPhoto(ready, spec, shape) { path = null; failed = true }
        else Box(Modifier.fillMaxWidth().clip(shape), Alignment.Center) { Column { MediaPreview(ready, spec) } }
        return
    }
    fun load() {
        if (loading) return
        loading = true
        failed = false
        scope.launch {
            try { show(channels.file(channel, post)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true }
            finally { loading = false }
        }
    }
    Box(Modifier.fillMaxWidth().then(if (spec.kind.visual) Modifier.aspectRatio(4f / 3) else Modifier.heightIn(min = 72.dp)).clip(shape)
        .background(MaterialTheme.colorScheme.surfaceContainerHighest), Alignment.Center) {
        if (spec.kind.visual) MediaThumbnail(spec, Modifier.matchParentSize(), ContentScale.Crop)
        if (loading) ContainedLoadingIndicator()
        else FilledTonalButton(::load, shapes = ButtonDefaults.shapes()) {
            Icon(if (failed) Icons.Rounded.Refresh else Icons.Rounded.Download, null)
            Spacer(Modifier.width(8.dp))
            Text(if (failed) stringResource(R.string.media_retry) else spec.kind.title())
        }
    }
}

/** Without pinch to zoom, which would keep the list from scrolling. */
@Composable
private fun ChannelPhoto(file: File, spec: MediaSpec, shape: androidx.compose.ui.graphics.Shape, unreadable: () -> Unit) {
    val photo by produceState(remember(file) { MediaPictures.peek(file) }, file) {
        if (value == null) try { value = withContext(Dispatchers.IO) { decodePhoto(file, 1600).also { MediaPictures.keep(file, it) } } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { unreadable() }
    }
    // Channels don't say how big a photo is, so the card starts at 4:3 and grows smoothly to the real shape.
    Box(Modifier.fillMaxWidth().animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()), Alignment.Center) {
        val image = photo
        if (image == null) Box(Modifier.fillMaxWidth().aspectRatio(4f / 3), Alignment.Center) { LoadingIndicator() }
        else androidx.compose.foundation.Image(image.asImageBitmap(), spec.kind.title(), Modifier.fillMaxWidth().heightIn(max = 480.dp).clip(shape))
    }
}
