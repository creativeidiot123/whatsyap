package com.ankit.whatsyap

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest

/** Never left this phone, because WhatsApp allowed no new chats. Other numbers come from WhatsApp. */
internal const val HELD_BACK = 1
internal val NO_LIMIT: StateFlow<Long> = MutableStateFlow(0L)
private const val NO_TOKEN = 463
private const val CAPPED = 475

/** The end of the restriction, and 0 as soon as it has passed. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun Flow<Long>.untilOver(clock: Clock = SystemClock): Flow<Long> = transformLatest { until ->
    val left = until - clock.now()
    if (left > 0) {
        emit(until)
        delay(left)
    }
    emit(0L)
}.distinctUntilChanged()

/**
 * While WhatsApp allows no new chats, a first message to someone is marked as failed instead of sent.
 * It never goes out by itself afterwards. True when [item] was held back.
 */
internal suspend fun WebConnection.holdBack(item: Message, clock: Clock = SystemClock): Boolean {
    if (newChatsUntil.value <= clock.now() || item.chatId.endsWith("@g.us") || store.hasTalked(item.chatId)) return false
    // Their messages can be under the other address until the next start joins the two.
    if (alias(item.chatId)?.let { store.hasTalked(it) } == true) return false
    store.holdBack(item.chatId, item.id, HELD_BACK)
    return true
}

/** Why a message failed, or null when there is nothing to add to "Retry". */
@Composable
internal fun refusalWords(refusal: Int, newChatsUntil: Long): String? = when {
    refusal == 0 -> null
    refusal in intArrayOf(HELD_BACK, NO_TOKEN, CAPPED) && newChatsUntil > SystemClock.now() ->
        stringResource(R.string.refused_new_chats_until, momentWords(newChatsUntil))
    refusal == NO_TOKEN -> stringResource(R.string.refused_stranger)
    refusal == HELD_BACK || refusal == CAPPED -> stringResource(R.string.refused_new_chats)
    else -> stringResource(R.string.refused_code, refusal)
}

@Composable
internal fun momentWords(at: Long): String = momentWords(LocalContext.current, at)

/** The time, with the date unless it is today. */
internal fun momentWords(context: Context, at: Long): String = DateUtils.formatDateTime(context, at,
    DateUtils.FORMAT_SHOW_TIME or if (DateUtils.isToday(at)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
