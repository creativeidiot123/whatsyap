@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import androidx.compose.ui.text.style.TextDirection
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.*
import android.graphics.Bitmap
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.launch

internal val LocalPeerExits = compositionLocalOf<Map<String, Map<String, GroupExit>>> { emptyMap() }
internal val LocalPeerProfiles = compositionLocalOf<Map<String, PeerProfiles?>> { emptyMap() }

@Composable
internal fun PeerAvatar(
    seed: String, glyph: AvatarPlaceholderGlyph, size: Dp,
    modifier: Modifier = Modifier, personalScheme: ColorScheme? = null,
    accountId: String?, commonGroup: String = "",
    photoLabel: String? = null, longPress: (() -> Unit)? = null,
    /** Replaces opening the photo. */
    onClick: (() -> Unit)? = null,
) {
    val community = glyph == AvatarPlaceholderGlyph.COMMUNITY
    val owner = accountId?.let { LocalPeerProfiles.current[it] }
    val hidden = LocalPeerExits.current[accountId]?.get(commonGroup.ifEmpty { seed }).readOnly
    val image = if (hidden) null else owner?.let { peerPhoto(it, seed, community, false, commonGroup) }
    val preview = image?.bitmap
    var expanded by rememberSaveable(accountId, seed, commonGroup) { mutableStateOf(false) }
    val target = if (photoLabel == null) modifier else modifier
        .semantics { contentDescription = photoLabel }
        .combinedClickable(onClickLabel = stringResource(if (onClick == null) R.string.wa_photo else R.string.wa_profile),
            onLongClick = longPress, onClick = onClick ?: { expanded = true })
    if (preview == null) {
        GeneratedAvatarPlaceholder(seed, glyph, size, target, personalScheme)
    } else {
        Image(preview.asImageBitmap(), null, target.size(size), contentScale = ContentScale.Crop)
    }
    if (expanded && photoLabel != null) {
        val close = { expanded = false }
        ProfilePhotoDialog(close) {
            if (owner != null && !hidden && image == null) {
                LoadingIndicator()
            } else if (preview != null && owner != null) {
                ZoomablePhoto(peerPhoto(owner, seed, community, true, commonGroup)?.bitmap ?: preview, close, {})
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    GeneratedAvatarPlaceholder(seed, glyph, 160.dp, Modifier.clip(CircleShape), personalScheme)
                    Text(stringResource(R.string.peer_no_photo), color = Color.White)
                }
            }
        }
    }
}

@Composable
internal fun ProfilePhotoDialog(close: () -> Unit, content: @Composable () -> Unit) {
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(),
            contentAlignment = Alignment.Center) {
            content()
            IconButton(close, shapes = IconButtonDefaults.shapes(), modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
                colors = IconButtonDefaults.iconButtonColors(containerColor = Color.Black.copy(alpha = .55f))) {
                Icon(Icons.Rounded.Close, stringResource(R.string.close), tint = Color.White)
            }
        }
    }
}

// A completed lookup can have no photo. Keep it distinct from a queued lookup.
private class PhotoResult(val bitmap: Bitmap?)

@Composable
private fun peerPhoto(owner: PeerProfiles, jid: String, community: Boolean, full: Boolean, commonGroup: String): PhotoResult? =
    key(owner, jid, community, full, commonGroup) {
        val cached = remember { owner.peek(jid, community, full, commonGroup) }
        val shown = remember { cached?.let { PhotoResult(it.bitmap) } }
        if (cached?.fresh == true) shown else produceState(shown) {
            if (value == null) owner.saved(jid, community, full, commonGroup)?.let { value = PhotoResult(it) }
            if (!owner.online) {
                if (value == null) value = PhotoResult(null)
                owner.awaitOnline()
            }
            value = PhotoResult(owner.photo(jid, community, full, commonGroup))
        }.value
    }

