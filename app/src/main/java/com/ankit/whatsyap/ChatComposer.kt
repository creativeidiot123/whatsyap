package com.ankit.whatsyap

import androidx.compose.animation.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The "@name" being typed at the cursor: where the "@" is, and what follows it. */
internal fun mentionQuery(text: CharSequence, cursor: Int): Pair<Int, String>? {
    if (cursor !in 1..text.length) return null
    val at = (cursor - 1 downTo maxOf(0, cursor - 30)).firstOrNull { text[it] == '@' || text[it].isWhitespace() } ?: return null
    if (text[at] != '@' || (at > 0 && text[at - 1].isLetterOrDigit())) return null
    return at to text.substring(at + 1, cursor)
}

/** The addresses behind typed numbers. A number that isn't in the group mentions nobody. */
internal fun mentionedMembers(numbers: List<String>, members: List<GroupMember>): List<String> = numbers.mapNotNull { number ->
    members.firstOrNull { it.jid.substringBefore('@') == number || it.phone?.substringBefore('@') == number }?.jid
}.distinct()

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun ChatComposer(
    text: TextFieldState, state: AccountState, chat: Chat, reply: String?, quoted: Message?,
    media: MediaActions?, active: Boolean, saving: Boolean, focus: FocusRequester,
    cancelReply: () -> Unit, unavailable: (Int) -> Unit, send: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    val hasText by remember { derivedStateOf { text.text.isNotBlank() } }
    val pasteReceiver = rememberMediaPasteReceiver(media, enabled = active && !saving)
    val members = if (chat.groupChat && state.account.live) mentionMembers(text, state, chat.id) else emptyList()
    if (active) MentionSuggestions(text, members)
    Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Bottom) {
        ChatButton(Icons.Rounded.Add, stringResource(R.string.chat_attach),
            colors.secondaryContainer, colors.onSecondaryContainer, 56.dp) {
            keyboard?.hide()
            if (media != null) media.attach() else unavailable(R.string.attachments)
        }
        Column(Modifier.weight(1f).clip(RoundedCornerShape(if (reply == null) 28.dp else 24.dp))
            .background(colors.surfaceContainerHigh)) {
            if (reply != null) {
                Box(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 2.dp)) {
                    val earlier = stringResource(R.string.chat_earlier_message)
                    val words = LocalResources.current
                    Quote(when {
                        quoted == null -> stringResource(R.string.ui_full_screen_media_viewer_reply)
                        quoted.mine -> stringResource(R.string.nav_you)
                        else -> state.contacts.displaySender(quoted.author)
                    }, quoted?.let { words.messageWords(it, state.contacts).plainStyle(state.contacts) } ?: earlier,
                        LocalWaColors.current, composer = true)
                    // The button keeps its full touch area. Only the small circle inside is drawn.
                    IconButton(cancelReply, Modifier.align(Alignment.TopEnd)) {
                        Box(Modifier.size(21.dp).background(colors.secondaryContainer, CircleShape), Alignment.Center) {
                            Icon(Icons.Rounded.Close, stringResource(R.string.chat_cancel_reply), Modifier.size(13.dp),
                                tint = colors.onSecondaryContainer)
                        }
                    }
                }
            }
            val showCamera = !hasText && media != null && active
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .padding(start = 16.dp, end = if (showCamera) 4.dp else 16.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val label = stringResource(R.string.chat_input_placeholder)
                val names = remember(members) { members.associate { it.first to it.second } }
                BasicTextField(text, Modifier.weight(1f).focusRequester(focus)
                    .contentReceiver(pasteReceiver)
                    .semantics { contentDescription = label }, readOnly = !active || saving,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface,
                        fontSize = WhatsYapTextSize.Title, lineHeight = 20.5.sp),
                    cursorBrush = SolidColor(colors.primary),
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5),
                    // The text keeps the number that WhatsApp needs. Only its look is the name.
                    outputTransformation = if (names.isEmpty()) null else OutputTransformation {
                        MENTION.findAll(asCharSequence().toString()).toList().asReversed().forEach { match ->
                            names[match.groupValues[1]]?.let { replace(match.range.first, match.range.last + 1, "@$it") }
                        }
                    },
                    decorator = { field ->
                        Box {
                            if (text.text.isEmpty()) Text(
                                stringResource(R.string.chat_input_placeholder_from_account, state.account.label),
                                color = colors.onSurfaceVariant, fontSize = WhatsYapTextSize.Title,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            field()
                        }
                    })
                AnimatedVisibility(
                    visible = showCamera,
                    enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        scaleIn(MaterialTheme.motionScheme.fastSpatialSpec(), initialScale = 0.8f),
                    exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        scaleOut(MaterialTheme.motionScheme.fastEffectsSpec(), targetScale = 0.8f),
                ) {
                    IconButton({ keyboard?.hide(); media?.camera?.invoke() }, enabled = active && !saving) {
                        Icon(Icons.Rounded.PhotoCamera, stringResource(R.string.media_camera), tint = colors.onSurfaceVariant)
                    }
                }
            }
        }
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val corner by androidx.compose.animation.core.animateDpAsState(
            if (pressed) 28.dp else 18.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "composer")
        Box(Modifier.size(56.dp).clip(RoundedCornerShape(corner)).background(colors.primary)
            .clickable(interactionSource = interaction, indication = ripple(), enabled = active && !saving) {
                if (hasText) send()
                else if (media != null) media.record()
                else unavailable(R.string.chat_record_voice_note)
            }, contentAlignment = Alignment.Center) {
            val motion = MaterialTheme.motionScheme
            AnimatedContent(hasText, transitionSpec = {
                (scaleIn(motion.fastSpatialSpec(), initialScale = .78f) + fadeIn(motion.fastEffectsSpec())) togetherWith
                    (scaleOut(motion.fastEffectsSpec(), targetScale = .78f) + fadeOut(motion.fastEffectsSpec()))
            }, label = "composer_right_actions") { sending ->
                if (sending) Icon(Icons.AutoMirrored.Rounded.Send,
                    stringResource(R.string.send_as, state.account.label), tint = colors.onPrimary)
                else Icon(Icons.Rounded.Mic, stringResource(R.string.chat_record_voice_note), tint = colors.onPrimary)
            }
        }
    }
}

