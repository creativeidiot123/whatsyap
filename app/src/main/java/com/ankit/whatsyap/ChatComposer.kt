package com.ankit.whatsyap

import androidx.compose.animation.core.MutableTransitionState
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** What follows the last "@" before the cursor, and where that is. It may have spaces, as names do. */
internal fun mentionQuery(text: CharSequence, cursor: Int): Pair<Int, String>? {
    if (cursor !in 1..text.length) return null
    val at = (cursor - 1 downTo maxOf(0, cursor - 30)).firstOrNull { text[it] == '@' || text[it] == '\n' } ?: return null
    if (text[at] != '@' || (at > 0 && text[at - 1].isLetterOrDigit())) return null
    return (at to text.substring(at + 1, cursor)).takeUnless { it.second.startsWith(' ') }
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
    cancelReply: () -> Unit, unavailable: (Int) -> Unit,
    link: LinkDraft? = null, stickers: (() -> Unit)? = null, send: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    val hasText by remember { derivedStateOf { text.text.isNotBlank() } }
    val pasteReceiver = rememberMediaPasteReceiver(media, enabled = active && !saving)
    val members = if (chat.groupChat && state.account.live) mentionMembers(text, state, chat.id) else emptyList()
    if (active) MentionSuggestions(text, members, state, chat.id)
    val voice = media?.voice
    val recording = voice != null && voice.mode != VoiceRecorder.Mode.Idle
    val held = voice?.mode == VoiceRecorder.Mode.Held
    val drag = remember { HoldDrag() }
    var tooShort by remember { mutableIntStateOf(0) }
    if (tooShort > 0) RecordHint(tooShort) { tooShort = 0 }
    Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Bottom) {
        if (voice != null && recording) VoiceBar(voice, drag, Modifier.weight(1f))
        else {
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
                    IconButton(cancelReply, shapes = IconButtonDefaults.shapes(), modifier = Modifier.align(Alignment.TopEnd)) {
                        Box(Modifier.size(21.dp).background(colors.secondaryContainer, CircleShape), Alignment.Center) {
                            Icon(Icons.Rounded.Close, stringResource(R.string.chat_cancel_reply), Modifier.size(13.dp),
                                tint = colors.onSecondaryContainer)
                        }
                    }
                }
            }
            if (link != null) LinkDraftRow(link)
            val showCamera = !hasText && media != null && active
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .padding(start = if (stickers != null) 4.dp else 16.dp, end = if (showCamera) 4.dp else 16.dp,
                        top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (stickers != null) IconButton({ keyboard?.hide(); stickers() }, shapes = IconButtonDefaults.shapes(), enabled = active && !saving) {
                    Icon(Icons.Rounded.EmojiEmotions, stringResource(R.string.stickers_open), tint = colors.onSurfaceVariant)
                }
                val label = stringResource(R.string.chat_input_placeholder)
                val tagged = SpanStyle(color = colors.primary, fontWeight = FontWeight.Medium)
                val names = remember(members) { members.associate { it.member.jid.substringBefore('@') to it.name } }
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
                            names[match.groupValues[1]]?.let { name ->
                                replace(match.range.first, match.range.last + 1, "@$name")
                                addStyle(tagged, match.range.first, match.range.first + name.length + 1)
                            }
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
                        scaleOut(MaterialTheme.motionScheme.fastSpatialSpec(), targetScale = 0.8f),
                ) {
                    IconButton({ keyboard?.hide(); media?.camera?.invoke() }, shapes = IconButtonDefaults.shapes(), enabled = active && !saving) {
                        Icon(Icons.Rounded.PhotoCamera, stringResource(R.string.media_camera), tint = colors.onSurfaceVariant)
                    }
                }
            }
        }
        }
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val motion = MaterialTheme.motionScheme
        val corner by androidx.compose.animation.core.animateDpAsState(
            if (pressed || held) 28.dp else 18.dp, motion.fastSpatialSpec(), label = "composer")
        // The held button grows out from under the finger, so it is clear what is recording.
        val grown by androidx.compose.animation.core.animateFloatAsState(
            if (held) 1.35f else 1f, motion.fastSpatialSpec(), label = "record")
        val record = stringResource(R.string.chat_record_voice_note)
        val action = when {
            voice != null && recording && !held -> Modifier.clickable(interaction, ripple()) { if (!voice.send()) tooShort++ }
            hasText && !recording -> Modifier.clickable(interaction, ripple(), enabled = active && !saving, onClick = send)
            voice != null -> Modifier.holdToRecord(voice, drag, { active && !saving && media.canRecord() }) { tooShort++ }
                // A screen reader can't hold and slide. Its action records hands-free.
                .semantics { role = Role.Button; onClick(record) { if (media.canRecord()) voice.start(held = false); true } }
            else -> Modifier.clickable(interaction, ripple(), enabled = active) { unavailable(R.string.chat_record_voice_note) }
        }
        Box(contentAlignment = Alignment.BottomCenter) {
            val hint = remember { MutableTransitionState(false) }.apply { targetState = held }
            if (hint.currentState || !hint.isIdle) androidx.compose.ui.window.Popup(Alignment.BottomCenter,
                androidx.compose.ui.unit.IntOffset(0, with(androidx.compose.ui.platform.LocalDensity.current) { -80.dp.roundToPx() })) {
                LockHint(hint, drag)
            }
            if (voice != null) VoiceRing(voice, held, Modifier.matchParentSize())
            Box(Modifier.graphicsLayer { scaleX = grown; scaleY = grown }.size(56.dp).clip(RoundedCornerShape(corner))
                .background(colors.primary).then(action), contentAlignment = Alignment.Center) {
                AnimatedContent(hasText || (recording && !held), transitionSpec = {
                    (scaleIn(motion.fastSpatialSpec(), initialScale = .78f) + fadeIn(motion.fastEffectsSpec())) togetherWith
                        (scaleOut(motion.fastSpatialSpec(), targetScale = .78f) + fadeOut(motion.fastEffectsSpec()))
                }, label = "composer_right_actions") { sending ->
                    if (sending) Icon(Icons.AutoMirrored.Rounded.Send,
                        stringResource(R.string.send_as, state.account.label), tint = colors.onPrimary)
                    else Icon(Icons.Rounded.Mic, record, tint = colors.onPrimary)
                }
            }
        }
    }
}

