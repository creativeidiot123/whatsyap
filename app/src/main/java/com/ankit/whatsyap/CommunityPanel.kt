package com.ankit.whatsyap

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CommunityGroupsPanel(
    community: CommunityThread,
    showAccount: Boolean,
    searchState: TextFieldState,
    selectedGroupKeys: Set<ThreadKey>,
    activeThread: ThreadKey?,
    actions: InboxActions,
    onOpenInfo: () -> Unit,
    onToggleCommunityPin: () -> Unit,
    onToggleSelectGroup: (ThreadKey) -> Unit,
    onClearSelection: () -> Unit,
    onOpenGroup: (ThreadKey) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val query = searchState.text.toString()
    val visibleGroups = remember(community.groups, query) { filterCommunityGroups(community.groups, query) }
    val selectedRows = remember(visibleGroups, selectedGroupKeys) {
        if (selectedGroupKeys.isEmpty()) emptyList() else visibleGroups.filter { it.key in selectedGroupKeys }
    }
    var panelMenu by remember { mutableStateOf(false) }
    var muteTargets by remember { mutableStateOf<List<ThreadKey>?>(null) }
    var clearTarget by remember { mutableStateOf<ThreadKey?>(null) }
    var deleteTargets by remember { mutableStateOf<List<ThreadKey>?>(null) }
    val listState = rememberLazyListState()
    LaunchedEffect(community.key, query) { listState.scrollToItem(0) }
    BackHandler(query.isNotEmpty() && selectedRows.isEmpty()) {
        searchState.edit { replace(0, length, "") }
    }

    Column(Modifier.fillMaxSize()) {
        if (selectedRows.isNotEmpty()) {
            ChatSelectionBar(
                selectedRows = selectedRows,
                onClearSelection = onClearSelection,
                onPinToggle = {
                    val targetPin = selectedRows.any { !it.chat.pinned }
                    actions.pinAll(selectedRows.filter { it.chat.pinned != targetPin }.map { it.key }, targetPin)
                    onClearSelection()
                },
                onMuteToggle = {
                    val allMuted = selectedRows.all { it.chat.isMutedNow() }
                    if (allMuted) {
                        actions.muteAll(selectedRows.map { it.key }, 0L)
                        onClearSelection()
                    } else {
                        muteTargets = selectedRows.map { it.key }
                    }
                },
                onArchiveToggle = {
                    val targetArchive = selectedRows.any { !it.chat.archived }
                    actions.archiveAll(selectedRows.map { it.key }, targetArchive)
                    onClearSelection()
                },
                onReadToggle = {
                    val markRead = selectedRows.any { it.chat.unread > 0 }
                    actions.setReadAll(selectedRows.map { it.key }, markRead)
                    onClearSelection()
                },
                onClearChat = if (selectedRows.size == 1) ({ clearTarget = selectedRows.single().key }) else null,
                onDeleteChats = { deleteTargets = selectedRows.map { it.key } },
                allowArchive = false,
            )
        } else {
            Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp), Alignment.Top) {
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(WhatsYapRadius.Medium))
                            .clickable(onClick = onOpenInfo).padding(vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                community.title,
                                Modifier.weight(1f, fill = false),
                                style = MaterialTheme.typography.titleLargeEmphasized,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                stringResource(R.string.community_info),
                                Modifier.size(20.dp),
                                tint = scheme.onSurfaceVariant,
                            )
                        }
                        val groupLabel = pluralStringResource(R.plurals.community_groups_count, community.groups.size, community.groups.size)
                        val memberLabel = if (community.memberCount > 0) {
                            pluralStringResource(R.plurals.community_members_count, community.memberCount, community.memberCount)
                        } else null
                        val meta = listOfNotNull(memberLabel, groupLabel, if (showAccount) community.account.label else null)
                            .joinToString(" · ")
                        Text(meta, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (community.description.isNotBlank()) {
                            Text(
                                community.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    val pinLabel = stringResource(if (community.pinned) R.string.community_action_unpin else R.string.community_action_pin)
                    FilledTonalIconToggleButton(
                        checked = community.pinned,
                        onCheckedChange = { onToggleCommunityPin() },
                        shapes = IconButtonDefaults.toggleableShapes(),
                        colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
                            containerColor = scheme.surfaceContainerHigh,
                            contentColor = scheme.onSurfaceVariant,
                            checkedContainerColor = scheme.primaryContainer,
                            checkedContentColor = scheme.onPrimaryContainer,
                        ),
                    ) {
                        Icon(painterResource(R.drawable.ic_pin), pinLabel, Modifier.size(18.dp))
                    }
                    Box {
                        IconButton(onClick = { panelMenu = true }) {
                            Icon(Icons.Rounded.MoreVert, stringResource(R.string.community_menu))
                        }
                        DropdownMenu(panelMenu, { panelMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.community_info)) },
                                onClick = { panelMenu = false; onOpenInfo() },
                                leadingIcon = { Icon(Icons.Rounded.Info, null) },
                            )
                            DropdownMenuItem(
                                text = { Text(pinLabel) },
                                onClick = { panelMenu = false; onToggleCommunityPin() },
                                leadingIcon = { Icon(painterResource(R.drawable.ic_pin), null) },
                            )
                            if (community.unreadGroups > 0) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.inbox_mark_all_read)) },
                                    onClick = {
                                        panelMenu = false
                                        actions.setReadAll(community.groups.filter { it.chat.unread > 0 }.map { it.key }, true)
                                    },
                                    leadingIcon = { Icon(Icons.Rounded.DoneAll, null) },
                                )
                            }
                        }
                    }
                }
                CommunitySearchPill(searchState)
            }
        }

        HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.6f))

        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 6.dp, bottom = 110.dp)) {
            if (visibleGroups.isEmpty()) {
                item("empty_groups") {
                    Text(
                        stringResource(if (query.isNotBlank()) R.string.community_no_groups_match else R.string.community_no_groups),
                        Modifier.padding(20.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            items(visibleGroups, key = { it.account.id + "/" + it.chat.id }) { row ->
                val isSelected = row.key in selectedGroupKeys
                CommunityGroupRow(
                    row = row,
                    selected = isSelected,
                    selecting = selectedRows.isNotEmpty(),
                    openInPane = activeThread == row.key,
                    modifier = Modifier.animateItem(),
                    onOpen = { if (selectedRows.isEmpty()) onOpenGroup(row.key) else onToggleSelectGroup(row.key) },
                    onSelect = { onToggleSelectGroup(row.key) },
                    onTogglePin = { actions.pin(row.key) },
                )
            }
        }
    }

    muteTargets?.let { keys ->
        MuteDurationDialog(
            onSelect = { until ->
                actions.muteAll(keys, until)
                muteTargets = null
                onClearSelection()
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
                onClearSelection()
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
                onClearSelection()
            },
            onDismiss = { deleteTargets = null },
        )
    }
}

@Composable
private fun CommunitySearchPill(query: TextFieldState) {
    val scheme = MaterialTheme.colorScheme
    val searchLabel = stringResource(R.string.community_search_groups)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 42.dp).clip(CircleShape)
            .background(scheme.surfaceContainerHigh).padding(horizontal = 14.dp, vertical = 8.dp),
        Arrangement.spacedBy(10.dp),
        Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_search), null, Modifier.size(18.dp), tint = scheme.onSurfaceVariant)
        BasicTextField(
            state = query,
            modifier = Modifier.weight(1f).semantics { contentDescription = searchLabel },
            lineLimits = TextFieldLineLimits.SingleLine,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = scheme.onSurface),
            cursorBrush = SolidColor(scheme.primary),
            decorator = { field ->
                Box {
                    if (query.text.isEmpty()) {
                        Text(searchLabel, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    field()
                }
            },
        )
        if (query.text.isNotEmpty()) {
            Box(
                Modifier.minimumInteractiveComponentSize().size(20.dp).clip(CircleShape)
                    .background(scheme.onSurfaceVariant.copy(alpha = 0.28f))
                    .clickable { query.edit { replace(0, length, "") } },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Close, stringResource(R.string.ui_home_clear_search), Modifier.size(13.dp), tint = scheme.surface)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CommunityGroupRow(
    row: InboxRow,
    selected: Boolean,
    selecting: Boolean,
    openInPane: Boolean,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit,
    onSelect: () -> Unit,
    onTogglePin: () -> Unit,
) {
    val (account, summary, online) = row
    val chat = summary.chat
    val delivery = summary.latestDelivery
    val scheme = MaterialTheme.colorScheme
    val unread = chat.unread > 0
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val progress by animateFloatAsState(if (pressed) 1f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "community_group_row")
    val bg = when {
        selected -> scheme.secondaryContainer
        openInPane -> scheme.surfaceContainerHighest
        unread -> scheme.primary.copy(alpha = 0.10f)
        else -> Color.Transparent
    }
    val pinActionLabel = stringResource(if (chat.pinned) R.string.chat_action_unpin else R.string.chat_action_pin)
    val announcementLabel = stringResource(R.string.community_announcements)
    val offline = stringResource(R.string.home_offline)

    Row(
        modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp)
            .graphicsLayer {
                scaleX = 1f - 0.015f * progress
                scaleY = scaleX
                clip = true
                shape = RoundedCornerShape(
                    if (selected || unread || openInPane) WhatsYapRadius.Large
                    else lerp(WhatsYapRadius.Small, WhatsYapRadius.Large, progress.coerceIn(0f, 1f))
                )
            }
            .background(bg)
            .accountAccent(account)
            .semantics {
                if (chat.isDefaultSubgroup) stateDescription = announcementLabel
                customActions = listOf(CustomAccessibilityAction(pinActionLabel) { onTogglePin(); true })
            }
            .combinedClickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onOpen,
                onLongClick = onSelect,
                onLongClickLabel = stringResource(R.string.chat_peek_select),
            )
            .heightIn(min = 66.dp)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val kind = if (unread) ChatAvatarKind.UNREAD_GROUP else ChatAvatarKind.GROUP
        Box(Modifier.size(42.dp)) {
            PeerAvatar(chat.id, AvatarPlaceholderGlyph.GROUP, 42.dp, Modifier.clip(rememberChatAvatarShape(selected, kind)),
                accountId = account.id, photoLabel = row.displayTitle.takeUnless { selecting }, longPress = onSelect)
            if (selected) {
                Icon(
                    Icons.Rounded.Check, stringResource(R.string.home_appearance_selected),
                    Modifier.align(Alignment.BottomEnd).size(18.dp).background(scheme.primary, CircleShape)
                        .border(1.5.dp, scheme.secondaryContainer, CircleShape).padding(3.dp),
                    tint = scheme.onPrimary,
                )
            } else if (chat.isDefaultSubgroup) {
                Box(
                    Modifier.align(Alignment.BottomEnd).size(18.dp).clip(CircleShape)
                        .background(scheme.tertiaryContainer).border(1.5.dp, scheme.surface, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Campaign, null, Modifier.size(11.dp), tint = scheme.onTertiaryContainer)
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    chat.title, Modifier.weight(1f),
                    style = if (unread) MaterialTheme.typography.titleSmallEmphasized.copy(fontWeight = FontWeight.Bold) else MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    inboxTime(chat.updated),
                    style = if (unread) MaterialTheme.typography.labelSmallEmphasized else MaterialTheme.typography.labelSmall,
                    color = if (unread) scheme.primary else scheme.onSurfaceVariant,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val draft = chat.draft.isNotBlank()
                val outgoing = delivery != null && delivery != Delivery.Incoming
                if (!draft && outgoing) {
                    if (delivery == Delivery.Failed) Icon(Icons.Rounded.ErrorOutline, stringResource(R.string.link_retry), Modifier.size(15.dp), tint = scheme.error)
                    else if (delivery == Delivery.Unconfirmed) Icon(Icons.AutoMirrored.Rounded.HelpOutline, stringResource(R.string.link_uncertain), Modifier.size(15.dp))
                    else ReceiptGlyph(receiptLevelOf(delivery.name), scheme.onSurfaceVariant, stringResource(delivery.label))
                    Spacer(Modifier.width(4.dp))
                }
                val draftPrefix = stringResource(R.string.home_draft)
                val words = androidx.compose.ui.platform.LocalResources.current
                val preview = remember(summary, row.contacts, words) {
                    words.summaryWords(summary, row.contacts).plainStyle(row.contacts)
                }
                Text(
                    buildAnnotatedString {
                        if (draft) {
                            withStyle(SpanStyle(color = scheme.primary, fontWeight = FontWeight.Medium)) { append(draftPrefix) }
                            append(chat.draft)
                        } else {
                            val lastAuthor = row.displayLastAuthor
                            if (!outgoing && lastAuthor != null) append(lastAuthor + ": ")
                            append(preview)
                        }
                    },
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (unread && !draft) scheme.onSurface else scheme.onSurfaceVariant,
                )
                if (!online) Icon(Icons.Rounded.CloudOff, offline, Modifier.size(14.dp))
                if (chat.isMutedNow()) {
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.AutoMirrored.Rounded.VolumeOff, stringResource(R.string.chat_muted_label), Modifier.size(14.dp), tint = scheme.onSurfaceVariant)
                }
                if (chat.pinned) {
                    Spacer(Modifier.width(4.dp))
                    Icon(painterResource(R.drawable.ic_pin), stringResource(R.string.message_info_pinned), Modifier.size(14.dp), tint = scheme.onSurfaceVariant)
                }
                if (unread) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier.defaultMinSize(20.dp, 18.dp).background(scheme.primary, CircleShape).padding(horizontal = 5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (chat.unread > 99) "99+" else chat.unread.toString(),
                            color = scheme.primary.contrastingContentColor(),
                            style = MaterialTheme.typography.labelSmallEmphasized,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CommunityInfoSheet(
    community: CommunityThread,
    showAccount: Boolean,
    onTogglePin: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val avatarShape = rememberExpressiveMorphShape(MaterialShapes.Circle, MaterialShapes.Square, 1f)
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = LocalWaColors.current.elevatedBar) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                PeerAvatar(community.id, AvatarPlaceholderGlyph.COMMUNITY, 64.dp, Modifier.clip(avatarShape),
                    accountId = community.account.id, photoLabel = community.title)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(community.title, style = MaterialTheme.typography.headlineSmallEmphasized)
                    if (showAccount) Text(community.account.label, style = MaterialTheme.typography.labelLarge, color = scheme.primary)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (community.memberCount > 0) {
                    CommunityStatChip(pluralStringResource(R.plurals.community_members_count, community.memberCount, community.memberCount))
                }
                CommunityStatChip(pluralStringResource(R.plurals.community_groups_count, community.groups.size, community.groups.size))
                if (community.unreadMessages > 0) {
                    CommunityStatChip(pluralStringResource(R.plurals.chat_unread, community.unreadMessages, community.unreadMessages))
                }
            }
            if (community.description.isNotBlank()) {
                Text(community.description, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            }
            if (community.pinned) {
                FilledTonalButton(onClick = onTogglePin, modifier = Modifier.fillMaxWidth()) {
                    Icon(painterResource(R.drawable.ic_pin), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.community_action_unpin))
                }
            } else {
                Button(onClick = onTogglePin, modifier = Modifier.fillMaxWidth()) {
                    Icon(painterResource(R.drawable.ic_pin), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.community_action_pin))
                }
            }
        }
    }
}

@Composable
private fun CommunityStatChip(text: String) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Text(
            text,
            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
