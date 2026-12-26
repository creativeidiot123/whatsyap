@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import androidx.compose.animation.*
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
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

/** Nearer than this a new message is followed. Further up the button shows instead. */
internal fun isFarFromNewestMessages(firstIndex: Int, firstOffset: Int, viewportHeight: Int, rowHeight: Int): Boolean =
    viewportHeight > 0 && firstIndex * rowHeight + firstOffset > viewportHeight / 2

@Composable
internal fun ScrollToLatestFab(
    latest: LatestMessage,
    hidden: Boolean,
) {
    val showScrollToBottom by remember(latest) { derivedStateOf { latest.offersJump } }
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
            animationSpec = scrollFabMotion.fastSpatialSpec(),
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
            onClick = latest::glide,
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
