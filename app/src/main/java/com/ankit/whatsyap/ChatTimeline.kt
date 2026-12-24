@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import androidx.compose.animation.*
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun Long.localDate(zone: ZoneId) = Instant.ofEpochMilli(this).atZone(zone).toLocalDate()

// The store returns newest first. Anchor to an ID so later arrivals cannot move the line.
internal fun firstUnreadId(messages: List<Message>, unread: Int): String? {
    if (unread <= 0) return null
    return messages.asSequence().filter { !it.mine && !it.revoked && !it.system }.elementAtOrNull(unread - 1)?.id
}

internal fun Message.groupsWith(other: Message?, zone: ZoneId): Boolean =
    other != null && !system && !other.system && mine == other.mine && author == other.author &&
        time.localDate(zone) == other.time.localDate(zone)

@Composable
private fun dateLabel(day: LocalDate): String {
    val today = LocalDate.now()
    val locale = LocalConfiguration.current.locales[0]
    return when (day) {
        today -> stringResource(R.string.chat_today)
        today.minusDays(1) -> stringResource(R.string.chat_yesterday)
        else -> day.format(DateTimeFormatter.ofPattern("MMMM d, yyyy", locale))
    }
}

internal fun isFarFromNewestMessages(firstIndex: Int, firstOffset: Int, viewportHeight: Int): Boolean =
    firstIndex > 2 || (viewportHeight > 0 && firstOffset > viewportHeight / 2)

@Composable
internal fun ScrollToLatestFab(
    listState: LazyListState,
    hidden: Boolean,
    onClick: () -> Unit
) {
    val showScrollToBottom by remember(listState) {
        derivedStateOf {
            isFarFromNewestMessages(
                firstIndex = listState.firstVisibleItemIndex,
                firstOffset = listState.firstVisibleItemScrollOffset,
                viewportHeight = listState.layoutInfo.viewportSize.height
            )
        }
    }
    // M3 Expressive small FAB: tonal secondary container, springs in and out
    // with the theme's motion scheme, and its corners round off while pressed
    // like the send button.
    val scrollFabMotion = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible = showScrollToBottom && !hidden,
        enter = scaleIn(
            animationSpec = scrollFabMotion.fastSpatialSpec(),
            initialScale = 0.6f
        ) + fadeIn(scrollFabMotion.fastEffectsSpec()),
        exit = scaleOut(
            animationSpec = scrollFabMotion.fastEffectsSpec(),
            targetScale = 0.6f
        ) + fadeOut(scrollFabMotion.fastEffectsSpec())
    ) {
        val scrollFabInteraction = remember { MutableInteractionSource() }
        val scrollFabPressed by scrollFabInteraction.collectIsPressedAsState()
        val scrollFabCorner by animateDpAsState(
            targetValue = if (scrollFabPressed) 20.dp else 12.dp,
            animationSpec = scrollFabMotion.fastSpatialSpec(),
            label = "scroll_fab_corner"
        )
        SmallFloatingActionButton(
            onClick = onClick,
            interactionSource = scrollFabInteraction,
            shape = RoundedCornerShape(scrollFabCorner),
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
        ) {
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = stringResource(R.string.chat_scroll_to_latest_message)
            )
        }
    }
}

@Composable
internal fun DateHeaderPill(day: LocalDate) {
    // Material 3 Expressive date pill in the Material You tertiary colour, so it follows the
    // wallpaper or chosen theme and stands apart from the message bubbles around it.
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.tertiaryContainer)
                .padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Text(
                text = dateLabel(day),
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

/** A line about the group itself, such as someone joining. */
@Composable
internal fun SystemNotice(text: String) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
        Text(text, Modifier.clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer).padding(horizontal = 12.dp, vertical = 5.dp),
            color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.labelMedium,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun UnreadMessagesDividerPill(unreadCount: Int) {
    // Material 3 Expressive unread boundary: flanking hairline rules with a tonal primaryContainer
    // pill so new messages stand out from tertiary date headers and secondary system notices.
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            thickness = 1.dp,
            color = scheme.outlineVariant
        )
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(scheme.primaryContainer)
                .padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Text(
                text = pluralStringResource(R.plurals.chat_unread, unreadCount, unreadCount),
                color = scheme.onPrimaryContainer,
                style = MaterialTheme.typography.labelLargeEmphasized,
                maxLines = 1,
                softWrap = false
            )
        }
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            thickness = 1.dp,
            color = scheme.outlineVariant
        )
    }
}

/**
 * Scroll offset that lifts the unread line's row from the bottom of the screen up to just under
 * the header, before the row has been measured ([rowEstimatePx] stands in for its height). The
 * list is bottom-up, so a negative offset moves the row up. The list stops at the newest
 * message on its own, so a short run of unread messages simply opens at the bottom.
 */
internal fun unreadLineStartOffset(viewportEnd: Int, topPadding: Int, rowEstimatePx: Int): Int {
    if (viewportEnd <= 0) return 0
    return -(viewportEnd - topPadding - rowEstimatePx).coerceAtLeast(0)
}

/**
 * Opens the chat with the unread line near the top of the screen and the newest messages under
 * it, like WhatsApp. Before, the line was put at the very bottom, which hid the new messages
 * below the screen. When all unread messages fit, this is just the bottom of the chat.
 */
internal suspend fun LazyListState.scrollToUnreadLine(index: Int, rowEstimatePx: Int) {
    val before = layoutInfo
    scrollToItem(
        index,
        unreadLineStartOffset(before.viewportEndOffset, before.afterContentPadding, rowEstimatePx)
    )
    // The row is measured now: line its top up with the top of the message area exactly.
    val info = layoutInfo
    val row = info.visibleItemsInfo.firstOrNull { it.index >= index && it.size > 0 } ?: return
    val visibleTop = info.viewportEndOffset - info.afterContentPadding
    val gap = visibleTop - (row.offset + row.size)
    if (gap != 0) scrollBy(-gap.toFloat())
}