@Composable
private fun ProfileImage(account: String, jid: String, group: Boolean, label: String, commonGroup: String = "") {
    PeerAvatar(jid, if (group) AvatarPlaceholderGlyph.GROUP else AvatarPlaceholderGlyph.PERSON,
        112.dp, Modifier.clip(if (group) MaterialTheme.shapes.extraLarge else CircleShape),
        accountId = account, commonGroup = commonGroup, photoLabel = label)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PeerInfo(
    chat: Chat, state: AccountState, history: List<Message>, dismiss: () -> Unit,
    message: suspend (ContactPickerItem) -> Unit, jump: (String) -> Unit,
    caller: @Composable (String) -> CallActions,
    media: List<Message>?,
    viewMedia: (String) -> Unit,
    openGroup: (String) -> Unit,
    activity: String?,
    settings: @Composable () -> Unit,
    actions: @Composable () -> Unit,
) {
    val account = state.account.id
    val profiles = LocalPeerProfiles.current[account]
    var selected by rememberSaveable(account, chat.id) { mutableStateOf<String?>(null) }
    val group = chat.groupChat
    val jid = chat.id
    val photoKey = state.contacts.canonicalKey(jid)
    val phone = state.contacts.displayPhone(jid)
    Dialog(dismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        key(account, jid, profiles, state.online) {
            var loading by remember { mutableStateOf(profiles != null) }
            val details by produceState<PeerDetails?>(null) {
                value = profiles?.details(jid)
                loading = false
            }
            val title = details?.title?.takeIf { it.isNotBlank() } ?: state.contacts.displayChatTitle(chat)
            val about = details?.description ?: if (group) chat.description else ""
            val colors = MaterialTheme.colorScheme
            val list = rememberLazyListState()
            val collapsed by remember { derivedStateOf { list.firstVisibleItemIndex > 0 } }
            val query = rememberTextFieldState()
            val roster = details?.members?.takeUnless { state.readOnly(jid) }
            var showAll by rememberSaveable { mutableStateOf(false) }
            val groups = remember(chat.parentGroupId, group, state.summaries) {
                relatedGroups(chat, state.summaries)
            }
            val rows = remember(media) { galleryItems(media.orEmpty(), SystemClock.now()).asReversed().chunked(3) }
            var allMedia by rememberSaveable { mutableStateOf(false) }
            val term = query.text.toString().trim()
            val filtered = remember(roster, term, state.contacts) {
                if (term.isEmpty()) roster.orEmpty() else roster.orEmpty().filter {
                    val contact = it.contact(state)
                    contact.displayName.contains(term, true) || contact.phone?.contains(term) == true
                }
            }
            val selectedMember = selected?.let { id -> roster?.firstOrNull { it.jid == id && !it.mine } }
            if (selectedMember != null) {
                val contact = selectedMember.contact(state)
                MemberInfo(contact, chat.id, profiles, caller, { selected = null }, selectedMember.admin) {
                    message(contact.withExistingChat(state))
                }
            }
            Surface(Modifier.fillMaxSize(), color = colors.surface) {
                Column(Modifier.safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth().padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(dismiss, shapes = IconButtonDefaults.shapes()) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.full_screen_status_viewer_back)) }
                        Text(if (collapsed) title else stringResource(R.string.chat_info),
                            style = MaterialTheme.typography.titleLargeEmphasized.copy(textDirection = TextDirection.Content),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    LazyColumn(Modifier.widthIn(max = 640.dp).fillMaxWidth(), state = list,
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        item("hero", "hero") {
                            Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge)
                                .background(colors.secondaryContainer).animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())
                                .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                ProfileImage(account, photoKey, group, title)
                                Text(title, style = MaterialTheme.typography.headlineSmallEmphasized.copy(textDirection = TextDirection.Content),
                                    color = colors.onSecondaryContainer, textAlign = TextAlign.Center)
                                if (phone != null && phone != title) Text(phone,
                                    style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr))
                                Text(state.account.label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                                (if (state.online) activity else stringResource(R.string.home_offline))?.let {
                                    Text(it, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                                }
                                if (loading) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                                if (about.isNotBlank()) Text(about, textAlign = TextAlign.Center,
                                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content))
                                val exit = state.exits[jid]
                                if (exit != null) Text(stringResource(exit.label), style = MaterialTheme.typography.titleMedium)
                                if (group && !state.readOnly(jid)) details?.let { GroupStatus(it) }
                            }
                        }
                        item("actions") { actions() }
                        if (group && !state.readOnly(jid)) {
                            item("search") {
                                Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (roster != null) {
                                        val count = details?.memberCount ?: roster.size
                                        Text(pluralStringResource(R.plurals.community_members_count, count, count),
                                            style = MaterialTheme.typography.titleMediumEmphasized, color = colors.primary)
                                        if (details?.partial == true) Text(stringResource(R.string.peer_partial))
                                        OutlinedTextField(state = query, modifier = Modifier.fillMaxWidth(),
                                            lineLimits = TextFieldLineLimits.SingleLine,
                                            trailingIcon = if (term.isNotEmpty()) ({
                                                IconButton({ query.edit { replace(0, length, "") } }, shapes = IconButtonDefaults.shapes()) {
                                                    Icon(Icons.Rounded.Close, stringResource(R.string.ui_home_clear_search))
                                                }
                                            }) else null,
                                            shape = MaterialTheme.shapes.extraLarge, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                                            placeholder = { Text(stringResource(R.string.peer_search)) })
                                    } else if (!loading) Text(stringResource(R.string.peer_unavailable))
                                }
                            }
                            if (roster != null && filtered.isEmpty() && term.isNotBlank()) {
                                item("empty") { Text(stringResource(R.string.contacts_no_matches)) }
                            }
                            val visible = if (!showAll && term.isEmpty()) filtered.take(5) else filtered
                            itemsIndexed(visible, key = { _, person -> "person:" + (person.phone ?: person.jid) }, contentType = { _, _ -> "person" }) { index, person ->
                                val contact = remember(person, state.contacts, state.account) { person.contact(state) }
                                ListItem(content = { Text(if (person.mine) stringResource(R.string.nav_you) else contact.displayName) },
                                    leadingContent = {
                                        // A tap on someone's face belongs to the row, which opens their profile. The photo opens from there.
                                        PeerAvatar(contact.jid, AvatarPlaceholderGlyph.PERSON, 48.dp, Modifier.clip(CircleShape),
                                            accountId = account, commonGroup = jid,
                                            photoLabel = if (person.mine) stringResource(R.string.wa_photo) else null)
                                    },
                                    trailingContent = if (person.admin) ({
                                        Surface(shape = MaterialTheme.shapes.medium, color = colors.tertiaryContainer) {
                                            Text(stringResource(R.string.peer_admin), Modifier.padding(8.dp), style = MaterialTheme.typography.labelMedium)
                                        }
                                    }) else null,
                                    modifier = Modifier.clip(profileRowShape(index == 0, index == visible.lastIndex))
                                        .then(if (person.mine) Modifier else Modifier.clickable { selected = person.jid }),
                                    colors = ListItemDefaults.colors(containerColor = colors.surfaceContainer))
                            }
                            if (term.isEmpty() && filtered.size > 5) item("moreMembers") {
                                ExpandButton(showAll) { showAll = !showAll }
                            }
                        }
                        item("media") { ProfileHeading(R.string.peer_media) }
                        if (media == null) item("loadingMedia") { LinearWavyProgressIndicator(Modifier.fillMaxWidth()) }
                        else if (rows.isEmpty()) item("noMedia") { Text(stringResource(R.string.peer_empty)) }
                        items(if (allMedia) rows else rows.take(2), key = { "media:" + it.first().id }, contentType = { "media" }) {
                            MediaRow(it, viewMedia)
                        }
                        if (rows.size > 2) item("moreMedia") { ExpandButton(allMedia) { allMedia = !allMedia } }
                        item("shared") { SharedItems(history, jump) }
                        if (groups.isNotEmpty()) item("related") { ProfileHeading(R.string.peer_related) }
                        itemsIndexed(groups, key = { _, other -> "group:" + other.id }, contentType = { _, _ -> "group" }) { index, other ->
                            ListItem(content = { Text(state.contacts.displayChatTitle(other)) },
                                leadingContent = {
                                    PeerAvatar(other.id, AvatarPlaceholderGlyph.GROUP, 48.dp, Modifier.clip(CircleShape),
                                        accountId = account, photoLabel = stringResource(R.string.wa_photo))
                                },
                                modifier = Modifier.clip(profileRowShape(index == 0, index == groups.lastIndex)).clickable { openGroup(other.id) },
                                colors = ListItemDefaults.colors(containerColor = colors.surfaceContainer))
                        }
                        item("settings") { settings() }
                    }
                }
            }
        }
    }
}

