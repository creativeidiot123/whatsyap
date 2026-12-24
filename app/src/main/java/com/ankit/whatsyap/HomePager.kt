package com.ankit.whatsyap

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HomePager(
    accounts: List<AccountState>, updates: List<StatusThread>, selected: String?, select: (String?) -> Unit,
    picker: () -> Unit, actions: InboxActions, pinCommunity: (ThreadKey, String) -> Unit,
    active: ThreadKey?, open: (ThreadKey) -> Unit,
    direct: suspend (String, String) -> ThreadKey?,
    openContact: suspend (ContactPickerItem) -> ThreadKey?,
    storage: () -> Unit, openStatus: (StatusThread) -> Unit,
    pager: PagerState, openSettings: () -> Unit, accountSettings: AccountSettings,
    prefs: AppPrefs, onSetTheme: (AppThemePreference) -> Unit,
    onSetShowUnread: (Boolean) -> Unit,
    findMessages: suspend (String?, String) -> List<MessageHit>, openMessage: (ThreadKey, String) -> Unit,
    unlocked: Boolean, unlock: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val unread = remember(accounts, selected) {
        inbox(accounts, selected).count { !it.chat.archived && it.chat.unread > 0 }
    }
    val communityUnread = remember(accounts, selected) { communities(accounts, selected).sumOf { it.unreadGroups } }
    val unseen = updates.count { it.unseen }
    fun navigate(page: Int) { scope.launch { pager.animateScrollToPage(page) } }
    BackHandler(pager.currentPage != 0 && active == null) { navigate(0) }
    Box(Modifier.fillMaxSize()) {
        HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { page ->
            when (page) {
                0 -> Inbox(
                    accounts = accounts, selected = selected, select = select, picker = picker,
                    actions = actions, activeThread = active, settings = openSettings,
                    storage = storage, prefs = prefs, onSetTheme = onSetTheme, onSetShowUnread = onSetShowUnread,
                    open = open, direct = direct, openContact = openContact,
                    findMessages = findMessages, openMessage = openMessage, unlocked = unlocked, unlock = unlock,
                )
                1 -> CommunitiesPage(
                    accounts = accounts, selectedAccount = selected, picker = picker,
                    pinCommunity = pinCommunity, actions = actions, activeThread = active,
                    settings = openSettings, storage = storage, open = open,
                )
                2 -> UpdatesPage(
                    threads = updates, showAccount = accounts.size > 1, picker = picker,
                    settings = openSettings, storage = storage, open = openStatus,
                )
                else -> ProfilePage(accounts, selected, picker, storage, openSettings, accountSettings,
                    visible = pager.currentPage == page && !pager.isScrollInProgress)
            }
        }
        val tabs = listOf(
            NavTab(stringResource(R.string.nav_chats), Icons.Rounded.ChatBubble, MaterialTheme.colorScheme.primaryContainer, unread),
            NavTab(stringResource(R.string.nav_communities), Icons.Rounded.Diversity3, MaterialTheme.colorScheme.secondaryContainer, communityUnread),
            NavTab(stringResource(R.string.updates), Icons.Rounded.DataUsage,
                MaterialTheme.colorScheme.tertiaryContainer, unseen),
            NavTab(stringResource(R.string.nav_you), Icons.Rounded.AccountCircle, MaterialTheme.colorScheme.tertiaryContainer, 0),
        )
        FloatingNavBar(tabs, if (pager.isScrollInProgress) pager.targetPage else pager.currentPage, ::navigate, Modifier.align(Alignment.BottomCenter))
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
            val bg by animateColorAsState(if (checked) tab.tone else Color.Transparent, motion.fastEffectsSpec(), label = "tab")
            val fg = if (checked) scheme.contentColorFor(tab.tone) else scheme.onSurfaceVariant
            Row(Modifier.minimumInteractiveComponentSize().height(40.dp).widthIn(min = 40.dp)
                .clip(CircleShape).background(bg).clickable(role = Role.Tab) { navigate(page) }
                .semantics { contentDescription = label; selected = checked }
                .animateContentSize(motion.fastSpatialSpec()).padding(horizontal = if (checked) 14.dp else 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(tab.icon, null, tint = fg)
                if (checked) Text(label, Modifier.widthIn(max = 124.dp), style = MaterialTheme.typography.labelLargeEmphasized,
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
