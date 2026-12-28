package com.ankit.whatsyap

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Groups know people by a hidden address, but the first sync can bring a name under a phone number only.
 * The engine learns later who is who and doesn't say so. This asks it again about names that are still
 * without an address, so they show in groups. It uses only what this account already knows, never the server.
 */
internal suspend fun WebConnection.matchNames(settle: Long = 5_000, pause: Long = 60_000) {
    state.map { it == WebState.Online }.distinctUntilChanged().collectLatest { online ->
        if (!online) return@collectLatest
        // Room reports every write to a contact, even when this list stays the same. A match takes its name
        // off the list and an unknown one writes nothing, so this never keeps itself going.
        var rest = pause
        store.namesWithoutAddress().collect { waiting ->
            if (waiting.isEmpty()) return@collect
            delay(settle)
            var matched = 0
            optionalWork("name matching") { matched = matchNamesOnce() }
            // Some people never get an address. The longer nothing is found, the less often they are looked up.
            if (matched > 0) rest = pause
            delay(rest)
            rest = minOf(rest * 2, pause * 4)
        }
    }
}

private suspend fun WebConnection.matchNamesOnce(): Int = withContext(Dispatchers.IO) {
    val names = store.namesWithoutAddress().first()
    var matched = 0
    // In small steps, so messages can be stored in between.
    for (some in names.chunked(100)) {
        val pairs = some.mapNotNull { number -> alias(number)?.let { number to it } }
        if (pairs.isNotEmpty()) matched += store.connectNames(pairs, SystemClock.now())
    }
    if (matched > 0) android.util.Log.i("WhatsYap", "Matched $matched of ${names.size} names")
    matched
}
