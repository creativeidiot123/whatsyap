package com.ankit.whatsyap

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The groups of a community that this account isn't in, below the ones it is in. */
internal fun LazyListScope.otherGroups(
    community: ThreadKey, groups: List<CommunityGroup>, joins: Map<ThreadKey, GroupJoin>, open: (CommunityGroup) -> Unit,
) {
    if (groups.isEmpty()) return
    item("others") {
        Text(stringResource(R.string.community_other_groups),
            Modifier.padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 6.dp).semantics { heading() },
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
    }
    items(groups, key = { "other/" + it.id }, contentType = { "other" }) { group ->
        val requested = joins[ThreadKey(community.accountId, group.id)] == GroupJoin.Requested
        OtherGroup(community, group, requested, movingRow()) { open(group) }
    }
}

// There is no chat to open yet, so a tap offers to join.
@Composable
private fun OtherGroup(community: ThreadKey, group: CommunityGroup, requested: Boolean, modifier: Modifier, open: () -> Unit) {
    Row(modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.community_join), onClick = open)
        .heightIn(min = 66.dp).padding(horizontal = 18.dp, vertical = 10.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        PeerAvatar(group.id, AvatarPlaceholderGlyph.GROUP, 42.dp, Modifier.clip(CircleShape),
            accountId = community.accountId, commonGroup = community.chatId)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(group.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val line = if (requested) stringResource(R.string.community_join_requested) else memberLine(group)
            if (line != null) Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun memberLine(group: CommunityGroup): String? =
    if (group.members > 0) pluralStringResource(R.plurals.community_members_count, group.members, group.members) else null

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun JoinGroupSheet(community: ThreadKey, group: CommunityGroup, state: GroupJoin?, join: () -> Unit, dismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LocalWaColors.current.elevatedBar) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                PeerAvatar(group.id, AvatarPlaceholderGlyph.GROUP, 64.dp, Modifier.clip(CircleShape),
                    accountId = community.accountId, commonGroup = community.chatId, photoLabel = group.title)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(group.title, style = MaterialTheme.typography.headlineSmallEmphasized)
                    memberLine(group)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant) }
                }
            }
            val note = when (state) {
                GroupJoin.Requested -> R.string.community_join_waiting
                GroupJoin.Refused -> R.string.community_join_refused
                GroupJoin.Failed -> R.string.community_join_failed
                GroupJoin.Joining, null -> null
            }
            if (note != null) Text(stringResource(note), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
                color = if (state == GroupJoin.Requested) scheme.onSurfaceVariant else scheme.error)
            SheetAction(when (state) {
                GroupJoin.Joining -> R.string.community_joining
                GroupJoin.Requested -> R.string.community_join_requested
                else -> R.string.community_join
            }, enabled = state != GroupJoin.Joining && state != GroupJoin.Requested, onClick = join)
        }
    }
}
