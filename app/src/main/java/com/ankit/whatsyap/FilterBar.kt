package com.ankit.whatsyap

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource

/** The name someone gave it, or the translated one it came with. */
@Composable
internal fun ChatFilter.title(accounts: List<AccountState>): String = when {
    name.isNotBlank() -> name
    account != null -> accounts.find { it.account.id == account }?.account?.label.orEmpty()
    else -> builtInName()
}

@Composable
internal fun ChatFilter.builtInName(): String = when (id) {
    ChatFilter.GROUPS -> stringResource(R.string.home_filter_groups)
    ChatFilter.PEOPLE -> stringResource(R.string.filter_people)
    ChatFilter.UNREAD -> stringResource(R.string.home_filter_unread)
    ChatFilter.ARCHIVED -> stringResource(R.string.sync_archived)
    ChatFilter.Locked.id -> stringResource(R.string.locked_chats)
    else -> ""
}

/** The row above the chat list. A filter and an account can be on together, and each shows even if hidden while it is on. */
@Composable
internal fun ChatFilterBar(
    row: List<ChatFilter>, rows: List<InboxRow>, accounts: List<AccountState>, active: ChatFilter, selected: String?,
    gated: Boolean, pick: (ChatFilter) -> Unit, select: (String?) -> Unit, hide: (ChatFilter) -> Unit, actions: InboxActions,
    editFilters: () -> Unit, editAccount: (String) -> Unit, unlink: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf<String?>(null) }
    val archive = remember(rows) { rows.any { it.chat.archived } }
    val news = remember(row, rows, gated) {
        if (gated) emptySet() else row.filter { filter ->
            filter.account == null && !filter.hidden && filterRows(rows, filter, "").any { it.chat.unread > 0 }
        }.mapTo(HashSet()) { it.id }
    }
    val options = stringResource(R.string.account_options)
    fun on(filter: ChatFilter) = if (filter.account != null) filter.account == selected else filter.id == active.id
    val places = (if (active == ChatFilter.Locked) row + active else row)
        .filter { on(it) || !it.hidden && (it.id != ChatFilter.ARCHIVED || archive) }
    val segments = buildList {
        for (filter in places) key(filter.id) {
            val state = filter.account?.let { id -> accounts.find { it.account.id == id } }
            val on = on(filter)
            if (state == null) add(HomeFilterSegment(filter.id, filter.title(accounts), on, onClick = { pick(filter) },
                hasNew = filter.id in news,
                tone = if (filter.id == ChatFilter.UNREAD) null else colors.tertiary to colors.onTertiary))
            else {
                val account = state.account
                val toggle = { select(if (on) null else account.id) }
                add(HomeFilterSegment(filter.id, account.label, on, onClick = toggle, icon = Icons.Rounded.Person,
                    hasNew = state.unread > 0, tone = accountColor(account)?.let { it to it.contrastingContentColor() },
                    onLongClick = { menu = account.id }, onLongClickLabel = options,
                    menu = {
                        AccountOptionsMenu(
                            expanded = menu == account.id, account = account, isFiltered = on, onDismiss = { menu = null },
                            onToggleFilter = toggle, onEdit = { editAccount(account.id) },
                            onReconnect = { actions.reconnectAccount(account.id) }, onUnlink = { unlink(account.id) },
                            onHide = { hide(filter) },
                        )
                    }))
            }
        }
    }
    HomeFilterBar(segments, reducedMotion = false, onEditFilters = editFilters)
}
