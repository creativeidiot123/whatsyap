package com.ankit.whatsyap

import androidx.compose.animation.animateColorAsState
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
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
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
    newChatsUntil: Long = 0,
    onRetry: (() -> Unit)?, onReply: (() -> Unit)?, onQuote: (String) -> Unit,
    onSelect: (() -> Unit)? = null,
    onReactions: (() -> Unit)? = null,
    onSender: ((String) -> Unit)? = null,
    card: CardActions = CardActions(),
    checked: Boolean? = null, toggle: () -> Unit = {}, admin: Boolean = false,
    attachment: @Composable (() -> Unit) -> Unit = {},
) {
    val theme = LocalWaColors.current
    val words = LocalResources.current
    val scheme = MaterialTheme.colorScheme
    val sender = group && !message.mine
    val senderKey = remember(message.author, contacts) { contacts.canonicalKey(message.author) }
    val senderLabel = remember(message.author, contacts) { contacts.displaySender(message.author) }
    val senderPhone = remember(message.author, contacts, sender) { if (sender) contacts.unsavedPhone(message.author) else null }
    val tint = remember(group, senderKey, message.mine, scheme) {
        when {
            sender -> groupSenderBubbleTint(senderKey, scheme.primary, theme.isDark)
            group -> scheme.groupBubbleTint()
            else -> null
        }
    }
    val profile = onSender?.takeIf { checked == null && isPersonJid(senderKey) }?.let { show -> { show(senderKey) } }
    // A picture, GIF or sticker sits the same small distance from the top and both sides. Words around it keep the usual one.
    val shownKind = message.media?.kind?.takeIf { (it.visual || it == MediaKind.Sticker) && !message.revoked }
    val picture = shownKind != null
    val sticker = shownKind == MediaKind.Sticker
    val pictureWidth = shownKind?.tileWidth ?: Dp.Unspecified
    val inset = if (picture) Modifier.widthIn(max = pictureWidth).padding(horizontal = 8.dp) else Modifier
    val colors = remember(tint, theme) { tint?.let { theme.insideVividBubble(it) } ?: theme }
    val fill = if (message.mine) colors.outgoingBubble else colors.incomingBubble
    // A sticker has no bubble. The words around it lie on the wallpaper, so each gets a small plate to stay readable.
    val plate = if (sticker) Modifier.clip(RoundedCornerShape(WhatsYapRadius.Medium)).background(fill) else Modifier
    val rowTint by animateColorAsState(
        if (highlighted) scheme.primary.copy(alpha = .22f) else Color.Transparent,
        MaterialTheme.motionScheme.defaultEffectsSpec(), label = "row_highlight",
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
                        senderLabel, onSelect, profile)
                    else Spacer(Modifier.width(28.dp))
                    Spacer(Modifier.width(6.dp))
                }
                Column(
                    Modifier.bubbleWidth(),
                    horizontalAlignment = if (message.mine) Alignment.End else Alignment.Start,
                ) {
                    val shape = expressiveBubbleCorners(message.mine, first, last).toShape()
                    NamedBubble(level = senderPhone != null, stretch = !picture, name = {
                        if (sender && first) SenderName(senderLabel, senderPhone, tint!!.label, admin, profile, onSelect)
                    }) {
                        BubbleColumn((if (sticker) Modifier else Modifier.clip(shape).background(fill))
                            .then(if (checked == true) Modifier.border(2.dp, scheme.primary, shape) else Modifier)
                            .then(if (sticker) Modifier.padding(4.dp)
                                else if (picture) Modifier.padding(start = 4.dp, top = 4.dp, end = 4.dp, bottom = 8.dp)
                                else Modifier.padding(horizontal = 12.dp, vertical = 8.dp)), end = sticker && message.mine) {
                            if (message.forwarded > 0 && !message.revoked) Row(Modifier.padding(bottom = if (sticker) 4.dp else 0.dp).then(plate).then(inset)
                                .padding(vertical = if (picture) 4.dp else 0.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(Icons.AutoMirrored.Rounded.Forward, null, Modifier.size(14.dp), tint = colors.textSecondary)
                                Text(stringResource(if (message.forwarded >= MANY_FORWARDS) R.string.message_forwarded_many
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
                                Box(plate.then(if (picture) Modifier.widthIn(max = pictureWidth) else Modifier).then(quoteModifier)) {
                                    val who = it.substringBefore(" · ")
                                    Quote(if (who == "You") stringResource(R.string.nav_you) else contacts.displaySender(who),
                                        words.quoteWords(it).plainStyle(contacts), colors)
                                }
                                Spacer(Modifier.height(5.dp))
                            }
                            CompositionLocalProvider(LocalWaColors provides colors) { attachment { if (checked != null) toggle() else onSelect?.invoke() } }
                            MessageCard(message, contacts, colors, enabled = checked == null, card)
                            if (sticker) Box(Modifier.padding(top = 4.dp), Alignment.BottomEnd) {
                                Column(plate.padding(horizontal = 8.dp, vertical = 2.dp), horizontalAlignment = Alignment.End) {
                                    SendProblem(message, colors, newChatsUntil, onRetry)
                                    MessageMeta(message, colors)
                                }
                            } else MessageText(message, contacts, colors, links = checked == null,
                                if (picture) inset.padding(top = 4.dp) else Modifier) { SendProblem(message, colors, newChatsUntil, onRetry) }
                        }
                    }
                    if (!message.revoked && message.reactions.isNotEmpty()) {
                        MessageReactionsRow(
                            reactionsRaw = message.reactions,
                            mineAligned = message.mine,
                            interactive = checked == null && onReactions != null,
                            onOpen = { onReactions?.invoke() },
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

@Composable
private fun SendProblem(message: Message, colors: WaColors, newChatsUntil: Long, onRetry: (() -> Unit)?) {
    if (message.delivery == Delivery.Failed) {
        refusalWords(message.refusal, newChatsUntil)?.let {
            Text(it, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, color = colors.textPrimary)
        }
        if (onRetry == null) Text(stringResource(R.string.message_status_failed), color = colors.textPrimary)
        else TextButton(onClick = onRetry, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.link_retry), color = colors.textPrimary) }
    } else if (message.delivery == Delivery.Unconfirmed) {
        Text(stringResource(R.string.link_uncertain), style = MaterialTheme.typography.labelSmall,
            color = colors.textPrimary)
    }
}

/**
 * A bubble with the sender's name above it. When [level], the name line is at least as wide as the bubble, so a number
 * stands over its corner. A short bubble grows for that if it may [stretch] and the line fits. A picture keeps its size.
 */
@Composable
private fun NamedBubble(level: Boolean, stretch: Boolean, name: @Composable () -> Unit, bubble: @Composable () -> Unit) =
    Layout(listOf(name, bubble)) { (names, bubbles), bounds ->
        val loose = bounds.copy(minWidth = 0, minHeight = 0)
        val wanted = if (level && stretch) names.maxOfOrNull { it.maxIntrinsicWidth(Constraints.Infinity) } ?: 0 else 0
        val below = bubbles.map { it.measure(loose.copy(minWidth = if (wanted <= bounds.maxWidth) wanted else 0)) }
        val end = below.maxOfOrNull { it.width } ?: 0
        val above = names.map { it.measure(if (level) loose.copy(minWidth = end) else loose) }
        val parts = above + below
        layout(parts.maxOfOrNull { it.width } ?: 0, parts.sumOf { it.height }) {
            var y = 0
            for (part in parts) { part.placeRelative(0, y); y += part.height }
        }
    }

@Composable
private fun SenderName(name: String, phone: String?, color: Color, admin: Boolean, open: (() -> Unit)?, longPress: (() -> Unit)?) {
    // The number goes to a line of its own when both don't fit, so neither is cut off.
    FlowRow((if (open == null) Modifier else Modifier.clip(if (phone == null) CircleShape else MaterialTheme.shapes.small)
        .combinedClickable(role = Role.Button, onClickLabel = stringResource(R.string.wa_profile), onLongClick = longPress, onClick = open))
        .padding(start = 12.dp, end = if (phone == null) 0.dp else 12.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.padding(end = if (phone == null) 0.dp else 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f, fill = false), color, style = MaterialTheme.typography.labelLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (admin) Text(stringResource(R.string.peer_admin), Modifier.background(color, CircleShape).padding(horizontal = 8.dp),
                color.contrastingContentColor(), style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
        if (phone != null) Text(phone, color = color, maxLines = 1,
            style = MaterialTheme.typography.labelMedium.copy(textDirection = TextDirection.Ltr))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SenderAvatar(
    accountId: String, chatId: String, name: String, scheme: ColorScheme,
    label: String, longPress: (() -> Unit)?, open: (() -> Unit)?,
) {
    val shape = remember(name) {
        when (Math.floorMod(name.hashCode(), 4)) {
            0 -> MaterialShapes.Cookie9Sided
            1 -> MaterialShapes.Sunny
            2 -> MaterialShapes.Clover4Leaf
            else -> MaterialShapes.SoftBurst
        }
    }.toShape()
    // Next to a message it only ever opens the profile. Without one a tap does nothing, rather than showing the photo.
    PeerAvatar(name, AvatarPlaceholderGlyph.PERSON, 28.dp, Modifier.clip(shape), scheme, accountId, chatId,
        label.takeIf { open != null }, longPress, open)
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

/** A column whose last child, the text with the time, is as wide as the widest thing above it. With [end] the rest lines up on that side. */
@Composable
private fun BubbleColumn(modifier: Modifier, end: Boolean, content: @Composable () -> Unit) = Layout(content, modifier) { parts, bounds ->
    val loose = bounds.copy(minWidth = 0, minHeight = 0)
    val above = parts.dropLast(1).map { it.measure(loose) }
    val width = maxOf(bounds.minWidth, above.maxOfOrNull { it.width } ?: 0)
    val placed = above + parts.takeLast(1).map { it.measure(loose.copy(minWidth = width)) }
    val total = placed.maxOfOrNull { it.width } ?: width
    layout(total, placed.sumOf { it.height }) {
        var y = 0
        for (part in placed) { part.placeRelative(if (end) total - part.width else 0, y); y += part.height }
    }
}

private fun WaColors.metaInk(message: Message) = if (message.mine && isDark) Color.White.copy(alpha = .66f) else textSecondary

/** The time of a message with its pin, star and ticks. */
@Composable
private fun MessageMeta(message: Message, colors: WaColors) {
    val secondary = colors.metaInk(message)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        if (message.isPinnedNow()) {
            Icon(painterResource(R.drawable.ic_pin), null, Modifier.size(11.dp), tint = secondary)
        }
        if (message.starred && !message.revoked) {
            Icon(Icons.Rounded.Star, null, Modifier.size(12.dp), tint = secondary)
        }
        if (message.editedAt > 0) Text(stringResource(R.string.message_edited), color = secondary,
            style = MaterialTheme.typography.labelMedium)
        Text(clock(message.time), color = secondary, style = MaterialTheme.typography.labelMedium)
        if (message.mine && message.delivery != Delivery.Failed) {
            ReceiptGlyph(receiptLevelOf(message.delivery.name), colors.textPrimary, stringResource(message.delivery.label))
        }
    }
}

// The time stays in the bottom end corner. It shares the last line when it fits, or the line of what is [below] the text.
@Composable
private fun MessageText(
    message: Message, contacts: ContactBook, colors: WaColors, links: Boolean, modifier: Modifier, below: @Composable () -> Unit,
) {
    val style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp)
    val probe = rememberTextMeasurer()
    val secondary = colors.metaInk(message)
    val context = LocalContext.current
    val words = LocalResources.current
    val raw = if (message.hasCard()) "" else if (message.media != null && !message.revoked) message.media.caption
        else words.messageWords(message, contacts, full = true)
    var expanded by androidx.compose.runtime.saveable.rememberSaveable(message.id) { mutableStateOf(false) }
    val cut = !expanded && raw.length > LONG_MESSAGE
    val note = message.revoked || (message.note.isNotEmpty() && message.media == null)
    val scheme = MaterialTheme.colorScheme
    // The app's own accent, unless it would melt into this bubble.
    val (chip, chipInk) = remember(scheme, colors, message.mine) {
        val fill = if (message.mine) colors.outgoingBubble else colors.incomingBubble
        if (contrastRatio(scheme.primary, fill) >= 3) scheme.primary to scheme.onPrimary
        else colors.brightGreen to colors.brightGreen.contrastingContentColor()
    }
    var laidOut by remember { mutableStateOf<TextLayoutResult?>(null) }
    val body = remember(raw, cut, contacts, colors, links, note, chipInk) {
        val text = if (cut) raw.take(LONG_MESSAGE).trimEnd() + "…" else raw
        if (note) AnnotatedString(text) else richText(text, contacts, RichColors(colors.brightGreen, colors.textSecondary,
            colors.textPrimary.copy(alpha = .10f), chipInk, everyone = message.chatId.endsWith("@g.us")), if (links) { url -> openLink(context, url) } else null)
    }
    val shown = when {
        message.revoked || message.noteCode == NOTE_WAITING -> style.copy(fontStyle = FontStyle.Italic)
        remember(raw, note) { !note && message.media == null && isEmojiOnly(raw) } -> style.copy(fontSize = 38.sp, lineHeight = 46.sp)
        else -> style
    }
    Layout(content = {
        Text(body, Modifier.mentionChips(body, chip) { laidOut }, color = if (message.revoked) secondary else colors.textPrimary,
            onTextLayout = { laidOut = it }, style = shown)
        MessageMeta(message, colors)
        Column {
            if (cut) TextButton({ expanded = true }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.message_read_more), color = colors.brightGreen) }
            below()
        }
    }, modifier) { parts, bounds ->
        val max = bounds.maxWidth
        val layout = probe.measure(body, shown, constraints = Constraints(maxWidth = max))
        val longest = (0 until layout.lineCount).maxOfOrNull { layout.getLineRight(it) - layout.getLineLeft(it) } ?: 0f
        val width = if (layout.lineCount > 1) (ceil(longest).toInt() + 1).coerceIn(0, max) else max
        val text = parts[0].measure(Constraints(maxWidth = width))
        val meta = parts[1].measure(Constraints(maxWidth = max))
        val foot = parts[2].measure(Constraints(maxWidth = max))
        val lastEnd = when {
            foot.height > 0 -> foot.width
            layout.lineCount == 0 -> text.width
            // The time goes where the line ends, which is on the left in a mirrored bubble.
            layoutDirection == LayoutDirection.Rtl -> layout.size.width - layout.getLineLeft(layout.lineCount - 1).roundToInt()
            else -> layout.getLineRight(layout.lineCount - 1).roundToInt()
        }
        val combined = lastEnd + 8.dp.roundToPx() + meta.width
        val fits = combined <= max
        val total = maxOf(text.width, foot.width, if (fits) combined else meta.width).coerceIn(bounds.minWidth, max)
        val top = 1.dp.roundToPx()
        val bottom = top + text.height + foot.height
        val y = when {
            !fits -> bottom + 2.dp.roundToPx()
            foot.height > 0 -> bottom - meta.height
            else -> (bottom - meta.height + 1.5.dp.roundToPx()).coerceAtLeast(0)
        }
        layout(total, maxOf(bottom, y + meta.height)) {
            text.placeRelative(0, top)
            foot.placeRelative(0, top + text.height)
            meta.placeRelative(total - meta.width, y)
        }
    }
}
