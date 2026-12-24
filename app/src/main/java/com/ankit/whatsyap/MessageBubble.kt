package com.ankit.whatsyap

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Forward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlin.math.ceil
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Bubble(
    accountId: String,
    message: Message, group: Boolean, first: Boolean, last: Boolean,
    contacts: ContactBook = ContactBook.Empty,
    highlighted: Boolean = false,
    onRetry: (() -> Unit)?, onReply: (() -> Unit)?, onQuote: (String) -> Unit,
    onSelect: (() -> Unit)? = null,
    onReact: ((String) -> Unit)? = null,
    checked: Boolean? = null, toggle: () -> Unit = {},
    attachment: @Composable (() -> Unit) -> Unit = {},
) {
    val theme = LocalWaColors.current
    val words = LocalResources.current
    val scheme = MaterialTheme.colorScheme
    val sender = group && !message.mine
    val senderKey = remember(message.author, contacts) { contacts.canonicalKey(message.author) }
    val senderLabel = remember(message.author, contacts) { contacts.displaySender(message.author) }
    val tint = remember(group, senderKey, message.mine, scheme) {
        when {
            sender -> groupSenderBubbleTint(senderKey, scheme.primary, theme.isDark)
            group -> scheme.groupBubbleTint()
            else -> null
        }
    }
    val colors = remember(tint, theme) { tint?.let { theme.insideVividBubble(it) } ?: theme }
    val fill = if (message.mine) colors.outgoingBubble else colors.incomingBubble
    val rowTint by animateColorAsState(
        if (checked == true || highlighted) scheme.primary.copy(alpha = .22f) else Color.Transparent,
        tween(240), label = "row_highlight",
    )
    val rowInteraction = remember { MutableInteractionSource() }
    val rowHoldModifier = if (checked == null && onSelect != null) {
        Modifier.combinedClickable(
            interactionSource = rowInteraction,
            indication = null,
            onClick = {},
            onLongClick = onSelect,
        )
    } else Modifier
    // A deleted message has nothing left to quote or copy; disable swipe while selecting.
    SwipeToReplyBox(if (message.revoked || checked != null) null else onReply) {
        Box(Modifier.fillMaxWidth().background(rowTint).then(rowHoldModifier)) {
            Row(
                Modifier.fillMaxWidth()
                    .then(if (checked == null) Modifier else Modifier.clearAndSetSemantics {})
                    .padding(
                        top = if (first) 10.dp else 2.dp,
                        bottom = 2.dp,
                        start = if (message.mine) 52.dp else 8.dp,
                        end = when { message.mine -> 8.dp; sender -> 36.dp; else -> 48.dp },
                    ),
                horizontalArrangement = if (message.mine) Arrangement.End else Arrangement.Start,
                verticalAlignment = Alignment.Bottom,
            ) {
                if (sender) {
                    if (last) SenderAvatar(accountId, message.chatId, senderKey, tint!!.scheme,
                        senderLabel.takeIf { checked == null }, onSelect)
                    else Spacer(Modifier.width(28.dp))
                    Spacer(Modifier.width(6.dp))
                }
                Column(
                    Modifier.widthIn(max = 340.dp),
                    horizontalAlignment = if (message.mine) Alignment.End else Alignment.Start,
                ) {
                    if (sender && first) Text(senderLabel, Modifier.padding(start = 8.dp, bottom = 3.dp),
                        color = tint!!.label, fontWeight = FontWeight.SemiBold, fontSize = WhatsYapTextSize.BodySmall)
                    val shape = expressiveBubbleCorners(message.mine, first, last).toShape()
                    Box {
                        Column(Modifier.clip(shape).background(fill)
                            .padding(horizontal = 12.dp, vertical = 6.dp)) {
                            if (message.forwarded > 0 && !message.revoked) Row(
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(Icons.AutoMirrored.Rounded.Forward, null, Modifier.size(14.dp), tint = colors.textSecondary)
                                Text(stringResource(if (message.forwarded > 4) R.string.message_forwarded_many
                                    else R.string.message_forwarded), style = MaterialTheme.typography.labelSmall,
                                    fontStyle = FontStyle.Italic, color = colors.textSecondary)
                            }
                            message.quote?.let {
                                val id = message.quoteId
                                val quoteModifier = if (checked == null && id != null) {
                                    Modifier.combinedClickable(
                                        onClick = { onQuote(id) },
                                        onLongClick = onSelect,
                                    )
                                } else Modifier
                                Box(quoteModifier) {
                                    val who = it.substringBefore(" · ")
                                    Quote(if (who == "You") stringResource(R.string.nav_you) else contacts.displaySender(who),
                                        words.quoteWords(it).plainStyle(contacts), colors)
                                }
                                Spacer(Modifier.height(5.dp))
                            }
                            attachment { if (checked != null) toggle() else onSelect?.invoke() }
                            MessageText(message, contacts, colors, links = checked == null)
                            val place = remember(message.note) { noteLocation(message.note) }
                            if (place != null && checked == null) {
                                val context = LocalContext.current
                                TextButton({ openLink(context, place) }) {
                                    Text(stringResource(R.string.message_open_map), color = colors.brightGreen)
                                }
                            }
                            if (message.delivery == Delivery.Failed) {
                                if (onRetry == null) Text(stringResource(R.string.message_status_failed), color = colors.textPrimary)
                                else TextButton(onClick = onRetry) { Text(stringResource(R.string.link_retry), color = colors.textPrimary) }
                            } else if (message.delivery == Delivery.Unconfirmed) {
                                Text(stringResource(R.string.link_uncertain), style = MaterialTheme.typography.labelSmall,
                                    color = colors.textPrimary)
                            }
                        }
                        if (checked == true) {
                            val badgeAlign = if (message.mine) Alignment.TopStart else Alignment.TopEnd
                            val badgeOffsetX = if (message.mine) (-6).dp else 6.dp
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = scheme.primary,
                                modifier = Modifier.align(badgeAlign)
                                    .offset(x = badgeOffsetX, y = (-6).dp)
                                    .size(20.dp)
                                    .background(scheme.surface, CircleShape),
                            )
                        }
                    }
                    if (!message.revoked && message.reactions.isNotEmpty()) {
                        MessageReactionsRow(
                            reactionsRaw = message.reactions,
                            mineAligned = message.mine,
                            interactive = checked == null && onReact != null,
                            onTapReaction = { emoji -> onReact?.invoke(emoji) },
                        )
                    }
                }
            }
            if (checked != null) {
                Box(
                    Modifier.matchParentSize()
                        .semantics { contentDescription = words.messageWords(message, contacts) }
                        .toggleable(
                            value = checked,
                            interactionSource = rowInteraction,
                            indication = null,
                            role = Role.Checkbox,
                            onValueChange = { toggle() },
                        ),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SenderAvatar(
    accountId: String, chatId: String, name: String, scheme: ColorScheme,
    photoLabel: String?, longPress: (() -> Unit)?,
) {
    val shape = remember(name) {
        when (Math.floorMod(name.hashCode(), 4)) {
            0 -> MaterialShapes.Cookie9Sided
            1 -> MaterialShapes.Sunny
            2 -> MaterialShapes.Clover4Leaf
            else -> MaterialShapes.SoftBurst
        }
    }.toShape()
    PeerAvatar(name, AvatarPlaceholderGlyph.PERSON, 28.dp, Modifier.clip(shape), scheme, accountId, chatId, photoLabel, longPress)
}

@Composable
internal fun Quote(author: String, body: String, colors: WaColors, composer: Boolean = false) {
    Row((if (composer) Modifier.fillMaxWidth() else Modifier.widthIn(min = 148.dp)).height(IntrinsicSize.Min).clip(RoundedCornerShape(WhatsYapRadius.Medium)).background(colors.quotedBg)) {
        Spacer(Modifier.width(if (composer) 3.5.dp else 3.dp).fillMaxHeight().background(colors.brightGreen))
        Column(Modifier.padding(start = 9.dp, end = if (composer) 28.dp else 9.dp, top = 6.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(author, color = colors.brightGreen, style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(body, color = colors.textSecondary, style = MaterialTheme.typography.bodySmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

private const val LONG_MESSAGE = 3_000

// Same text width, last-line gap and timestamp baseline as WhatsYap's InlineTimestampMessage.
@Composable
private fun MessageText(message: Message, contacts: ContactBook, colors: WaColors, links: Boolean) {
    val style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.5.sp, lineHeight = 20.5.sp)
    val probe = rememberTextMeasurer()
    val secondary = if (message.mine && colors.isDark) Color.White.copy(alpha = .66f) else colors.textSecondary
    val context = LocalContext.current
    val words = LocalResources.current
    val raw = if (message.media != null && !message.revoked) message.media.caption
        else words.messageWords(message, contacts, full = true)
    var expanded by androidx.compose.runtime.saveable.rememberSaveable(message.id) { mutableStateOf(false) }
    val cut = !expanded && raw.length > LONG_MESSAGE
    val note = message.revoked || (message.note.isNotEmpty() && message.media == null)
    val body = remember(raw, cut, contacts, colors, links, note) {
        val text = if (cut) raw.take(LONG_MESSAGE).trimEnd() + "…" else raw
        if (note) AnnotatedString(text) else richText(text, contacts, RichColors(colors.brightGreen, colors.textSecondary,
            colors.textPrimary.copy(alpha = .10f)), if (links) { url -> openLink(context, url) } else null)
    }
    val shown = when {
        message.revoked || message.noteCode == NOTE_WAITING -> style.copy(fontStyle = FontStyle.Italic)
        remember(raw, note) { !note && message.media == null && isEmojiOnly(raw) } -> style.copy(fontSize = 38.sp, lineHeight = 46.sp)
        else -> style
    }
    Layout(content = {
        Text(body, color = if (message.revoked) secondary else colors.textPrimary, style = shown)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            if (message.isPinnedNow()) {
                Icon(painterResource(R.drawable.ic_pin), null, Modifier.size(11.dp), tint = secondary)
            }
            if (message.starred && !message.revoked) {
                Icon(Icons.Rounded.Star, null, Modifier.size(12.dp), tint = secondary)
            }
            if (message.editedAt > 0) Text(stringResource(R.string.message_edited), color = secondary,
                fontSize = WhatsYapTextSize.Caption, lineHeight = 13.sp)
            Text(clock(message.time), color = secondary, fontSize = WhatsYapTextSize.Caption, lineHeight = 13.sp)
            if (message.mine && message.delivery != Delivery.Failed) {
                ReceiptGlyph(receiptLevelOf(message.delivery.name), colors.textPrimary, stringResource(message.delivery.label))
            }
        }
    }) { parts, bounds ->
        val max = bounds.maxWidth
        val layout = probe.measure(body, shown, constraints = Constraints(maxWidth = max))
        val longest = (0 until layout.lineCount).maxOfOrNull { layout.getLineRight(it) - layout.getLineLeft(it) } ?: 0f
        val width = if (layout.lineCount > 1) (ceil(longest).toInt() + 1).coerceIn(0, max) else max
        val text = parts[0].measure(Constraints(maxWidth = width))
        val meta = parts[1].measure(Constraints(maxWidth = max))
        val lastRight = if (layout.lineCount > 0) layout.getLineRight(layout.lineCount - 1).roundToInt() else text.width
        val combined = lastRight + 8.dp.roundToPx() + meta.width
        val fits = combined <= max
        val total = maxOf(text.width, if (fits) combined else meta.width).coerceIn(bounds.minWidth, max)
        val top = 1.dp.roundToPx()
        val y = if (fits) (top + text.height - meta.height + 1.5.dp.roundToPx()).coerceAtLeast(0)
            else top + text.height + 2.dp.roundToPx()
        layout(total, maxOf(top + text.height, y + meta.height)) {
            text.placeRelative(0, top)
            meta.placeRelative(total - meta.width, y)
        }
    }
    if (cut) TextButton({ expanded = true }) { Text(stringResource(R.string.message_read_more), color = colors.brightGreen) }
}