/** Number to name for everyone in the group. The roster is only asked for once an "@" is typed. */
@Composable
private fun mentionMembers(text: TextFieldState, state: AccountState, chatId: String): List<Pair<String, String>> {
    val wanted by remember(text) { derivedStateOf { '@' in text.text } }
    val profiles = LocalPeerProfiles.current[state.account.id]
    val roster by produceState(emptyList<GroupMember>(), wanted, profiles, chatId) {
        if (wanted && value.isEmpty()) value = profiles?.details(chatId)?.members.orEmpty().filterNot { it.mine }
    }
    return remember(roster, state.contacts) {
        roster.map { it.jid.substringBefore('@') to it.contact(state).displayName.removePrefix("~") }
    }
}

@Composable
private fun MentionSuggestions(text: TextFieldState, members: List<Pair<String, String>>) {
    val query = mentionQuery(text.text, text.selection.takeIf { it.collapsed }?.start ?: -1) ?: return
    val matches = remember(query.second, members) {
        members.filter { (number, name) ->
            query.second.isEmpty() || number.startsWith(query.second) ||
                name.split(' ').any { it.startsWith(query.second, ignoreCase = true) }
        }.take(5)
    }
    if (matches.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(RoundedCornerShape(20.dp))
        .background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        for ((number, name) in matches) Text(name, Modifier.fillMaxWidth().clickable {
            text.edit {
                val end = query.first + 1 + query.second.length
                if (end <= length && charAt(query.first) == '@') {
                    replace(query.first, end, "@$number ")
                    selection = TextRange(query.first + number.length + 2)
                }
            }
        }.heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 20.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
