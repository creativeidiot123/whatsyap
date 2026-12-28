@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.animateDpAsState
import androidx.activity.compose.BackHandler
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.*
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun ChatButton(
    image: ImageVector, label: String, container: Color, content: Color,
    size: Dp = 40.dp, onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val corner by animateDpAsState(if (pressed) 8.dp else size / 2,
        MaterialTheme.motionScheme.fastSpatialSpec(), label = "chat_press")
    Box(Modifier.size(size)
        .clip(RoundedCornerShape(corner)).background(container)
        .clickable(interaction, ripple(), role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(image, label, Modifier.size(24.dp), tint = content)
    }
}

@Composable
internal fun ChatHeader(
    chat: Chat, state: AccountState, unread: Int, activity: String? = null,
    history: List<Message> = emptyList(), details: PeerDetails? = null,
    back: () -> Unit, picker: () -> Unit, info: () -> Unit, search: () -> Unit,
    voice: () -> Unit, video: () -> Unit, pin: () -> Unit, mute: () -> Unit,
    archive: () -> Unit, markUnread: () -> Unit, clear: () -> Unit, delete: () -> Unit,
    retention: () -> Unit, pinned: Boolean = chat.pinned,
) {
    val colors = MaterialTheme.colorScheme
    val muted = chat.isMutedNow()
    // Whoever is typing takes the place of the member count.
    val typing = rememberTyping(ThreadKey(state.account.id, chat.id)).isNotEmpty()
    val members = (details?.memberCount ?: chat.memberCount).takeIf { chat.groupChat && it > 0 && !(typing && activity != null) }
    // The account's name only fills the line when there is nothing to say about the chat itself.
    val facts = listOfNotNull(
        members?.let { pluralStringResource(R.plurals.community_members_count, it, it) },
        when {
            !state.online -> stringResource(R.string.home_offline)
            activity != null -> activity
            muted -> stringResource(R.string.chat_muted_label)
            else -> null
        },
    )
    // Large text gives each its own row, and the member count is the one that may be cut.
    val subtitle = (if (LocalDensity.current.fontScale > 1f) facts.asReversed().joinToString("\n") else facts.joinToString(" · "))
        .ifEmpty { state.account.label }
    var menu by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp)
        .heightIn(min = if (chat.groupChat) 88.dp else 64.dp), contentAlignment = Alignment.Center) {
        if (chat.groupChat) {
            Column(Modifier.padding(horizontal = 92.dp).clip(MaterialTheme.shapes.small).clickable(onClick = info),
                horizontalAlignment = Alignment.CenterHorizontally) {
                GroupFaces(chat, state, history, details?.members.orEmpty())
                Spacer(Modifier.height(4.dp))
                ChatIdentity(state.contacts.displayChatTitle(chat), subtitle, true)
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(start = 54.dp, end = 96.dp)
                .clip(MaterialTheme.shapes.small).clickable(onClick = info),
                verticalAlignment = Alignment.CenterVertically) {
                Avatar(state.contacts.canonicalKey(chat.id), 40, accountId = state.account.id)
                Spacer(Modifier.width(12.dp))
                ChatIdentity(state.contacts.displayChatTitle(chat), subtitle, false)
            }
        }
        Box(Modifier.align(Alignment.CenterStart)) {
            ChatButton(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.full_screen_status_viewer_back),
                Color.Transparent, colors.onSurface, onClick = back)
            if (unread > 0) Box(Modifier.align(Alignment.TopEnd).offset(6.dp, (-4).dp)
                .defaultMinSize(18.dp, 18.dp).background(colors.primary, CircleShape)
                .border(2.dp, colors.surfaceContainer, CircleShape).padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center) {
                Text(if (unread > 99) "99+" else unread.toString(), color = colors.onPrimary,
                    style = MaterialTheme.typography.labelSmallEmphasized, maxLines = 1)
            }
        }
        Row(Modifier.align(Alignment.CenterEnd), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            ChatButton(if (chat.groupChat) Icons.Rounded.Search else Icons.Rounded.Call,
                stringResource(if (chat.groupChat) R.string.search_messages else R.string.chat_voice_call),
                colors.secondaryContainer, colors.onSecondaryContainer, onClick = if (chat.groupChat) search else voice)
            Box {
                ChatButton(Icons.Rounded.MoreVert, stringResource(R.string.chat_menu),
                    Color.Transparent, colors.onSurface) { menu = true }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_info)) },
                        onClick = { menu = false; info() },
                        leadingIcon = { Icon(Icons.Rounded.Info, null) },
                    )
                    if (!chat.groupChat) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_video_call)) },
                            onClick = { menu = false; video() },
                            leadingIcon = { Icon(Icons.Rounded.Videocam, null) },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.search_messages)) },
                            onClick = { menu = false; search() },
                            leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(if (pinned) R.string.chat_action_unpin else R.string.chat_action_pin)) },
                        onClick = { menu = false; pin() },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_pin), null) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(if (muted) R.string.chat_action_unmute else R.string.chat_action_mute)) },
                        onClick = { menu = false; mute() },
                        leadingIcon = {
                            Icon(if (muted) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff, null)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(if (chat.archived) R.string.chat_action_unarchive else R.string.chat_action_archive)) },
                        onClick = { menu = false; archive() },
                        leadingIcon = { Icon(if (chat.archived) Icons.Rounded.Unarchive else Icons.Rounded.Archive, null) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_action_mark_unread)) },
                        onClick = { menu = false; markUnread() },
                        leadingIcon = { Icon(Icons.Rounded.MarkChatUnread, null) },
                    )
                    if (state.account.live) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.media_retention)) },
                            onClick = { menu = false; retention() },
                            leadingIcon = { Icon(Icons.Rounded.AutoDelete, null) },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.ui_home_accounts)) },
                        onClick = { menu = false; picker() },
                        leadingIcon = { Icon(Icons.Rounded.ManageAccounts, null) },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_action_clear)) },
                        onClick = { menu = false; clear() },
                        leadingIcon = { Icon(Icons.Rounded.CleaningServices, null) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_action_delete), color = colors.error) },
                        onClick = { menu = false; delete() },
                        leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = colors.error) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatIdentity(title: String, subtitle: String, centered: Boolean) {
    Column(horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start) {
        Text(title, style = MaterialTheme.typography.titleMediumEmphasized,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        // "Last seen yesterday at 10:32 PM" needs two lines beside the buttons, and its end is what matters.
        // Large text needs one more. A group always keeps both, or the chat would jump whenever someone types.
        val large = LocalDensity.current.fontScale > 1f
        val lines = (if (centered) 1 else 2) + (if (large) 1 else 0)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = if (centered) TextAlign.Center else null,
            minLines = if (centered) lines else 1, maxLines = lines, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun ChatSearch(
    query: TextFieldState, contacts: ContactBook, search: suspend (String) -> List<Message>,
    jump: (String?) -> Unit, open: Boolean = true, close: () -> Unit,
) {
    val term = query.text.toString().trim()
    // Null while the search runs, so "no matches" never flashes up in between.
    var found by remember { mutableStateOf<List<Message>?>(null) }
    LaunchedEffect(term) {
        found = null
        if (term.length < 2) return@LaunchedEffect
        kotlinx.coroutines.delay(200)
        found = search(term)
    }
    val matches = found.orEmpty()
    var index by remember(found) { mutableIntStateOf(0) }
    val current = matches.getOrNull(index)
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(current?.id) { jump(current?.id) }
    BackHandler(open, onBack = close) // Not while it closes, or it would take the Back that leaves the chat.
    val colors = LocalWaColors.current
    val words = androidx.compose.ui.platform.LocalResources.current
    val preview = remember(current, contacts, words) { current?.let { words.messageWords(it, contacts).plainStyle(contacts) } }
    Column(Modifier.background(colors.elevatedBar).padding(horizontal = 12.dp, vertical = 6.dp)) {
        OutlinedTextField(state = query, lineLimits = TextFieldLineLimits.SingleLine,
            placeholder = { Text(stringResource(R.string.search_messages)) },
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (current != null) {
                        IconButton({ index++ }, shapes = IconButtonDefaults.shapes(), enabled = index < matches.lastIndex) {
                            Icon(Icons.Rounded.KeyboardArrowUp, stringResource(R.string.chat_older_match))
                        }
                        IconButton({ index-- }, shapes = IconButtonDefaults.shapes(), enabled = index > 0) {
                            Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.chat_newer_match))
                        }
                    }
                    IconButton(close, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) }
                }
            })
        // Always one line, or the messages would move with every letter.
        Text(when {
            found == null -> ""
            current != null -> "${index + 1} / ${matches.size} · “$preview”"
            else -> stringResource(R.string.ui_chat_no_matches_found)
        }, Modifier.padding(top = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontSize = WhatsYapTextSize.Label, color = if (current == null) colors.textSecondary else colors.brightGreen)
    }
}
