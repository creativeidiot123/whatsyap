package com.ankit.whatsyap

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.launch
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.lerp
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import java.time.LocalDate
import java.time.format.FormatStyle
import androidx.compose.ui.text.*
import kotlin.math.roundToInt
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun clock(time: Long): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    val is24 = android.text.format.DateFormat.is24HourFormat(context)
    return remember(time, is24) {
        Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern(if (is24) "HH:mm" else "h:mm a"))
    }
}

/** A time in a sentence: just the clock today, with the date otherwise. */
@Composable
internal fun momentText(time: Long): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    val today = time.localDate(ZoneId.systemDefault()) == LocalDate.now()
    return remember(time, today) {
        android.text.format.DateUtils.formatDateTime(context, time, android.text.format.DateUtils.FORMAT_SHOW_TIME or
            if (today) 0 else android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_ABBREV_MONTH)
    }
}

@Composable
internal fun inboxTime(time: Long): String {
    if (time <= 0) return ""
    val day = time.localDate(ZoneId.systemDefault())
    val locale = LocalConfiguration.current.locales[0]
    return when (LocalDate.now().toEpochDay() - day.toEpochDay()) {
        0L -> clock(time)
        1L -> stringResource(R.string.chat_yesterday)
        in 2L..6L -> day.format(DateTimeFormatter.ofPattern("EEEE", locale))
        else -> day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale))
    }
}

