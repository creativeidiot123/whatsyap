package com.ankit.whatsyap

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DataUsage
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val STATUS_SHOWN_MS = 5_000
private const val STATUS_GRID_COLUMNS = 2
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
fun UpdatesPage(
    threads: List<StatusThread>,
    showAccount: Boolean,
    picker: () -> Unit,
    settings: () -> Unit = {},
    storage: () -> Unit = {},
    open: (StatusThread) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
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
            columns = GridCells.Fixed(STATUS_GRID_COLUMNS),
            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(scheme.surface),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 110.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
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
                    StatusPreviewCard(thread, showAccount, Modifier.animateItem()) { open(thread) }
                }
            }
        }
    }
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

// Shows one person's updates in order. Tap the end side for next, the start side for previous,
// and hold to pause. Each update is marked seen when it appears.
@Composable
fun StatusViewer(
    thread: StatusThread,
    showAccount: Boolean,
    see: (Status) -> Unit,
    muteAuthor: (() -> Unit)? = null,
    close: () -> Unit,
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
    var held by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val clipboard = androidx.compose.ui.platform.LocalContext.current
        .getSystemService(android.content.ClipboardManager::class.java)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    fun step(forward: Boolean) {
        when {
            forward && index < items.lastIndex -> index++
            forward -> close()
            index > 0 -> index--
        }
    }
    LaunchedEffect(current.id) { if (!current.seen) see(current) }
    LaunchedEffect(current.id, held, menu) {
        if (held || menu) return@LaunchedEffect
        val left = ((1f - progress.value) * STATUS_SHOWN_MS).toInt()
        progress.animateTo(1f, tween(left, easing = LinearEasing))
        step(forward = true)
    }
    BackHandler(onBack = close)
    val background = Color(current.background)
    val content = background.contrastingContentColor()
    Box(Modifier.fillMaxSize().background(background).pointerInput(items.size, rtl) {
        detectTapGestures(
            onPress = { held = true; tryAwaitRelease(); held = false },
            onTap = { offset -> step(forward = (offset.x > size.width / 3) != rtl) },
        )
    }.safeDrawingPadding()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                items.forEachIndexed { i, item ->
                    val filled = when { i < index -> 1f; i == index -> progress.value; else -> 0f }
                    LinearProgressIndicator({ filled }, Modifier.weight(1f).height(3.dp), color = content,
                        trackColor = content.copy(alpha = .35f), gapSize = 0.dp, drawStopIndicator = {})
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(close) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.close), tint = content)
                }
                Avatar(thread.avatarKey, 36, accountId = thread.account.id)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(thread.displayAuthor, color = content, style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(clock(current.time) + if (showAccount) " · " + thread.account.label else "",
                        color = content.copy(alpha = .8f), style = MaterialTheme.typography.bodySmall)
                }
                Box {
                    IconButton({ menu = true }) {
                        Icon(Icons.Rounded.MoreVert, stringResource(R.string.home_menu), tint = content)
                    }
                    DropdownMenu(menu, { menu = false }) {
                        if (current.text.isNotBlank()) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.status_copy_text)) },
                                onClick = {
                                    clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("WhatsYap", current.text))
                                    menu = false
                                },
                                leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                            )
                        }
                        if (muteAuthor != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.status_mute_author)) },
                                onClick = { menu = false; muteAuthor() },
                                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.VolumeOff, null) },
                            )
                        }
                    }
                }
            }
        }
        Text(current.text, Modifier.align(Alignment.Center).padding(32.dp), color = content,
            style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
    }
}
