package com.ankit.whatsyap

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import java.time.ZoneId
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)
@Composable
fun Conversation(
    model: InboxModel, state: AccountState, chat: Chat, unread: Int, active: Boolean,
    back: () -> Unit, picker: () -> Unit, open: (ThreadKey) -> Unit,
    target: String? = null, targetShown: () -> Unit = {},
) {
    val key = ThreadKey(state.account.id, chat.id)
    val readOnly = state.readOnly(chat.id)
    val context = androidx.compose.ui.platform.LocalContext.current
    val caller = if (!chat.groupChat) rememberWhatsAppCaller(chat.id, state.contacts) { model.linked.find(key.accountId) } else null
    var retention by rememberSaveable(key.accountId, key.chatId) { mutableStateOf(false) }
    var showInfo by rememberSaveable(key.accountId, key.chatId) { mutableStateOf(false) }
    var showTimer by rememberSaveable(key.accountId, key.chatId) { mutableStateOf(false) }
    var showMute by rememberSaveable(key.accountId, key.chatId) { mutableStateOf(false) }
    var confirmClear by rememberSaveable(key.accountId, key.chatId) { mutableStateOf(false) }
    var confirmDelete by rememberSaveable(key.accountId, key.chatId) { mutableStateOf(false) }
    var editingMessage by remember(key) { mutableStateOf<Message?>(null) }
    var savingEdit by remember(key) { mutableStateOf(false) }
    var infoMessage by remember(key) { mutableStateOf<Message?>(null) }
    var pinMessageTarget by remember(key) { mutableStateOf<Message?>(null) }
    var reactPickerTarget by remember(key) { mutableStateOf<Message?>(null) }
    var deleteMessages by remember(key) { mutableStateOf<List<Message>?>(null) }
    var forwardMessages by remember(key) { mutableStateOf<List<Message>?>(null) }
    if (retention) RetentionDialog(key, model::retention, model::keepDownloads) { retention = false }
    val initialUnread = rememberSaveable { chat.unread }
    var limit by rememberSaveable { mutableIntStateOf(initialUnread.coerceIn(50, 500)) }
    // Null until the first page arrives, so "not loaded" never looks like "not found".
    val loaded by remember(key, limit) { model.history(key, limit) }.collectAsStateWithLifecycle(null)
    val pinnedMessages by remember(key) { model.pinnedMessages(key) }.collectAsStateWithLifecycle(emptyList())
    val history = loaded.orEmpty()
    var viewing by rememberSaveable(key) { mutableStateOf<String?>(null) }
    var selection by rememberSaveable(key) { mutableStateOf(emptyList<String>()) }
    val selectedIds = remember(selection) { selection.toSet() }
    val selected = remember(selectedIds, history) {
        if (selectedIds.isEmpty()) emptyList() else history.filter { it.id in selectedIds && !it.revoked }
    }
    LaunchedEffect(selected.isEmpty(), loaded != null) {
        if (loaded != null && selected.isEmpty() && selection.isNotEmpty()) selection = emptyList()
    }
    val selectedMedia = remember(selected, state.account.live) {
        if (!state.account.live) emptyList() else selected.filter { it.media != null }
    }
    val selecting = selected.isNotEmpty()
    fun shareText(text: String) {
        if (text.isBlank()) return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        try { context.startActivity(Intent.createChooser(intent, null)) } catch (_: Exception) { }
    }
    fun toggleMute() {
        if (chat.isMutedNow()) model.muteAll(listOf(key), 0L) else showMute = true
    }
    androidx.activity.compose.BackHandler(active && selecting) { selection = emptyList() }
    if (active && loaded != null) viewing?.let { id ->
        MediaGallery(key.accountId, chat, state.contacts, history, id, { model.linked.find(key.accountId) },
            { viewing = it }, { model.saves.prepare(key, listOf(it)) })
    }
    val colors = MaterialTheme.colorScheme
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    var marker by rememberSaveable { mutableStateOf<String?>(null) }
    var anchored by rememberSaveable { mutableStateOf(target != null) }
    val zone = ZoneId.systemDefault()
    val estimate = with(androidx.compose.ui.platform.LocalDensity.current) { 88.dp.roundToPx() }
    LaunchedEffect(loaded) {
        val page = loaded ?: return@LaunchedEffect
        if (!anchored) {
            marker = firstUnreadId(page, initialUnread)
            anchored = true
            val index = page.indexOfFirst { it.id == marker }
            if (index > 0) list.scrollToUnreadLine(index, estimate)
        }
    }
    var notice by remember { mutableStateOf<Int?>(null) }
    notice?.let { title ->
        AlertDialog(onDismissRequest = { notice = null }, title = { Text(stringResource(title)) },
            text = { Text(stringResource(R.string.link_scope)) },
            confirmButton = { TextButton({ notice = null }) { Text(stringResource(R.string.common_ok)) } })
    }
    var searching by remember { mutableStateOf(false) }
    val query = remember { TextFieldState() }
    var highlighted by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(target) {
        if (target != null) {
            highlighted = target
            targetShown()
        }
    }
    fun closeSearch() {
        searching = false
        query.edit { replace(0, length, "") }
        highlighted = null
    }
    val text = remember { TextFieldState(chat.draft) }
    var reply by remember { mutableStateOf(chat.replyTo) }
    var saving by remember { mutableStateOf(false) }
    val quoted = history.find { it.id == reply }
    // Drop a reply whose message was deleted, or expired while the whole chat is loaded.
    LaunchedEffect(loaded, reply) {
        val all = loaded ?: return@LaunchedEffect
        val target = all.find { it.id == reply }
        if (reply != null && (target?.revoked == true || (target == null && all.size < limit))) reply = null
    }
    // Keep typing local. Flush on navigation or backgrounding even inside the debounce window.
    var lastDraft by remember { mutableStateOf(chat.draft to chat.replyTo) }
    fun flushDraft() {
        val current = text.text.toString() to reply
        if (!saving && lastDraft != current) {
            model.draft(key, current.first, current.second)
            lastDraft = current
        }
    }
    LaunchedEffect(key) {
        snapshotFlow { text.text.toString() to reply }.collectLatest {
            delay(250)
            flushDraft()
        }
    }
    val media = if (state.account.live && active && !readOnly) androidx.compose.runtime.key(key) {
        rememberMediaComposer(state.account, chat, state.contacts, reply, quoted, onQueued = { sentReply ->
            if (sentReply != null && reply == sentReply) {
                reply = null
                flushDraft()
            }
        }, onRecording = { model.chatActivity(key, if (it) ChatAction.Recording else ChatAction.Paused) }) { model.linked.find(key.accountId) }
    } else null
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    // An outgoing page is still drawn for the back animation. Stop editing on navigation.
    DisposableEffect(key, active) {
        onDispose {
            if (active) {
                flushDraft()
                keyboard?.hide()
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { flushDraft() }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val visible = active && lifecycle == Lifecycle.State.RESUMED
    val reading = visible && viewing == null && !showInfo
    val atLatest by remember(list) { derivedStateOf { list.firstVisibleItemIndex == 0 } }
    DisposableEffect(key, reading, atLatest) {
        if (reading && atLatest) VisibleConversation.key = key
        onDispose { if (reading && atLatest && VisibleConversation.key == key) VisibleConversation.key = null }
    }
    // Use stable row keys from the actual layout. History and the unread count
    // can arrive separately while the user is reading an older page.
    LaunchedEffect(key, reading, chat.unread, history.isNotEmpty()) {
        if (!reading || history.isEmpty() || chat.unread == 0) return@LaunchedEffect
        snapshotFlow { list.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String } }
            .collect { ids -> if (ids.isNotEmpty()) model.markRead(key, ids) }
    }
    // Only the open conversation listens. Never persist contacts’ presence.
    var available by remember(key) { mutableStateOf(false) }
    var lastSeen by remember(key) { mutableLongStateOf(0) }
    var composing by remember(key) { mutableStateOf(PeerActivity.Idle) }
    LaunchedEffect(key, visible, state.online) {
        available = false
        composing = PeerActivity.Idle
        if (!visible || !state.account.live || !state.online) return@LaunchedEffect
        if (!chat.groupChat) launch {
            delay(600)
            model.subscribe(key)
        }
        var idle: kotlinx.coroutines.Job? = null
        model.activity(key).collect { presence ->
            when (val code = presence.activity) {
                PeerActivity.Online, PeerActivity.Offline -> {
                    available = code == PeerActivity.Online
                    if (presence.at > 0) lastSeen = presence.at
                }
                else -> {
                    idle?.cancel()
                    composing = code
                    if (code != PeerActivity.Idle) idle = launch { delay(10_000); composing = PeerActivity.Idle }
                }
            }
        }
    }
    LaunchedEffect(key, visible, state.online, readOnly) {
        if (readOnly || !visible || !state.account.live || !state.online) return@LaunchedEffect
        var typing = false
        try {
            snapshotFlow { text.text.toString() }.drop(1).collectLatest { body ->
                if (body.isNotBlank()) {
                    if (!typing) model.chatActivity(key, ChatAction.Typing)
                    typing = true
                    delay(4500)
                }
                if (typing) model.chatActivity(key, ChatAction.Paused)
                typing = false
            }
        } finally {
            if (typing) model.chatActivity(key, ChatAction.Paused)
        }
    }
    var newest by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(history.firstOrNull()?.id) {
        val latest = history.firstOrNull() ?: return@LaunchedEffect
        val previous = newest
        newest = latest.id
        if (previous != null && latest.mine && query.text.isEmpty()) list.scrollToItem(0)
    }
    var pendingFocus by remember(key) { mutableStateOf(false) }
    LaunchedEffect(pendingFocus, selecting) {
        if (pendingFocus && !selecting) {
            pendingFocus = false
            runCatching { focus.requestFocus() }
        }
    }
    fun setReply(id: String?) {
        if (active && !saving) {
            reply = id
            if (id != null) {
                if (selecting) pendingFocus = true else runCatching { focus.requestFocus() }
            }
        }
    }
    val activePinned = rememberActivePinnedMessages(pinnedMessages, key)
    Column(Modifier.fillMaxSize()) {
        if (selecting) {
            val single = selected.singleOrNull()
            val joinedText = remember(selected) {
                selected.asReversed().map(Message::copyableText).filter { it.isNotEmpty() }.joinToString("\n")
            }
            val forwardable = remember(selected, state.account.live) {
                selected.asReversed().filter { canForwardMessage(it, state.account.live) }
            }
            val starrable = remember(selected, state.account.live) {
                selected.filter { canReactOrPinMessage(it, state.account.live) }
            }
            val singleReply = single?.takeIf { !readOnly && (!state.account.live || it.canQuoteLive()) }
            val singleEditable = single?.takeIf { active && !readOnly && canEditSelectedMessage(it, state.account.live) }
            val singlePinnable = single?.takeIf { active && !readOnly && canReactOrPinMessage(it, state.account.live) }
            val singlePinnedNow = singlePinnable?.isPinnedNow() == true
            MessageSelectionBar(
                selected = selected,
                live = state.account.live,
                onClear = { selection = emptyList() },
                onReply = singleReply?.let { msg -> { setReply(msg.id); selection = emptyList() } },
                onStarToggle = if (starrable.isNotEmpty()) ({ star ->
                    model.starMessages(key, starrable, star)
                    selection = emptyList()
                }) else null,
                allStarred = starrable.isNotEmpty() && starrable.all { it.starred },
                onCopy = if (joinedText.isNotEmpty()) ({
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("WhatsYap", joinedText))
                    selection = emptyList()
                }) else null,
                onPinToggle = singlePinnable?.let { msg ->
                    {
                        if (singlePinnedNow) model.pinMessage(key, msg, durationSecs = null)
                        else pinMessageTarget = msg
                        selection = emptyList()
                    }
                },
                isSinglePinned = singlePinnedNow,
                onEdit = singleEditable?.let { msg -> { editingMessage = msg; selection = emptyList() } },
                onForward = if (forwardable.isNotEmpty()) ({ forwardMessages = forwardable; selection = emptyList() }) else null,
                onSaveMedia = if (selectedMedia.isNotEmpty()) ({ model.saves.prepare(key, selectedMedia); selection = emptyList() }) else null,
                onShare = if (joinedText.isNotEmpty()) ({ shareText(joinedText); selection = emptyList() }) else null,
                onInfo = single?.let { msg -> { infoMessage = msg; selection = emptyList() } },
                onDelete = { deleteMessages = selected },
            )
        } else ChatHeader(chat, state, unread,
            activity = when {
                composing == PeerActivity.Typing -> stringResource(R.string.peer_typing)
                composing == PeerActivity.Recording -> stringResource(R.string.peer_recording)
                available -> stringResource(R.string.link_online)
                lastSeen > 0 -> stringResource(R.string.peer_last_seen, momentText(lastSeen))
                else -> null
            },
            back = { if (searching) closeSearch() else back() }, picker = picker,
            info = { showInfo = true },
            search = { if (searching) closeSearch() else searching = true },
            voice = { caller?.voice?.invoke() },
            video = { caller?.video?.invoke() },
            pin = { model.pin(key) },
            mute = ::toggleMute,
            archive = { model.archiveAll(listOf(key), !chat.archived) },
            markUnread = { model.setChatsRead(listOf(key), read = false); back() },
            clear = { confirmClear = true },
            delete = { confirmDelete = true },
            retention = { retention = true })
        AnimatedVisibility(searching && !selecting) {
            ChatSearch(query, { model.searchChat(key, it) }, jump = { id ->
                if (searching) highlighted = id
            }, close = ::closeSearch)
        }
        LaunchedEffect(highlighted, history.size, loaded != null) {
            val id = highlighted ?: return@LaunchedEffect
            if (loaded == null) return@LaunchedEffect
            val index = history.indexOfFirst { it.id == id }
            if (index >= 0) {
                list.animateScrollToItem(index)
                if (!searching) {
                    delay(1200)
                    highlighted = null
                }
            } else {
                // Load exactly as far back as the message is, however old it may be.
                val depth = model.depth(key, id)
                if (depth == null) highlighted = null
                else if (depth > limit) limit = depth + 50
            }
        }
        // Older messages arrive before the reader gets to the end of the loaded ones.
        LaunchedEffect(history.size, limit) {
            if (history.size < limit) return@LaunchedEffect
            snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.first { it >= history.size - 15 }
            limit += maxOf(50, limit / 2)
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(bottom = 4.dp)
            .clip(RoundedCornerShape(WhatsYapRadius.Sheet)).background(colors.surface)) {
            ChatWallpaper()
            val hasTopBanner = (!selecting && activePinned.isNotEmpty()) ||
                (selecting && selected.size == 1 && !readOnly && canReactOrPinMessage(selected.single(), state.account.live))
            LazyColumn(Modifier.fillMaxSize(), reverseLayout = true, state = list,
                contentPadding = PaddingValues(top = if (hasTopBanner) 66.dp else 18.dp, bottom = 12.dp)) {
                itemsIndexed(history, key = { _, m -> m.id }) { index, message ->
                    val older = history.getOrNull(index + 1)
                    val day = remember(message.time, zone) { message.time.localDate(zone) }
                    val showDate = if (older == null) history.size < limit else older.time.localDate(zone) != day
                    val showUnread = message.id == marker && !message.revoked
                    val first = !message.groupsWith(older, zone) || showUnread
                    val newer = history.getOrNull(index - 1)
                    val last = !message.groupsWith(newer, zone) || (marker != null && newer?.id == marker)
                    val mediaEligible = active && state.account.live && message.media != null && !message.revoked
                    val selectable = active && !message.revoked && !message.system
                    val marked = selectable && message.id in selectedIds
                    Column(Modifier.fillMaxWidth().animateItem(fadeInSpec = tween(200),
                        placementSpec = null, fadeOutSpec = null)) {
                        if (showDate) DateHeaderPill(day)
                        if (showUnread) UnreadMessagesDividerPill(initialUnread)
                        if (message.system) SystemNotice(androidx.compose.ui.platform.LocalResources.current
                            .messageWords(message, state.contacts))
                        else Bubble(state.account.id, message, chat.groupChat, first, last,
                            contacts = state.contacts,
                            highlighted = message.id == highlighted,
                            onRetry = if (readOnly) null else ({ model.retry(key, message.id) }),
                            onReply = if (readOnly || (state.account.live && !message.canQuoteLive())) null else ({ setReply(message.id) }),
                            onQuote = { id -> highlighted = id },
                            onSelect = if (selectable) ({ selection = listOf(message.id) }) else null,
                            onReact = if (active && !readOnly && canReactOrPinMessage(message, state.account.live)) ({ emoji ->
                                model.reactMessage(key, message, emoji)
                            }) else null,
                            checked = if (selecting && selectable) marked else null,
                            toggle = {
                                selection = if (marked) selection - message.id else selection + message.id
                            },
                            attachment = { menu ->
                                if (mediaEligible) MediaTile(state.account.id, message, menu, { viewing = message.id },
                                    { model.saves.prepare(key, listOf(message)) }) { model.linked.find(key.accountId) }
                            })
                    }
                }
            }
            val reactTarget = selected.singleOrNull()?.takeIf { selecting && active && !readOnly && canReactOrPinMessage(it, state.account.live) }
            if (!selecting) {
                PinnedMessageBanner(
                    active = activePinned,
                    contacts = state.contacts,
                    onJump = { id -> highlighted = id },
                    onUnpin = if (readOnly) null else { msg -> model.pinMessage(key, msg, durationSecs = null) },
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }
            QuickReactionBar(
                visible = reactTarget != null,
                myReaction = reactTarget?.let { parseMessageReactions(it.reactions)["You"] },
                onReact = { emoji ->
                    reactTarget?.let { model.reactMessage(key, it, emoji) }
                    selection = emptyList()
                },
                onMoreEmojis = { reactPickerTarget = reactTarget },
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
            )
            Box(Modifier.align(Alignment.BottomEnd).padding(10.dp)) {
                ScrollToLatestFab(list, hidden = false) { scope.launch { list.animateScrollToItem(0) } }
            }
        }
        if (selecting) return@Column
        if (readOnly) {
            state.exits[chat.id]?.let { Text(stringResource(it.label), Modifier.padding(16.dp)) }
            return@Column
        }
        ChatComposer(text, state, chat, reply, quoted, media, active, saving, focus,
            cancelReply = { setReply(null) }, unavailable = { notice = it }) {
            if (!saving) {
                saving = true
                model.send(key, text.text.toString(), reply) { committed ->
                    if (committed) {
                        text.edit { replace(0, length, "") }
                        reply = null
                        lastDraft = "" to null
                    }
                    saving = false
                    if (!committed) flushDraft()
                }
            }
        }
    }
    if (showInfo && active) {
        val shared by remember(key) { model.sharedMedia(key) }.collectAsStateWithLifecycle(null)
        var sharedId by rememberSaveable(key.accountId, key.chatId) { mutableStateOf<String?>(null) }
        ChatInfoSheet(
            media = shared,
            viewMedia = { sharedId = it },
            openGroup = { showInfo = false; open(ThreadKey(key.accountId, it)) },
            onLeave = { model.leaveGroup(key) },
            chat = chat,
            state = state,
            history = history,
            caller = { jid -> rememberWhatsAppCaller(jid, state.contacts) { model.linked.find(key.accountId) } },
            message = { item -> model.openContact(item)?.let { showInfo = false; open(it) } },
            jump = { showInfo = false; highlighted = it },
            onCallVoice = caller?.voice,
            onCallVideo = caller?.video,
            onSearch = { searching = true },
            onPin = { model.pin(key) },
            onMuteToggle = ::toggleMute,
            onArchiveToggle = { model.archiveAll(listOf(key), !chat.archived) },
            onRetention = if (state.account.live) ({ retention = true }) else null,
            onTimer = if (state.account.live && state.online && !readOnly) ({ showTimer = true }) else null,
            onClearChat = { confirmClear = true },
            onDeleteChat = { confirmDelete = true },
            onDismiss = { showInfo = false },
        )
        sharedId?.let { id ->
            MediaGallery(key.accountId, chat, state.contacts, shared, id, { model.linked.find(key.accountId) },
                { sharedId = it }, { model.saves.prepare(key, listOf(it)) })
        }
    }
    if (showTimer) TimerDialog(chat.timer, { model.setTimer(key, it); showTimer = false }) { showTimer = false }
    if (showMute) {
        MuteDurationDialog(
            onSelect = { until -> model.muteAll(listOf(key), until); showMute = false },
            onDismiss = { showMute = false },
        )
    }
    if (confirmClear) {
        ConfirmChatDangerDialog(
            titleRes = R.string.chat_action_clear,
            bodyRes = R.string.chat_action_clear_confirm,
            confirmRes = R.string.chat_action_clear,
            onConfirm = { model.clearChat(key); confirmClear = false },
            onDismiss = { confirmClear = false },
        )
    }
    if (confirmDelete) {
        ConfirmChatDangerDialog(
            titleRes = R.string.chat_action_delete,
            bodyRes = R.string.chat_action_delete_confirm,
            confirmRes = R.string.chat_action_delete,
            onConfirm = { model.deleteChats(listOf(key)); confirmDelete = false; back() },
            onDismiss = { confirmDelete = false },
        )
    }
    editingMessage?.let { msg ->
        EditMessageDialog(
            initialText = msg.copyableText(),
            saving = savingEdit,
            onSave = { updated ->
                savingEdit = true
                model.editMessage(key, msg.id, updated) { ok ->
                    savingEdit = false
                    if (ok) editingMessage = null
                }
            },
            onDismiss = { if (!savingEdit) editingMessage = null },
        )
    }
    infoMessage?.let { msg ->
        val receipts by remember(msg.id) {
            if (chat.groupChat && msg.mine) model.groupReceipts(key, msg.id) else kotlinx.coroutines.flow.flowOf(emptyList())
        }.collectAsStateWithLifecycle(emptyList())
        MessageInfoDialog(msg, state.account.label, state.contacts, receipts) { infoMessage = null }
    }
    pinMessageTarget?.let { msg ->
        PinDurationDialog(
            onSelect = { secs ->
                model.pinMessage(key, msg, durationSecs = secs)
                pinMessageTarget = null
            },
            onDismiss = { pinMessageTarget = null },
        )
    }
    reactPickerTarget?.let { msg ->
        EmojiReactionPickerDialog(
            myReaction = parseMessageReactions(msg.reactions)["You"],
            onSelect = { emoji ->
                model.reactMessage(key, msg, emoji)
                reactPickerTarget = null
                selection = emptyList()
            },
            onDismiss = { reactPickerTarget = null },
        )
    }
    deleteMessages?.let { targets ->
        DeleteMessageDialog(
            count = targets.size,
            canDeleteForEveryone = !readOnly && canRevokeSelectedMessages(targets, state.account.live),
            onDeleteForMe = {
                model.deleteMessages(key, targets, forEveryone = false)
                deleteMessages = null
                selection = emptyList()
            },
            onDeleteForEveryone = {
                model.deleteMessages(key, targets, forEveryone = true)
                deleteMessages = null
                selection = emptyList()
            },
            onDismiss = { deleteMessages = null },
        )
    }
    forwardMessages?.let { targets ->
        ForwardChatSheet(
            accountState = state,
            onSelect = { dests ->
                forwardMessages = null
                model.forwardMessages(key.accountId, dests, targets) {}
            },
            onDismiss = { forwardMessages = null },
        )
    }
}
