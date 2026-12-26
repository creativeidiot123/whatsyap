package com.ankit.whatsyap

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.ManageAccounts
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Two cards on a phone and in the narrowest pane, more where they fit. */
private val STATUS_CARD_WIDTH = 124.dp
private const val STATUS_GRID_CARD_ASPECT = 0.68f
private const val MAX_STATUS_SEGMENTS = 12
private val StatusCardShape = RoundedCornerShape(WhatsYapRadius.XXLarge)
private val StatusFallbackBackground = Color(0xFF1A3438)
private val StatusCardScrim = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = 0.34f),
    0.28f to Color.Transparent,
    0.58f to Color.Transparent,
    1f to Color.Black.copy(alpha = 0.78f),
)

// The card previews the same update StatusViewer opens to first.
internal fun StatusThread.previewStatus(): Status? = items.getOrNull(startIndex) ?: items.lastOrNull()

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun UpdatesPage(
    threads: List<StatusThread>,
    showAccount: Boolean,
    accounts: List<AccountState>,
    visible: Boolean,
    posts: StatusPosts,
    channels: Channels,
    picker: () -> Unit,
    settings: () -> Unit = {},
    storage: () -> Unit = {},
    open: (StatusThread) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val own = accounts.filter { it.account.live }
    val online = own.filter { it.online }.map { it.account.id }
    val followed by channels.followed.collectAsStateWithLifecycle()
    LaunchedEffect(visible, online) { if (visible) channels.refresh(online) }
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 12.dp)) {
            Row(
                Modifier.fillMaxWidth().height(52.dp),
                Arrangement.spacedBy(8.dp, Alignment.End),
                Alignment.CenterVertically,
            ) {
                HomeHeaderButton(picker, stringResource(R.string.ui_home_accounts)) { Icon(Icons.Rounded.ManageAccounts, null) }
                Box {
                    HomeHeaderButton(
                        { menu = true },
                        stringResource(R.string.home_menu),
                        tone = scheme.tertiaryContainer to scheme.onTertiaryContainer,
                    ) {
                        Icon(Icons.Rounded.MoreVert, null)
                    }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.ui_home_accounts)) },
                            onClick = { menu = false; picker() },
                            leadingIcon = { Icon(Icons.Rounded.ManageAccounts, null) },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.storage_title)) },
                            onClick = { menu = false; storage() },
                            leadingIcon = { Icon(Icons.Rounded.DataUsage, null) },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.nav_settings)) },
                            onClick = { menu = false; settings() },
                            leadingIcon = { Icon(Icons.Rounded.Settings, null) },
                        )
                    }
                }
            }
            Text(stringResource(R.string.updates), style = MaterialTheme.typography.displaySmallEmphasized)
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(STATUS_CARD_WIDTH),
            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(scheme.surface),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 110.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(own, key = { "own/" + it.account.id }, span = { GridItemSpan(maxLineSpan) }, contentType = { "own" }) { state ->
                OwnStatusCard(state, showAccount, posts) { open(it) }
            }
            if (threads.isEmpty()) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                    Text(
                        stringResource(R.string.updates_empty),
                        Modifier.padding(horizontal = 8.dp, vertical = 20.dp),
                        color = scheme.onSurfaceVariant,
                    )
                }
            } else {
                // Threads arrive sorted unseen-first, newest-first from statusThreads().
                items(threads, key = { it.account.id + "/" + it.author }, contentType = { "status_card" }) { thread ->
                    StatusPreviewCard(thread, showAccount, movingCell()) { open(thread) }
                }
            }
            if (own.isNotEmpty()) {
                item(key = "channels", span = { GridItemSpan(maxLineSpan) }, contentType = "heading") { ChannelsHeading(own.map { it.account }, channels) }
                val shown = own.flatMap { state -> followed[state.account.id].orEmpty().map { state.account to it } }
                items(shown, key = { (account, channel) -> account.id + "/" + channel.id }, span = { GridItemSpan(maxLineSpan) }, contentType = { "channel" }) { (account, channel) ->
                    ChannelRow(channel, account.label.takeIf { showAccount }) { channels.show(channel) }
                }
                if (shown.isEmpty()) item(key = "no-channels", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                    Text(stringResource(if (online.isEmpty()) R.string.channels_offline else R.string.channels_none), Modifier.padding(horizontal = 8.dp), color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Our own updates, and the ways to post another. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OwnStatusCard(state: AccountState, showAccount: Boolean, posts: StatusPosts, open: (StatusThread) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val account = state.account
    val thread = remember(state.statuses) { ownThread(state) }
    var writing by rememberSaveable(account.id) { mutableStateOf(false) }
    var picked by rememberSaveable(account.id) { mutableStateOf<android.net.Uri?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { picked = it }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(WhatsYapRadius.SheetIncreased)).background(scheme.primaryContainer)
            .then(if (thread != null) Modifier.clickable(role = Role.Button) { open(thread) } else Modifier).padding(16.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.status_mine) + if (showAccount) " · " + account.label else "", color = scheme.onPrimaryContainer,
                style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val latest = thread?.items?.last()
            Text(when {
                thread == null || latest == null -> stringResource(R.string.status_none)
                latest.delivery == Delivery.Failed -> stringResource(R.string.status_failed_short)
                latest.delivery == Delivery.Pending -> stringResource(R.string.status_posting)
                latest.delivery == Delivery.Unconfirmed -> stringResource(R.string.status_unsure)
                else -> {
                    val views = thread.items.flatMap { statusViewers(it.viewers) }.distinctBy { it.who }.size
                    pluralStringResource(R.plurals.status_views, views, views) + " · " + clock(thread.latest)
                }
            }, color = scheme.onPrimaryContainer.copy(alpha = .8f), style = MaterialTheme.typography.bodyMedium)
        }
        FilledTonalIconButton({ optionalWork("photo picker") { pick.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) } },
            modifier = Modifier.size(48.dp), shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.PhotoLibrary, stringResource(R.string.status_add_media)) }
        FilledIconButton({ writing = true }, modifier = Modifier.size(48.dp), shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Edit, stringResource(R.string.status_add_text)) }
    }
    if (writing) TextStatusComposer(account, posts) { writing = false }
    picked?.let { MediaStatusComposer(account, it, posts) { picked = null } }
}

