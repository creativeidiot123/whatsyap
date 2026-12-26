@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package com.ankit.whatsyap

import android.graphics.Paint
import android.icu.lang.UCharacter
import android.icu.text.UnicodeSet
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class EmojiGroup(val label: Int) {
    Often(R.string.emoji_often), Smileys(R.string.emoji_smileys), Nature(R.string.emoji_nature), Food(R.string.emoji_food),
    Activity(R.string.emoji_activity), Travel(R.string.emoji_travel), Objects(R.string.emoji_objects),
    Symbols(R.string.emoji_symbols), Flags(R.string.emoji_flags),
}

/** The emoji this phone can draw, taken from Android's own Unicode tables instead of a bundled list. */
internal object EmojiCatalog {
    class Entry(val emoji: String, val name: String, val group: EmojiGroup)

    val all: List<Entry> by lazy {
        val paint = Paint()
        val signs = UnicodeSet("[[:Emoji:]-[:Emoji_Component:]]").map { sign ->
            val code = sign.codePointAt(0)
            // Older signs are drawn as plain text without the emoji selector.
            val shown = if (UCharacter.hasBinaryProperty(code, android.icu.lang.UProperty.EMOJI_PRESENTATION)) sign else sign + "\uFE0F"
            Entry(shown, UCharacter.getName(code).orEmpty().lowercase(Locale.ROOT), groupOf(code))
        }
        val flags = Locale.getISOCountries().map { country ->
            Entry(country.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString(""),
                "flag " + Locale.Builder().setRegion(country).build().getDisplayCountry(Locale.ENGLISH).lowercase(Locale.ROOT), EmojiGroup.Flags)
        }
        val often = EXTRA_REACTIONS.map { Entry(it, "", EmojiGroup.Often) }
        (often + (signs + flags).filter { paint.hasGlyph(it.emoji) }.sortedBy { it.group })
    }

    fun search(term: String): List<Entry> {
        val words = term.lowercase(Locale.ROOT).split(' ').filter { it.isNotEmpty() }
        return all.filter { entry -> entry.name.isNotEmpty() && words.all { it in entry.name } }
    }

    fun tones(emoji: String): List<String> {
        val base = emoji.codePointAt(0)
        if (!UCharacter.hasBinaryProperty(base, android.icu.lang.UProperty.EMOJI_MODIFIER_BASE)) return emptyList()
        return (0x1F3FB..0x1F3FF).map { String(Character.toChars(base)) + String(Character.toChars(it)) }
    }

    internal fun groupOf(code: Int): EmojiGroup = when (code) {
        in 0x1F600..0x1F64F, in 0x1F440..0x1F450, in 0x1F464..0x1F487, in 0x1F90C..0x1F93E, in 0x1F970..0x1F97A,
        in 0x1F9B0..0x1F9BF, in 0x1F9CC..0x1F9DF, in 0x1FAC0..0x1FAC8, in 0x1FAE0..0x1FAFF, in 0x1F574..0x1F57A,
        in 0x1F590..0x1F596, 0x261D, 0x263A, 0x2639, in 0x270A..0x270D -> EmojiGroup.Smileys
        in 0x1F300..0x1F344, in 0x1F400..0x1F43F, in 0x1F980..0x1F9AE, in 0x1FAB0..0x1FABF, in 0x1FACD..0x1FACF,
        in 0x2600..0x2604, 0x2614, 0x2618, 0x26C4, 0x26C5, 0x26C8, 0x2744, 0x2B50, 0x1F490 -> EmojiGroup.Nature
        in 0x1F345..0x1F37F, in 0x1F950..0x1F96F, in 0x1F9C0..0x1F9CB, in 0x1FAD0..0x1FADF, 0x1FAD7, 0x2615, 0x1F382 -> EmojiGroup.Food
        in 0x1F380..0x1F3D3, in 0x1F3F8..0x1F3FA, in 0x1F93F..0x1F94F, 0x26BD, 0x26BE, 0x26F3, 0x26F7, 0x26F8, 0x26F9 -> EmojiGroup.Activity
        in 0x1F3D4..0x1F3F0, in 0x1F680..0x1F6FF, in 0x1F5FA..0x1F5FF, 0x2693, in 0x26E9..0x26F5, 0x26FA, 0x26FD, 0x2708 -> EmojiGroup.Travel
        in 0x1F451..0x1F463, in 0x1F488..0x1F48A, in 0x1F4A1..0x1F573, in 0x1F57B..0x1F5F3, in 0x1F97B..0x1F97F,
        in 0x1F9AF..0x1F9AF, in 0x1F9E0..0x1F9FF, in 0x1FA70..0x1FAAF, 0x231A, 0x231B, 0x260E, 0x2702, 0x2709, 0x270F, 0x2712 ->
            if (code in 0x1F500..0x1F549 || code in 0x1F550..0x1F567 || code in 0x1FA75..0x1FA77) EmojiGroup.Symbols else EmojiGroup.Objects
        else -> EmojiGroup.Symbols
    }
}

