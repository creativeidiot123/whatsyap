@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

/** Sheets that are opened from a chat. */
internal enum class ChatTool { Place, Contacts, Poll, Stickers }

/** Sheets that are opened from the inbox. */
internal enum class HomeTool { Starred, MyCode }

@Composable
internal fun ChatToolSheet(
    tool: ChatTool, model: InboxModel, state: AccountState, key: ThreadKey, text: TextFieldState, reply: String?,
    media: MediaActions?, dismiss: () -> Unit, replied: () -> Unit,
) {
    fun send(note: String) {
        model.extras.sendNote(key, note, reply)
        replied()
        dismiss()
    }
    when (tool) {
        ChatTool.Place -> PlaceSheet(dismiss, ::send)
        ChatTool.Contacts -> ContactsSheet(state, dismiss, ::send)
        ChatTool.Poll -> PollSheet(dismiss, ::send)
        ChatTool.Stickers -> if (media == null) LaunchedEffect(Unit) { dismiss() }
            else StickerSheet(state.account.id, { model.linked.find(key.accountId) }, media, dismiss)
    }
}

@Composable
internal fun HomeTools(
    tool: HomeTool?, model: InboxModel, accounts: List<AccountState>, dismiss: () -> Unit,
    openMessage: (ThreadKey, String) -> Unit, open: (ThreadKey) -> Unit,
) {
    when (tool) {
        HomeTool.Starred -> StarredSheet({ model.starred() }, dismiss, openMessage)
        HomeTool.MyCode -> {
            val profiles by model.accountSettings.profiles.state.collectAsStateWithLifecycle()
            MyCodeSheet(accounts.mapNotNull { state ->
                val who = profiles[state.account.id]?.identity
                who?.number?.takeIf { it.isNotBlank() }?.let { who.name.ifBlank { state.account.label } to it }
            }, dismiss)
        }
        null -> Unit
    }
    val arrived by model.extras.arrived.collectAsStateWithLifecycle()
    val content = arrived
    if (content != null && accounts.isNotEmpty() && tool == null)
        ChatPickerSheet(R.string.share_pick, accounts, ForwardLimit(), { keys ->
            model.extras.arrive(null)
            if (keys.size == 1) {
                model.extras.offer(keys.single(), content)
                open(keys.single())
            } else model.extras.shareTo(keys, content)
        }, { model.extras.arrive(null) })
}

/** Archiving is easy to do by accident, so it can be taken back for a few seconds. */
@Composable
internal fun UndoBar(model: InboxModel, modifier: Modifier) {
    val moved by model.extras.undo.collectAsStateWithLifecycle()
    var shown by remember { mutableStateOf(moved) }
    val access = androidx.compose.ui.platform.LocalAccessibilityManager.current
    LaunchedEffect(moved) {
        shown = moved ?: return@LaunchedEffect
        delay(access?.calculateRecommendedTimeoutMillis(5_000, containsText = true, containsControls = true) ?: 5_000)
        model.extras.forgetUndo()
    }
    AnimatedVisibility(moved != null, modifier.padding(start = 16.dp, end = 16.dp, bottom = 92.dp),
        enter = snackbarIn(), exit = snackbarOut()) {
        val last = shown ?: return@AnimatedVisibility
        val count = last.keys.size
        Snackbar(action = { TextButton(model::undoArchive, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.common_undo),
            color = MaterialTheme.colorScheme.inversePrimary) } }) {
            Text(pluralStringResource(if (last.archived) R.plurals.chats_archived else R.plurals.chats_unarchived, count, count))
        }
    }
}

/** Follows the text and finds the page behind its first link, unless the account has previews switched off. */
@Composable
internal fun rememberLinkDraft(key: ThreadKey, text: TextFieldState, model: InboxModel, enabled: Boolean): LinkDraft {
    val draft = remember(key) { LinkDraft() }
    LaunchedEffect(key, enabled) { if (enabled && model.previews(key.accountId)) draft.follow(text) }
    return draft
}

@Composable
internal fun TakeShared(extras: ChatExtras, key: ThreadKey, text: TextFieldState, media: MediaActions?) {
    val waiting by extras.shared.collectAsStateWithLifecycle()
    LaunchedEffect(waiting, media != null) {
        val (target, content) = waiting ?: return@LaunchedEffect
        if (target != key || media == null) return@LaunchedEffect
        extras.taken()
        if (content.text.isNotBlank()) text.edit {
            if (length > 0) append("\n")
            append(content.text)
        }
        if (content.files.isNotEmpty()) media.receive(content.files)
    }
}

/** At the top of a chat, once everything on this phone is shown. */
@Composable
internal fun OlderButton(state: ChatExtras.Older?, enabled: Boolean, load: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (state == ChatExtras.Older.Asking) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LoadingIndicator(Modifier.size(32.dp))
            Text(stringResource(R.string.older_asking), color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else FilledTonalButton(load, enabled = enabled, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.older_load)) }
        if (state == ChatExtras.Older.Quiet) Text(stringResource(R.string.older_quiet), Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The same content for our own task, together with the right to read its files. */
internal fun SharedContent.handOver(context: Context) = Intent(context, MainActivity::class.java)
    .setAction(Intent.ACTION_SEND_MULTIPLE).putExtra(Intent.EXTRA_TEXT, text)
    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList<Uri>(files))
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or
        Intent.FLAG_GRANT_READ_URI_PERMISSION).apply {
        if (files.isNotEmpty()) clipData = ClipData.newRawUri("", files.first()).also { clip ->
            files.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        }
    }
