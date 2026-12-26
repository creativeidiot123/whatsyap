package com.ankit.whatsyap

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Whether the other side is there. Only the open chat listens, and nothing is stored. */
@Stable
internal class ChatPresence {
    private var available by mutableStateOf(false)
    private var lastSeen by mutableLongStateOf(0)
    private var count by mutableIntStateOf(0)
    private var today by mutableStateOf(LocalDate.now())

    /** We stopped listening. They may have come and gone since, so an old time would be wrong too. */
    fun pause() { available = false; count = 0; lastSeen = 0 }

    /** An update replaces all of the last one: someone who just left may not share when. */
    fun heard(update: PeerPresence) {
        available = update.activity == PeerActivity.Online
        count = update.count
        lastSeen = if (available) 0 else update.at
    }

    /** "Today" has to become "yesterday" in a chat that stays open. */
    suspend fun followDay(): Nothing {
        while (true) {
            today = LocalDate.now()
            delay(Duration.between(ZonedDateTime.now(), today.plusDays(1).atStartOfDay(ZoneId.systemDefault())).toMillis().coerceAtLeast(1_000))
        }
    }

    fun words(context: Context, group: Boolean): String? = when {
        group -> if (count > 0) context.getString(R.string.peer_online_count, count) else null
        available -> context.getString(R.string.link_online)
        lastSeen > 0 -> context.lastSeenWords(lastSeen, today)
        else -> null
    }
}

/** "Last seen today at 14:32", then yesterday, the weekday for a week, and the date. */
internal fun Context.lastSeenWords(time: Long, today: LocalDate): String {
    val clock = DateUtils.formatDateTime(this, time, DateUtils.FORMAT_SHOW_TIME)
    val day = time.localDate(ZoneId.systemDefault())
    return when (today.toEpochDay() - day.toEpochDay()) {
        // A phone clock that runs behind can put it in the future.
        in Long.MIN_VALUE..0 -> getString(R.string.peer_seen_today, clock)
        1L -> getString(R.string.peer_seen_yesterday, clock)
        in 2L..6L -> getString(R.string.peer_seen_day,
            day.format(DateTimeFormatter.ofPattern("EEEE", resources.configuration.locales[0])), clock)
        else -> getString(R.string.peer_seen_day,
            DateUtils.formatDateTime(this, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH), clock)
    }
}

/** Asks to hear about a chat, and again each time we have been announced, because WhatsApp ignores it before that. */
internal suspend fun ChatSignals.follow(chat: String) = announced.distinctUntilChanged().collectLatest { here ->
    if (here) {
        delay(600)
        signal(chat, ChatAction.Subscribe)
    }
}

/**
 * The chats one session asked about. On every new connection the engine asks about all of them again, people and groups,
 * until it is told to stop. Each chat has its own lock, which keeps closing and opening it again in order.
 */
internal class FollowedChats(
    private val wait: Long = 5_000, private val pause: Long = 500,
    private val send: suspend (chat: String, action: ChatAction) -> Boolean,
) {
    private class Followed {
        val lock = Mutex()
        @Volatile var turn = 0
        @Volatile var asked = false
        @Volatile var closed = false
    }
    private val chats = ConcurrentHashMap<String, Followed>()

    /** Closed, but WhatsApp still tells us about them. */
    val waiting: Set<String> get() = chats.filterValues { it.closed }.keys

    suspend fun follow(chat: String): Boolean {
        val entry = chats.getOrPut(chat, ::Followed)
        return entry.lock.withLock {
            // Counted first: after a timeout nobody knows whether WhatsApp heard it.
            entry.turn++
            entry.asked = true
            entry.closed = false
            send(chat, ChatAction.Subscribe)
        }
    }

    /** Waits a little, so turning the phone or a quick look elsewhere sends nothing. */
    suspend fun leave(chat: String, wanted: () -> Boolean) {
        val entry = chats[chat] ?: return
        val turn = entry.turn
        delay(wait)
        entry.lock.withLock {
            if (entry.turn != turn || !entry.asked) return
            entry.closed = true
            stop(chat, entry, wanted)
        }
    }

    /** The chats that were closed without a connection, or while the setting was off. Never all at once. */
    suspend fun finishLeaving(wanted: () -> Boolean) {
        for (chat in waiting) {
            val entry = chats[chat] ?: continue
            if (!entry.lock.withLock { !entry.closed || stop(chat, entry, wanted) }) return
            delay(pause)
        }
    }

    private suspend fun stop(chat: String, entry: Followed, wanted: () -> Boolean): Boolean {
        val done = wanted() && send(chat, ChatAction.Unsubscribe)
        if (done) { entry.asked = false; entry.closed = false }
        return done
    }
}

@Composable
internal fun rememberChatPresence(model: InboxModel, key: ThreadKey, listening: Boolean): ChatPresence {
    val presence = remember(key) { ChatPresence() }
    LaunchedEffect(key, listening) {
        presence.pause()
        if (!listening) return@LaunchedEffect
        launch { model.subscribe(key) }
        launch { presence.followDay() }
        model.presence(key).collect(presence::heard)
    }
    DisposableEffect(key) { onDispose { model.leaveChat(key) } }
    return presence
}

/** What the header says: who is typing or, failing that, who is there. */
@Composable
internal fun chatActivity(presence: ChatPresence, typists: List<Typist>, chat: Chat, contacts: ContactBook): String? =
    typingWords(typists, contacts) ?: presence.words(LocalContext.current, chat.groupChat)

/** Tells the other side that we are typing, and that we stopped. */
@Composable
internal fun ShareTyping(model: InboxModel, key: ThreadKey, text: TextFieldState, enabled: Boolean) {
    LaunchedEffect(key, enabled) {
        if (!enabled) return@LaunchedEffect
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
}
