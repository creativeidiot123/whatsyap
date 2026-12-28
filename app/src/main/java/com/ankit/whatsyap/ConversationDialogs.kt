package com.ankit.whatsyap

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle

// These live outside Conversation because Android never compiles a method above 16383 instructions.
// Everything in Conversation then runs interpreted, and every frame of an open chat pays for it.

/**
 * What is open on top of one conversation. Whole-chat dialogs and the member card survive a process
 * restart. The ones about a message don't, because the message is only known once the history has loaded.
 */
@Stable
internal class ChatDialogs(open: List<Boolean> = List(6) { false }) {
    var info by mutableStateOf(open[0])
    var retention by mutableStateOf(open[1])
    var timer by mutableStateOf(open[2])
    var mute by mutableStateOf(open[3])
    var clear by mutableStateOf(open[4])
    var delete by mutableStateOf(open[5])
    var editing by mutableStateOf<Message?>(null)
    var savingEdit by mutableStateOf(false)
    var details by mutableStateOf<Message?>(null)
    var pinning by mutableStateOf<Message?>(null)
    var reacting by mutableStateOf<Message?>(null)
    var deleting by mutableStateOf<List<Message>?>(null)
    var forwarding by mutableStateOf<List<Message>?>(null)
    var reactionsOf by mutableStateOf<String?>(null)
    var member by mutableStateOf<String?>(null)

    companion object {
        val Saver = listSaver<ChatDialogs, Any?>(
            save = { listOf(it.info, it.retention, it.timer, it.mute, it.clear, it.delete, it.member) },
            restore = { saved -> ChatDialogs(saved.map { it == true }).also { it.member = saved.last() as String? } },
        )
    }
}

@Composable
internal fun rememberChatDialogs(key: ThreadKey): ChatDialogs =
    rememberSaveable(key.accountId, key.chatId, saver = ChatDialogs.Saver) { ChatDialogs() }

@Composable
internal fun ConversationHeader(
    model: InboxModel, key: ThreadKey, chat: Chat, state: AccountState, unread: Int, activity: String?,
    history: List<Message>, details: PeerDetails?, caller: CallActions?, dialogs: ChatDialogs,
    back: () -> Unit, leave: () -> Unit, picker: () -> Unit, search: () -> Unit, mute: () -> Unit, place: PinPlace,
) = ChatHeader(chat, state, unread, activity, history, details,
    back = back, picker = picker, info = { dialogs.info = true }, search = search,
    voice = { caller?.voice?.invoke() }, video = { caller?.video?.invoke() },
    pin = { model.pin(listOf(key), !chat.pinnedIn(place), place) }, mute = mute, archive = { model.archiveAll(listOf(key), !chat.archived) },
    markUnread = { model.setChatsRead(listOf(key), read = false); leave() },
    clear = { dialogs.clear = true }, delete = { dialogs.delete = true }, retention = { dialogs.retention = true }, pinned = chat.pinnedIn(place))

/** Compiles its content as a method of its own. The layouts around it are inlined into the caller. */
@Composable
internal fun Section(content: @Composable () -> Unit) = content()

@Composable
internal fun NoticeDialog(title: Int?, dismiss: () -> Unit) {
    if (title != null) AlertDialog(dismiss, title = { Text(stringResource(title)) },
        text = { Text(stringResource(R.string.link_scope)) },
        confirmButton = { TextButton(dismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.common_ok)) } })
}

/** The quick reactions for one selected message, in reach of a thumb. */
@Composable
internal fun ReactBar(model: InboxModel, key: ThreadKey, target: Message?, dialogs: ChatDialogs, modifier: Modifier, done: () -> Unit) =
    QuickReactionBar(
        visible = target != null,
        myReaction = target?.let { parseMessageReactions(it.reactions)["You"] },
        onReact = { emoji -> target?.let { model.reactMessage(key, it, emoji) }; done() },
        onMoreEmojis = { dialogs.reacting = target },
        modifier = modifier,
    )

