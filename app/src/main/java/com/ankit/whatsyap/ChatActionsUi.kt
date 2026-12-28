package com.ankit.whatsyap

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.unit.dp

private const val EIGHT_HOURS_MS = 8L * 60 * 60 * 1000
private const val ONE_WEEK_MS = 7L * 24 * 60 * 60 * 1000

internal fun Chat.isMutedNow(now: Long = SystemClock.now()): Boolean =
    mutedUntil == Long.MAX_VALUE || mutedUntil > now

internal data class InboxActions(
    val pin: (List<ThreadKey>, Boolean, PinPlace) -> Unit,
    val archiveAll: (List<ThreadKey>, Boolean) -> Unit,
    val muteAll: (List<ThreadKey>, Long) -> Unit,
    val setReadAll: (List<ThreadKey>, Boolean) -> Unit,
    val markAllRead: (String?) -> Unit,
    val clearChat: (ThreadKey) -> Unit,
    val deleteChats: (List<ThreadKey>) -> Unit,
    val editAccount: (String, String, Int?) -> Unit,
    val reconnectAccount: (String) -> Unit,
    val unlinkAccount: (String) -> Unit,
)

@Composable
internal fun ChatSelectionBar(
    selectedRows: List<InboxRow>,
    onClearSelection: () -> Unit,
    onPinToggle: () -> Unit,
    onMuteToggle: () -> Unit,
    onArchiveToggle: () -> Unit,
    onReadToggle: () -> Unit,
    onClearChat: (() -> Unit)?,
    onDeleteChats: () -> Unit,
    allowArchive: Boolean = true,
    place: PinPlace = PinPlace.Chats,
) {
    val scheme = MaterialTheme.colorScheme
    val anyUnpinned = selectedRows.any { !it.chat.pinnedIn(place) }
    val allMuted = selectedRows.all { it.chat.isMutedNow() }
    val allArchived = selectedRows.all { it.chat.archived }
    val anyUnread = selectedRows.any { it.chat.unread > 0 }
    var overflow by remember { mutableStateOf(false) }

    Row(
        Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClearSelection, shapes = IconButtonDefaults.shapes()) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.chat_clear_selection))
        }
        SelectionCount(selectedRows.size, Modifier.weight(1f).padding(start = 8.dp))
        IconButton(onClick = onPinToggle, shapes = IconButtonDefaults.shapes()) {
            Icon(
                painterResource(R.drawable.ic_pin),
                stringResource(if (anyUnpinned) R.string.chat_action_pin else R.string.chat_action_unpin),
            )
        }
        IconButton(onClick = onMuteToggle, shapes = IconButtonDefaults.shapes()) {
            Icon(
                if (allMuted) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                stringResource(if (allMuted) R.string.chat_action_unmute else R.string.chat_action_mute),
            )
        }
        if (allowArchive) {
            IconButton(onClick = onArchiveToggle, shapes = IconButtonDefaults.shapes()) {
                Icon(
                    if (allArchived) Icons.Rounded.Unarchive else Icons.Rounded.Archive,
                    stringResource(if (allArchived) R.string.chat_action_unarchive else R.string.chat_action_archive),
                )
            }
        }
        Box {
            IconButton(onClick = { overflow = true }, shapes = IconButtonDefaults.shapes()) {
                Icon(Icons.Rounded.MoreVert, stringResource(R.string.home_menu))
            }
            DropdownMenu(overflow, { overflow = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(if (anyUnread) R.string.chat_action_mark_read else R.string.chat_action_mark_unread)) },
                    onClick = { overflow = false; onReadToggle() },
                    leadingIcon = {
                        Icon(
                            if (anyUnread) Icons.Rounded.MarkChatRead else Icons.Rounded.MarkChatUnread,
                            null,
                        )
                    },
                )
                if (onClearChat != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_action_clear)) },
                        onClick = { overflow = false; onClearChat() },
                        leadingIcon = { Icon(Icons.Rounded.CleaningServices, null) },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_action_delete), color = scheme.error) },
                    onClick = { overflow = false; onDeleteChats() },
                    leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = scheme.error) },
                )
            }
        }
    }
}

@Composable
internal fun MuteDurationDialog(
    onSelect: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_action_mute)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onSelect(SystemClock.now() + EIGHT_HOURS_MS) },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.chat_mute_8h)) }
                OutlinedButton(
                    onClick = { onSelect(SystemClock.now() + ONE_WEEK_MS) },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.chat_mute_1w)) }
                OutlinedButton(
                    onClick = { onSelect(Long.MAX_VALUE) },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.chat_mute_always)) }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

private val TIMERS = listOf(0 to R.string.wa_off, 86_400 to R.string.wa_day, 604_800 to R.string.wa_week,
    7_776_000 to R.string.wa_quarter)

@Composable
private fun timerName(seconds: Int): String = TIMERS.find { it.first == seconds }?.let { stringResource(it.second) }
    ?: androidx.compose.ui.platform.LocalResources.current.timerLength(seconds)

