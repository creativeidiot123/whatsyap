@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Forward
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

internal val DEFAULT_QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")
internal val EXTRA_REACTIONS = listOf(
    "👍", "❤️", "😂", "😮", "😢", "🙏",
    "🔥", "🎉", "👏", "💯", "😍", "🤔",
    "🤯", "😡", "👎", "🥳", "😎", "🤝",
    "👀", "✨", "💪", "✅", "🫶", "🫡",
)

internal const val PIN_DURATION_24H_SECS = 86_400L
internal const val PIN_DURATION_7D_SECS = 604_800L
internal const val PIN_DURATION_30D_SECS = 2_592_000L

internal data class ReactionBadge(val emoji: String, val count: Int, val mine: Boolean)

internal fun parseMessageReactions(raw: String): Map<String, String> {
    if (raw.isBlank()) return emptyMap()
    return runCatching {
        val obj = JSONObject(raw)
        val result = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.optString(k, "")
            if (k.isNotBlank() && v.isNotBlank() && v.encodeToByteArray().size <= 64) {
                result[k] = v
            }
        }
        result
    }.getOrDefault(emptyMap())
}

internal fun applyMessageReaction(raw: String, reactor: String, emoji: String): String {
    if (reactor.isBlank()) return raw
    val map = LinkedHashMap(parseMessageReactions(raw))
    val clean = emoji.trim()
    if (clean.isEmpty()) {
        map.remove(reactor)
    } else if (clean.encodeToByteArray().size <= 64 && '\n' !in clean) {
        if (reactor !in map && map.size >= 100) {
            val oldest = map.keys.firstOrNull { it != "You" }
            if (oldest != null) map.remove(oldest) else return raw
        }
        map[reactor] = clean
    }
    if (map.isEmpty()) return ""
    val obj = JSONObject()
    for ((k, v) in map) obj.put(k, v)
    return obj.toString()
}

internal fun summarizeMessageReactions(raw: String): List<ReactionBadge> {
    val map = parseMessageReactions(raw)
    if (map.isEmpty()) return emptyList()
    val grouped = LinkedHashMap<String, Pair<Int, Boolean>>()
    for ((reactor, emoji) in map) {
        val prev = grouped[emoji]
        val mine = (prev?.second == true) || reactor == "You"
        grouped[emoji] = ((prev?.first ?: 0) + 1) to mine
    }
    return grouped.entries
        .map { (emoji, pair) -> ReactionBadge(emoji, pair.first, pair.second) }
        .sortedWith(compareByDescending<ReactionBadge> { it.count }.thenByDescending { it.mine }.thenBy { it.emoji })
}

internal fun canEditSelectedMessage(message: Message, live: Boolean, now: Long = SystemClock.now()): Boolean {
    val withinEditWindow = !live || (now - message.time) <= 15 * 60_000L
    return message.mine && !message.revoked && message.media == null && message.note.isEmpty() &&
        withinEditWindow && message.delivery in listOf(Delivery.Sent, Delivery.Delivered, Delivery.Read)
}

internal fun canRevokeSelectedMessages(messages: List<Message>, live: Boolean, now: Long = SystemClock.now()): Boolean {
    if (messages.isEmpty()) return false
    return messages.all { m ->
        val withinWindow = !live || (now - m.time) <= 60L * 60 * 60_000L
        m.mine && !m.revoked && withinWindow &&
            m.delivery in listOf(Delivery.Sent, Delivery.Delivered, Delivery.Read)
    }
}

internal fun canReactOrPinMessage(message: Message, live: Boolean): Boolean =
    !message.revoked && !message.system && message.noteCode != NOTE_WAITING &&
        (!live || message.delivery in listOf(Delivery.Incoming, Delivery.Sent, Delivery.Delivered, Delivery.Read))

internal fun canForwardMessage(message: Message, live: Boolean): Boolean =
    !message.revoked && if (message.media != null) live || message.copyableText().isNotEmpty()
        else message.note.isEmpty() && message.copyableText().isNotEmpty()

