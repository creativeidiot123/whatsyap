package com.ankit.whatsyap

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException

@Composable
private fun size(bytes: Long) = android.text.format.Formatter.formatShortFileSize(LocalContext.current, bytes)

@Composable
private fun limitLabel(mb: Int) = stringResource(if (mb < 1024) R.string.storage_mb else R.string.storage_gb,
    if (mb < 1024) mb else mb / 1024)

@Composable
private fun Setting(label: String, value: String? = null, action: () -> Unit) {
    ListItem(content = { Text(label) },
        supportingContent = value?.let { { Text(it) } },
        trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.padding(vertical = 1.dp).clip(RoundedCornerShape(14.dp)).clickable(onClick = action))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StorageSheet(model: InboxModel, accounts: List<AccountState>, close: () -> Unit) {
    val revision by model.storageChanges.collectAsStateWithLifecycle()
    val owners = accounts.map { it.account.id }
    var details by rememberSaveable { mutableStateOf(false) }
    var selected by remember(owners) { mutableStateOf<ChatUsage?>(null) }
    var clear by remember(owners) { mutableStateOf(false) }
    var retention by remember(owners) { mutableStateOf(false) }
    var limit by rememberSaveable { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var usage by remember(owners, details) { mutableStateOf<StorageUsage?>(null) }
    LaunchedEffect(owners, details, revision, retry) {
        failed = false
        try {
            val result = model.storage(details)
            usage = result
            // A refresh must never turn a one-chat confirmation into a global action.
            selected = selected?.let { old -> result.chats.find { it.key == old.key } ?: old.copy(bytes = 0) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    fun back() {
        when {
            selected != null -> selected = null
            details -> details = false
            else -> close()
        }
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        BackHandler(details) { back() }
        val chat = selected
        val data = usage
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (details) IconButton({ back() }, shapes = IconButtonDefaults.shapes()) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.full_screen_status_viewer_back))
            }
            Text(chat?.title ?: stringResource(if (details) R.string.storage_manage else R.string.storage_title),
                style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            IconButton(close, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) }
        }
        when {
            failed -> TextButton({ retry++ }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.media_retry)) }
            data == null -> LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            else -> LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp)) {
                item {
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer).padding(20.dp)) {
                        val ink = MaterialTheme.colorScheme.onPrimaryContainer
                        Text(chat?.account?.label ?: stringResource(R.string.storage_cached), color = ink)
                        Text(size(chat?.bytes ?: data.bytes), style = MaterialTheme.typography.displaySmall, color = ink)
                        if (chat == null) {
                            Spacer(Modifier.height(12.dp))
                            val fraction = (data.bytes / (data.limit * 1048576f)).coerceIn(0f, 1f)
                            LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth(), color = ink)
                            if (fraction == 1f) Text(stringResource(R.string.storage_paused), color = ink)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
                if (!details) item {
                    Setting(stringResource(R.string.storage_manage)) { details = true }
                    ListItem(content = { Text(stringResource(R.string.storage_wifi)) },
                        supportingContent = { Text(stringResource(R.string.storage_mobile)) },
                        trailingContent = { Switch(data.wifi, null) },
                        modifier = Modifier.toggleable(data.wifi, role = Role.Switch, onValueChange = model::setWifi))
                    Setting(stringResource(R.string.storage_limit), limitLabel(data.limit)) { limit = true }
                }
                if (chat != null || !details) item {
                    Setting(stringResource(R.string.media_retention),
                        if (chat == null) stringResource(R.string.media_days, data.defaultDays) else null) { retention = true }
                }
                if (details && chat == null) {
                    items(data.kinds.entries.toList()) { (kind, bytes) ->
                        ListItem(content = { Text(kind.title()) }, trailingContent = { Text(size(bytes)) })
                    }
                    val other = data.bytes - data.kinds.values.sum()
                    if (other > 0) item {
                        ListItem(content = { Text(stringResource(R.string.storage_other)) },
                            trailingContent = { Text(size(other)) })
                    }
                    items(data.chats, key = { MediaCache.key(it.account.id, it.key.chatId) }, contentType = { "chat" }) { row ->
                        ListItem(content = { Text(row.title) }, supportingContent = { Text(row.account.label) },
                            leadingContent = { Box(Modifier.size(14.dp).background(
                                accountColor(row.account) ?: MaterialTheme.colorScheme.outline, CircleShape)) },
                            trailingContent = { Text(size(row.bytes)) }, modifier = Modifier.clickable { selected = row })
                    }
                }
                item {
                    TextButton({ clear = true }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.storage_clear), color = MaterialTheme.colorScheme.error) }
                    Text(stringResource(R.string.storage_private), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (limit) AlertDialog(onDismissRequest = { limit = false },
            title = { Text(stringResource(R.string.storage_limit)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.storage_limit_info))
                    MediaCache.limits.forEach { mb ->
                        Row(Modifier.fillMaxWidth().clickable { model.setLimit(mb); limit = false }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(data?.limit == mb, null)
                            Spacer(Modifier.width(10.dp))
                            Text(limitLabel(mb))
                        }
                    }
                }
            }, confirmButton = { TextButton({ limit = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(android.R.string.cancel)) } })
        if (retention) RetentionDialog(chat?.key, model::retention, model::keepDownloads) { retention = false }
        if (clear) AlertDialog(onDismissRequest = { clear = false },
            title = { Text(stringResource(R.string.storage_clear)) },
            text = { Text(stringResource(if (chat == null) R.string.storage_confirm else R.string.storage_confirm_chat)) },
            dismissButton = { TextButton({ clear = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(android.R.string.cancel)) } },
            confirmButton = { TextButton({ model.clearMedia(chat?.key); clear = false; selected = null }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.storage_clear), color = MaterialTheme.colorScheme.error)
            } })
    }
}

@Composable
internal fun RetentionDialog(
    key: ThreadKey?, read: suspend (ThreadKey?) -> Retention,
    save: (ThreadKey?, Int?) -> Unit, close: () -> Unit,
) {
    val initial by produceState<Retention?>(null, key) { value = read(key) }
    val policy = initial ?: return
    var choice by rememberSaveable { mutableIntStateOf(policy.override ?: if (key == null) policy.default else 0) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val value = if (choice == 0) policy.default else choice
    val shorter = value < (policy.override ?: policy.default)
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.media_retention)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (confirm) Text(stringResource(R.string.storage_shorter, value))
                else {
                    Text(stringResource(if (key == null) R.string.storage_default_info else R.string.media_days_info))
                    if (key != null) FilterChip(choice == 0, { choice = 0 },
                        label = { Text(stringResource(R.string.storage_default, policy.default)) })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (n in listOf(1, 2, 3, 7, 14, 30))
                            FilterChip(choice == n, { choice = n }, label = { Text(n.toString()) })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton({ choice = value - 1 }, shapes = ButtonDefaults.shapes(), enabled = value > 1) { Text("−") }
                        Text(stringResource(R.string.media_days, value), Modifier.weight(1f).padding(horizontal = 10.dp))
                        OutlinedButton({ choice = value + 1 }, shapes = ButtonDefaults.shapes(), enabled = value < 30) { Text("+") }
                    }
                }
            }
        },
        dismissButton = { TextButton(close, shapes = ButtonDefaults.shapes()) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = { TextButton({
            if (shorter && !confirm) confirm = true else { save(key, choice.takeIf { it > 0 }); close() }
        }, shapes = ButtonDefaults.shapes()) { Text(stringResource(android.R.string.ok)) } })
}
