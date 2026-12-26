package com.ankit.whatsyap

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Albums of a page, each under the id of its newest file. The page is newest first, an album oldest first. */
internal fun albumsOf(page: List<Message>): Map<String, List<Message>> {
    val out = HashMap<String, List<Message>>()
    var index = 0
    while (index < page.size) {
        val first = page[index]
        val album = first.albumId()
        var end = index + 1
        if (album != null) while (end < page.size && page[end].albumId() == album && page[end].author == first.author) end++
        if (end - index > 1) out[first.id] = page.subList(index, end).asReversed()
        index = end
    }
    return out
}

private fun Message.albumId() = media?.takeIf { !revoked && it.kind.visual }?.extra?.album?.takeIf { it.isNotEmpty() }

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
        quote = first().quote, quoteId = first().quoteId, starred = any { it.starred }, forwarded = maxOf { it.forwarded })
}

private const val SHOWN = 4

@Composable
internal fun AlbumTile(items: List<Message>, tile: @Composable (Message, Modifier?) -> Unit) {
    val shown = items.take(SHOWN)
    val rows = if (shown.size == 3) listOf(shown.take(1), shown.drop(1)) else shown.chunked(2)
    Column(Modifier.width(260.dp).clip(RoundedCornerShape(16.dp)), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        for (row in rows) Row(Modifier.fillMaxWidth().height(if (rows.size == 1) 180.dp else 128.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            for (item in row) Box(Modifier.weight(1f).fillMaxHeight()) {
                tile(item, Modifier.fillMaxSize())
                val hidden = items.size - SHOWN
                // The tile below still gets the tap, and the viewer pages on from there.
                if (hidden > 0 && item === shown.last()) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .5f)), Alignment.Center) {
                    Text("+$hidden", color = Color.White, style = MaterialTheme.typography.headlineMedium)
                }
            }
        }
    }
}
