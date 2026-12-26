@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.ankit.whatsyap

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/** The room the bar takes at the top of the messages. */
internal val PINNED_BAR_SPACE = 72.dp

/** The pinned messages of a chat, one at a time. A tap goes to the shown one and moves on to the next. */
@Composable
internal fun PinnedBar(
    pinned: List<Message>, contacts: ContactBook, jump: (String) -> Unit, unpin: ((Message) -> Unit)?, glide: Boolean = true, modifier: Modifier = Modifier,
) {
    var last by remember { mutableStateOf(pinned) } // Stays while the bar leaves.
    if (pinned.isNotEmpty()) SideEffect { last = pinned }
    val motion = MaterialTheme.motionScheme
    // The first ones belong to a chat that is only just opening, so they are simply there.
    AnimatedVisibility(pinned.isNotEmpty(), modifier,
        enter = if (glide) slideInVertically(motion.defaultSpatialSpec()) { -it } + fadeIn(motion.defaultEffectsSpec()) else EnterTransition.None,
        exit = slideOutVertically(motion.defaultSpatialSpec()) { -it } + fadeOut(motion.fastEffectsSpec())) {
        PinnedRow(pinned.ifEmpty { last }, contacts, jump, unpin)
    }
}

@Composable
private fun PinnedRow(pinned: List<Message>, contacts: ContactBook, jump: (String) -> Unit, unpin: ((Message) -> Unit)?) {
    if (pinned.isEmpty()) return
    var cursor by remember(pinned.size) { mutableIntStateOf(0) }
    var all by remember { mutableStateOf(false) }
    val at = cursor.coerceIn(0, pinned.lastIndex)
    val current = pinned[at]
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(8.dp).clip(CircleShape).background(colors.surfaceContainerHigh)
        .clickable { jump(current.id); cursor = (at + 1) % pinned.size }
        .heightIn(min = 56.dp).padding(start = 12.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        // The newest pin comes first in the list and last on screen, as in the chat below it.
        val place = pinned.size - at
        Column(Modifier.height(36.dp).width(3.dp), Arrangement.spacedBy(3.dp)) {
            for (i in 1..pinned.size) Box(Modifier.weight(1f).fillMaxWidth()
                .background(if (i == place) colors.primary else colors.outlineVariant, CircleShape))
        }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(if (pinned.size == 1) stringResource(R.string.message_info_pinned)
                else stringResource(R.string.pinned_position, place, pinned.size),
                style = MaterialTheme.typography.labelLargeEmphasized, color = colors.primary, maxLines = 1)
            Text(pinnedWords(current, contacts), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (unpin != null) IconButton({ unpin(current) }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Close, stringResource(R.string.message_action_unpin)) }
        if (pinned.size > 1) FilledIconButton({ all = true }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(40.dp)) {
            Icon(Icons.AutoMirrored.Rounded.FormatListBulleted, stringResource(R.string.pinned_all), Modifier.size(22.dp))
        }
    }
    if (all) ModalBottomSheet({ all = false }, sheetState = rememberListSheet()) {
        Text(stringResource(R.string.pinned_all), Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            style = MaterialTheme.typography.titleLargeEmphasized)
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
            items(pinned, key = { it.id }) { message ->
                ListItem(
                    content = { Text(pinnedWords(message, contacts), maxLines = 3, overflow = TextOverflow.Ellipsis) },
                    trailingContent = { Text(inboxTime(message.time)) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { all = false; jump(message.id) },
                )
            }
        }
    }
}

@Composable
private fun pinnedWords(message: Message, contacts: ContactBook) = buildAnnotatedString {
    val words = LocalResources.current
    val who = if (message.mine) stringResource(R.string.nav_you) else contacts.displaySender(message.author)
    withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)) { append("$who: ") }
    append(remember(message, contacts, words) { words.messageWords(message, contacts).plainStyle(contacts) })
}
