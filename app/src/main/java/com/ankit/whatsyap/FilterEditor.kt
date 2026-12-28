package com.ankit.whatsyap

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject

private const val FILTER_NAME_LIMIT = 32
private val draftSaver = Saver<ChatFilter, String>({ it.toJson().toString() }, { chatFilter(JSONObject(it)) })

/** The list of chats that is being picked. */
private enum class Picking { Always, Never }

/** Makes or changes one filter. Nothing is saved before Save. */
@Composable
internal fun FilterEditor(
    start: ChatFilter, fresh: Boolean, accounts: List<AccountState>,
    save: (ChatFilter) -> Unit, delete: () -> Unit, back: () -> Unit,
) {
    var draft by rememberSaveable(start.id, stateSaver = draftSaver) { mutableStateOf(start) }
    val name = rememberTextFieldState(start.name)
    var picking by rememberSaveable { mutableStateOf<Picking?>(null) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var leaving by rememberSaveable { mutableStateOf(false) }
    val rows = remember(accounts) { inbox(accounts, null) }
    when (picking) {
        Picking.Always -> return ChatChooser(if (draft.kind == FilterKind.Picked) R.string.nav_chats else R.string.filter_always,
            rows, accounts.size > 1, draft.always, { picking = null }) { row, chosen ->
            draft = if (chosen) draft.copy(always = draft.always + row.key, never = draft.never.without(row))
                else draft.copy(always = draft.always.without(row))
        }
        Picking.Never -> return ChatChooser(R.string.filter_never, rows, accounts.size > 1, draft.never, { picking = null }) { row, chosen ->
            draft = if (chosen) draft.copy(never = draft.never + row.key, always = draft.always.without(row))
                else draft.copy(never = draft.never.without(row))
        }
        null -> Unit
    }
    fun edited() = draft.copy(name = name.text.toString()).tidy()
    val ready = edited()
    val picked = draft.kind == FilterKind.Picked
    // Back can come before a change is drawn, so this looks at the newest one.
    fun leave() { if (edited() == start.tidy()) back() else leaving = true }
    BackHandler(onBack = ::leave)
    Column(Modifier.fillMaxWidth().imePadding()) {
        StepHeader(stringResource(if (fresh) R.string.filter_new else R.string.filter_edit), ::leave,
            stringResource(R.string.account_save), ready.complete) { save(ready) }
        val shown = remember(ready, rows) { filterRows(rows, ready, "").size }
        Text(when {
            picked && draft.always.isEmpty() -> stringResource(R.string.filter_need_chat)
            !ready.complete -> stringResource(R.string.filter_need_name)
            else -> pluralStringResource(R.plurals.filter_matches, shown, shown)
        }, Modifier.padding(horizontal = 20.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            OutlinedTextField(name, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                inputTransformation = InputTransformation.maxLengthReject(FILTER_NAME_LIMIT),
                label = { Text(stringResource(R.string.filter_name)) },
                placeholder = { Text(start.builtInName()) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                lineLimits = TextFieldLineLimits.SingleLine)
            Choices(stringResource(R.string.filter_show)) {
                for (kind in FilterKind.entries) FilterChip(draft.kind == kind, { draft = draft.copy(kind = kind) },
                    label = { Text(stringResource(kind.title)) })
            }
            if (!picked && (accounts.size > 1 || draft.accounts.isNotEmpty())) Choices(stringResource(R.string.ui_home_accounts)) {
                FilterChip(draft.accounts.isEmpty(), { draft = draft.copy(accounts = emptySet()) },
                    label = { Text(stringResource(R.string.account_all)) })
                for (state in accounts) {
                    val id = state.account.id
                    val on = id in draft.accounts
                    FilterChip(on, { draft = draft.copy(accounts = if (on) draft.accounts - id else draft.accounts + id) },
                        label = { Text(state.account.label, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                }
            }
            if (!picked) {
                Toggle(R.string.filter_unread_only, draft.unread) { draft = draft.copy(unread = it) }
                Toggle(R.string.filter_skip_muted, draft.unmuted) { draft = draft.copy(unmuted = it) }
            }
            ChatsLine(if (picked) R.string.nav_chats else R.string.filter_always, rows, draft.always) { picking = Picking.Always }
            if (!picked) ChatsLine(R.string.filter_never, rows, draft.never) { picking = Picking.Never }
            if (start.own && !fresh) TextButton({ deleting = true }, modifier = Modifier.padding(horizontal = 8.dp), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.filter_delete), color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (deleting) Ask(R.string.filter_delete_ask, R.string.filter_delete_note, R.string.status_delete, delete) { deleting = false }
    if (leaving) Ask(R.string.edit_discard_title, null, R.string.edit_discard, back) { leaving = false }
}

@Composable
private fun Ask(title: Int, note: Int?, action: Int, act: () -> Unit, cancel: () -> Unit) = AlertDialog(
    onDismissRequest = cancel,
    title = { Text(stringResource(title)) },
    text = note?.let { { Text(stringResource(it)) } },
    confirmButton = {
        TextButton(act, shapes = ButtonDefaults.shapes()) { Text(stringResource(action), color = MaterialTheme.colorScheme.error) }
    },
    dismissButton = { TextButton(cancel, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.account_cancel)) } },
)

@Composable
private fun StepHeader(title: String, back: () -> Unit, action: String, enabled: Boolean, act: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(back, shapes = IconButtonDefaults.shapes()) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.full_screen_status_viewer_back))
        }
        Text(title, Modifier.weight(1f).padding(horizontal = 4.dp), style = MaterialTheme.typography.headlineSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Button(act, enabled = enabled, shapes = ButtonDefaults.shapes()) { Text(action) }
    }
}

@Composable
private fun Choices(title: String, chips: @Composable () -> Unit) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { chips() }
    }
}

@Composable
private fun Toggle(title: Int, on: Boolean, set: (Boolean) -> Unit) = ListItem(
    content = { Text(stringResource(title)) },
    trailingContent = { Switch(on, null) },
    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    modifier = Modifier.toggleable(on, role = Role.Switch, onValueChange = set).padding(horizontal = 4.dp),
)

@Composable
private fun ChatsLine(title: Int, rows: List<InboxRow>, chosen: Set<ThreadKey>, open: () -> Unit) {
    // Counted from the list, so a chat that is locked by now isn't given away.
    val count = remember(rows, chosen) { rows.count(chosen::has) }
    ListItem(
        content = { Text(stringResource(title)) },
        supportingContent = {
            Text(if (count == 0) stringResource(R.string.filter_none_picked) else pluralStringResource(R.plurals.filter_chat_count, count, count))
        },
        trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = open).padding(horizontal = 4.dp),
    )
}

