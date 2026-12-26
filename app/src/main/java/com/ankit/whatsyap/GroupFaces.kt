package com.ankit.whatsyap

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp

private const val HEADER_FACES = 5

/** Who to show above a group's name: people who wrote last, whose photos the chat already loads, then other members. */
internal fun groupFaces(history: List<Message>, roster: List<GroupMember>, contacts: ContactBook): List<String> =
    (history.asSequence().filter { !it.mine && !it.system && it.author.isNotBlank() }.map { it.author } +
        roster.asSequence().filter { !it.mine }.map { it.jid })
        .map(contacts::canonicalKey).distinct().take(HEADER_FACES).toList()

/** The member list of an open group, from the short-lived copy that group info and mentions use too. */
@Composable
internal fun rememberGroupDetails(chat: Chat, state: AccountState): PeerDetails? {
    val profiles = LocalPeerProfiles.current[state.account.id]
    val wanted = chat.groupChat && state.account.live && state.online && !state.readOnly(chat.id)
    return produceState<PeerDetails?>(null, profiles, chat.id, wanted) {
        value = if (wanted) profiles?.details(chat.id) else null
    }.value
}

/** Overlapping member photos. A group whose members aren't known yet shows its own picture. */
@Composable
internal fun GroupFaces(chat: Chat, state: AccountState, history: List<Message>, roster: List<GroupMember>) {
    // Chosen once per visit, so photos don't trade places while people write.
    val faces = remember(chat.id, history.isEmpty(), roster, state.contacts) { groupFaces(history, roster, state.contacts) }
    if (faces.size < 2 || state.readOnly(chat.id)) return Avatar(chat.id, 40, group = true, accountId = state.account.id)
    val scheme = MaterialTheme.colorScheme
    val dark = LocalWaColors.current.isDark
    Row(Modifier.clearAndSetSemantics {}, Arrangement.spacedBy((-10).dp), Alignment.CenterVertically) {
        for (face in faces) key(face) {
            Box(Modifier.background(scheme.surfaceContainer, CircleShape).padding(2.dp)) {
                PeerAvatar(face, AvatarPlaceholderGlyph.PERSON, 32.dp, Modifier.clip(CircleShape),
                    groupSenderBubbleTint(face, scheme.primary, dark).scheme, state.account.id, chat.id)
            }
        }
    }
}