@Composable
internal fun ConversationSelectionBar(
    model: InboxModel, key: ThreadKey, selected: List<Message>, live: Boolean, writable: Boolean, readOnly: Boolean,
    dialogs: ChatDialogs, clearSelection: () -> Unit, reply: (String) -> Unit,
) {
    val context = LocalContext.current
    val single = selected.singleOrNull()
    val joinedText = remember(selected) {
        selected.asReversed().map(Message::copyableText).filter { it.isNotEmpty() }.joinToString("\n")
    }
    val forwardable = remember(selected, live) { selected.asReversed().filter { canForwardMessage(it, live) } }
    val starrable = remember(selected, live) { selected.filter { canReactOrPinMessage(it, live) } }
    val media = remember(selected, live) { if (live) selected.filter { it.media != null } else emptyList() }
    val singleReply = single?.takeIf { !readOnly && (!live || it.canQuoteLive()) }
    val singleEditable = single?.takeIf { writable && canEditSelectedMessage(it, live) }
    val singlePinnable = single?.takeIf { writable && canReactOrPinMessage(it, live) }
    val singlePinnedNow = singlePinnable?.isPinnedNow() == true
    MessageSelectionBar(
        selected = selected,
        live = live,
        onClear = clearSelection,
        onReply = singleReply?.let { msg -> { reply(msg.id); clearSelection() } },
        onStarToggle = if (starrable.isNotEmpty()) ({ star ->
            model.starMessages(key, starrable, star)
            clearSelection()
        }) else null,
        allStarred = starrable.isNotEmpty() && starrable.all { it.starred },
        onCopy = if (joinedText.isNotEmpty()) ({
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText("WhatsYap", joinedText))
            clearSelection()
        }) else null,
        onPinToggle = singlePinnable?.let { msg ->
            {
                if (singlePinnedNow) model.pinMessage(key, msg, durationSecs = null)
                else dialogs.pinning = msg
                clearSelection()
            }
        },
        isSinglePinned = singlePinnedNow,
        onEdit = singleEditable?.let { msg -> { dialogs.editing = msg; clearSelection() } },
        onForward = if (forwardable.isNotEmpty()) ({ dialogs.forwarding = forwardable; clearSelection() }) else null,
        onSaveMedia = if (media.isNotEmpty()) ({ model.saves.prepare(key, media); clearSelection() }) else null,
        onShare = if (joinedText.isNotEmpty()) ({
            if (joinedText.isNotBlank()) {
                val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, joinedText)
                // Forward is the way to another chat here, with its limits and its label.
                val chooser = Intent.createChooser(intent, null)
                    .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(android.content.ComponentName(context, MainActivity::class.java)))
                try { context.startActivity(chooser) } catch (_: Exception) { }
            }
            clearSelection()
        }) else null,
        onInfo = single?.let { msg -> { dialogs.details = msg; clearSelection() } },
        onSticker = single?.takeIf { it.media?.kind == MediaKind.Sticker }?.let { msg ->
            { model.extras.keepSticker(key, msg); clearSelection() }
        },
        onDelete = { dialogs.deleting = selected },
    )
}

@Composable
internal fun ConversationInfo(
    model: InboxModel, state: AccountState, chat: Chat, activity: String?, history: List<Message>, readOnly: Boolean,
    caller: CallActions?, dialogs: ChatDialogs,
    open: (ThreadKey) -> Unit, jump: (String) -> Unit, search: () -> Unit, toggleMute: () -> Unit, place: PinPlace,
) {
    val key = ThreadKey(state.account.id, chat.id)
    val shared by remember(key) { model.sharedMedia(key) }.collectAsStateWithLifecycle(null)
    var sharedId by rememberSaveable(key.accountId, key.chatId) { mutableStateOf<String?>(null) }
    ChatInfoSheet(
        media = shared,
        viewMedia = { sharedId = it },
        openGroup = { dialogs.info = false; open(ThreadKey(key.accountId, it)) },
        onLeave = { model.leaveGroup(key) },
        chat = chat,
        state = state,
        activity = activity,
        history = history,
        caller = { jid -> rememberWhatsAppCaller(jid, state.contacts) { model.linked.find(key.accountId) } },
        message = { item -> model.openContact(item)?.let { dialogs.info = false; open(it) } },
        jump = { dialogs.info = false; jump(it) },
        onCallVoice = caller?.voice,
        onCallVideo = caller?.video,
        onSearch = search,
        onPin = { model.pin(listOf(key), !chat.pinnedIn(place), place) },
        pinned = chat.pinnedIn(place),
        onMuteToggle = toggleMute,
        onArchiveToggle = { model.archiveAll(listOf(key), !chat.archived) },
        onRetention = if (state.account.live) ({ dialogs.retention = true }) else null,
        onTimer = if (state.account.live && state.online && !readOnly) ({ dialogs.timer = true }) else null,
        onClearChat = { dialogs.clear = true },
        onDeleteChat = { dialogs.delete = true },
        onDismiss = { dialogs.info = false },
    )
    sharedId?.let { id ->
        MediaGallery(key.accountId, chat, state.contacts, shared, id, { model.linked.find(key.accountId) },
            { sharedId = it }, { model.saves.prepare(key, listOf(it)) })
    }
}

/** The profile of someone who wrote in a group. */
@Composable
internal fun MemberDialog(
    model: InboxModel, state: AccountState, chat: Chat, jid: String, dialogs: ChatDialogs, open: (ThreadKey) -> Unit,
) {
    val roster = rememberGroupDetails(chat, state)?.members.orEmpty()
    // Someone who left the group is not on its list any more.
    val key = state.contacts.canonicalKey(jid)
    val member = roster.firstOrNull { state.contacts.canonicalKey(it.jid) == key || it.phone == key } ?: GroupMember(key, null, false)
    val contact = member.contact(state)
    MemberInfo(contact, chat.id, LocalPeerProfiles.current[state.account.id],
        caller = { id -> rememberWhatsAppCaller(id, state.contacts) { model.linked.find(state.account.id) } },
        close = { dialogs.member = null }, admin = member.admin) {
        model.openContact(contact.withExistingChat(state))?.let { dialogs.member = null; open(it) }
    }
}

