package com.ankit.whatsyap

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal fun relatedGroups(chat: Chat, summaries: List<ChatSummary>): List<Chat> {
    if (!chat.groupChat || chat.parentGroupId.isBlank()) return emptyList()
    return summaries.map { it.chat }.filter {
        it.groupChat && !it.isCommunityParent && !it.metadataOnly && it.id != chat.id &&
            it.parentGroupId == chat.parentGroupId
    }
}

internal val GroupExit.label get() = when (this) {
    GroupExit.Leaving -> R.string.peer_leaving
    GroupExit.Left -> R.string.peer_left
    GroupExit.LeftUnsaved -> R.string.peer_left_unsaved
    GroupExit.Unconfirmed -> R.string.peer_uncertain
}

internal fun profileRowShape(first: Boolean, last: Boolean): RoundedCornerShape {
    val top = if (first) 20.dp else 4.dp
    val bottom = if (last) 20.dp else 4.dp
    return RoundedCornerShape(top, top, bottom, bottom)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ProfileActions(
    voice: (() -> Unit)?, video: (() -> Unit)?, search: () -> Unit,
    dismiss: () -> Unit,
) {
    val searchLabel = stringResource(R.string.search_messages)
    if (voice == null && video == null) {
        FilledTonalButton({ dismiss(); search() }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Icon(Icons.Rounded.Search, null)
            Spacer(Modifier.width(8.dp))
            Text(searchLabel, textAlign = TextAlign.Center)
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        @Composable fun action(icon: ImageVector, label: String, click: () -> Unit) {
            Surface(onClick = { dismiss(); click() }, modifier = Modifier.weight(1f).fillMaxHeight(),
                shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
                Column(Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
                    Icon(icon, null)
                    Text(label, style = MaterialTheme.typography.labelLargeEmphasized, textAlign = TextAlign.Center)
                }
            }
        }
        if (voice != null) action(Icons.Rounded.Call, stringResource(R.string.chat_voice_call), voice)
        if (video != null) action(Icons.Rounded.Videocam, stringResource(R.string.chat_video_call), video)
        action(Icons.Rounded.Search, searchLabel, search)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ProfileHeading(title: Int) {
    Text(stringResource(title), Modifier.padding(top = 16.dp, bottom = 8.dp),
        style = MaterialTheme.typography.titleMediumEmphasized, color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun ExpandButton(expanded: Boolean, toggle: () -> Unit) {
    TextButton(onClick = toggle, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (expanded) R.string.peer_less else R.string.peer_more))
        Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
    }
}

@Composable
internal fun GroupStatus(details: PeerDetails) {
    val labels = listOfNotNull(
        R.string.peer_admin_posts.takeIf { details.announcementsOnly },
        R.string.peer_admin_edits.takeIf { details.adminsEdit },
        R.string.peer_approval.takeIf { details.joinApproval },
    )
    for (label in labels) {
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
            Text(stringResource(label), Modifier.padding(horizontal = 12.dp, vertical = 6.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
internal fun MediaRow(row: List<Message>, open: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (message in row) {
            val spec = message.media ?: continue
            val label = spec.kind.title()
            Surface(onClick = { open(message.id) },
                modifier = Modifier.weight(1f).aspectRatio(1f).semantics { contentDescription = label },
                shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Box(contentAlignment = Alignment.Center) {
                    if (spec.kind == MediaKind.Photo) Icon(Icons.Rounded.Photo, null)
                    if (spec.preview.isNotEmpty()) MediaThumbnail(spec, Modifier.fillMaxSize(), ContentScale.Crop)
                    if (spec.kind == MediaKind.Video) {
                        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.inverseSurface) {
                            Icon(Icons.Rounded.PlayArrow, null, Modifier.padding(4.dp))
                        }
                    }
                }
            }
        }
        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
    }
}
