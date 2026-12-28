package com.ankit.whatsyap

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private const val COMMUNITIES = 2

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HomePager(
    accounts: List<AccountState>, updates: List<StatusThread>, selected: String?, select: (String?) -> Unit,
    picker: () -> Unit, actions: InboxActions, pinCommunity: (ThreadKey, String) -> Unit,
    active: ThreadKey?, onTop: Boolean, open: (ThreadKey, PinPlace) -> Unit,
    direct: suspend (String, String) -> ThreadKey?,
    openContact: suspend (ContactPickerItem) -> ThreadKey?,
    storage: () -> Unit, openStatus: (StatusThread) -> Unit,
    pager: PagerState, openSettings: () -> Unit, accountSettings: AccountSettings,
    openAccountSettings: (String) -> Unit, tool: (HomeTool) -> Unit, change: PrefChanges, prefs: AppPrefs,
    filters: List<ChatFilter>, changeFilters: ((List<ChatFilter>) -> List<ChatFilter>) -> Unit,
    findMessages: suspend (String?, String) -> List<MessageHit>, openMessage: (ThreadKey, String) -> Unit,
    unlocked: Boolean, unlock: () -> Unit, posts: StatusPosts, channels: Channels, communities: CommunityRefresh,
) {
    val unread = remember(accounts, selected) {
        inbox(accounts, selected).count { !it.chat.archived && it.chat.unread > 0 }
    }
    val listed by communities.listed.collectAsStateWithLifecycle()
    val shown = remember(accounts, selected, listed) { communities(accounts, selected, listed) }
    val communityUnread = remember(shown) { shown.sumOf { it.unreadGroups } }
    val unseen = updates.count { it.unseen }
    // Only for Back on this page: it is already drawn while another page on top of it is still leaving.
    val tabs = rememberTabSwitch(pager, onTop)
    // A group that has just been joined may belong to a community this phone hasn't heard of.
    val atCommunities = tabs.tab == COMMUNITIES && !pager.isScrollInProgress
    val groups = accounts.map { state -> Triple(state.account.id, state.online, state.summaries.count { it.chat.groupChat }) }
    LaunchedEffect(atCommunities, groups) { if (atCommunities) communities.refresh(accounts) }
    Box(Modifier.fillMaxSize().clipToBounds()) { // A tab that comes back starts larger than its pane.
        HorizontalPager(pager, with(tabs) { Modifier.fillMaxSize().switched() }, beyondViewportPageCount = 1, userScrollEnabled = !tabs.moving) { page ->
            Box(Modifier.fillMaxSize().safeDrawingPadding()) { when (page) {
                0 -> Inbox(
                    accounts = accounts, selected = selected, select = select, picker = picker,
                    actions = actions, activeThread = active, settings = openSettings,
                    storage = storage, prefs = prefs, onSetTheme = change.theme,
                    filters = filters, changeFilters = changeFilters,
                    open = { open(it, PinPlace.Chats) }, direct = direct, openContact = openContact,
                    findMessages = findMessages, openMessage = openMessage, unlocked = unlocked, unlock = unlock,
                )
                COMMUNITIES -> CommunitiesPage(
                    items = shown, accounts = accounts, selectedAccount = selected, picker = picker,
                    pinCommunity = pinCommunity, actions = actions, activeThread = active,
                    settings = openSettings, storage = storage, open = { open(it, PinPlace.Communities) },
                    visible = atCommunities, refresh = communities,
                )
                1 -> UpdatesPage(
                    threads = updates, showAccount = accounts.size > 1, accounts = accounts,
                    visible = tabs.tab == page && !pager.isScrollInProgress, posts = posts, channels = channels, picker = picker,
                    settings = openSettings, storage = storage, open = openStatus,
                )
                else -> ProfilePage(accounts, selected, picker, storage, prefs, change, openAccountSettings, tool, accountSettings,
                    visible = tabs.tab == page && !pager.isScrollInProgress)
            } }
        }
        val items = listOf(
            NavTab(stringResource(R.string.nav_chats), Icons.Rounded.ChatBubble, MaterialTheme.colorScheme.primaryContainer, unread),
            NavTab(stringResource(R.string.updates), Icons.Rounded.DataUsage,
                MaterialTheme.colorScheme.tertiaryContainer, unseen),
            NavTab(stringResource(R.string.nav_communities), Icons.Rounded.Diversity3, MaterialTheme.colorScheme.secondaryContainer, communityUnread),
            NavTab(stringResource(R.string.nav_you), Icons.Rounded.AccountCircle, MaterialTheme.colorScheme.tertiaryContainer, 0),
        )
        FloatingNavBar(items, tabs.tab, tabs::open, Modifier.align(Alignment.BottomCenter).safeDrawingPadding())
    }
}

private data class NavTab(val label: String, val icon: ImageVector, val tone: Color, val badge: Int)

// Material 3 floating navigation bar for the top-level destinations.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FloatingNavBar(tabs: List<NavTab>, current: Int, navigate: (Int) -> Unit, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    Row(modifier.padding(horizontal = 12.dp, vertical = 16.dp).shadow(6.dp, CircleShape, clip = false).clip(CircleShape)
        .background(scheme.surfaceContainerHigh).height(64.dp).padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        tabs.forEachIndexed { page, tab ->
            val checked = current == page
            val label = tab.label
            val bg by animateColorAsState(if (checked) tab.tone else Color.Transparent, motion.defaultEffectsSpec(), label = "tab")
            val fg = if (checked) scheme.contentColorFor(tab.tone) else scheme.onSurfaceVariant
            // Measured last, so a long name gives way instead of pushing the other tabs out of a narrow pane.
            Row((if (checked) Modifier.weight(1f, fill = false) else Modifier).minimumInteractiveComponentSize().height(40.dp).widthIn(min = 40.dp)
                .clip(CircleShape).background(bg).clickable(role = Role.Tab) { navigate(page) }
                .semantics { contentDescription = label; selected = checked }
                .animateContentSize(motion.defaultSpatialSpec()).padding(horizontal = if (checked) 14.dp else 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(tab.icon, null, tint = fg)
                if (checked) Text(label, Modifier.weight(1f, fill = false).widthIn(max = 124.dp), style = MaterialTheme.typography.labelLargeEmphasized,
                    color = fg, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                val unread = tab.badge
                if (unread > 0) {
                    Box(Modifier.defaultMinSize(16.dp, 16.dp).clip(CircleShape).background(scheme.primary)
                        .padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                        Text(if (unread > 99) "99+" else unread.toString(),
                            style = MaterialTheme.typography.labelSmall, color = scheme.onPrimary)
                    }
                }
            }
        }
    }
}
