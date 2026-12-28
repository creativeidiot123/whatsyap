package com.ankit.whatsyap

import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun List<ChatFilter>.moved(id: String, by: Int): List<ChatFilter> {
    val from = indexOfFirst { it.id == id }
    val to = from + by
    if (from < 0 || to !in indices) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}

/** This row in the order of [ids]. What isn't among them, such as an account linked meanwhile, stays last. */
internal fun List<ChatFilter>.inOrder(ids: List<String>) =
    sortedBy { filter -> ids.indexOf(filter.id).let { if (it < 0) Int.MAX_VALUE else it } }

/** Replaces the filter, or puts a new one first, where it is seen right away. */
internal fun List<ChatFilter>.with(filter: ChatFilter) =
    if (any { it.id == filter.id }) map { if (it.id == filter.id) filter else it } else listOf(filter) + this

/** All filters and accounts of the row: their order, which of them show, and the way to change one or make a new one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilterSheet(
    row: List<ChatFilter>, accounts: List<AccountState>, change: ((List<ChatFilter>) -> List<ChatFilter>) -> Unit,
    setHidden: (ChatFilter, Boolean) -> Unit, editAccount: (String) -> Unit, openAccounts: () -> Unit, close: () -> Unit,
) {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    ModalBottomSheet(
        onDismissRequest = close, sheetState = rememberListSheet(), containerColor = LocalWaColors.current.elevatedBar,
        // A slip of the finger must not throw away a filter that is half made. Back asks first.
        sheetGesturesEnabled = editing == null,
        dragHandle = { if (editing == null) BottomSheetDefaults.DragHandle() else Spacer(Modifier.height(20.dp)) },
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = true, shouldDismissOnClickOutside = editing == null),
    ) {
        val id = editing
        if (id == null) FilterList(row, accounts, change, setHidden, { editing = it }, editAccount, openAccounts)
        else {
            val known = row.find { it.id == id }
            FilterEditor(known ?: ChatFilter(id), known == null, accounts,
                save = { filter -> change { it.with(filter) }; editing = null },
                delete = { change { all -> all.filter { it.id != id } }; editing = null },
                back = { editing = null })
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FilterList(
    row: List<ChatFilter>, accounts: List<AccountState>, change: ((List<ChatFilter>) -> List<ChatFilter>) -> Unit,
    setHidden: (ChatFilter, Boolean) -> Unit, edit: (String) -> Unit, editAccount: (String) -> Unit, openAccounts: () -> Unit,
) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val settle = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    // The order under the finger. It is saved when the finger lets go.
    var order by remember(row) { mutableStateOf(row) }
    var held by remember { mutableStateOf<String?>(null) }
    var shift by remember { mutableFloatStateOf(0f) }
    var landing by remember { mutableStateOf<Job?>(null) }
    fun drag(id: String, by: Float) {
        if (id != held) return
        shift += by
        val step = if (shift > 0) 1 else -1
        val next = order.getOrNull(order.indexOfFirst { it.id == id } + step)
        if (next == null) { shift = 0f; return }
        val height = list.layoutInfo.visibleItemsInfo.find { it.key == next.id }?.size ?: return
        if (abs(shift) <= height / 2f) return
        order = order.moved(id, step)
        shift -= step * height
        // The list would otherwise follow its first row to the new place.
        list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
    }
    fun drop() {
        val ids = order.map { it.id }
        change { it.inOrder(ids) }
        landing = scope.launch {
            animate(shift, 0f, animationSpec = settle) { value, _ -> shift = value }
            held = null
        }
    }
    // A row held at the edge pulls the rest of the list along.
    LaunchedEffect(held) {
        val id = held ?: return@LaunchedEffect
        while (true) {
            withFrameNanos { }
            val view = list.layoutInfo
            val row = view.visibleItemsInfo.find { it.key == id }
            if (row == null || landing?.isActive == true) continue
            val top = row.offset + shift
            val over = minOf(top - view.viewportStartOffset, 0f) + maxOf(top + row.size - view.viewportEndOffset, 0f)
            val moved = if (over == 0f) 0f else list.scrollBy(over / 6)
            if (moved != 0f) drag(id, moved)
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.edit_filters), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.width(8.dp))
            Button({ edit(ChatFilter.new().id) }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.filter_new))
            }
        }
        Text(stringResource(R.string.filter_list_note), Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), list, contentPadding = PaddingValues(bottom = 24.dp)) {
            items(order, key = { it.id }) { filter ->
                val mine = held == filter.id
                val account = filter.account
                FilterLine(filter, accounts, mine,
                    if (mine) Modifier.zIndex(1f).graphicsLayer { translationY = shift } else movingRow(),
                    Modifier.pointerInput(filter.id, row) {
                        try {
                            detectDragGestures(onDragStart = { landing?.cancel(); held = filter.id; shift = 0f },
                                onDragEnd = ::drop, onDragCancel = ::drop) { point, by -> point.consume(); drag(filter.id, by.y) }
                        } finally {
                            // The row changed under the finger, for example because an account was linked.
                            if (held == filter.id && landing?.isActive != true) { held = null; shift = 0f }
                        }
                    },
                    move = { by -> change { it.moved(filter.id, by) } }, show = { setHidden(filter, !it) },
                    edit = if (account != null) ({ editAccount(account) }) else if (filter.editable) ({ edit(filter.id) }) else null)
            }
            item("accounts") {
                TextButton(openAccounts, modifier = Modifier.padding(horizontal = 12.dp), shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.ui_home_accounts))
                }
            }
        }
    }
}

@Composable
private fun FilterLine(
    filter: ChatFilter, accounts: List<AccountState>, held: Boolean, modifier: Modifier, handle: Modifier,
    move: (Int) -> Unit, show: (Boolean) -> Unit, edit: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val title = filter.title(accounts)
    val up = stringResource(R.string.filter_move_up)
    val down = stringResource(R.string.filter_move_down)
    Row(modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(RoundedCornerShape(16.dp))
        .background(if (held) colors.surfaceContainerHighest else Color.Transparent)
        .then(if (edit == null) Modifier else Modifier.clickable(onClickLabel = stringResource(R.string.message_action_edit), onClick = edit))
        .semantics(mergeDescendants = true) {
            customActions = listOf(CustomAccessibilityAction(up) { move(-1); true }, CustomAccessibilityAction(down) { move(1); true })
        }
        .heightIn(min = 64.dp).height(IntrinsicSize.Min).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        // As tall as the row, or a finger between two handles would drag the sheet away.
        Box(handle.width(48.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.DragHandle, null, tint = colors.onSurfaceVariant)
        }
        val account = accounts.find { it.account.id == filter.account }?.account
        if (account != null) Icon(Icons.Rounded.Person, null, Modifier.padding(end = 8.dp).size(20.dp),
            tint = accountColor(account) ?: colors.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val summary = filter.summary(accounts)
            if (summary != title) Text(summary, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (edit != null) Icon(Icons.Rounded.Edit, null, Modifier.padding(horizontal = 12.dp).size(20.dp), tint = colors.onSurfaceVariant)
        Switch(!filter.hidden, show, Modifier.semantics { contentDescription = title })
    }
}

/** What the filter lets through, in a few words. */
@Composable
private fun ChatFilter.summary(states: List<AccountState>): String {
    if (id == ChatFilter.ARCHIVED) return stringResource(R.string.filter_archived_note)
    if (account != null) return stringResource(R.string.filter_account_note)
    val parts = buildList {
        if (kind != FilterKind.All) add(stringResource(kind.title))
        for (state in states) if (state.account.id in accounts) add(state.account.label)
        if (kind != FilterKind.Picked && accounts.any { id -> states.none { it.account.id == id } }) add(stringResource(R.string.filter_account_gone))
        if (unread) add(stringResource(R.string.home_filter_unread))
        if (unmuted) add(stringResource(R.string.filter_not_muted))
    }
    return parts.joinToString(" · ").ifEmpty { stringResource(FilterKind.All.title) }
}

internal val FilterKind.title get() = when (this) {
    FilterKind.All -> R.string.filter_kind_all
    FilterKind.People -> R.string.filter_people
    FilterKind.Groups -> R.string.home_filter_groups
    FilterKind.Picked -> R.string.filter_kind_picked
}
