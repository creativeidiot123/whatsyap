package com.ankit.whatsyap

import androidx.compose.animation.*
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)
@Composable
fun Conversation(
    model: InboxModel, state: AccountState, chat: Chat, unread: Int, active: Boolean,
    back: () -> Unit, picker: () -> Unit, open: (ThreadKey) -> Unit,
    target: String? = null, targetShown: () -> Unit = {}, visit: Int? = null, place: PinPlace = PinPlace.Chats,
) {
    val key = ThreadKey(state.account.id, chat.id)
    val readOnly = state.readOnly(chat.id)
    val caller = if (!chat.groupChat) rememberWhatsAppCaller(chat.id, state.contacts) { model.linked.find(key.accountId) } else null
    val dialogs = rememberChatDialogs(key)
    var tool by rememberSaveable(key.accountId, key.chatId) { mutableStateOf<ChatTool?>(null) }
    val voting by model.extras.voting.collectAsStateWithLifecycle()
    val older by model.extras.older.collectAsStateWithLifecycle()
    val initialUnread = rememberSaveable { chat.unread }
    var limit by rememberSaveable { mutableIntStateOf(firstPageSize(initialUnread)) }
    val loaded by rememberHistory(model, key, limit)
    val pinnedMessages by remember(key) { model.pinnedMessages(key) }.collectAsStateWithLifecycle(emptyList())
    val history = loaded.orEmpty()
    val albums = remember(history) { albumsOf(history) }
    val folded = remember(albums) { albums.values.flatMap { it.dropLast(1) }.mapTo(HashSet()) { it.id } }
    var viewing by rememberSaveable(key) { mutableStateOf<String?>(null) }
    var pile by rememberSaveable(key) { mutableStateOf(emptyList<String>()) }
    val pilePictures = remember(key) { PilePictures(20) }
    var selection by rememberSaveable(key) { mutableStateOf(emptyList<String>()) }
    val selectedIds = remember(selection) { selection.toSet() }
    val selected = remember(selectedIds, history) {
        if (selectedIds.isEmpty()) emptyList() else history.filter { it.id in selectedIds && !it.revoked }
    }
    LaunchedEffect(selected.isEmpty(), loaded != null) {
        if (loaded != null && selected.isEmpty() && selection.isNotEmpty()) selection = emptyList()
    }
    val selecting = selected.isNotEmpty()
    fun toggleMute() {
        if (chat.isMutedNow()) model.muteAll(listOf(key), 0L) else dialogs.mute = true
    }
    androidx.activity.compose.BackHandler(active && selecting) { selection = emptyList() }
    if (active && loaded != null) ChatPictures(model, key, chat, state.contacts, history, albums, pile, viewing, { pile = emptyList() }, { viewing = it }) {
        selection = it
    }
    val colors = MaterialTheme.colorScheme
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    var marker by rememberSaveable { mutableStateOf<String?>(null) }
    var anchored by rememberSaveable { mutableStateOf(target != null) }
    val zone = ZoneId.systemDefault()
    val placed = rememberPlaced(loaded) { page ->
        if (!anchored) {
            marker = firstUnreadId(page, initialUnread)
            anchored = true
        }
    }
    var notice by remember { mutableStateOf<Int?>(null) }
    NoticeDialog(notice) { notice = null }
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
    DropLostReply(reply, loaded, limit) { reply = null }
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
        }, onRecording = { model.chatActivity(key, if (it) ChatAction.Recording else ChatAction.Paused) }, tools = { tool = it }) { model.linked.find(key.accountId) }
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
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { flushDraft(); VoicePlayback.pause() }
    DisposableEffect(key) { onDispose { VoicePlayback.stop() } }
    val link = rememberLinkDraft(key, text, model, enabled = media != null)
    TakeShared(model.extras, key, text, media)
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val visible = active && lifecycle == Lifecycle.State.RESUMED
    val reading = visible && viewing == null && pile.isEmpty() && !dialogs.info
    val latest = rememberLatestMessage(list, history, folded, visit, target) { query.text.isNotEmpty() }
    TrackReading(model, key, reading, latest, chat.unread, history.firstOrNull()?.id)
    // A back swipe that is let go only pauses the page. Asking for the presence again would cost a request each time.
    val listening = active && lifecycle.isAtLeast(Lifecycle.State.STARTED) && state.account.live && state.online
    val typists = rememberTyping(key)
    val details = rememberGroupDetails(chat, state)
    val admins = remember(details, state.contacts) {
        details?.members.orEmpty().filter { it.admin }.mapTo(HashSet()) { state.contacts.canonicalKey(it.jid) }
    }
    val presence = rememberChatPresence(model, key, listening && !readOnly)
    val activity = chatActivity(presence, typists, chat, state.contacts)
    ShareTyping(model, key, text, listening && !readOnly)
    fun setReply(id: String?) {
        if (active && !saving) {
            reply = id
            if (id != null) runCatching { focus.requestFocus() }
        }
    }
    val activePinned = rememberActivePinnedMessages(pinnedMessages, key)
    Column(Modifier.fillMaxSize()) {
        InPlace(selecting, Alignment.CenterStart, other = {
            ConversationSelectionBar(model, key, selected, state.account.live, active && !readOnly, readOnly, dialogs,
                clearSelection = { selection = emptyList() }, reply = ::setReply)
        }) { ConversationHeader(model, key, chat, state, unread, activity,
            history, details, caller, dialogs, back = { if (searching) closeSearch() else back() }, leave = back, picker = picker,
            search = { if (searching) closeSearch() else searching = true }, mute = ::toggleMute, place = place) }
        AnimatedVisibility(searching && !selecting, enter = unfold(), exit = fold()) {
            ChatSearch(query, state.contacts, { model.searchChat(key, it) }, jump = { id ->
                if (searching) highlighted = id
            }, open = searching && !selecting, close = ::closeSearch)
        }
        ShowHighlighted(highlighted, history, folded, loaded != null, list, keep = { searching }, done = { highlighted = null }) { id ->
            // Load exactly as far back as the message is, however old it may be.
            val depth = model.depth(key, id)
            if (depth == null) highlighted = null
            else if (depth > limit) limit = depth + 50
        }
        LoadEarlier(history.size, limit, list) { limit = it }
        Box(Modifier.weight(1f).fillMaxWidth().padding(bottom = 4.dp)
            .clip(RoundedCornerShape(WhatsYapRadius.Sheet)).background(colors.surface)) {
            ChatWallpaper()
            val reactTarget = selected.singleOrNull()?.takeIf { active && !readOnly && canReactOrPinMessage(it, state.account.live) }
            Column(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth().showWhen(placed).risesWith(latest), reverseLayout = true, state = list, cacheWindow = ROWS_AHEAD,
                contentPadding = rememberMessageSpace(activePinned.isNotEmpty(), reactTarget != null, placed)) {
                itemsIndexed(history, key = { _, m -> m.id }, contentType = { _, m -> m.rowKind(folded) }) { index, message ->
                    if (message.id in folded) return@itemsIndexed
                    val album = albums[message.id]
                    val ids = album?.map { it.id } ?: listOf(message.id)
                    val older = history.getOrNull(index + ids.size)
                    val day = remember(message.time, zone) { message.time.localDate(zone) }
                    val showDate = if (older == null) history.size < limit else older.time.localDate(zone) != day
                    val showUnread = marker != null && marker in ids && !message.revoked
                    val first = !message.groupsWith(older, zone) || showUnread
                    val newer = history.getOrNull(index - 1)
                    val last = !message.groupsWith(newer, zone) || (marker != null && newer?.id == marker)
                    val mediaEligible = active && state.account.live && message.media != null && !message.revoked
                    val shown = remember(album, message) { album?.asOne() ?: message }
                    val selectable = active && !message.revoked && !message.system
                    val marked = selectable && ids.any { it in selectedIds }
                    Column(Modifier.fillMaxWidth().animateItem(fadeInSpec = if (album == null) MaterialTheme.motionScheme.defaultEffectsSpec() else null,
                        placementSpec = null, fadeOutSpec = null)) {
                        if (showDate) DateHeaderPill(day)
                        if (showUnread) UnreadMessagesDividerPill(initialUnread)
                        if (message.system) SystemNotice(androidx.compose.ui.platform.LocalResources.current
                            .messageWords(message, state.contacts))
                        else Bubble(state.account.id, shown, chat.groupChat, first, last,
                            contacts = state.contacts,
                            highlighted = highlighted in ids,
                            newChatsUntil = state.newChatsUntil,
                            onRetry = if (readOnly) null else ({
                                (album ?: listOf(message)).filter { it.delivery == Delivery.Failed }.forEach { model.retry(key, it.id) }
                            }),
                            onReply = if (readOnly || (state.account.live && !message.canQuoteLive())) null else ({ setReply(message.id) }),
                            onQuote = { id -> highlighted = id },
                            onSelect = if (selectable) ({ selection = ids }) else null,
                            onReactions = if (active) ({ dialogs.reactionsOf = message.id }) else null,
                            onSender = if (active) ({ dialogs.member = it }) else null,
                            card = CardActions(
                                vote = if (active && !readOnly && state.online) ({ poll, options -> model.extras.vote(key, poll, options) }) else null,
                                voting = voting,
                                openContact = if (active) ({ phone -> scope.launch { model.direct(key.accountId, phone)?.let(open) } }) else null,
                            ),
                            checked = if (selecting && selectable) marked else null,
                            admin = state.contacts.canonicalKey(message.author) in admins,
                            toggle = {
                                selection = if (marked) selection - ids.toSet() else (selection + ids).distinct()
                            },
                            attachment = { menu ->
                                val tile: @Composable (Message, Modifier?) -> Unit = { item, cell ->
                                    MediaTile(state.account.id, item, menu, { viewing = item.id },
                                        { model.saves.prepare(key, listOf(item)) }, cell) { model.linked.find(key.accountId) }
                                }
                                if (mediaEligible) when {
                                    album == null -> tile(message, null)
                                    album.size < PILE -> AlbumTile(album, tile)
                                    else -> AlbumPile(state.account.id, album, pilePictures, menu) { pile = ids }
                                }
                            })
                    }
                }
                if (state.account.live && loaded != null && history.isNotEmpty() && history.size < limit) item("older") {
                    OlderButton(older[key], state.online && active) { model.extras.loadOlder(key, history.last()) }
                }
            }
            TypingRow(state, chat, if (active) typists else emptyList())
            }
            PinnedBar(activePinned, state.contacts, jump = { highlighted = it },
                unpin = if (readOnly) null else { msg -> model.pinMessage(key, msg, durationSecs = null) },
                glide = placed, modifier = Modifier.align(Alignment.TopCenter))
            ReactBar(model, key, reactTarget, dialogs, Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) { selection = emptyList() }
            Box(Modifier.align(Alignment.BottomEnd).padding(10.dp)) {
                ScrollToLatestFab(latest, hidden = reactTarget != null)
            }
        }
        if (readOnly) {
            state.exits[chat.id]?.let { Text(stringResource(it.label), Modifier.padding(16.dp)) }
            return@Column
        }
        ChatComposer(text, state, chat, reply, quoted, media, active, saving, focus,
            cancelReply = { setReply(null) }, unavailable = { notice = it }, link = link,
            stickers = if (media != null) ({ tool = ChatTool.Stickers }) else null) {
            if (!saving) {
                saving = true
                val body = text.text.toString()
                model.send(key, body, reply, link.encoded(body)) { committed ->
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
    Section {
        if (dialogs.info && active) {
            ConversationInfo(model, state, chat, activity, history, readOnly, caller, dialogs, open,
                jump = { highlighted = it }, search = { searching = true }, toggleMute = ::toggleMute, place = place)
        }
        if (active) dialogs.member?.let { MemberDialog(model, state, chat, it, dialogs, open) }
        ChatDialogHost(model, key, chat, dialogs, back)
        val ownAdmin = if (chat.groupChat) details?.members?.firstOrNull { it.mine }?.admin else false
        MessageDialogHost(model, key, state, chat, readOnly, ownAdmin, dialogs,
            messagesOf = { id -> albums[id] ?: history.filter { it.id == id } },
            clearSelection = { selection = emptyList() })
        if (active && !readOnly) tool?.let { open ->
            ChatToolSheet(open, model, state, key, text, reply?.takeIf { quoted?.canQuoteLive() == true }, media, { tool = null }) { reply = null; flushDraft() }
        }
    }
}