@Composable
private fun StatusPreviewCard(thread: StatusThread, showAccount: Boolean, modifier: Modifier, open: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val preview = thread.previewStatus()
    val background = preview?.background?.takeIf { (it ushr 24) != 0 }?.let(::Color) ?: StatusFallbackBackground
    val captionInk = background.contrastingContentColor().copy(alpha = 0.92f)
    val fresh = thread.items.count { !it.seen }
    val detail = buildString {
        append(clock(thread.latest))
        if (showAccount) append(" · ").append(thread.account.label)
    }
    val news = if (fresh > 0) pluralStringResource(R.plurals.updates_new, fresh, fresh) else null

    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(STATUS_GRID_CARD_ASPECT)
            .clip(StatusCardShape)
            .background(background)
            .clickable(role = Role.Button, onClick = open)
            .semantics(mergeDescendants = true) { if (news != null) stateDescription = news }
    ) {
        preview?.media?.let { MediaThumbnail(it, Modifier.fillMaxSize(), androidx.compose.ui.layout.ContentScale.Crop) }
        val text = preview?.text.orEmpty()
        if (text.isNotBlank()) {
            Text(
                text = text,
                color = captionInk,
                fontSize = WhatsYapTextSize.BodyLarge,
                fontWeight = FontWeight.Medium,
                lineHeight = 20.sp,
                textAlign = TextAlign.Center,
                maxLines = 6,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(start = 14.dp, end = 14.dp, top = 74.dp, bottom = 64.dp),
            )
        }

        Box(Modifier.fillMaxSize().background(StatusCardScrim))

        StatusCardSegments(
            items = thread.items,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(start = 12.dp, end = 12.dp, top = 10.dp),
        )

        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 10.dp, top = 22.dp)
                .size(46.dp)
                .clip(CircleShape)
                .border(
                    width = 2.dp,
                    color = if (thread.unseen) scheme.primary else Color.White.copy(alpha = 0.55f),
                    shape = CircleShape,
                )
                .padding(3.dp),
            contentAlignment = Alignment.Center,
        ) {
            Avatar(thread.avatarKey, 40, accountId = thread.account.id)
        }

        if (showAccount) {
            accountColor(thread.account)?.let { accent ->
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 12.dp, top = 24.dp)
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(accent)
                        .border(1.5.dp, Color.White.copy(alpha = 0.9f), CircleShape)
                )
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = thread.displayAuthor,
                color = Color.White,
                fontSize = WhatsYapTextSize.BodyLarge,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 19.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = detail,
                color = Color.White.copy(alpha = 0.78f),
                fontSize = WhatsYapTextSize.Label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// Thin bars across the top of a card, one per update: bright for unseen, dim for seen.
@Composable
private fun StatusCardSegments(items: List<Status>, modifier: Modifier = Modifier) {
    if (items.isEmpty()) return
    val shown = if (items.size > MAX_STATUS_SEGMENTS) items.subList(items.size - MAX_STATUS_SEGMENTS, items.size) else items
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        shown.forEach { item ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = if (item.seen) 0.4f else 0.95f))
            )
        }
    }
}