@Composable
private fun SearchBar(query: androidx.compose.foundation.text.input.TextFieldState, close: () -> Unit) {
    val label = stringResource(R.string.ui_home_appearance_search)
    val focus = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 12.dp).height(64.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        HomeHeaderButton(close, stringResource(R.string.full_screen_status_viewer_back)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, Modifier.size(22.dp))
        }
        Row(Modifier.weight(1f).padding(8.dp).height(56.dp).clip(CircleShape)
            .background(colors.surfaceContainerHigh).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_search), null, Modifier.size(24.dp), tint = colors.onSurfaceVariant)
            Spacer(Modifier.width(16.dp))
            BasicTextField(query, Modifier.weight(1f).focusRequester(focus)
                .semantics { contentDescription = label }, lineLimits = TextFieldLineLimits.SingleLine,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                decorator = { field ->
                    Box {
                        if (query.text.isEmpty()) Text(stringResource(R.string.home_search_placeholder), maxLines = 1,
                            overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
                        field()
                    }
                })
            if (query.text.isNotEmpty()) Box(Modifier.minimumInteractiveComponentSize().size(20.dp).clip(CircleShape)
                .background(colors.onSurfaceVariant.copy(alpha = .28f))
                .clickable { query.edit { replace(0, length, "") } }, contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Close, stringResource(R.string.ui_home_clear_search), Modifier.size(13.dp), tint = colors.surface)
            }
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BackHandler(onBack = close)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Inbox(
    accounts: List<AccountState>, selected: String?, select: (String?) -> Unit,
    picker: () -> Unit, actions: InboxActions, activeThread: ThreadKey?, settings: () -> Unit,
    storage: () -> Unit, prefs: AppPrefs, onSetTheme: (AppThemePreference) -> Unit,
    onSetShowUnread: (Boolean) -> Unit,
    open: (ThreadKey) -> Unit, direct: suspend (String, String) -> ThreadKey?,
    openContact: suspend (ContactPickerItem) -> ThreadKey? = { item ->
        item.existingChatId?.let { ThreadKey(item.account.id, it) }
    },
    findMessages: suspend (String?, String) -> List<MessageHit> = { _, _ -> emptyList() },
    openMessage: (ThreadKey, String) -> Unit = { key, _ -> open(key) },
    unlocked: Boolean = false, unlock: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val search = rememberTextFieldState()
    val query = search.text.toString()
    var searching by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf(Filter.All) }
    val showUnread = prefs.showUnreadFilter
    var edit by rememberSaveable { mutableStateOf(false) }
    var newChat by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var showTheme by rememberSaveable { mutableStateOf(false) }
    var selectedKeys by remember(selected, filter, query) { mutableStateOf<Set<ThreadKey>>(emptySet()) }
    var muteTargets by remember { mutableStateOf<List<ThreadKey>?>(null) }
    var clearTarget by remember { mutableStateOf<ThreadKey?>(null) }
    var deleteTargets by remember { mutableStateOf<List<ThreadKey>?>(null) }
    var accountMenuId by remember { mutableStateOf<String?>(null) }
    var editingAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    var unlinkAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    val lockedList = filter == Filter.Locked
    val rows = remember(accounts, selected, lockedList) { inbox(accounts, selected, lockedList) }
    val anyLocked = remember(accounts) { accounts.any { state -> state.summaries.any { it.chat.locked } } }
    val gated = lockedList && !unlocked
    val hits by produceState(emptyList<MessageHit>(), query, selected, lockedList) {
        value = emptyList()
        if (query.trim().length < 2 || lockedList) return@produceState
        kotlinx.coroutines.delay(250)
        value = findMessages(selected, query)
    }
    val visible = remember(rows, query, filter, gated) { if (gated) emptyList() else filterRows(rows, filter, query) }
    val selectedRows = remember(visible, selectedKeys) {
        if (selectedKeys.isEmpty()) emptyList() else visible.filter { it.key in selectedKeys }
    }
    LaunchedEffect(selectedRows.size) { if (selectedRows.isEmpty() && selectedKeys.isNotEmpty()) selectedKeys = emptySet() }
    val list = rememberLazyListState()
    val header = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var lastScope by rememberSaveable { mutableStateOf(selected) }
    LaunchedEffect(query, filter) {
        if (query.isNotBlank()) list.scrollToItem(0)
    }
    LaunchedEffect(selected) {
        if (lastScope != selected) {
            lastScope = selected
            list.scrollToItem(0)
        }
    }
    BackHandler(selectedRows.isNotEmpty()) { selectedKeys = emptySet() }
    Column(Modifier.fillMaxSize().nestedScroll(header.nestedScrollConnection)) {
        if (selectedRows.isNotEmpty()) {
            ChatSelectionBar(
                selectedRows = selectedRows,
                onClearSelection = { selectedKeys = emptySet() },
                onPinToggle = {
                    val targetPin = selectedRows.any { !it.chat.pinned }
                    actions.pinAll(selectedRows.filter { it.chat.pinned != targetPin }.map { it.key }, targetPin)
                    selectedKeys = emptySet()
                },
                onMuteToggle = {
                    val allMuted = selectedRows.all { it.chat.isMutedNow() }
                    if (allMuted) {
                        actions.muteAll(selectedRows.map { it.key }, 0L)
                        selectedKeys = emptySet()
                    } else {
                        muteTargets = selectedRows.map { it.key }
                    }
                },
                onArchiveToggle = {
                    val targetArchive = selectedRows.any { !it.chat.archived }
                    actions.archiveAll(selectedRows.map { it.key }, targetArchive)
                    selectedKeys = emptySet()
                },
                onReadToggle = {
                    val markRead = selectedRows.any { it.chat.unread > 0 }
                    actions.setReadAll(selectedRows.map { it.key }, markRead)
                    selectedKeys = emptySet()
                },
                onClearChat = if (selectedRows.size == 1) ({ clearTarget = selectedRows.single().key }) else null,
                onDeleteChats = { deleteTargets = selectedRows.map { it.key } },
            )
        } else if (searching) {
            SearchBar(search) { search.edit { replace(0, length, "") }; searching = false }
        } else {
            Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 12.dp)) {
                Row(Modifier.fillMaxWidth().height(52.dp), Arrangement.spacedBy(8.dp, Alignment.End),
                    Alignment.CenterVertically) {
                    Text(stringResource(R.string.nav_chats), Modifier.weight(1f).graphicsLayer {
                        val fraction = header.state.collapsedFraction
                        alpha = ((fraction - .5f) * 2f).coerceIn(0f, 1f)
                        translationY = (1f - fraction) * 12.dp.toPx()
                    }, style = MaterialTheme.typography.headlineSmallEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    HomeHeaderButton({ searching = true }, stringResource(R.string.ui_home_appearance_search),
                        tone = colors.secondaryContainer to colors.onSecondaryContainer) {
                        Icon(painterResource(R.drawable.ic_search), null, Modifier.size(22.dp))
                    }
                    HomeHeaderButton({ newChat = true }, stringResource(R.string.home_new_chat), highlighted = true) {
                        Icon(Icons.Rounded.Add, null)
                    }
                    Box {
                        HomeHeaderButton({ menu = true }, stringResource(R.string.home_menu),
                            tone = colors.tertiaryContainer to colors.onTertiaryContainer) {
                            Icon(Icons.Rounded.MoreVert, null)
                        }
                        val hasUnread = rows.any { !it.chat.archived && it.chat.unread > 0 }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text(stringResource(R.string.home_new_chat)) }, { menu = false; newChat = true },
                                leadingIcon = { Icon(Icons.Rounded.ChatBubbleOutline, null) })
                            if (hasUnread) {
                                DropdownMenuItem({ Text(stringResource(R.string.inbox_mark_all_read)) },
                                    { menu = false; actions.markAllRead(selected) },
                                    leadingIcon = { Icon(Icons.Rounded.DoneAll, null) })
                            }
                            DropdownMenuItem({ Text(stringResource(R.string.inbox_archived)) },
                                { menu = false; filter = if (filter == Filter.Archived) Filter.All else Filter.Archived },
                                leadingIcon = { Icon(Icons.Rounded.Archive, null) })
                            if (anyLocked) DropdownMenuItem({ Text(stringResource(R.string.locked_chats)) },
                                { menu = false; filter = if (lockedList) Filter.All else Filter.Locked },
                                leadingIcon = { Icon(Icons.Rounded.Lock, null) })
                            DropdownMenuItem({ Text(stringResource(R.string.edit_filters)) }, { menu = false; edit = true },
                                leadingIcon = { Icon(Icons.Rounded.Tune, null) })
                            DropdownMenuItem({ Text(stringResource(R.string.ui_home_accounts)) }, { menu = false; picker() },
                                leadingIcon = { Icon(Icons.Rounded.ManageAccounts, null) })
                            DropdownMenuItem({ Text(stringResource(R.string.storage_title)) }, { menu = false; storage() },
                                leadingIcon = { Icon(Icons.Rounded.DataUsage, null) })
                            DropdownMenuItem({ Text(stringResource(R.string.settings_appearance)) }, { menu = false; showTheme = true },
                                leadingIcon = { Icon(Icons.Rounded.Palette, null) })
                            DropdownMenuItem({ Text(stringResource(R.string.nav_settings)) }, { menu = false; settings() },
                                leadingIcon = { Icon(Icons.Rounded.Settings, null) })
                        }
                    }
                }
                Box(Modifier.fillMaxWidth().clipToBounds().layout { measurable, constraints ->
                    val child = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                    val height = (child.height + header.state.heightOffset).roundToInt().coerceIn(0, child.height)
                    layout(child.width, height) { child.place(0, height - child.height) }
                }.graphicsLayer { alpha = (1f - header.state.collapsedFraction * 1.6f).coerceIn(0f, 1f) }) {
                    Text(stringResource(R.string.nav_chats), Modifier.onSizeChanged { header.state.heightOffsetLimit = -it.height.toFloat() },
                        style = MaterialTheme.typography.displaySmallEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize().clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
            .background(colors.surface), state = list, contentPadding = PaddingValues(bottom = 110.dp)) {
            if (accounts.isEmpty()) item("link_empty") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier.size(64.dp).clip(CircleShape).background(colors.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.PhoneAndroid, null, Modifier.size(32.dp), tint = colors.onPrimaryContainer)
                    }
                    Text(
                        stringResource(R.string.link_empty_title),
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        stringResource(R.string.link_empty_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(4.dp))
                    Button(onClick = picker) {
                        Text(stringResource(R.string.link_title))
                    }
                }
            } else item("filters") {
                val segments = buildList {
                    for (option in listOf(Filter.Groups, Filter.People, Filter.Unread, Filter.Archived, Filter.Locked)) {
                        if (option == Filter.Locked && !lockedList) continue
                        if (option == Filter.Archived && rows.none { it.chat.archived } && filter != option) continue
                        if (option == Filter.Unread && !showUnread) continue
                        val active = option == filter
                        val label = stringResource(when (option) {
                            Filter.Groups -> R.string.home_filter_groups
                            Filter.Archived -> R.string.sync_archived
                            Filter.People -> R.string.filter_people
                            Filter.Locked -> R.string.locked_chats
                            else -> R.string.home_filter_unread
                        })
                        add(HomeFilterSegment(option.name, label, active,
                            onClick = { filter = if (active) Filter.All else option },
                            hasNew = !gated && filterRows(rows, option, "").any { it.chat.unread > 0 },
                            tone = if (option == Filter.Unread) null else colors.tertiary to colors.onTertiary))
                    }
                    val accountOptionsLabel = stringResource(R.string.account_options)
                    for (state in accounts) {
                        val account = state.account
                        val active = selected == account.id
                        val tone = accountColor(account)?.let { it to it.contrastingContentColor() }
                        add(HomeFilterSegment(
                            key = account.id,
                            label = account.label,
                            checked = active,
                            onClick = { select(if (active) null else account.id) },
                            hasNew = state.unread > 0,
                            tone = tone,
                            onLongClick = { accountMenuId = account.id },
                            onLongClickLabel = accountOptionsLabel,
                            menu = {
                                AccountOptionsMenu(
                                    expanded = accountMenuId == account.id,
                                    account = account,
                                    isFiltered = active,
                                    onDismiss = { accountMenuId = null },
                                    onToggleFilter = { select(if (active) null else account.id) },
                                    onEdit = { editingAccountId = account.id },
                                    onReconnect = { actions.reconnectAccount(account.id) },
                                    onUnlink = { unlinkAccountId = account.id },
                                )
                            },
                        ))
                    }
                }
                HomeFilterBar(segments, reducedMotion = false, onEditFilters = { edit = true })
            }
            if (accounts.any { it.loading && (selected == null || selected == it.account.id) }) item("loading") {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else if (gated) item("locked") { LockGate(unlocked = unlock) }
            else if (accounts.isNotEmpty() && visible.isEmpty() && hits.isEmpty()) item("empty") {
                Text(stringResource(when {
                    query.isNotBlank() -> R.string.chat_lists_no_chats_found
                    rows.isEmpty() -> R.string.link_scope
                    else -> R.string.home_empty_chats
                }),
                    Modifier.padding(24.dp), color = colors.onSurfaceVariant)
            }
            items(visible, key = { it.account.id + "/" + it.chat.id }) { row ->
                val isSelected = row.key in selectedKeys
                fun toggleSelect() {
                    selectedKeys = if (isSelected) selectedKeys - row.key else selectedKeys + row.key
                }
                ChatRow(row, isSelected, activeThread == row.key, selectedKeys.isNotEmpty(),
                    Modifier.animateItem(), open = {
                        if (selectedKeys.isEmpty()) open(row.key) else toggleSelect()
                    }, select = ::toggleSelect)
            }
            if (hits.isNotEmpty()) item("message_hits") {
                Text(stringResource(R.string.messages_channel), Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.titleSmall, color = colors.primary)
            }
            items(hits, key = { "hit/" + it.row.account.id + "/" + it.message.chatId + "/" + it.message.id }) { hit ->
                MessageHitRow(hit) { openMessage(hit.row.key, hit.message.id) }
            }
        }
    }
    if (edit) ModalBottomSheet(onDismissRequest = { edit = false }) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(stringResource(R.string.edit_filters), style = MaterialTheme.typography.headlineSmall)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.home_filter_unread), Modifier.weight(1f))
                Switch(showUnread, { onSetShowUnread(it); if (!it && filter == Filter.Unread) filter = Filter.All })
            }
            TextButton({ edit = false; picker() }) { Text(stringResource(R.string.ui_home_accounts)) }
        }
    }
    if (showTheme) {
        ThemePickerDialog(prefs.theme, { onSetTheme(it); showTheme = false }) { showTheme = false }
    }
    muteTargets?.let { keys ->
        MuteDurationDialog(
            onSelect = { until ->
                actions.muteAll(keys, until)
                muteTargets = null
                selectedKeys = emptySet()
            },
            onDismiss = { muteTargets = null },
        )
    }
    clearTarget?.let { key ->
        ConfirmChatDangerDialog(
            titleRes = R.string.chat_action_clear,
            bodyRes = R.string.chat_action_clear_confirm,
            confirmRes = R.string.chat_action_clear,
            onConfirm = {
                actions.clearChat(key)
                clearTarget = null
                selectedKeys = emptySet()
            },
            onDismiss = { clearTarget = null },
        )
    }
    deleteTargets?.let { keys ->
        ConfirmChatDangerDialog(
            titleRes = R.string.chat_action_delete,
            bodyRes = R.string.chat_action_delete_confirm,
            confirmRes = R.string.chat_action_delete,
            onConfirm = {
                actions.deleteChats(keys)
                deleteTargets = null
                selectedKeys = emptySet()
            },
            onDismiss = { deleteTargets = null },
        )
    }
    AccountDialogs(accounts, editingAccountId, unlinkAccountId, actions.editAccount, actions.unlinkAccount) {
        editingAccountId = null
        unlinkAccountId = null
    }
    if (newChat) ModalBottomSheet(onDismissRequest = { newChat = false }) {
        NewChatSheet(
            accounts = accounts,
            selected = selected,
            direct = direct,
            openContact = openContact,
            onOpen = {
                newChat = false
                open(it)
            },
        )
    }
}

