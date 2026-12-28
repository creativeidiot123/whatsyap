package com.ankit.whatsyap

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first

/** Where a message is shown. A picture inside a group has no row of its own: the group is at the row of its newest one. */
internal fun shownRow(id: String, history: List<Message>, folded: Set<String>): Int {
    var index = history.indexOfFirst { it.id == id }
    while (index > 0 && history[index].id in folded) index--
    return index
}

/** Scrolls to a message and marks it for a moment. One that isn't loaded yet is asked for with [load]. */
@Composable
internal fun ShowHighlighted(
    id: String?, history: List<Message>, folded: Set<String>, ready: Boolean, list: LazyListState,
    keep: () -> Boolean, done: () -> Unit, load: suspend (String) -> Unit,
) {
    val place = if (id == null) -1 else shownRow(id, history, folded)
    val index by rememberUpdatedState(place)
    // Messages that load or arrive on the way don't start it over.
    LaunchedEffect(id, if (place < 0) history.size else -1, ready) {
        if (id == null || !ready) return@LaunchedEffect
        if (index < 0) return@LaunchedEffect load(id)
        try { list.glideTo { index } }
        catch (_: CancellationException) { currentCoroutineContext().ensureActive() } // A finger on the list ends the way there, not the mark.
        if (!keep()) {
            delay(1200)
            done()
        }
    }
}

/** Older messages arrive before the reader gets to the end of the loaded ones. */
@Composable
internal fun LoadEarlier(size: Int, limit: Int, list: LazyListState, more: (Int) -> Unit) {
    LaunchedEffect(size, limit) {
        if (size < limit) return@LaunchedEffect
        snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.first { it >= size - 15 }
        more(limit + maxOf(50, limit / 2))
    }
}

/**
 * While the chat is really looked at: no alerts for it, and its messages count as read. Opening it reads all of them.
 * One that arrives later is read once the reader is at the newest message.
 */
@Composable
internal fun TrackReading(
    model: InboxModel, key: ThreadKey, reading: Boolean, latest: LatestMessage, unread: Int, newest: String?,
) {
    val atLatest by remember(latest) { derivedStateOf { latest.reached } }
    DisposableEffect(key, reading, atLatest) {
        if (reading && atLatest) VisibleConversation.key = key
        onDispose { if (VisibleConversation.key == key) VisibleConversation.key = null }
    }
    var opened by rememberSaveable(key.accountId, key.chatId) { mutableStateOf(false) }
    // Two messages in a row can leave the count as it was, so the newest one is watched too.
    LaunchedEffect(key, reading, newest, unread, atLatest) {
        if (!reading || newest == null) return@LaunchedEffect
        if (unread > 0 && (atLatest || !opened)) model.markRead(key)
        opened = true
    }
}

/** Drops a reply whose message was deleted, or expired while the whole chat is loaded. */
@Composable
internal fun DropLostReply(reply: String?, loaded: List<Message>?, limit: Int, drop: () -> Unit) {
    LaunchedEffect(loaded, reply) {
        if (reply == null || loaded == null) return@LaunchedEffect
        val target = loaded.find { it.id == reply }
        if (target?.revoked == true || (target == null && loaded.size < limit)) drop()
    }
}
