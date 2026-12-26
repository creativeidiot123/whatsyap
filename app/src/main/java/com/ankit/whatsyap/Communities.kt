package com.ankit.whatsyap

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Diversity3
import androidx.compose.material.icons.rounded.ManageAccounts
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CommunitiesPage(
    items: List<CommunityThread>,
    accounts: List<AccountState>,
    selectedAccount: String?,
    picker: () -> Unit,
    pinCommunity: (ThreadKey, String) -> Unit,
    actions: InboxActions,
    activeThread: ThreadKey?,
    settings: () -> Unit,
    storage: () -> Unit,
    open: (ThreadKey) -> Unit,
    visible: Boolean, refresh: CommunityRefresh,
) {
    val scheme = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val joins by refresh.joins.collectAsStateWithLifecycle()
    val showAccount = accounts.size > 1 && selectedAccount == null
    val keySaver = remember {
        listSaver<ThreadKey?, String>(
            save = { if (it == null) emptyList() else listOf(it.accountId, it.chatId) },
            restore = { it.takeIf { parts -> parts.size == 2 }?.let { (a, c) -> ThreadKey(a, c) } }
        )
    }
    var selectedCommunityKey by rememberSaveable(stateSaver = keySaver) { mutableStateOf<ThreadKey?>(null) }
    val currentCommunity = remember(items, selectedCommunityKey) {
        items.find { it.key == selectedCommunityKey } ?: items.firstOrNull()
    }
    LaunchedEffect(items.map { it.key }) {
        // After a restart the account of the open community may still be on its way.
        val opening = selectedCommunityKey?.let { key -> accounts.none { it.account.id == key.accountId } } == true
        if (!opening && items.none { it.key == selectedCommunityKey }) selectedCommunityKey = items.firstOrNull()?.key
    }
    val wanted = currentCommunity?.takeIf { visible && it.online && it.account.live }?.key
    LaunchedEffect(wanted) {
        delay(300) // Tapping past a community on the way to another one asks nothing.
        wanted?.let(refresh::list)
    }
    var joinKey by rememberSaveable(stateSaver = keySaver) { mutableStateOf<ThreadKey?>(null) }
    val joined = joinKey?.let { key -> accounts.find { it.account.id == key.accountId }?.let { state ->
        !state.readOnly(key.chatId) && state.summaries.any { it.chat.id == key.chatId && !it.chat.locked } } } == true
    LaunchedEffect(joined, visible) {
        // The group on the join sheet has become a chat.
        if (joined && visible) joinKey?.let { joinKey = null; open(it) }
    }
    var showInfoSheet by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(currentCommunity == null) {
        if (currentCommunity == null) showInfoSheet = false
    }
    var selectedGroupKeys by remember(currentCommunity?.key) { mutableStateOf<Set<ThreadKey>>(emptySet()) }
    val searchState = rememberTextFieldState()
    LaunchedEffect(currentCommunity?.key) {
        if (searchState.text.isNotEmpty()) searchState.edit { replace(0, length, "") }
        selectedGroupKeys = emptySet()
    }
    BackHandler(selectedGroupKeys.isNotEmpty()) { selectedGroupKeys = emptySet() }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 6.dp).height(52.dp),
            Arrangement.spacedBy(8.dp),
            Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.nav_communities),
                Modifier.weight(1f),
                style = MaterialTheme.typography.headlineSmallEmphasized,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            HomeHeaderButton(picker, stringResource(R.string.ui_home_accounts)) {
                Icon(Icons.Rounded.ManageAccounts, null)
            }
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

        if (accounts.any { it.loading && (selectedAccount == null || selectedAccount == it.account.id) }) {
            LinearWavyProgressIndicator(Modifier.fillMaxWidth().noRoom())
        }

        if (items.isEmpty()) {
            CommunitiesEmptyPanel(
                Modifier.fillMaxSize().clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(scheme.surface)
            )
        } else {
            val (pinnedItems, unpinnedItems) = remember(items) { items.partition { it.pinned } }
            val railState = rememberLazyListState()
            Row(Modifier.fillMaxSize()) {
                LazyColumn(
                    state = railState,
                    modifier = Modifier.width(72.dp).fillMaxHeight(),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 110.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(pinnedItems, key = { it.account.id + "/" + it.id }) { community ->
                        CommunityRailIcon(
                            community = community,
                            selected = currentCommunity?.key == community.key,
                            showAccountDot = showAccount,
                            modifier = movingRow(),
                            onSelect = { selectedCommunityKey = community.key },
                            onTogglePin = { pinCommunity(community.key, community.title) },
                        )
                    }
                    if (pinnedItems.isNotEmpty() && unpinnedItems.isNotEmpty()) {
                        item(key = "pinned_divider") {
                            HorizontalDivider(
                                Modifier.width(28.dp).padding(vertical = 2.dp).then(movingRow()),
                                color = scheme.outlineVariant,
                            )
                        }
                    }
                    items(unpinnedItems, key = { it.account.id + "/" + it.id }) { community ->
                        CommunityRailIcon(
                            community = community,
                            selected = currentCommunity?.key == community.key,
                            showAccountDot = showAccount,
                            modifier = movingRow(),
                            onSelect = { selectedCommunityKey = community.key },
                            onTogglePin = { pinCommunity(community.key, community.title) },
                        )
                    }
                }

                Box(
                    Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(topStart = 28.dp))
                        .background(scheme.surface)
                ) {
                    AnimatedContent(
                        targetState = currentCommunity,
                        contentKey = { it?.key },
                        transitionSpec = { fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec()) },
                        label = "community_panel",
                    ) { community ->
                        if (community != null) {
                            CommunityGroupsPanel(
                                community = community,
                                showAccount = showAccount,
                                searchState = searchState,
                                selectedGroupKeys = selectedGroupKeys,
                                activeThread = activeThread,
                                actions = actions,
                                onOpenInfo = { showInfoSheet = true },
                                onToggleCommunityPin = { pinCommunity(community.key, community.title) },
                                onToggleSelectGroup = { key ->
                                    selectedGroupKeys = if (key in selectedGroupKeys) selectedGroupKeys - key else selectedGroupKeys + key
                                },
                                onClearSelection = { selectedGroupKeys = emptySet() },
                                onOpenGroup = open,
                                joins = joins,
                                onOpenOther = { joinKey = ThreadKey(community.account.id, it.id) },
                            )
                        }
                    }
                }
            }
        }
    }

    val joining = joinKey
    val group = joining?.takeIf { it.accountId == currentCommunity?.account?.id }
        ?.let { key -> currentCommunity?.others?.find { it.id == key.chatId } }
    if (visible && joining != null && currentCommunity != null && group != null) {
        JoinGroupSheet(
            community = currentCommunity.key, group = group, state = joins[joining],
            join = { refresh.join(currentCommunity.key, group) },
            dismiss = { joinKey = null; refresh.seen(joining) },
        )
    }
    if (showInfoSheet && currentCommunity != null) {
        CommunityInfoSheet(
            community = currentCommunity,
            showAccount = showAccount,
            onTogglePin = { pinCommunity(currentCommunity.key, currentCommunity.title) },
            onDismiss = { showInfoSheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CommunityRailIcon(
    community: CommunityThread,
    selected: Boolean,
    showAccountDot: Boolean,
    modifier: Modifier = Modifier,
    onSelect: () -> Unit,
    onTogglePin: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val hasUnread = community.unreadMessages > 0
    val morphProgress by animateFloatAsState(
        if (selected) 1f else 0f, motion.fastSpatialSpec(), label = "community_rail_shape"
    )
    val iconShape = rememberExpressiveMorphShape(MaterialShapes.Circle, MaterialShapes.Square, morphProgress)
    val pillHeight by animateDpAsState(
        when { selected -> 32.dp; hasUnread -> 10.dp; else -> 0.dp },
        motion.fastSpatialSpec(),
        label = "community_rail_pill",
    )
    val pillColor by animateColorAsState(
        if (selected) scheme.primary else scheme.onSurface,
        motion.fastEffectsSpec(),
        label = "community_rail_pill_color",
    )
    val pinActionLabel = stringResource(if (community.pinned) R.string.community_action_unpin else R.string.community_action_pin)
    val pinnedState = stringResource(R.string.message_info_pinned)
    val unreadState = if (hasUnread) pluralStringResource(R.plurals.chat_unread, community.unreadMessages, community.unreadMessages) else null
    val stateSummary = listOfNotNull(
        if (community.pinned) pinnedState else null,
        unreadState,
        if (showAccountDot) community.account.label else null,
    ).joinToString(" · ")

    Box(modifier.fillMaxWidth().height(54.dp), contentAlignment = Alignment.Center) {
        if (pillHeight > 0.dp) {
            Box(
                Modifier.align(Alignment.CenterStart).width(4.dp).height(pillHeight)
                    .clip(RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp))
                    .background(pillColor)
            )
        }
        Box(
            Modifier.size(52.dp).semantics(mergeDescendants = true) {
                role = Role.Tab
                this.selected = selected
                contentDescription = community.title
                if (stateSummary.isNotEmpty()) stateDescription = stateSummary
                customActions = listOf(CustomAccessibilityAction(pinActionLabel) { onTogglePin(); true })
            },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.size(48.dp).clip(iconShape)
                    .then(if (selected) Modifier.border(2.dp, scheme.primary, iconShape) else Modifier)
                    .combinedClickable(onClick = onSelect, onLongClick = onTogglePin, onLongClickLabel = pinActionLabel),
                contentAlignment = Alignment.Center,
            ) {
                PeerAvatar(community.id, AvatarPlaceholderGlyph.COMMUNITY, 48.dp, accountId = community.account.id)
            }
            if (community.pinned) {
                Box(
                    Modifier.align(Alignment.TopEnd).size(18.dp).clip(CircleShape)
                        .background(scheme.secondaryContainer).border(1.5.dp, scheme.surfaceContainer, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(R.drawable.ic_pin), null, Modifier.size(10.dp), tint = scheme.onSecondaryContainer)
                }
            } else if (showAccountDot) {
                accountColor(community.account)?.let { accent ->
                    Box(
                        Modifier.align(Alignment.TopEnd).size(12.dp).clip(CircleShape)
                            .background(accent).border(1.5.dp, scheme.surfaceContainer, CircleShape)
                    )
                }
            }
            if (hasUnread) {
                Box(
                    Modifier.align(Alignment.BottomEnd).defaultMinSize(20.dp, 18.dp).clip(CircleShape)
                        .background(scheme.primary).border(1.5.dp, scheme.surfaceContainer, CircleShape)
                        .padding(horizontal = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (community.unreadMessages > 99) "99+" else community.unreadMessages.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.primary.contrastingContentColor(),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CommunitiesEmptyPanel(modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier.padding(horizontal = 32.dp, vertical = 48.dp),
        Arrangement.Center,
        Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(64.dp).clip(RoundedCornerShape(WhatsYapRadius.XLarge)).background(scheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Diversity3, null, Modifier.size(32.dp), tint = scheme.onSecondaryContainer)
        }
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.communities_empty_title), style = MaterialTheme.typography.titleLargeEmphasized, color = scheme.onSurface)
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.communities_empty_body), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
    }
}