@Composable
private fun SharedItems(history: List<Message>, jump: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    if (history.isEmpty()) return
    ListItem(
        content = { Text(stringResource(R.string.peer_shared)) },
        leadingContent = { Icon(Icons.Rounded.Link, null) },
        trailingContent = { Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.clip(MaterialTheme.shapes.large).clickable { expanded = !expanded },
    )
    if (!expanded) return
    val items = remember(history) {
        val now = SystemClock.now()
        history.filter {
            !it.revoked && (it.expiresAt ?: Long.MAX_VALUE) > now &&
                ((it.media != null && !it.media.kind.visual && it.media.kind != MediaKind.Sticker) || it.text.contains("https://", true) || it.text.contains("http://", true))
        }
    }
    if (items.isEmpty()) Text(stringResource(R.string.peer_empty))
    else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
        items(items, key = { it.id }) { row ->
            val media = row.media
            Text(media?.name?.takeIf { it.isNotBlank() } ?: media?.kind?.title() ?: row.text,
                Modifier.fillMaxWidth().clickable { jump(row.id) }.padding(16.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MemberInfo(
    contact: ContactPickerItem, groupId: String, profiles: PeerProfiles?, caller: @Composable (String) -> CallActions,
    close: () -> Unit, admin: Boolean = false, message: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    // The answer can turn a hidden address into a number. That is still the same person, so nothing is asked twice.
    val address = remember { contact.jid }
    val about by produceState<String?>(null, address, profiles) {
        value = profiles?.details(address)?.description
    }
    val sheet = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    ModalBottomSheet(onDismissRequest = close, sheetState = sheet) {
        val calls = caller(contact.phone?.removePrefix("+")?.let { "$it@s.whatsapp.net" } ?: contact.jid)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ProfileImage(contact.account.id, address, false, contact.displayName, groupId)
            Text(contact.displayName, style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center)
            contact.phone?.takeIf { it != contact.displayName }?.let {
                Text(it, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr))
            }
            if (admin) Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.tertiaryContainer) {
                Text(stringResource(R.string.peer_admin), Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge)
            }
            about?.takeIf(String::isNotBlank)?.let {
                Text(it, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(enabled = !busy, shapes = ButtonDefaults.shapes(), onClick = {
                    if (!busy) {
                        busy = true
                        scope.launch { try { message() } finally { busy = false } }
                    }
                }) { Text(stringResource(R.string.peer_message)) }
                FilledTonalIconButton(calls.voice, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Call, stringResource(R.string.chat_voice_call)) }
                FilledTonalIconButton(calls.video, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Videocam, stringResource(R.string.chat_video_call)) }
            }
        }
    }
}
