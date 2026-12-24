package com.ankit.whatsyap

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        alert = intent.action?.takeIf { it.startsWith("whatsyap.message.") }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) alert = intent.action?.takeIf { it.startsWith("whatsyap.message.") }
        setContent { WhatsYapApp(alert = alert, consumed = { alert = null }) }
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
fun WhatsYapApp(model: InboxModel = viewModel(), alert: String? = null, consumed: () -> Unit = {}) {
    val accounts by model.accounts.collectAsStateWithLifecycle()
    val links by model.linked.links.collectAsStateWithLifecycle()
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val threadSaver = remember {
        androidx.compose.runtime.saveable.listSaver<ThreadKey?, String>(
            save = { if (it == null) emptyList() else listOf(it.accountId, it.chatId) },
            restore = { ThreadKey(it[0], it[1]) }
        )
    }
    var active by rememberSaveable(stateSaver = threadSaver) { mutableStateOf<ThreadKey?>(null) }
    // Keep navigation above the phone / two-pane split so resizing cannot fork the back stack.
    val pager = rememberPagerState { 4 }
    var settings by rememberSaveable { mutableStateOf(false) }
    var storage by rememberSaveable { mutableStateOf(false) }
    var picker by rememberSaveable { mutableStateOf(false) }
    var viewing by rememberSaveable(stateSaver = threadSaver) { mutableStateOf<ThreadKey?>(null) }
    val opening = links.any { it.phase == LinkPhase.Opening } || accounts.any { it.loading }
    LaunchedEffect(alert, accounts, opening) {
        val token = alert ?: return@LaunchedEffect
        val target = inbox(accounts, null).firstOrNull { it.account.live && it.key.alertToken() == token }
        if (target != null) {
            settings = false
            storage = false
            picker = false
            viewing = null
            selected = target.account.id
            active = target.key
        }
        // A chat that is gone or locked by now must not pop up later on its own.
        if (target != null || !opening) consumed()
    }
    val updates = remember(accounts) { statusThreads(accounts) }
    val story = updates.find { it.key == viewing }
    // Forget a viewer whose updates all expired, so a later post can't reopen it by surprise.
    val viewerReady = accounts.any { it.account.id == viewing?.accountId && !it.loading }
    LaunchedEffect(story == null, viewerReady) {
        if (story == null && viewerReady) viewing = null
    }
    val account = accounts.find { it.account.id == active?.accountId }
    LaunchedEffect(accounts.map { it.account.id }) {
        if (accounts.isNotEmpty()) {
            if (accounts.none { it.account.id == selected }) selected = null
            if (accounts.none { it.account.id == active?.accountId }) active = null
        }
    }
    val chat = account?.summaries?.find { it.chat.id == active?.chatId && !it.chat.isCommunityParent }?.chat
    val back = { active = null }
    val error by model.error.collectAsStateWithLifecycle()
    val prefs by model.prefs.collectAsStateWithLifecycle()
    val unlocked by model.unlocked.collectAsStateWithLifecycle()
    // The message a search result points at, until the conversation has scrolled to it.
    var target by remember { mutableStateOf<String?>(null) }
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
    val inboxState = rememberSaveableStateHolder()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { model.left() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { model.returned(); model.expireDue() }

    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val profiles = if (lifecycle.isAtLeast(Lifecycle.State.STARTED)) model.peerProfiles(accounts) else emptyMap()
    WhatsYapTheme(themeMode = prefs.theme.resolveThemeMode(), hapticsEnabled = prefs.haptics) {
        CompositionLocalProvider(LocalPeerProfiles provides profiles,
            LocalPeerExits provides accounts.associate { it.account.id to it.exits }) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
                BoxWithConstraints(Modifier.safeDrawingPadding().imePadding()) {
                    val wide = maxWidth >= 600.dp
                    BackHandler(enabled = chat != null && !picker, onBack = back)
                    val restoring = accounts.isEmpty() && links.any { it.phase == LinkPhase.Opening }
                    if (restoring || (accounts.isNotEmpty() && accounts.all { it.loading })) {
                        CircularProgressIndicator(Modifier.align(Alignment.Center))
                    } else if (settings) {
                        BackHandler { settings = false }
                        SettingsPage(
                            accounts, prefs, { picker = true }, { storage = true },
                            model::setTheme, model::setHaptics, model::setAlertText, model.accountSettings,
                        ) { settings = false }
                    } else {
                        val inboxWidth = (maxWidth * .42f).coerceIn(300.dp, 400.dp)
                        ThreadTransition(wide, active.takeIf { chat != null }) { thread ->
                            Row(Modifier.fillMaxSize()) {
                                if (wide || thread == null) {
                                    Box(if (wide) Modifier.width(inboxWidth) else Modifier.fillMaxWidth()) {
                                        inboxState.SaveableStateProvider("inbox") {
                                            HomePager(
                                                accounts = accounts, updates = updates, selected = selected,
                                                select = { id ->
                                                    selected = id
                                                    if (id != null && id != active?.accountId) back()
                                                },
                                                picker = { picker = true }, actions = actions,
                                                pinCommunity = model::pinCommunity, active = active,
                                                open = { active = it }, direct = model::direct,
                                                openContact = model::openContact, storage = { storage = true },
                                                openStatus = { viewing = it.key }, prefs = prefs,
                                                pager = pager, openSettings = { settings = true },
                                                accountSettings = model.accountSettings,
                                                onSetTheme = model::setTheme,
                                                onSetShowUnread = model::setShowUnreadFilter,
                                                findMessages = model::searchAll,
                                                openMessage = { key, id -> target = id; active = key },
                                                unlocked = unlocked, unlock = model::unlockChats,
                                            )
                                        }
                                    }
                                }
                                if (wide) VerticalDivider()
                                val owner = accounts.find { it.account.id == thread?.accountId }
                                val current = owner?.summaries?.find { it.chat.id == thread?.chatId && !it.chat.isCommunityParent }?.chat
                                if (owner != null && current?.locked == true && !unlocked) {
                                    LockGate(Modifier.fillMaxSize(), model::unlockChats)
                                } else if (owner != null && current != null) {
                                    key(thread) {
                                        val unread = accounts.sumOf { source ->
                                            source.summaries.count { !it.chat.isCommunityParent && !it.chat.metadataOnly && !it.chat.locked &&
                                                it.chat.unread > 0 &&
                                                (source.account.id != owner.account.id || it.chat.id != current.id) }
                                        }
                                        Conversation(model, owner, current, unread, thread == active && !storage && !picker && story == null, back, { picker = true }, { active = it },
                                            target.takeIf { thread == active }) { target = null }
                                    }
                                } else if (wide) {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text(stringResource(R.string.chat_choose), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                    if (storage) StorageSheet(model, accounts) { storage = false }
                    if (picker) {
                        AccountPicker(
                            accounts = accounts, selected = selected, linked = model.linked,
                            edit = model::editAccount, reconnect = model::reconnectAccount,
                            unlink = model::unlinkAccount, dismiss = { picker = false },
                        ) {
                            selected = it
                            back()
                            picker = false
                        }
                    }
                    if (error != null) {
                        Snackbar(Modifier.align(Alignment.BottomCenter),
                            action = { TextButton(model::dismissError) { Text(stringResource(R.string.common_dismiss)) } }) { Text(error.orEmpty()) }
                    }
                }
                // Drawn over the whole window, behind no system-bar padding, like a full-screen story.
                if (story != null) {
                    key(story.key) {
                        StatusViewer(
                            thread = story,
                            showAccount = accounts.size > 1,
                            see = { model.seeStatus(story.account, it.id) },
                            muteAuthor = if (story.account.live) ({
                                model.muteStatus(story.account.id, story.author, muted = true)
                                viewing = null
                            }) else null,
                            close = { viewing = null },
                        )
                    }
                }
                SaveDialog(model.saves)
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
                            if (account != null) IconButton({ menu = true }, enabled = !state.loading) {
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
