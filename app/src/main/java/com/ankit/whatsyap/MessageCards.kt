@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package com.ankit.whatsyap

import android.content.Intent
import android.provider.ContactsContract
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** What a card in a bubble can do. Null parts are switched off, for example while selecting. */
internal class CardActions(
    val vote: ((Message, List<Int>) -> Unit)? = null,
    val voting: Set<String> = emptySet(),
    val openContact: ((phone: String) -> Unit)? = null,
)

/** True when the note is drawn as a card, so the bubble doesn't repeat it as text. */
internal fun Message.hasCard() = !revoked && media == null &&
    (poll() != null || noteLocation(note) != null || noteContacts(note).any { it.phone.isNotEmpty() })

@Composable
internal fun MessageCard(message: Message, contacts: ContactBook, colors: WaColors, enabled: Boolean, actions: CardActions) {
    if (message.revoked) return
    val poll = remember(message.note, message.votes) { message.poll() }
    if (poll != null) return PollCard(message, poll, contacts, colors, enabled, actions)
    val place = remember(message.note) { noteLocation(message.note) }
    if (place != null) return PlaceCard(message, place, colors, enabled)
    val people = remember(message.note) { noteContacts(message.note).filter { it.phone.isNotEmpty() } }
    if (people.isNotEmpty()) ContactCards(people, colors, enabled, actions)
    val link = remember(message.link) { linkCard(message.link) }
    if (link != null) LinkCardView(link, colors, enabled)
}

@Composable
private fun PollCard(message: Message, poll: Poll, contacts: ContactBook, colors: WaColors, enabled: Boolean, actions: CardActions) {
    var showVotes by remember { mutableStateOf(false) }
    val vote = actions.vote.takeIf { enabled }
    val busy = message.id in actions.voting
    Column(Modifier.widthIn(min = 240.dp).padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(poll.question, color = colors.textPrimary, style = MaterialTheme.typography.titleMediumEmphasized)
        Text(stringResource(if (poll.single) R.string.poll_pick_one else R.string.poll_pick_many),
            color = colors.textSecondary, style = MaterialTheme.typography.labelMedium)
        poll.options.forEachIndexed { index, option ->
            val mine = index in poll.mine
            val count = poll.count(index)
            val share by animateFloatAsState(if (poll.voters == 0) 0f else count / poll.voters.toFloat(),
                MaterialTheme.motionScheme.defaultSpatialSpec(), label = "votes")
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(WhatsYapRadius.Medium)).then(
                if (vote == null) Modifier else Modifier.toggleable(mine, enabled = !busy, role = if (poll.single) Role.RadioButton else Role.Checkbox) { on ->
                    // Tapping the chosen option of a single-choice poll takes the vote back.
                    vote(message, when { !on -> poll.mine - index; poll.single -> listOf(index); else -> poll.mine + index })
                }).heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(if (mine) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null,
                        Modifier.size(20.dp), tint = if (mine) colors.brightGreen else colors.textSecondary)
                    Text(option, Modifier.weight(1f), color = colors.textPrimary, style = MaterialTheme.typography.bodyLarge)
                    if (count > 0) Text(count.toString(), color = colors.textSecondary, style = MaterialTheme.typography.labelLarge)
                }
                LinearProgressIndicator({ share.coerceIn(0f, 1f) }, Modifier.fillMaxWidth().height(6.dp),
                    color = colors.brightGreen, trackColor = colors.quotedBg, gapSize = 0.dp, drawStopIndicator = {})
            }
        }
        if (busy) LinearWavyProgressIndicator(Modifier.fillMaxWidth(), color = colors.brightGreen, trackColor = colors.quotedBg)
        val voters = poll.voters
        TextButton({ showVotes = true }, shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.CenterHorizontally), enabled = enabled && voters > 0) {
            Text(if (voters == 0) stringResource(R.string.poll_no_votes)
                else pluralStringResource(R.plurals.poll_votes, voters, voters) + " · " + stringResource(R.string.poll_view_votes),
                color = if (voters > 0 && enabled) colors.brightGreen else colors.textSecondary)
        }
    }
    if (showVotes) VotesSheet(poll, contacts) { showVotes = false }
}

@Composable
private fun VotesSheet(poll: Poll, contacts: ContactBook, dismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = LocalWaColors.current.elevatedBar) {
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
            item { Text(poll.question, style = MaterialTheme.typography.headlineSmallEmphasized) }
            poll.options.forEachIndexed { index, option ->
                val voters = poll.votes.filter { index in it.options }.sortedByDescending { it.at }
                item {
                    Row(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 4.dp), Arrangement.spacedBy(12.dp)) {
                        Text(option, Modifier.weight(1f), style = MaterialTheme.typography.titleMediumEmphasized)
                        Text(pluralStringResource(R.plurals.poll_votes, voters.size, voters.size),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(voters) { PersonRow(it.voter, contacts, momentText(it.at)) }
            }
        }
    }
}

@Composable
internal fun PersonRow(who: String, contacts: ContactBook, detail: String, trailing: String = "", onClick: (() -> Unit)? = null) {
    val mine = who == "You"
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(WhatsYapRadius.Large))
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 56.dp).padding(horizontal = 4.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Avatar(if (mine) "You" else contacts.canonicalKey(who), 40)
        Column(Modifier.weight(1f)) {
            Text(if (mine) stringResource(R.string.nav_you) else contacts.displaySender(who), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (trailing.isNotEmpty()) Text(trailing, style = MaterialTheme.typography.headlineSmall)
    }
}

@Composable
private fun PlaceCard(message: Message, place: String, colors: WaColors, enabled: Boolean) {
    val context = LocalContext.current
    CardRow(Icons.Rounded.Place, noteBody(message.note).ifBlank { stringResource(R.string.note_location) },
        stringResource(R.string.message_open_map), colors, if (enabled) ({ openLink(context, place) }) else null)
}

@Composable
private fun CardRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, detail: String, colors: WaColors, onClick: (() -> Unit)?) {
    Row(Modifier.widthIn(min = 220.dp).padding(vertical = 2.dp).clip(RoundedCornerShape(WhatsYapRadius.Medium)).background(colors.quotedBg)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(10.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.tertiaryContainer), Alignment.Center) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
        }
        Column(Modifier.weight(1f, fill = false)) {
            Text(title, color = colors.textPrimary, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(detail, color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ContactCards(people: List<CardContact>, colors: WaColors, enabled: Boolean, actions: CardActions) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (person in people) {
            CardRow(Icons.Rounded.Person, person.name, person.phone, colors, null)
            if (enabled) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                actions.openContact?.let { open ->
                    TextButton({ open(person.phone) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.contact_message), color = colors.brightGreen) }
                }
                TextButton({
                    val add = Intent(ContactsContract.Intents.Insert.ACTION).setType(ContactsContract.RawContacts.CONTENT_TYPE)
                        .putExtra(ContactsContract.Intents.Insert.NAME, person.name)
                        .putExtra(ContactsContract.Intents.Insert.PHONE, person.phone)
                    optionalWork("contact editor") { context.startActivity(add) }
                }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.contact_add), color = colors.brightGreen) }
            }
        }
    }
}