@Composable
private fun MessageHitRow(hit: MessageHit, open: () -> Unit) {
    val words = LocalResources.current
    val contacts = hit.row.contacts
    val preview = remember(hit, words) { words.messageWords(hit.message, contacts).plainStyle(contacts) }
    ListItem(
        content = { Text(hit.row.displayTitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(preview, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        trailingContent = { Text(inboxTime(hit.message.time)) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = open),
    )
}

@Composable
private fun NewChatSheet(
    accounts: List<AccountState>,
    selected: String?,
    direct: suspend (String, String) -> ThreadKey?,
    openContact: suspend (ContactPickerItem) -> ThreadKey?,
    onOpen: (ThreadKey) -> Unit,
) {
    val search = rememberTextFieldState()
    val query = search.text.toString()
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    var enterNumber by rememberSaveable { mutableStateOf(false) }
    val showAccount = accounts.size > 1 && selected == null
    val live = accounts.filter { it.account.live && (selected == null || selected == it.account.id) }
    val items = remember(accounts, selected, query) { contactPickerItems(accounts, selected, query) }
    Column(Modifier.fillMaxWidth().imePadding()) {
        val showDirect = live.isNotEmpty() && (enterNumber || (items.isEmpty() && query.isEmpty()))
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.home_new_chat),
                Modifier.weight(1f),
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (live.isNotEmpty() && (items.isNotEmpty() || query.isNotEmpty())) {
                TextButton(onClick = { enterNumber = !enterNumber }) {
                    Text(stringResource(if (enterNumber) R.string.close else R.string.contacts_enter_number))
                }
            }
        }
        if (showDirect) {
            DirectChat(live, direct, onOpen)
        }
        OutlinedTextField(
            state = search,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            lineLimits = TextFieldLineLimits.SingleLine,
            placeholder = { Text(stringResource(R.string.contacts_search_placeholder), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_search), null, Modifier.size(20.dp)) },
            trailingIcon = if (query.isNotEmpty()) ({
                IconButton(onClick = { search.edit { replace(0, length, "") } }) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.ui_home_clear_search))
                }
            }) else null,
        )
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (items.isEmpty()) {
                item("empty_contacts") {
                    Text(
                        stringResource(if (query.isNotBlank()) R.string.contacts_no_matches else R.string.contacts_empty),
                        Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(items, key = { it.account.id + "/" + it.jid }) { item ->
                val subtitle = listOfNotNull(
                    item.phone?.takeIf { it != item.displayName },
                    item.account.label.takeIf { showAccount },
                ).joinToString(" · ")
                ListItem(
                    content = { Text(item.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = if (subtitle.isNotEmpty()) ({
                        Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }) else null,
                    leadingContent = {
                        PeerAvatar(item.jid, AvatarPlaceholderGlyph.PERSON, 48.dp, Modifier.clip(CircleShape),
                            accountId = item.account.id, photoLabel = item.displayName)
                    },
                    modifier = Modifier.clickable(enabled = !opening) {
                        opening = true
                        scope.launch {
                            try { openContact(item)?.let(onOpen) } finally { opening = false }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun DirectChat(
    accounts: List<AccountState>, direct: suspend (String, String) -> ThreadKey?, open: (ThreadKey) -> Unit
) {
    val number = remember { TextFieldState() }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    val phone = internationalNumber(number.text.toString())
    Column(Modifier.fillMaxWidth().padding(16.dp).imePadding()) {
        OutlinedTextField(number, Modifier.fillMaxWidth(), readOnly = saving,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            lineLimits = TextFieldLineLimits.SingleLine,
            label = { Text(stringResource(R.string.link_phone)) },
            supportingText = { Text(stringResource(R.string.link_phone_hint)) })
        accounts.forEach { state ->
            TextButton(onClick = {
                if (!saving && phone != null) {
                    saving = true
                    scope.launch {
                        try { direct(state.account.id, phone)?.let(open) } finally { saving = false }
                    }
                }
            }, enabled = phone != null && !saving) {
                Text(stringResource(R.string.link_open_as, state.account.label))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ChatRow(
    row: InboxRow, selected: Boolean, openInPane: Boolean, selecting: Boolean, modifier: Modifier,
    open: () -> Unit, select: () -> Unit
) {
    val (account, summary, online) = row
    val chat = summary.chat
    val delivery = summary.latestDelivery
    val scheme = MaterialTheme.colorScheme
    val unread = chat.unread > 0
    val offline = stringResource(R.string.home_offline)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val progress by androidx.compose.animation.core.animateFloatAsState(
        if (pressed) 1f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "row")
    val bg = when {
        selected -> scheme.secondaryContainer
        openInPane -> scheme.surfaceContainerHighest
        unread -> scheme.primary.copy(alpha = .10f)
        else -> Color.Transparent
    }
    Row(modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 1.dp)
        .graphicsLayer {
            scaleX = 1f - .015f * progress
            scaleY = scaleX
            clip = true
            shape = RoundedCornerShape(if (selected || unread) WhatsYapRadius.Large
                else lerp(WhatsYapRadius.XSmall, WhatsYapRadius.Large, progress.coerceIn(0f, 1f)))
        }.background(bg).accountAccent(account)
        .semantics { stateDescription = account.label + if (online) "" else " · $offline" }
        .combinedClickable(interactionSource = interaction, indication = LocalIndication.current,
            onClick = open, onLongClick = select, onLongClickLabel = stringResource(R.string.chat_peek_select))
        .heightIn(min = 71.dp).padding(horizontal = 12.dp, vertical = 9.5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val kind = when {
            unread && chat.groupChat -> ChatAvatarKind.UNREAD_GROUP
            unread -> ChatAvatarKind.UNREAD
            chat.groupChat -> ChatAvatarKind.GROUP
            else -> ChatAvatarKind.NO_PHOTO
        }
        Box(Modifier.size(48.dp)) {
            PeerAvatar(row.contacts.canonicalKey(chat.id), if (chat.groupChat) AvatarPlaceholderGlyph.GROUP else AvatarPlaceholderGlyph.PERSON,
                48.dp, Modifier.clip(rememberChatAvatarShape(selected, kind)), accountId = account.id,
                photoLabel = row.displayTitle.takeUnless { selecting }, longPress = select)
            if (selected) Icon(Icons.Rounded.Check, stringResource(R.string.home_appearance_selected),
                Modifier.align(Alignment.BottomEnd).size(21.dp).background(scheme.primary, CircleShape)
                    .border(2.dp, scheme.secondaryContainer, CircleShape).padding(4.dp), tint = scheme.onPrimary)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (account.color == 0) Text(account.label, style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(row.displayTitle, Modifier.weight(1f), style = if (unread)
                    MaterialTheme.typography.titleMediumEmphasized.copy(fontWeight = FontWeight.Bold)
                    else MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(12.dp))
                Text(inboxTime(chat.updated), style = if (unread) MaterialTheme.typography.labelMediumEmphasized
                    else MaterialTheme.typography.labelMedium, color = if (unread) scheme.primary else scheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val draft = chat.draft.isNotBlank()
                val outgoing = delivery != null && delivery != Delivery.Incoming
                if (!draft && outgoing) {
                    if (delivery == Delivery.Failed) {
                        Icon(Icons.Rounded.ErrorOutline, stringResource(R.string.link_retry), Modifier.size(16.dp), tint = scheme.error)
                    } else if (delivery == Delivery.Unconfirmed) {
                        Icon(Icons.AutoMirrored.Rounded.HelpOutline, stringResource(R.string.link_uncertain), Modifier.size(16.dp))
                    } else {
                        ReceiptGlyph(receiptLevelOf(delivery.name), scheme.onSurfaceVariant, stringResource(delivery.label))
                    }
                    Spacer(Modifier.width(4.dp))
                }
                val draftPrefix = stringResource(R.string.home_draft)
                val words = LocalResources.current
                val preview = remember(summary, row.contacts, words) {
                    words.summaryWords(summary, row.contacts).plainStyle(row.contacts)
                }
                Text(buildAnnotatedString {
                    if (draft) {
                        withStyle(SpanStyle(color = scheme.primary, fontWeight = FontWeight.Medium)) { append(draftPrefix) }
                        append(chat.draft)
                    } else {
                        val lastAuthor = row.displayLastAuthor
                        if (chat.groupChat && !outgoing && lastAuthor != null) append(lastAuthor + ": ")
                        append(preview)
                    }
                }, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = if (unread && !draft) scheme.onSurface else scheme.onSurfaceVariant)
                if (!online) Icon(Icons.Rounded.CloudOff, offline, Modifier.size(15.dp))
                if (chat.isMutedNow()) {
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.AutoMirrored.Rounded.VolumeOff, stringResource(R.string.chat_muted_label), Modifier.size(15.dp), tint = scheme.onSurfaceVariant)
                }
                if (chat.pinned) {
                    Spacer(Modifier.width(4.dp))
                    Icon(painterResource(R.drawable.ic_pin), stringResource(R.string.message_info_pinned), Modifier.size(15.dp), tint = scheme.onSurfaceVariant)
                }
                if (unread) {
                    Spacer(Modifier.width(6.dp))
                    Box(Modifier.defaultMinSize(20.dp, 20.dp).background(scheme.primary, CircleShape)
                        .padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                        Text(chat.unread.toString(), color = scheme.primary.contrastingContentColor(),
                            style = MaterialTheme.typography.labelMediumEmphasized)
                    }
                }
            }
        }
    }
}