@Composable
internal fun MessageSelectionBar(
    selected: List<Message>,
    live: Boolean,
    onClear: () -> Unit,
    onReply: (() -> Unit)?,
    onStarToggle: ((Boolean) -> Unit)?,
    allStarred: Boolean,
    onCopy: (() -> Unit)?,
    onPinToggle: (() -> Unit)?,
    isSinglePinned: Boolean,
    onEdit: (() -> Unit)?,
    onForward: (() -> Unit)?,
    onSaveMedia: (() -> Unit)?,
    onShare: (() -> Unit)?,
    onInfo: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val showCopyInBar = selected.size > 1 && onCopy != null
    val hasOverflow = (selected.size == 1 && onCopy != null) ||
        onPinToggle != null || onEdit != null || onSaveMedia != null || onShare != null || onInfo != null

    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClear) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.chat_clear_selection))
        }
        Text(
            if (selected.size == 1) stringResource(R.string.ui_chat_1_selected)
            else stringResource(R.string.inbox_selected_count, selected.size),
            Modifier.weight(1f).padding(start = 4.dp),
            style = MaterialTheme.typography.titleLargeEmphasized,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (selected.size == 1 && onReply != null) {
            IconButton(onClick = onReply) {
                Icon(Icons.AutoMirrored.Rounded.Reply, stringResource(R.string.ui_full_screen_media_viewer_reply))
            }
        }
        if (onStarToggle != null) {
            IconButton(onClick = { onStarToggle(!allStarred) }) {
                Icon(
                    if (allStarred) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                    stringResource(if (allStarred) R.string.message_action_unstar else R.string.message_action_star),
                )
            }
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.message_action_delete))
        }
        if (onForward != null) {
            IconButton(onClick = onForward) {
                Icon(Icons.AutoMirrored.Rounded.Forward, stringResource(R.string.message_action_forward))
            }
        }
        if (showCopyInBar) {
            IconButton(onClick = onCopy) {
                Icon(Icons.Rounded.ContentCopy, stringResource(R.string.ui_git_hub_copy))
            }
        }
        if (hasOverflow) {
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Rounded.MoreVert, stringResource(R.string.home_menu))
                }
                DropdownMenu(menu, { menu = false }) {
                    if (selected.size == 1 && onCopy != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.ui_git_hub_copy)) },
                            onClick = { menu = false; onCopy() },
                            leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                        )
                    }
                    if (onPinToggle != null) {
                        DropdownMenuItem(
                            text = {
                                Text(stringResource(if (isSinglePinned) R.string.message_action_unpin else R.string.message_action_pin))
                            },
                            onClick = { menu = false; onPinToggle() },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_pin), null) },
                        )
                    }
                    if (onEdit != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.message_action_edit)) },
                            onClick = { menu = false; onEdit() },
                            leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                        )
                    }
                    if (onSaveMedia != null && live) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.media_save)) },
                            onClick = { menu = false; onSaveMedia() },
                            leadingIcon = { Icon(Icons.Rounded.Download, null) },
                        )
                    }
                    if (onShare != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.message_action_share)) },
                            onClick = { menu = false; onShare() },
                            leadingIcon = { Icon(Icons.Rounded.Share, null) },
                        )
                    }
                    if (onInfo != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.message_action_info)) },
                            onClick = { menu = false; onInfo() },
                            leadingIcon = { Icon(Icons.Rounded.Info, null) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun QuickReactionBar(
    visible: Boolean,
    myReaction: String?,
    onReact: (String) -> Unit,
    onMoreEmojis: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = MaterialTheme.motionScheme
    val colors = MaterialTheme.colorScheme
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = scaleIn(motion.fastSpatialSpec(), initialScale = 0.85f) + fadeIn(motion.fastEffectsSpec()),
        exit = scaleOut(motion.fastEffectsSpec(), targetScale = 0.85f) + fadeOut(motion.fastEffectsSpec()),
    ) {
        Surface(
            shape = CircleShape,
            color = colors.surfaceContainerHigh,
            tonalElevation = 4.dp,
            shadowElevation = 4.dp,
            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.5f)),
        ) {
            Row(
                Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (emoji in DEFAULT_QUICK_REACTIONS) {
                    val active = myReaction == emoji
                    Box(
                        Modifier.size(40.dp)
                            .clip(CircleShape)
                            .background(if (active) colors.primaryContainer else colors.surfaceContainerHigh)
                            .clickable(role = Role.Button) { onReact(emoji) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(emoji, fontSize = 22.sp)
                    }
                }
                Box(
                    Modifier.size(36.dp)
                        .clip(CircleShape)
                        .background(colors.secondaryContainer)
                        .clickable(role = Role.Button, onClick = onMoreEmojis),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Add,
                        stringResource(R.string.message_action_react),
                        Modifier.size(20.dp),
                        tint = colors.onSecondaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
internal fun EmojiReactionPickerDialog(
    myReaction: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.message_action_react)) },
        text = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (emoji in EXTRA_REACTIONS) {
                    val active = myReaction == emoji
                    Box(
                        Modifier.size(44.dp)
                            .clip(CircleShape)
                            .background(if (active) colors.primaryContainer else colors.surfaceContainerHigh)
                            .clickable(role = Role.Button) { onSelect(emoji) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(emoji, fontSize = 24.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

@Composable
internal fun PinDurationDialog(
    onSelect: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.message_pin_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onSelect(PIN_DURATION_24H_SECS) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.message_pin_24h))
                }
                OutlinedButton(onClick = { onSelect(PIN_DURATION_7D_SECS) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.message_pin_7d))
                }
                OutlinedButton(onClick = { onSelect(PIN_DURATION_30D_SECS) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.message_pin_30d))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

@Composable
internal fun rememberActivePinnedMessages(pinned: List<Message>, key: ThreadKey): List<Message> {
    var tick by remember(key) { mutableIntStateOf(0) }
    LaunchedEffect(pinned, tick) {
        val now = SystemClock.now()
        val nextExpiry = pinned.mapNotNull { it.pinnedUntil.takeIf { u -> u > now } }.minOrNull()
            ?: return@LaunchedEffect
        kotlinx.coroutines.delay((nextExpiry - now + 100L).coerceAtLeast(100L))
        tick++
    }
    return remember(pinned, tick) {
        val now = SystemClock.now()
        pinned.filter { it.isPinnedNow(now) }
    }
}

@Composable
internal fun PinnedMessageBanner(
    active: List<Message>,
    contacts: ContactBook,
    onJump: (String) -> Unit,
    onUnpin: ((Message) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    if (active.isEmpty()) return
    var cursor by remember(active.size) { mutableIntStateOf(0) }
    val current = active[cursor.coerceIn(0, active.lastIndex)]
    val colors = MaterialTheme.colorScheme
    val words = androidx.compose.ui.platform.LocalResources.current
    val preview = remember(current, contacts, words) { words.messageWords(current, contacts).plainStyle(contacts) }
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerHigh.copy(alpha = 0.96f),
        tonalElevation = 2.dp,
        shadowElevation = 2.dp,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .clickable {
                    onJump(current.id)
                    if (active.size > 1) cursor = (cursor + 1) % active.size
                }
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                painterResource(R.drawable.ic_pin),
                stringResource(R.string.message_info_pinned),
                Modifier.size(18.dp),
                tint = colors.primary,
            )
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        if (current.mine) stringResource(R.string.nav_you) else contacts.displaySender(current.author),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (active.size > 1) {
                        Text(
                            "${cursor + 1}/${active.size}",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onUnpin != null) IconButton(onClick = { onUnpin(current) }) {
                Icon(Icons.Rounded.Close, stringResource(R.string.message_action_unpin), Modifier.size(18.dp))
            }
        }
    }
}

@Composable
internal fun MessageReactionsRow(
    reactionsRaw: String,
    mineAligned: Boolean,
    interactive: Boolean,
    onTapReaction: (String) -> Unit,
) {
    val badges = remember(reactionsRaw) { summarizeMessageReactions(reactionsRaw) }
    if (badges.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    FlowRow(
        modifier = Modifier.padding(top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp, if (mineAligned) Alignment.End else Alignment.Start),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (badge in badges) {
            val bg = if (badge.mine) colors.primaryContainer else colors.surfaceContainerHigh
            val stroke = if (badge.mine) colors.primary.copy(alpha = 0.55f) else colors.outlineVariant.copy(alpha = 0.6f)
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(bg)
                    .border(1.dp, stroke, CircleShape)
                    .then(if (interactive) Modifier.clickable(role = Role.Button) { onTapReaction(badge.emoji) } else Modifier)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(badge.emoji, fontSize = 13.sp)
                if (badge.count > 1) {
                    Text(
                        badge.count.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (badge.mine) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