@Composable
internal fun EmojiSheet(current: String?, dismiss: () -> Unit, pick: (String) -> Unit) {
    val term = rememberTextFieldState()
    val typed = term.text.toString().trim()
    val entries by produceState(emptyList<EmojiCatalog.Entry>(), typed) {
        value = withContext(Dispatchers.Default) { if (typed.isEmpty()) EmojiCatalog.all else EmojiCatalog.search(typed) }
    }
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = LocalWaColors.current.elevatedBar) {
        OutlinedTextField(term, Modifier.fillMaxWidth().padding(horizontal = 16.dp), lineLimits = TextFieldLineLimits.SingleLine,
            shape = CircleShape, leadingIcon = { Icon(Icons.Rounded.Search, null) },
            placeholder = { Text(stringResource(R.string.emoji_search)) })
        if (typed.isNotEmpty() && entries.isEmpty()) Text(stringResource(R.string.emoji_none), Modifier.padding(24.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        val groups = remember(entries) { entries.groupBy { it.group } }
        LazyVerticalGrid(GridCells.Adaptive(48.dp), Modifier.fillMaxWidth().heightIn(max = 480.dp),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 28.dp)) {
            for ((group, rows) in groups) {
                item(span = { GridItemSpan(maxLineSpan) }, contentType = "title") {
                    Text(stringResource(group.label), Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(rows, contentType = { "emoji" }) { EmojiCell(it.emoji, it.emoji == current, pick) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EmojiCell(emoji: String, chosen: Boolean, pick: (String) -> Unit) {
    var tones by remember(emoji) { mutableStateOf(emptyList<String>()) }
    Box(Modifier.size(48.dp).padding(2.dp).clip(CircleShape)
        .background(if (chosen) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent)
        .combinedClickable(role = Role.Button, onLongClick = { tones = EmojiCatalog.tones(emoji) }) { pick(emoji) },
        contentAlignment = Alignment.Center) {
        Text(emoji, fontSize = 26.sp)
        DropdownMenu(tones.isNotEmpty(), { tones = emptyList() }) {
            Row(Modifier.padding(horizontal = 8.dp)) {
                for (tone in tones) Text(tone, Modifier.clip(CircleShape).combinedClickable { tones = emptyList(); pick(tone) }.padding(8.dp), fontSize = 26.sp)
            }
        }
    }
}

/** Who reacted with what. Only our own row does something. */
@Composable
internal fun ReactionsSheet(raw: String, contacts: ContactBook, remove: ((String) -> Unit)?, dismiss: () -> Unit) {
    val all = remember(raw) { parseMessageReactions(raw).entries.sortedByDescending { it.key == "You" }.map { it.key to it.value } }
    val badges = remember(raw) { summarizeMessageReactions(raw) }
    LaunchedEffect(all.isEmpty()) { if (all.isEmpty()) dismiss() }
    var only by remember { mutableStateOf<String?>(null) }
    val chosen = only?.takeIf { badges.any { b -> b.emoji == it } }
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = LocalWaColors.current.elevatedBar) {
        Text(stringResource(R.string.reactions_title), Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.headlineSmallEmphasized)
        if (badges.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (badge in badges) FilterChip(chosen == badge.emoji, { only = if (chosen == badge.emoji) null else badge.emoji },
                label = { Text("${badge.emoji} ${badge.count}") })
        }
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp)) {
            items(all.filter { chosen == null || it.second == chosen }, key = { it.first }) { (who, emoji) ->
                val mine = who == "You" && remove != null
                PersonRow(who, contacts, if (mine) stringResource(R.string.reactions_remove) else "", emoji,
                    if (mine) ({ remove.invoke(emoji) }) else null)
            }
        }
    }
}