/** Shown after a press too short to be a voice note. */
@Composable
private fun RecordHint(times: Int, done: () -> Unit) {
    LaunchedEffect(times) { kotlinx.coroutines.delay(2_500); done() }
    Text(stringResource(R.string.voice_hold_hint), Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(8.dp))
        .background(MaterialTheme.colorScheme.inverseSurface).padding(horizontal = 16.dp, vertical = 8.dp)
        .semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.inverseOnSurface)
}

/** Everyone else in the group, with the name to show. The roster is only asked for once an "@" is typed. */
@Composable
private fun mentionMembers(text: TextFieldState, state: AccountState, chatId: String): List<Taggable> {
    val wanted by remember(text) { derivedStateOf { '@' in text.text } }
    val profiles = LocalPeerProfiles.current[state.account.id]
    val roster by produceState(emptyList<GroupMember>(), wanted, profiles, chatId, state.online) {
        if (wanted && value.isEmpty()) value = profiles?.details(chatId)?.members.orEmpty().filterNot { it.mine }
    }
    return remember(roster, state.contacts) {
        roster.map { member -> member.contact(state).let { Taggable(member, it.displayName.removePrefix("~"), it.phone) } }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MentionSuggestions(text: TextFieldState, members: List<Taggable>, state: AccountState, chatId: String) {
    val query = mentionQuery(text.text, text.selection.takeIf { it.collapsed }?.start ?: -1) ?: return
    val matches = remember(query.second, members) {
        members.asSequence().filter { it.matches(query.second, state.contacts) }.take(5).toList()
    }
    // Only people who are in the group appear here, so an empty roster means it isn't known yet.
    val everyone = members.isNotEmpty() && "all".startsWith(query.second, ignoreCase = true)
    if (matches.isEmpty() && !everyone) return
    fun insert(word: String) = text.edit {
        val end = query.first + 1 + query.second.length
        if (end <= length && charAt(query.first) == '@') {
            replace(query.first, end, "@$word ")
            selection = TextRange(query.first + word.length + 2)
        }
    }
    val rows = matches.size + if (everyone) 1 else 0
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 6.dp), Arrangement.spacedBy(2.dp)) {
        if (everyone) MentionRow(true, matches.isEmpty(), "@all", stringResource(R.string.mention_all), { insert("all") }) {
            Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.primary, CircleShape), Alignment.Center) {
                Icon(Icons.Rounded.Groups, null, tint = MaterialTheme.colorScheme.onPrimary)
            }
        }
        matches.forEachIndexed { index, person ->
            val at = index + if (everyone) 1 else 0
            MentionRow(at == 0, at == rows - 1, person.name, person.phone?.takeIf { it != person.name },
                { insert(person.member.jid.substringBefore('@')) }) { MentionFace(person.member, state, chatId) }
        }
    }
}

@Composable
private fun MentionFace(member: GroupMember, state: AccountState, chatId: String) {
    val face = state.contacts.canonicalKey(member.jid)
    PeerAvatar(face, AvatarPlaceholderGlyph.PERSON, 40.dp, Modifier.clip(CircleShape),
        groupSenderBubbleTint(face, MaterialTheme.colorScheme.primary, LocalWaColors.current.isDark).scheme, state.account.id, chatId)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MentionRow(first: Boolean, last: Boolean, name: String, detail: String?, pick: () -> Unit, face: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(profileRowShape(first, last)).background(scheme.surfaceContainerHigh).clickable(onClick = pick)
        .heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        face()
        Column {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium.copy(
                textDirection = if (detail.startsWith('+')) TextDirection.Ltr else TextDirection.Content), color = scheme.onSurfaceVariant, maxLines = 1)
        }
    }
}
