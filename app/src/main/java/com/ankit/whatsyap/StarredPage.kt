@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.ankit.whatsyap

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Opens fully. With a half-open step the sheet stays at the height it had while its list was still empty. */
@Composable
internal fun rememberListSheet() = rememberBottomSheetState(SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))

/** Starred messages of every account, newest first. The query itself leaves locked chats out. */
internal suspend fun InboxModel.starred(): List<MessageHit> = accounts.value.flatMap { state ->
    val rows = inbox(listOf(state), null).associateBy { it.chat.id }
    linked.find(state.account.id)?.store?.starred(300).orEmpty().mapNotNull { hit -> rows[hit.chatId]?.let { MessageHit(it, hit) } }
}.sortedByDescending { it.message.time }

@Composable
internal fun StarredSheet(load: suspend () -> List<MessageHit>, dismiss: () -> Unit, open: (ThreadKey, String) -> Unit) {
    val hits by produceState<List<MessageHit>?>(null) { value = load() }
    ModalBottomSheet(dismiss, sheetState = rememberListSheet()) {
        SheetTitle(R.string.starred_title)
        val found = hits
        when {
            found == null -> LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            found.isEmpty() -> Text(stringResource(R.string.starred_empty), Modifier.padding(24.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                items(found, key = { it.row.account.id + "/" + it.message.chatId + "/" + it.message.id }) { hit ->
                    MessageHitRow(hit) { dismiss(); open(hit.row.key, hit.message.id) }
                }
            }
        }
    }
}

/** A code that opens a chat with this account in any phone's camera. It only holds the phone number. */
@Composable
internal fun MyCodeSheet(numbers: List<Pair<String, String>>, dismiss: () -> Unit) {
    ModalBottomSheet(dismiss, sheetState = rememberListSheet()) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
            Text(stringResource(R.string.my_code_title), style = MaterialTheme.typography.titleLargeEmphasized)
            Text(stringResource(if (numbers.isEmpty()) R.string.my_code_offline else R.string.my_code_hint),
                textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            for ((name, number) in numbers) {
                val image by produceState<Bitmap?>(null, number) {
                    value = withContext(Dispatchers.Default) { renderCode("https://wa.me/$number") }
                }
                Text("$name · +$number", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                Box(Modifier.widthIn(max = 280.dp).fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.extraLarge)) {
                    image?.let { Image(it.asImageBitmap(), stringResource(R.string.my_code_title), Modifier.fillMaxSize()) }
                }
            }
        }
    }
}

@Composable
private fun SheetTitle(title: Int) {
    Text(stringResource(title), Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLargeEmphasized)
}
