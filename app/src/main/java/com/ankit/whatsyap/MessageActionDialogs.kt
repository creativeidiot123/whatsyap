package com.ankit.whatsyap

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

@Composable
internal fun EditMessageDialog(
    initialText: String,
    saving: Boolean = false,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val field = rememberTextFieldState(initialText)
    val trimmed = field.text.toString().trim()
    val changed = trimmed.isNotEmpty() && trimmed != initialText.trim()
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(R.string.message_edit_title)) },
        text = {
            OutlinedTextField(
                state = field,
                readOnly = saving,
                modifier = Modifier.fillMaxWidth(),
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(trimmed) }, shapes = ButtonDefaults.shapes(), enabled = changed && !saving) {
                Text(stringResource(R.string.message_edit_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes(), enabled = !saving) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

@Composable
internal fun DeleteMessageDialog(
    count: Int = 1,
    canDeleteForEveryone: Boolean,
    refusal: Int? = null,
    onDeleteForMe: () -> Unit,
    onDeleteForEveryone: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (count <= 1) stringResource(R.string.message_delete_title)
                else pluralStringResource(R.plurals.message_delete_title_many, count, count),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canDeleteForEveryone) {
                    OutlinedButton(onClick = onDeleteForEveryone, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.message_delete_for_everyone), color = scheme.error)
                    }
                } else if (refusal != null) Text(stringResource(refusal), Modifier.padding(bottom = 8.dp))
                OutlinedButton(onClick = onDeleteForMe, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.message_delete_for_me), color = scheme.error)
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
internal fun MessageInfoDialog(
    message: Message,
    accountLabel: String,
    contacts: ContactBook,
    receipts: List<GroupReceipt> = emptyList(),
    onDismiss: () -> Unit,
) {
    val sender = if (message.mine) stringResource(R.string.nav_you) else contacts.displaySender(message.author)
    val timeText = remember(message.time) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(message.time))
    }
    val reactionsSummary = remember(message.reactions) {
        summarizeMessageReactions(message.reactions).joinToString("  ") { badge ->
            if (badge.count > 1) "${badge.emoji} ${badge.count}" else badge.emoji
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.message_action_info)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InfoField(stringResource(R.string.message_info_sender), sender)
                InfoField(stringResource(R.string.message_info_time), timeText)
                InfoField(stringResource(R.string.message_info_status), stringResource(message.delivery.label))
                InfoField(stringResource(R.string.message_info_account), accountLabel)
                if (message.editedAt > 0) InfoField(stringResource(R.string.message_edited), momentText(message.editedAt))
                val (read, delivered) = receipts.partition { it.readAt > 0 }
                @Composable fun people(label: Int, rows: List<GroupReceipt>, time: (GroupReceipt) -> Long) {
                    if (rows.isEmpty()) return
                    val lines = rows.map { contacts.displaySender(it.member) + " · " + momentText(time(it)) }
                    InfoField(stringResource(label), lines.joinToString("\n"))
                }
                people(R.string.info_read_by, read) { it.readAt }
                people(R.string.info_delivered_to, delivered) { it.deliveredAt }
                if (message.starred) {
                    InfoField(stringResource(R.string.message_action_star), stringResource(R.string.message_info_starred))
                }
                if (message.isPinnedNow()) {
                    InfoField(stringResource(R.string.message_action_pin), stringResource(R.string.message_info_pinned))
                }
                if (reactionsSummary.isNotEmpty()) {
                    InfoField(stringResource(R.string.message_action_react), reactionsSummary)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.common_ok))
            }
        },
    )
}

@Composable
private fun InfoField(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatPickerSheet(
    title: Int,
    states: List<AccountState>,
    limit: ForwardLimit,
    onSelect: (List<ThreadKey>) -> Unit,
    onDismiss: () -> Unit,
) {
    val search = rememberTextFieldState()
    val term = search.text.toString().trim()
    var selection by remember { mutableStateOf<List<ThreadKey>>(emptyList()) }
    val available = remember(states) {
        states.flatMap { state -> inbox(listOf(state), state.account.id).filterNot { state.readOnly(it.chat.id) } }
            .sortedByDescending { it.chat.updated }
    }
    val availableKeys = remember(available) { available.mapTo(hashSetOf()) { it.key } }
    val picked = remember(selection, availableKeys) { selection.filter(availableKeys::contains) }
    val groups = remember(available, picked) { available.count { it.chat.groupChat && it.key in picked } }
    val targets = remember(available, term) {
        if (term.isEmpty()) available else available.filter { it.contacts.matchesQuery(it.chat, term) }
    }
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberListSheet(), containerColor = LocalWaColors.current.elevatedBar) {
        Column(Modifier.fillMaxWidth().imePadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(title),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (picked.isNotEmpty()) {
                    FilledTonalButton(onClick = { onSelect(picked) }, shapes = ButtonDefaults.shapes()) {
                        Icon(Icons.AutoMirrored.Rounded.Send, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.message_forward_send_count, picked.size))
                    }
                }
            }
            val rule = when {
                limit.chats == 1 || picked.size >= limit.chats -> pluralStringResource(R.plurals.pick_limit, limit.chats, limit.chats)
                limit.groups < limit.chats -> stringResource(R.string.forward_one_group)
                else -> null
            }
            if (rule != null) Text(rule, Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall, color = colors.primary)
            OutlinedTextField(
                state = search,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                lineLimits = TextFieldLineLimits.SingleLine,
                placeholder = { Text(stringResource(R.string.home_search_placeholder)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_search), null, Modifier.size(20.dp)) },
            )
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(bottom = 24.dp)) {
                if (targets.isEmpty()) {
                    item("empty_forward") {
                        Text(
                            stringResource(R.string.chat_lists_no_chats_found),
                            Modifier.padding(20.dp),
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                items(targets, key = { it.account.id + "/" + it.chat.id }) { row ->
                    val chosen = row.key in picked
                    val room = chosen || limit.allows(picked.size + 1, groups + if (row.chat.groupChat) 1 else 0)
                    ListItem(
                        content = { Text(row.displayTitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = if (states.size > 1) ({ Text(row.account.label) }) else null,
                        leadingContent = {
                            Avatar(
                                if (row.chat.groupChat) row.chat.id else row.contacts.canonicalKey(row.chat.id),
                                40,
                                group = row.chat.groupChat, accountId = row.account.id,
                            )
                        },
                        trailingContent = {
                            Checkbox(checked = chosen, onCheckedChange = null, enabled = room)
                        },
                        colors = ListItemDefaults.colors(
                            containerColor = if (chosen) colors.primaryContainer.copy(alpha = 0.35f) else androidx.compose.ui.graphics.Color.Transparent,
                        ),
                        modifier = Modifier.clickable(enabled = room) {
                            selection = if (chosen) picked - row.key else picked + row.key
                        },
                    )
                }
            }
        }
    }
}