/** Dialogs about the whole chat. */
@Composable
internal fun ChatDialogHost(model: InboxModel, key: ThreadKey, chat: Chat, dialogs: ChatDialogs, back: () -> Unit) {
    if (dialogs.retention) RetentionDialog(key, model::retention, model::keepDownloads) { dialogs.retention = false }
    if (dialogs.timer) TimerDialog(chat.timer, { model.setTimer(key, it); dialogs.timer = false }) { dialogs.timer = false }
    if (dialogs.mute) {
        MuteDurationDialog(
            onSelect = { until -> model.muteAll(listOf(key), until); dialogs.mute = false },
            onDismiss = { dialogs.mute = false },
        )
    }
    if (dialogs.clear) {
        ConfirmChatDangerDialog(
            titleRes = R.string.chat_action_clear,
            bodyRes = R.string.chat_action_clear_confirm,
            confirmRes = R.string.chat_action_clear,
            onConfirm = { model.clearChat(key); dialogs.clear = false },
            onDismiss = { dialogs.clear = false },
        )
    }
    if (dialogs.delete) {
        ConfirmChatDangerDialog(
            titleRes = R.string.chat_action_delete,
            bodyRes = R.string.chat_action_delete_confirm,
            confirmRes = R.string.chat_action_delete,
            onConfirm = { model.deleteChats(listOf(key)); dialogs.delete = false; back() },
            onDismiss = { dialogs.delete = false },
        )
    }
}

/** Dialogs about one message or a selection of them. */
@Composable
internal fun MessageDialogHost(
    model: InboxModel, key: ThreadKey, state: AccountState, chat: Chat, readOnly: Boolean, admin: Boolean?, dialogs: ChatDialogs,
    messagesOf: (String) -> List<Message>, clearSelection: () -> Unit,
) {
    val live = state.account.live
    dialogs.editing?.let { msg ->
        EditMessageDialog(
            initialText = msg.copyableText(),
            saving = dialogs.savingEdit,
            onSave = { updated ->
                dialogs.savingEdit = true
                model.editMessage(key, msg.id, updated) { ok ->
                    dialogs.savingEdit = false
                    if (ok) dialogs.editing = null
                }
            },
            onDismiss = { if (!dialogs.savingEdit) dialogs.editing = null },
        )
    }
    dialogs.details?.let { msg ->
        val receipts by remember(msg.id) {
            if (chat.groupChat && msg.mine) model.groupReceipts(key, msg.id) else kotlinx.coroutines.flow.flowOf(emptyList())
        }.collectAsStateWithLifecycle(emptyList())
        MessageInfoDialog(msg, state.account.label, state.contacts, receipts) { dialogs.details = null }
    }
    dialogs.pinning?.let { msg ->
        PinDurationDialog(
            onSelect = { secs ->
                model.pinMessage(key, msg, durationSecs = secs)
                dialogs.pinning = null
            },
            onDismiss = { dialogs.pinning = null },
        )
    }
    dialogs.reacting?.let { msg ->
        EmojiSheet(parseMessageReactions(msg.reactions)["You"], { dialogs.reacting = null }) { emoji ->
            model.reactMessage(key, msg, emoji)
            dialogs.reacting = null
            clearSelection()
        }
    }
    dialogs.deleting?.let { targets ->
        fun delete(forEveryone: Boolean) {
            model.deleteMessages(key, targets, forEveryone)
            dialogs.deleting = null
            clearSelection()
        }
        DeleteMessageDialog(
            count = targets.size,
            canDeleteForEveryone = !readOnly && canRevokeSelectedMessages(targets, live, admin),
            refusal = if (readOnly) null else revokeRefusal(targets, live, admin),
            onDeleteForMe = { delete(forEveryone = false) },
            onDeleteForEveryone = { delete(forEveryone = true) },
            onDismiss = { dialogs.deleting = null },
        )
    }
    dialogs.forwarding?.let { targets ->
        ChatPickerSheet(
            title = R.string.message_forward_title,
            states = listOf(state),
            limit = forwardLimit(targets),
            onSelect = { dests ->
                dialogs.forwarding = null
                model.forwardMessages(key.accountId, dests, targets) {}
            },
            onDismiss = { dialogs.forwarding = null },
        )
    }
    dialogs.reactionsOf?.let { id ->
        val targets = messagesOf(id)
        val raw = targets.takeIf { it.isNotEmpty() }?.asOne()?.reactions.orEmpty()
        ReactionsSheet(raw, state.contacts, if (readOnly) null else ({ emoji ->
            targets.filter { parseMessageReactions(it.reactions)["You"] == emoji && canReactOrPinMessage(it, live) }
                .forEach { model.reactMessage(key, it, emoji) }
        })) { dialogs.reactionsOf = null }
    }
}
