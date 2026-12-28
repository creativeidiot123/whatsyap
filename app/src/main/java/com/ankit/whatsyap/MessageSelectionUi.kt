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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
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

/** Someone's own message can go for 60 hours. WhatsApp gives a group admin two days for anyone else's. */
private fun Message.revocable(live: Boolean, now: Long) = !live || now - time <= (if (mine) 60L else 48L) * 60 * 60_000L

/** [admin] is whether this account is an admin of the group, or null while that isn't known. */
internal fun canRevokeSelectedMessages(messages: List<Message>, live: Boolean, admin: Boolean? = false, now: Long = SystemClock.now()): Boolean =
    messages.isNotEmpty() && messages.all { m ->
        !m.revoked && !m.system && m.revocable(live, now) &&
            if (m.mine) m.delivery in listOf(Delivery.Sent, Delivery.Delivered, Delivery.Read)
            else admin == true && m.delivery == Delivery.Incoming && m.author.isNotBlank()
    }

/** Why a selection can only be deleted here, if there is something to say about it. */
@androidx.annotation.StringRes
internal fun revokeRefusal(messages: List<Message>, live: Boolean, admin: Boolean?, now: Long = SystemClock.now()): Int? = when {
    admin == false && messages.any { !it.mine } -> R.string.message_delete_only_own
    messages.any { !it.revocable(live, now) } -> R.string.message_delete_too_late
    admin == null && messages.any { !it.mine } -> R.string.message_delete_admin_unknown
    else -> null
}

internal fun canReactOrPinMessage(message: Message, live: Boolean): Boolean =
    !message.revoked && !message.system && message.noteCode != NOTE_WAITING &&
        (!live || message.delivery in listOf(Delivery.Incoming, Delivery.Sent, Delivery.Delivered, Delivery.Read))

internal fun canForwardMessage(message: Message, live: Boolean): Boolean =
    !message.revoked && if (message.media != null) live || message.copyableText().isNotEmpty()
        else if (message.noteCode == "contact") noteContacts(message.note).let { cards -> cards.isNotEmpty() && cards.all { it.phone.isNotEmpty() } }
        else (message.note.isEmpty() || message.noteCode in SENDABLE_NOTES) && message.copyableText().isNotEmpty() ||
            message.noteCode == "location"

/** Only the number, because the buttons beside it leave no space for words. Screen readers get the words. */
@Composable
internal fun SelectionCount(count: Int, modifier: Modifier = Modifier) {
    val words = if (count == 1) stringResource(R.string.ui_chat_1_selected)
        else stringResource(R.string.inbox_selected_count, count)
    val locale = LocalConfiguration.current.locales[0]
    val number = remember(count, locale) { java.text.NumberFormat.getIntegerInstance(locale).format(count) }
    Text(number, modifier.clearAndSetSemantics { contentDescription = words },
        style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1)
}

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
    onSticker: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val showCopyInBar = selected.size > 1 && onCopy != null
    val hasOverflow = (selected.size == 1 && onCopy != null) ||
        onPinToggle != null || onEdit != null || onSaveMedia != null || onShare != null || onInfo != null || onSticker != null

    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClear, shapes = IconButtonDefaults.shapes()) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.chat_clear_selection))
        }
        SelectionCount(selected.size, Modifier.weight(1f).padding(start = 4.dp))
        if (selected.size == 1 && onReply != null) {
            IconButton(onClick = onReply, shapes = IconButtonDefaults.shapes()) {
                Icon(Icons.AutoMirrored.Rounded.Reply, stringResource(R.string.ui_full_screen_media_viewer_reply))
            }
        }
        if (onStarToggle != null) {
            IconButton(onClick = { onStarToggle(!allStarred) }, shapes = IconButtonDefaults.shapes()) {
                Icon(
                    if (allStarred) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                    stringResource(if (allStarred) R.string.message_action_unstar else R.string.message_action_star),
                )
            }
        }
        IconButton(onClick = onDelete, shapes = IconButtonDefaults.shapes()) {
            Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.message_action_delete))
        }
        if (onForward != null) {
            IconButton(onClick = onForward, shapes = IconButtonDefaults.shapes()) {
                Icon(Icons.AutoMirrored.Rounded.Forward, stringResource(R.string.message_action_forward))
            }
        }
        if (showCopyInBar) {
            IconButton(onClick = onCopy, shapes = IconButtonDefaults.shapes()) {
                Icon(Icons.Rounded.ContentCopy, stringResource(R.string.ui_git_hub_copy))
            }
        }
        if (hasOverflow) {
            Box {
                IconButton(onClick = { menu = true }, shapes = IconButtonDefaults.shapes()) {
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
                    if (onSticker != null) DropdownMenuItem(
                        text = { Text(stringResource(R.string.stickers_keep)) },
                        onClick = { menu = false; onSticker() },
                        leadingIcon = { Icon(Icons.Rounded.EmojiEmotions, null) },
                    )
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
        exit = scaleOut(motion.fastSpatialSpec(), targetScale = 0.85f) + fadeOut(motion.fastEffectsSpec()),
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
internal fun PinDurationDialog(
    onSelect: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.message_pin_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onSelect(PIN_DURATION_24H_SECS) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.message_pin_24h))
                }
                OutlinedButton(onClick = { onSelect(PIN_DURATION_7D_SECS) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.message_pin_7d))
                }
                OutlinedButton(onClick = { onSelect(PIN_DURATION_30D_SECS) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.message_pin_30d))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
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
internal fun MessageReactionsRow(
    reactionsRaw: String,
    mineAligned: Boolean,
    interactive: Boolean,
    onOpen: () -> Unit,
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
                    .then(if (interactive) Modifier.clickable(role = Role.Button, onClick = onOpen) else Modifier)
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