@Composable
private fun ChatChooser(
    title: Int, rows: List<InboxRow>, showAccount: Boolean, chosen: Set<ThreadKey>, back: () -> Unit, set: (InboxRow, Boolean) -> Unit,
) {
    BackHandler(onBack = back)
    val search = rememberTextFieldState()
    val term = search.text.toString().trim()
    // Chosen chats come first, but only from when the list opened, so a tapped row stays under the finger.
    val first = remember { rows.filter(chosen::has).mapTo(HashSet()) { it.key } }
    val shown = remember(rows, term) {
        rows.filter { (it.key in first || !it.chat.archived) && (term.isEmpty() || it.contacts.matchesQuery(it.chat, term)) }
            .sortedByDescending { it.key in first }
    }
    Column(Modifier.fillMaxWidth().imePadding()) {
        StepHeader(stringResource(title), back, stringResource(R.string.edit_done), true, back)
        OutlinedTextField(search, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            lineLimits = TextFieldLineLimits.SingleLine,
            placeholder = { Text(stringResource(R.string.home_search_placeholder), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_search), null, Modifier.size(20.dp)) })
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (shown.isEmpty()) item("none") {
                Text(stringResource(R.string.chat_lists_no_chats_found), Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(shown, key = { it.account.id + "/" + it.chat.id }) { row ->
                val on = chosen.has(row)
                ChatChoice(row, on, enabled = true, showAccount) { set(row, !on) }
            }
        }
    }
}