@Composable
internal fun TimerDialog(current: Int, onSelect: (Int) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.wa_disappearing)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.timer_hint))
                for ((seconds, label) in TIMERS) OutlinedButton({ onSelect(seconds) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth(),
                    enabled = seconds != current) { Text(stringResource(label)) }
            }
        },
        confirmButton = { TextButton(onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
internal fun ConfirmChatDangerDialog(
    titleRes: Int,
    bodyRes: Int,
    confirmRes: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(titleRes)) },
        text = { Text(stringResource(bodyRes)) },
        confirmButton = {
            TextButton(onClick = onConfirm, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(confirmRes), color = scheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ChatInfoSheet(
    chat: Chat,
    state: AccountState,
    history: List<Message>,
    media: List<Message>?,
    viewMedia: (String) -> Unit,
    openGroup: (String) -> Unit,
    onLeave: () -> Unit,
    caller: @Composable (String) -> CallActions,
    message: suspend (ContactPickerItem) -> Unit,
    jump: (String) -> Unit,
    onCallVoice: (() -> Unit)?,
    onCallVideo: (() -> Unit)?,
    onSearch: () -> Unit,
    onPin: () -> Unit,
    onMuteToggle: () -> Unit,
    onArchiveToggle: () -> Unit,
    onRetention: (() -> Unit)?,
    onTimer: (() -> Unit)? = null,
    onClearChat: () -> Unit,
    onDeleteChat: () -> Unit,
    onDismiss: () -> Unit,
    activity: String? = null,
    pinned: Boolean = chat.pinned,
) {
    val scheme = MaterialTheme.colorScheme
    val muted = chat.isMutedNow()
    PeerInfo(chat, state, history, onDismiss, message, jump, caller, media, viewMedia, openGroup, activity,
        actions = {
            ProfileActions(onCallVoice, onCallVideo, onSearch, onDismiss)
        },
        settings = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val canLeave = chat.canLeave && state.account.live && state.online && !state.readOnly(chat.id)
                ProfileHeading(if (chat.groupChat) R.string.peer_group_settings else R.string.peer_chat_settings)

                InfoActionRow(
                    first = true,
                    icon = { Icon(painterResource(R.drawable.ic_pin), null) },
                    label = stringResource(if (pinned) R.string.chat_action_unpin else R.string.chat_action_pin),
                    onClick = { onDismiss(); onPin() },
                )
                InfoActionRow(
                    icon = {
                        Icon(
                            if (muted) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                            null,
                        )
                    },
                    label = stringResource(if (muted) R.string.chat_action_unmute else R.string.chat_action_mute),
                    onClick = { onDismiss(); onMuteToggle() },
                )
                InfoActionRow(
                    icon = { Icon(if (chat.archived) Icons.Rounded.Unarchive else Icons.Rounded.Archive, null) },
                    label = stringResource(if (chat.archived) R.string.chat_action_unarchive else R.string.chat_action_archive),
                    onClick = { onDismiss(); onArchiveToggle() },
                )
                if (onTimer != null) {
                    InfoActionRow(
                        icon = { Icon(Icons.Rounded.Timer, null) },
                        label = stringResource(R.string.wa_disappearing) + " · " + timerName(chat.timer),
                        onClick = { onDismiss(); onTimer() },
                    )
                }
                if (onRetention != null) {
                    InfoActionRow(
                        icon = { Icon(Icons.Rounded.AutoDelete, null) },
                        label = stringResource(R.string.media_retention),
                        onClick = { onDismiss(); onRetention() },
                    )
                }
                InfoActionRow(
                    last = true,
                    icon = { Icon(Icons.Rounded.CleaningServices, null) },
                    label = stringResource(R.string.chat_action_clear),
                    onClick = { onDismiss(); onClearChat() },
                )
                Spacer(Modifier.height(8.dp))
                InfoActionRow(
                    first = true, last = !canLeave || state.exits[chat.id] != null,
                    icon = { Icon(Icons.Rounded.DeleteOutline, null, tint = scheme.error) },
                    label = stringResource(R.string.chat_action_delete),
                    destructive = true,
                    onClick = { onDismiss(); onDeleteChat() },
                )
                if (chat.canLeave && state.account.live) {
                    val exit = state.exits[chat.id]
                    if (exit != null) Text(stringResource(exit.label), Modifier.padding(12.dp))
                    if (canLeave) LeaveGroupAction(chat.id, first = exit != null, onLeave = onLeave)
                }
            }
        },
    )
}

@Composable
internal fun LeaveGroupAction(id: String, first: Boolean = true, onLeave: () -> Unit) {
    var confirm by rememberSaveable(id) { mutableStateOf(false) }
    InfoActionRow(
        first = first, last = true,
        icon = { Icon(Icons.AutoMirrored.Rounded.ExitToApp, null, tint = MaterialTheme.colorScheme.error) },
        label = stringResource(R.string.peer_leave),
        destructive = true,
        onClick = { confirm = true },
    )
    if (confirm) ConfirmChatDangerDialog(R.string.peer_leave, R.string.peer_leave_confirm, R.string.peer_leave,
        onConfirm = { confirm = false; onLeave() }, onDismiss = { confirm = false })
}

@Composable
private fun InfoActionRow(
    icon: @Composable () -> Unit,
    label: String,
    destructive: Boolean = false,
    first: Boolean = false,
    last: Boolean = false,
    onClick: () -> Unit,
) {
    ListItem(
        content = {
            Text(
                label,
                color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
        },
        leadingContent = icon,
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.clip(profileRowShape(first, last)).clickable(onClick = onClick),
    )
}
