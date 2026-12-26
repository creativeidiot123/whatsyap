package com.ankit.whatsyap

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** Someone writing or recording. [person] is empty in a one-to-one chat, where it can only be the other side. */
internal data class Typist(val person: String, val recording: Boolean)

internal typealias TypingChats = Map<ThreadKey, List<Typist>>

internal val LocalTyping = staticCompositionLocalOf<StateFlow<TypingChats>> { MutableStateFlow(emptyMap()) }

/** The stored chat that [jid] belongs to. A person has a phone address and a hidden one, and either may be used. */
internal fun AccountState.findChat(jid: String): String? {
    if (summaries.any { it.chat.id == jid }) return jid
    val same = contacts.canonicalKey(jid)
    return summaries.firstOrNull { contacts.canonicalKey(it.chat.id) == same }?.chat?.id
}

/** [findChat], and for someone who isn't in the contacts yet the pair the engine has on this phone. */
internal suspend fun AccountWriter.chatOf(state: AccountState, jid: String): String? =
    state.findChat(jid) ?: if (isPersonJid(jid)) phoneAlias(jid)?.let(state::findChat) else null

/**
 * Who is typing in every chat of every account. It only lives in memory: typing that isn't repeated ends
 * by itself, because the "stopped" notice can get lost.
 */
internal class TypingBoard(
    private val scope: CoroutineScope,
    private val accounts: StateFlow<List<AccountState>>,
    private val writer: (String) -> AccountWriter?,
    private val lastsMs: Long = 20_000,
) {
    private class Entry(val typist: Typist, val updated: Long, val end: Job)
    private val entries = LinkedHashMap<Pair<ThreadKey, String>, Entry>()
    private val _now = MutableStateFlow<TypingChats>(emptyMap())
    val now = _now.asStateFlow()

    fun start() {
        scope.launch {
            accounts.map { rows ->
                rows.filter { it.account.live && it.online }
                    .mapNotNull { row -> writer(row.account.id)?.let { row.account.id to it } }
            }.distinctUntilChanged().collectLatest { sessions ->
                drop { key, _ -> sessions.none { it.first == key.accountId } }
                coroutineScope {
                    for ((id, session) in sessions) launch { session.signals?.activity?.collect { heard(id, session, it) } }
                }
            }
        }
        // A new message ends the typing of whoever wrote it.
        scope.launch {
            accounts.collect { rows ->
                if (entries.isNotEmpty()) drop { key, entry ->
                    val state = rows.firstOrNull { it.account.id == key.accountId } ?: return@drop true
                    val last = state.summaries.firstOrNull { it.chat.id == key.chatId } ?: return@drop true
                    last.chat.updated > entry.updated && last.latestDelivery == Delivery.Incoming &&
                        (entry.typist.person.isEmpty() ||
                            state.contacts.canonicalKey(last.lastAuthor.orEmpty()) == entry.typist.person)
                }
            }
        }
    }

    private suspend fun heard(accountId: String, session: AccountWriter, event: PeerPresence) {
        if (event.activity == PeerActivity.Online) return
        val state = accounts.value.firstOrNull { it.account.id == accountId } ?: return
        val chat = state.summaries.firstOrNull { it.chat.id == session.chatOf(state, event.chat) } ?: return
        val key = ThreadKey(accountId, chat.chat.id)
        val slot = key to state.contacts.canonicalKey(event.sender)
        entries.remove(slot)?.end?.cancel()
        if (event.activity == PeerActivity.Typing || event.activity == PeerActivity.Recording) {
            val end = scope.launch { delay(lastsMs); entries.remove(slot); publish() }
            entries[slot] = Entry(Typist(slot.second, event.activity == PeerActivity.Recording), chat.chat.updated, end)
        }
        publish()
    }

    private fun drop(gone: (ThreadKey, Entry) -> Boolean) {
        val ended = entries.filter { (slot, entry) -> gone(slot.first, entry) }
        for ((slot, entry) in ended) { entry.end.cancel(); entries.remove(slot) }
        if (ended.isNotEmpty()) publish()
    }

    private fun publish() {
        _now.value = entries.entries.groupBy({ it.key.first }, { it.value.typist })
    }
}

@Composable
internal fun rememberTyping(key: ThreadKey): List<Typist> {
    val board = LocalTyping.current
    val here = remember(board, key) { board.map { it[key].orEmpty() }.distinctUntilChanged() }
    val first = remember(board, key) { board.value[key].orEmpty() }
    return here.collectAsStateWithLifecycle(first).value
}

/** "Typing…", or in a group who it is. Null when nobody is. */
@Composable
internal fun typingWords(typists: List<Typist>, contacts: ContactBook): String? {
    val one = typists.firstOrNull() ?: return null
    return when {
        one.person.isEmpty() -> stringResource(if (one.recording) R.string.peer_recording else R.string.peer_typing)
        typists.size == 1 -> stringResource(if (one.recording) R.string.peer_name_recording else R.string.peer_name_typing,
            contacts.displaySender(one.person).removePrefix("~"))
        else -> pluralStringResource(R.plurals.peer_many_typing, typists.size, typists.size)
    }
}

/** The line under the newest message while someone writes: their photo, moving dots and their name. */
@Composable
internal fun TypingRow(state: AccountState, chat: Chat, typists: List<Typist>) {
    // Keeps the last names while the row closes.
    var shown by remember(chat.id) { mutableStateOf(typists) }
    if (typists.isNotEmpty()) SideEffect { shown = typists }
    AnimatedVisibility(typists.isNotEmpty(),
        enter = unfold(), exit = fold()) {
        val people = typists.ifEmpty { shown }
        val words = typingWords(people, state.contacts) ?: return@AnimatedVisibility
        val face = people.first().person.ifEmpty { state.contacts.canonicalKey(chat.id) }
        val scheme = MaterialTheme.colorScheme
        val tint = if (chat.groupChat) groupSenderBubbleTint(face, scheme.primary, LocalWaColors.current.isDark) else null
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            PeerAvatar(face, AvatarPlaceholderGlyph.PERSON, 32.dp, Modifier.clip(CircleShape), tint?.scheme,
                state.account.id, if (chat.groupChat) chat.id else "")
            TypingDots(tint?.container ?: scheme.secondaryContainer, tint?.ink ?: scheme.onSecondaryContainer)
            // The names sit on the wallpaper, so they get a quiet pill of their own.
            Text(words, Modifier.background(scheme.surface.copy(alpha = .8f), CircleShape).padding(horizontal = 6.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun TypingDots(container: androidx.compose.ui.graphics.Color, dot: androidx.compose.ui.graphics.Color) {
    val beat by rememberInfiniteTransition(label = "typing").animateFloat(0f, 3f,
        infiniteRepeatable(tween(1_200, easing = LinearEasing)), label = "typing_dots")
    Canvas(Modifier.size(46.dp, 24.dp).background(container, CircleShape)) {
        val gap = 10.dp.toPx()
        for (i in 0..2) {
            // Each dot swells in turn. The distance wraps, so the loop has no jump.
            val away = kotlin.math.abs(beat - i).let { minOf(it, 3f - it) }
            val near = (1f - away).coerceIn(0f, 1f)
            drawCircle(dot, radius = (2.5f + near).dp.toPx(), center = center.copy(x = center.x + (i - 1) * gap), alpha = .45f + .5f * near)
        }
    }
}
