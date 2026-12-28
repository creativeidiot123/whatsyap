@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.AnimatedVisibility
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

internal object VisibleConversation {
    @Volatile var key: ThreadKey? = null
}

class MainActivity : ComponentActivity() {
    private var alert by mutableStateOf<String?>(null)
    private var shared by mutableStateOf<SharedContent?>(null)
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: android.content.Intent) {
        // Opened again from the recent apps: whatever it carried was dealt with long ago.
        if (intent.flags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        alert = intent.action?.takeIf { it.startsWith("whatsyap.message.") }
        intent.sharedContent(packageName)?.let { shared = it }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Another app opens this inside its own task. Continue in ours, so there is only one inbox.
        if (!isTaskRoot) intent.sharedContent(packageName)?.let {
            startActivity(it.handOver(this))
            finish()
            return
        }
        if (savedInstanceState == null) take(intent)
        setContent { WhatsYapApp(alert = alert, consumed = { alert = null }, shared = shared, taken = { shared = null }) }
    }
}

@Composable
fun Avatar(name: String, size: Int, group: Boolean = false, scheme: ColorScheme? = null,
           accountId: String? = null, commonGroup: String = "") {
    Box(Modifier.size(size.dp).clip(CircleShape)) {
        PeerAvatar(name, if (group) AvatarPlaceholderGlyph.GROUP else AvatarPlaceholderGlyph.PERSON,
            size.dp, personalScheme = scheme, accountId = accountId, commonGroup = commonGroup)
    }
}

