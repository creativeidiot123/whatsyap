package com.ankit.whatsyap

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The icon that says what the last message holds. Null for plain text and lines about the group. */
internal fun previewIcon(note: String?): ImageVector? = when (note?.substringBefore('\n')) {
    "photo" -> Icons.Outlined.Image
    "video" -> Icons.Outlined.Videocam
    "voice" -> Icons.Outlined.Mic
    "audio" -> Icons.Outlined.Headphones
    "document" -> Icons.Outlined.Description
    "sticker" -> Icons.Outlined.EmojiEmotions
    "location", "live_location" -> Icons.Outlined.Place
    "contact" -> Icons.Outlined.Person
    POLL_MANY, POLL_ONE -> Icons.Outlined.Poll
    "event" -> Icons.Outlined.Event
    "invite" -> Icons.Outlined.GroupAdd
    "call" -> Icons.Outlined.Call
    "view_once" -> Icons.Outlined.Timer
    else -> null
}

/** The second line of a chat row: who is typing, a draft, or the last message with its ticks and icon. */
@Composable
internal fun RowPreview(row: InboxRow, style: TextStyle, iconSize: Dp, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val summary = row.summary
    val chat = summary.chat
    typingWords(rememberTyping(row.key), row.contacts)?.let {
        Text(it, modifier, scheme.primary, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
        return
    }
    if (chat.draft.isNotBlank()) {
        val prefix = stringResource(R.string.home_draft)
        Text(buildAnnotatedString {
            withStyle(SpanStyle(color = scheme.primary, fontWeight = FontWeight.Medium)) { append(prefix) }
            append(chat.draft)
        }, modifier, scheme.onSurfaceVariant, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
        return
    }
    val delivery = summary.latestDelivery
    val outgoing = delivery != null && delivery != Delivery.Incoming
    val words = LocalResources.current
    val icon = previewIcon(summary.lastNote)
    val preview = remember(summary, row.contacts, words) {
        (if (icon == null) words.summaryWords(summary, row.contacts) else words.iconWords(summary)).plainStyle(row.contacts)
    }
    Row(modifier, Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        if (outgoing) when (delivery) {
            Delivery.Failed -> Icon(Icons.Rounded.ErrorOutline, stringResource(R.string.link_retry), Modifier.size(iconSize), scheme.error)
            Delivery.Unconfirmed -> Icon(Icons.AutoMirrored.Rounded.HelpOutline, stringResource(R.string.link_uncertain), Modifier.size(iconSize))
            else -> ReceiptGlyph(receiptLevelOf(delivery.name), scheme.onSurfaceVariant, stringResource(delivery.label))
        }
        if (icon != null) {
            // Said out loud only when the words beside it don't name the kind.
            val kind = words.kindName(summary.lastNote.orEmpty().substringBefore('\n'))
            Icon(icon, kind.takeIf { it != preview }, Modifier.size(iconSize), scheme.onSurfaceVariant)
        }
        val author = row.displayLastAuthor.takeIf { chat.groupChat && !outgoing }
        Text(buildAnnotatedString {
            if (author != null) withStyle(SpanStyle(color = scheme.onSurface)) { append("$author: ") }
            append(preview)
        }, Modifier.weight(1f), if (chat.unread > 0) scheme.onSurface else scheme.onSurfaceVariant,
            style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
