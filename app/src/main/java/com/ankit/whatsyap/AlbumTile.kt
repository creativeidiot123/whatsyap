package com.ankit.whatsyap

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import kotlin.math.abs

/** From this many files on, a group shows only the first ones in the chat and opens as a panel with all of them. */
internal const val PILE = 5

/** Longer than this between two pictures and they were not sent together. */
private const val PILE_GAP = 10 * 60_000L

/**
 * Albums of a page, each under the id of its newest file. The page is newest first, an album oldest first.
 * Not every app marks what it sends together, so [PILE] or more plain pictures in a row are one as well.
 */
internal fun albumsOf(page: List<Message>, zone: ZoneId = ZoneId.systemDefault()): Map<String, List<Message>> {
    val out = HashMap<String, List<Message>>()
    var index = 0
    while (index < page.size) {
        val first = page[index]
        val album = first.albumId()
        var end = index + 1
        if (album != null) while (end < page.size && page[end].albumId() == album && page[end].author == first.author) end++
        else if (first.plainPicture()) while (end < page.size && page[end].plainPicture() && page[end].author == first.author &&
            abs(page[end - 1].time - page[end].time) <= PILE_GAP && page[end].time.localDate(zone) == first.time.localDate(zone)) end++
        if (end - index >= if (album != null) 2 else PILE) out[first.id] = page.subList(index, end).asReversed()
        index = end
    }
    return out
}

private fun Message.albumId() = media?.takeIf { !revoked && it.kind.visual }?.extra?.album?.takeIf { it.isNotEmpty() }

/** Words, a quote or a GIF that plays need a bubble of their own. */
private fun Message.plainPicture() = !revoked && quote == null &&
    media?.run { kind.visual && !extra.gif && extra.album.isEmpty() && caption.isBlank() } == true

/** One bubble for the whole album. Problems and words of any file show up on it. */
internal fun List<Message>.asOne(): Message {
    val newest = last()
    val order = listOf(Delivery.Failed, Delivery.Unconfirmed, Delivery.Pending, Delivery.Sent, Delivery.Delivered, Delivery.Read)
    val delivery = if (newest.mine) order.first { state -> any { it.delivery == state } } else newest.delivery
    val captions = mapNotNull { it.media?.caption?.takeIf(String::isNotBlank) }.joinToString("\n")
    val reactions = fold("") { raw, item ->
        parseMessageReactions(item.reactions).entries.fold(raw) { all, (who, emoji) -> applyMessageReaction(all, who, emoji) }
    }
    return newest.copy(delivery = delivery, reactions = reactions, media = newest.media?.copy(caption = captions),
        quote = first().quote, quoteId = first().quoteId, starred = any { it.starred }, forwarded = maxOf { it.forwarded },
        refusal = firstOrNull { it.delivery == delivery && it.refusal != 0 }?.refusal ?: 0)
}

/** An album small enough to show every file. Each one opens by itself. */
@Composable
internal fun AlbumTile(items: List<Message>, tile: @Composable (Message, Modifier?) -> Unit) {
    val rows = if (items.size == 3) listOf(items.take(1), items.drop(1)) else items.chunked(2)
    Column(Modifier.width(260.dp).clip(RoundedCornerShape(16.dp)), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        for (row in rows) Row(Modifier.fillMaxWidth().height(if (rows.size == 1) 180.dp else 128.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            for (item in row) Box(Modifier.weight(1f).fillMaxHeight()) { tile(item, Modifier.fillMaxSize()) }
        }
    }
}
