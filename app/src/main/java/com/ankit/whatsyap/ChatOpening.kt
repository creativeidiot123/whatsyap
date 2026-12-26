package com.ankit.whatsyap

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** How many messages a chat with [unread] new ones starts with. */
internal fun firstPageSize(unread: Int) = unread.coerceIn(50, 500)

/** The newest messages of the chat that is about to open, read before its page moves. Dropped as soon as the chat shows. */
internal class FirstPage(private val history: (ThreadKey, Int) -> Flow<List<Message>>) {
    private data class Page(val key: ThreadKey, val limit: Int, val messages: List<Message>)
    private var page: Page? = null

    suspend fun load(key: ThreadKey, limit: Int) {
        page = null
        page = Page(key, limit, history(key, limit).first())
    }

    fun of(key: ThreadKey, limit: Int) = page?.takeIf { it.key == key && it.limit == limit }?.messages
    fun drop() { page = null }
}

/** The newest [limit] messages, or null until they are known, so "not loaded" never looks like "not found". */
@Composable
internal fun rememberHistory(model: InboxModel, key: ThreadKey, limit: Int): State<List<Message>?> {
    LaunchedEffect(key) { model.firstPage.drop() }
    return remember(key, limit) { model.history(key, limit) }
        .collectAsStateWithLifecycle(model.firstPage.of(key, limit)) // Only the first value counts, so it isn't kept.
}

/** The database answers within a few frames. If it doesn't, the page opens without the messages. */
private const val LONGEST_WAIT_MS = 200L

private val List<Screen>.chat get() = firstNotNullOfOrNull { (it as? Screen.Chat)?.key }

/** [wanted], except that a chat that is being opened waits for [load], so its page doesn't fill up while it moves. */
@Composable
internal fun rememberLoaded(wanted: List<Screen>, load: suspend (ThreadKey) -> Unit): List<Screen> {
    var shown by remember { mutableStateOf(wanted) }
    val opening = wanted.chat?.takeIf { it != shown.chat }
    LaunchedEffect(wanted) {
        if (opening != null) withTimeoutOrNull(LONGEST_WAIT_MS) { load(opening) }
        shown = wanted
    }
    return if (opening != null) shown else wanted
}