@Composable
internal fun WhatsYapApp(model: InboxModel = viewModel(), alert: String? = null, consumed: () -> Unit = {},
    shared: SharedContent? = null, taken: () -> Unit = {}) {
    val accounts by model.accounts.collectAsStateWithLifecycle()
    val links by model.linked.links.collectAsStateWithLifecycle()
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val threadSaver = remember {
        androidx.compose.runtime.saveable.listSaver<ThreadKey?, String>(
            save = { if (it == null) emptyList() else listOf(it.accountId, it.chatId) },
            restore = { ThreadKey(it[0], it[1]) }
        )
    }
    // Keep navigation above the phone / two-pane split so resizing cannot fork the back stack.
    val nav = rememberSaveable(saver = AppNav.Saver) { AppNav() }
    val active = nav.chat
    val pager = rememberPagerState { 4 }
    var storage by rememberSaveable { mutableStateOf(false) }
    var picker by rememberSaveable { mutableStateOf(false) }
    var viewing by rememberSaveable(stateSaver = threadSaver) { mutableStateOf<ThreadKey?>(null) }
    var tool by rememberSaveable { mutableStateOf<HomeTool?>(null) }
    LaunchedEffect(shared) { if (shared != null) { model.extras.arrive(shared); taken() } }
    val opening = links.any { it.phase == LinkPhase.Opening } || accounts.any { it.loading }
    LaunchedEffect(alert, accounts, opening) {
        val token = alert ?: return@LaunchedEffect
        val target = inbox(accounts, null).firstOrNull { it.account.live && it.key.alertToken() == token }
        if (target != null) {
            model.channels.close()
            storage = false
            picker = false
            viewing = null
            selected = target.account.id
            nav.openChat(target.key)
        }
        // A chat that is gone or locked by now must not pop up later on its own.
        if (target != null || !opening) consumed()
    }
    val updates = remember(accounts) { statusThreads(accounts) }
    val story = remember(updates, accounts, viewing) {
        if (viewing?.chatId == OWN_STATUS) accounts.find { it.account.id == viewing?.accountId }?.let(::ownThread) else updates.find { it.key == viewing }
    }
    // Forget a viewer whose updates all expired, so a later post can't reopen it by surprise.
    val viewerReady = accounts.any { it.account.id == viewing?.accountId && !it.loading }
    LaunchedEffect(story == null, viewerReady) {
        if (story == null && viewerReady) viewing = null
    }
    LaunchedEffect(accounts.map { it.account.id }) {
        if (accounts.isNotEmpty()) {
            if (accounts.none { it.account.id == selected }) selected = null
            nav.keep(accounts.mapTo(HashSet()) { it.account.id })
        }
    }
    val error by model.error.collectAsStateWithLifecycle()
    val prefs by model.prefs.collectAsStateWithLifecycle()
    val filters by model.filters.state.collectAsStateWithLifecycle()
    val unlocked by model.unlocked.collectAsStateWithLifecycle()
    // The message a search result points at, until the conversation has scrolled to it.
    var target by remember { mutableStateOf<String?>(null) }
    val change = remember(model) { PrefChanges(model::setTheme, model::setHaptics, model::setAlertText, model::setQuietClosedChats) }
    val actions = remember(model) {
        InboxActions(
            pin = model::pin,
            pinAll = model::pinAll,
            archiveAll = model::archiveAll,
            muteAll = model::muteAll,
            setReadAll = model::setChatsRead,
            markAllRead = model::markAllRead,
            clearChat = model::clearChat,
            deleteChats = model::deleteChats,
            editAccount = model::editAccount,
            reconnectAccount = model::reconnectAccount,
            unlinkAccount = model::unlinkAccount,
        )
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { model.left() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { model.returned(); model.expireDue(); model.releases.check() }

    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val profiles = if (lifecycle.isAtLeast(Lifecycle.State.STARTED)) model.peerProfiles(accounts) else emptyMap()
    WhatsYapTheme(themeMode = prefs.theme.resolveThemeMode(), hapticsEnabled = prefs.haptics) {
        CompositionLocalProvider(LocalPeerProfiles provides profiles,
            LocalTyping provides model.typing.now, LocalPeerExits provides accounts.associate { it.account.id to it.exits }) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
                BoxWithConstraints(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).clipToBounds()) {
                    val restoring = accounts.isEmpty() && links.any { it.phase == LinkPhase.Opening }
                    if (restoring || (accounts.isNotEmpty() && accounts.all { it.loading })) {
                        LoadingIndicator(Modifier.align(Alignment.Center))
                    } else AppPages(nav.stack.ready(accounts), maxWidth, nav::leave, choose = {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.chat_choose), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }, load = { key ->
                        accounts.chatAt(key)?.takeUnless { it.locked }?.let { model.firstPage.load(key, firstPageSize(it.unread)) }
                    }) { screen, beside ->
                        when (screen) {
                            Screen.Home -> Row {
                                Box(Modifier.weight(1f)) {
                                    HomePager(
                                        accounts = accounts, updates = updates, selected = selected,
                                        select = { id ->
                                            selected = id
                                            if (id != null && id != active?.accountId) nav.closeChat()
                                        },
                                        picker = { picker = true }, actions = actions,
                                        pinCommunity = model::pinCommunity, active = active, onTop = nav.stack.last() == Screen.Home,
                                        open = nav::openChat, direct = model::direct,
                                        openContact = model::openContact, storage = { storage = true },
                                        openStatus = { viewing = it.key }, prefs = prefs,
                                        pager = pager, openSettings = { nav.open(Screen.Settings) },
                                        openAccountSettings = { nav.open(Screen.AccountPage(it)) }, tool = { tool = it },
                                        accountSettings = model.accountSettings,
                                        change = change,
                                        filters = filters, changeFilters = { edit -> model.filters.change(accounts.map { it.account.id }, edit) },
                                        findMessages = model::searchAll,
                                        openMessage = { key, id -> target = id; nav.openChat(key) },
                                        unlocked = unlocked, unlock = model::unlockChats,
                                        posts = model.statusPosts, channels = model.channels, communities = model.communities,
                                    )
                                }
                                if (beside) VerticalDivider()
                            }
                            is Screen.Chat -> {
                                val thread = screen.key
                                val owner = accounts.find { it.account.id == thread.accountId }
                                val current = accounts.chatAt(thread)
                                if (owner != null && current?.locked == true && !unlocked) {
                                    LockGate(Modifier.fillMaxSize(), model::unlockChats)
                                } else if (owner != null && current != null) {
                                    key(thread) {
                                        val unread = accounts.sumOf { source ->
                                            source.summaries.count { !it.chat.isCommunityParent && !it.chat.metadataOnly && !it.chat.locked &&
                                                it.chat.unread > 0 &&
                                                (source.account.id != owner.account.id || it.chat.id != current.id) }
                                        }
                                        Conversation(model, owner, current, unread, screen == nav.stack.last() && !storage && !picker && story == null,
                                            { nav.leave(screen) }, { picker = true }, nav::openChat,
                                            target.takeIf { thread == active }, { target = null }, nav.visits.takeIf { thread == nav.chat })
                                    }
                                }
                            }
                            Screen.Settings -> SettingsPage(accounts, prefs, { picker = true }, { storage = true }, change,
                                { nav.open(Screen.AccountPage(it)) }) { nav.leave(screen) }
                            is Screen.AccountPage -> accounts.find { it.account.id == screen.account }?.let { owner ->
                                WhatsAppSettings(owner, model.accountSettings) { nav.leave(screen) }
                            }
                        }
                    }
                }
                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                    if (storage) StorageSheet(model, accounts) { storage = false }
                    HomeTools(tool, model, accounts, { tool = null }, { key, id -> target = id; nav.openChat(key) }) { key ->
                        viewing = null
                        nav.openChat(key)
                    }
                    UndoBar(model, Modifier.align(Alignment.BottomCenter))
                    if (picker) {
                        AccountPicker(
                            accounts = accounts, selected = selected, linked = model.linked,
                            edit = model::editAccount, reconnect = model::reconnectAccount,
                            unlink = model::unlinkAccount, dismiss = { picker = false },
                        ) {
                            selected = it
                            nav.closeChat()
                            picker = false
                        }
                    }
                    var problem by remember { mutableStateOf(error) } // Stays while the bar leaves.
                    if (error != null) SideEffect { problem = error }
                    AnimatedVisibility(error != null, Modifier.align(Alignment.BottomCenter),
                        enter = snackbarIn(), exit = snackbarOut()) {
                        Snackbar(action = { TextButton(model::dismissError, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.common_dismiss)) } }) { Text((error ?: problem).orEmpty()) }
                    }
                }
                // Drawn over the whole window, behind no system-bar padding, like a full-screen story.
                PageOver(story, StatusThread::key, close = { viewing = null }) { shown ->
                    StatusViewer(
                        thread = shown,
                        contacts = accounts.find { it.account.id == shown.account.id }?.contacts ?: ContactBook.Empty,
                        showAccount = accounts.size > 1,
                        posts = model.statusPosts,
                        see = { if (viewing != null) model.seeStatus(shown.account, it.id) },
                        muteAuthor = if (shown.account.live && shown.author != OWN_STATUS) ({
                            model.muteStatus(shown.account.id, shown.author, muted = true)
                            viewing = null
                        }) else null,
                        close = { viewing = null },
                    )
                }
                val feed by model.channels.open.collectAsStateWithLifecycle()
                PageOver(feed, { it.channel.key }, model.channels::close) { ChannelPage(it, model.channels) }
                if (model.saves.over == 0) SaveDialog(model.saves)
                val newer by model.releases.newer.collectAsStateWithLifecycle()
                newer?.let { ReleaseDialog(it, model.releases.installed, model.releases::answered) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountPicker(
    accounts: List<AccountState>, selected: String?, linked: LinkedAccounts,
    edit: (String, String, Int?) -> Unit,
    reconnect: (String) -> Unit,
    unlink: (String) -> Unit,
    dismiss: () -> Unit, choose: (String?) -> Unit
) {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var unlinkTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val sheet = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = sheet, containerColor = LocalWaColors.current.elevatedBar) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text(stringResource(R.string.ui_home_accounts), style = MaterialTheme.typography.headlineSmall)
            LinkPanel(linked)
            if (accounts.isNotEmpty()) {
                for (state in listOf(null) + accounts) {
                    val account = state?.account
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                            .combinedClickable(
                                enabled = state?.loading != true,
                                onClick = { choose(account?.id) },
                                onLongClick = if (account != null) ({ menu = true }) else null,
                                onLongClickLabel = if (account != null) stringResource(R.string.account_options) else null,
                            )
                            .heightIn(min = 64.dp).padding(horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (account == null) Icon(Icons.Rounded.Inbox, null, Modifier.size(40.dp).padding(7.dp))
                            else {
                                val tint = accountColor(account) ?: MaterialTheme.colorScheme.surfaceContainerHighest
                                Box(Modifier.size(40.dp).background(tint, CircleShape), contentAlignment = Alignment.Center) {
                                    Text(account.label.substring(0, account.label.offsetByCodePoints(0, 1)),
                                        color = tint.contrastingContentColor())
                                }
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(account?.label ?: stringResource(R.string.account_all), fontWeight = FontWeight.Medium,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val count = state?.unread ?: accounts.sumOf { it.unread }
                                Text(if (state?.loading == true) stringResource(R.string.account_loading)
                                    else pluralStringResource(R.plurals.chat_unread, count, count),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            if (selected == account?.id) Icon(Icons.Rounded.Check, stringResource(R.string.home_appearance_selected),
                                tint = MaterialTheme.colorScheme.primary)
                            if (account != null) IconButton({ menu = true }, shapes = IconButtonDefaults.shapes(), enabled = !state.loading) {
                                Icon(Icons.Rounded.MoreVert, stringResource(R.string.account_options))
                            }
                        }
                        if (account != null) {
                            AccountOptionsMenu(
                                expanded = menu,
                                account = account,
                                isFiltered = selected == account.id,
                                onDismiss = { menu = false },
                                onToggleFilter = { choose(if (selected == account.id) null else account.id) },
                                onEdit = { editing = account.id },
                                onReconnect = { reconnect(account.id) },
                                onUnlink = { unlinkTarget = account.id },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(22.dp))
        }
        AccountDialogs(accounts, editing, unlinkTarget, edit, unlink) {
            editing = null
            unlinkTarget = null
        }
    }
}
