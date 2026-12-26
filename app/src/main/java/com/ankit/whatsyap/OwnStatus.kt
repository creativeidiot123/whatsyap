package com.ankit.whatsyap

import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

/** Builds a request for engine/src/ask.rs. */
internal fun ask(what: String, vararg values: Pair<String, Any?>) = JSONObject().put("do", what).apply {
    for ((name, value) in values) put(name, when (value) {
        null -> JSONObject.NULL
        is Collection<*> -> JSONArray(value)
        else -> value
    })
}

internal fun ownStatus(text: String, background: Int = STATUS_COLOR, font: Int = 0, media: MediaSpec? = null,
    now: Long = SystemClock.now()) = Status(UUID.randomUUID().toString(), "You", text, background, now,
    now + STATUS_LIFETIME, seen = true, media = media, font = font, delivery = Delivery.Pending)

/** Our own updates leave one at a time. Only one that surely never left is tried again. */
internal suspend fun WebConnection.deliverStatuses() {
    var refused: String? = null
    while (true) {
        state.first { it == WebState.Online }
        val item = store.nextStatus().filterNotNull().first()
        if (state.value != WebState.Online) continue
        when (post(item)) {
            Submission.Submitted -> store.moveStatus(item.id, Delivery.Unconfirmed, Delivery.Sent)
            Submission.Unknown -> Unit // It stays "may have been posted".
            Submission.Rejected -> {
                store.moveStatus(item.id, Delivery.Unconfirmed, Delivery.Pending)
                if (state.value != WebState.Online) continue
                if (refused == item.id) store.moveStatus(item.id, Delivery.Pending, Delivery.Failed)
                else {
                    refused = item.id
                    delay(3_000)
                }
            }
        }
    }
}
