@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import androidx.compose.animation.AnimatedVisibility
import android.app.Application
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch

private val titles = mapOf(
    "photo" to R.string.wa_photo, "name" to R.string.wa_name, "about" to R.string.wa_about,
    "last" to R.string.wa_last, "online" to R.string.wa_online, "profile" to R.string.wa_photo,
    "status" to R.string.wa_about, "groupadd" to R.string.wa_groups,
    "blocked" to R.string.wa_blocked, "previews" to R.string.wa_previews, "timer" to R.string.wa_timer,
    "calladd" to R.string.wa_calls, "messages" to R.string.wa_messages, "defense" to R.string.wa_defense,
)

private val labels = mapOf(
    "all" to R.string.wa_everyone, "contacts" to R.string.wa_contacts, "none" to R.string.wa_nobody,
    "match_last_seen" to R.string.wa_match, "contact_blacklist" to R.string.wa_except,
    "known" to R.string.wa_known, "off" to R.string.wa_off, "on" to R.string.wa_on,
    "on_standard" to R.string.wa_standard, "0" to R.string.wa_off, "86400" to R.string.wa_day,
    "604800" to R.string.wa_week, "7776000" to R.string.wa_quarter,
)

@Composable
internal fun WhatsAppSettings(state: AccountState, settings: AccountSettings, back: () -> Unit) {
    val id = state.account.id
    val profiles by settings.profiles.state.collectAsStateWithLifecycle()
    val profile = profiles[id]
    val saves by settings.saves.collectAsStateWithLifecycle()
    val saveState = saves[id] ?: SettingsSaveState()
    val result = saveState.result
    val busy = result == SaveResult.Saving
    var identity by remember { mutableStateOf<ProfileIdentity?>(null) }
    var privacy by remember { mutableStateOf<Map<String, String>?>(null) }
    var loading by remember { mutableStateOf(state.online) }
    var retry by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<String?>(null) }
    var pickingPhoto by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.online, busy, retry) {
        if (!state.online) {
            editing = null
            pickingPhoto = false
            identity = null
        } else if (!busy) {
            identity = settings.identity(id)?.also { settings.profiles.refresh(id, it) }
        }
    }
    LaunchedEffect(state.online, saveState.privacyVersion, retry) {
        privacy = null
        loading = state.online
        if (state.online) {
            privacy = settings.privacy(id)
            loading = false
        }
    }

    @Composable fun section(title: Int) {
        Text(stringResource(title), Modifier.padding(top = 16.dp, bottom = 4.dp),
            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    }
    @Composable fun row(key: String) {
        val current = privacy?.get(key)
        // While the values are on their way each row already stands in its place, without its second line filled in.
        val waiting = loading && current == null && key in privacyOptions
        if (key in privacyOptions && current == null && !waiting) return
        val hint = when (key) {
            "name" -> identity?.name?.takeIf { it.isNotBlank() }
            else -> current?.let { stringResource(labels.getValue(it)) }
        }
        ListItem(
            content = { Text(stringResource(titles.getValue(key))) },
            supportingContent = (hint ?: " ".takeIf { waiting || loading && (key == "name" || key == "timer") })?.let { { Text(it) } },
            trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable(enabled = !busy && !waiting && identity != null) {
                settings.dismiss(id)
                if (key == "photo") pickingPhoto = true else editing = key
            },
        )
    }

    Column(Modifier.fillMaxSize()) {
        SettingsHeader(R.string.wa_settings, back)
        if (busy || loading) LinearWavyProgressIndicator(Modifier.fillMaxWidth().noRoom())
        val done = result.takeUnless { busy }
        var shown by remember { mutableStateOf(done) } // Stays while the line closes.
        if (done != null) SideEffect { shown = done }
        AnimatedVisibility(done != null, enter = unfold(), exit = fold()) {
            TextButton({ settings.dismiss(id) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if ((done ?: shown) == SaveResult.Saved) R.string.wa_saved else R.string.wa_unknown))
            }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).readable().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ProfileCard(state, identity ?: profile?.identity, profile)
            if (state.online) {
                section(R.string.wa_profile)
                row("photo")
                row("name")
                row("about")
                section(R.string.wa_privacy)
                if (!loading && (privacy.isNullOrEmpty() || identity == null)) {
                    TextButton({ retry++ }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.wa_retry)) }
                }
                row("last")
                row("online")
                row("profile")
                row("status")
                row("groupadd")
                row("blocked")
                row("previews")
                section(R.string.wa_disappearing)
                row("timer")
                val advanced = listOf("calladd", "messages", "defense")
                if (advanced.any { privacy?.containsKey(it) == true }) {
                    section(R.string.wa_advanced)
                    advanced.forEach { row(it) }
                }
            }
        }
    }
    val key = if (pickingPhoto) "photo" else editing ?: return
    if (!state.online) return
    val close = { editing = null; pickingPhoto = false }
    val save: (String, String, ByteArray) -> Unit = { action, value, bytes ->
        close()
        settings.save(id, action, value, bytes)
    }
    val title = stringResource(titles.getValue(key))
    val number = identity?.number.orEmpty()
    val account = if (number.isEmpty()) state.account.label else "${state.account.label} · +$number"
    when (key) {
        "blocked" -> BlockedContacts(state, settings, account, close, save)
        "photo" -> ProfilePhoto(account, close, save)
        else -> {
            val current = when (key) {
                "name" -> identity?.name
                "about" -> profile?.about
                else -> privacy?.get(key)
            }
            val field = remember(key) { TextFieldState(current.orEmpty()) }
            var selected by remember(key) { mutableStateOf(current.orEmpty()) }
            val options = when (key) {
                "timer" -> timerOptions
                "previews" -> previewOptions
                else -> privacyOptions[key]
            }
            val choice = if (options == null) field.text.toString() else selected
            val valid = validSetting(key, choice.trim())
            AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(account)
                    if (options == null) {
                        OutlinedTextField(state = field, lineLimits = TextFieldLineLimits.SingleLine,
                            label = { Text(title) }, isError = choice.isNotEmpty() && !valid)
                    } else {
                        if (current == "contact_blacklist") Text(stringResource(R.string.wa_except))
                        options.forEach { value ->
                            Row(Modifier.fillMaxWidth().selectable(choice == value, role = Role.RadioButton) {
                                selected = value
                            }.heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(choice == value, null)
                                Spacer(Modifier.width(10.dp))
                                Text(stringResource(labels.getValue(value)))
                            }
                        }
                    }
                }
            }, confirmButton = {
                TextButton({ save(key, choice.trim(), byteArrayOf()) }, shapes = ButtonDefaults.shapes(), enabled = valid && choice.trim() != current) {
                    Text(stringResource(R.string.account_save))
                }
            }, dismissButton = { CancelButton(close) })
        }
    }
}

@Composable
private fun CancelButton(close: () -> Unit) {
    TextButton(close, shapes = ButtonDefaults.shapes()) { Text(stringResource(android.R.string.cancel)) }
}

@Composable
private fun ProfilePhoto(account: String, close: () -> Unit, save: (String, String, ByteArray) -> Unit) {
    val scope = rememberCoroutineScope()
    val app = LocalContext.current.applicationContext as Application
    var draft by remember { mutableStateOf<ProfilePhotoDraft?>(null) }
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            loading = true
            draft = prepareProfilePhoto(app, uri)
            failed = draft == null
            loading = false
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.wa_photo)) }, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(account)
            if (remove) Text(stringResource(R.string.wa_remove)) else {
                if (loading) LoadingIndicator()
                if (failed) Text(stringResource(R.string.wa_bad_photo))
                draft?.let { Image(it.preview.asImageBitmap(), stringResource(R.string.wa_photo), Modifier.size(192.dp).clip(CircleShape)) }
                FilledTonalButton({ picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.fillMaxWidth(), enabled = !loading) { Text(stringResource(R.string.wa_choose)) }
                TextButton({ remove = true }, shapes = ButtonDefaults.shapes(), enabled = !loading) {
                    Text(stringResource(R.string.link_remove), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }, confirmButton = {
        TextButton({
            if (remove) save("remove_photo", "", byteArrayOf()) else draft?.let { save("photo", "", it.bytes) }
        }, shapes = ButtonDefaults.shapes(), enabled = !loading && (remove || draft != null)) {
            Text(stringResource(if (remove) R.string.link_remove else R.string.account_save))
        }
    }, dismissButton = { CancelButton(close) })
}

@Composable
private fun BlockedContacts(state: AccountState, settings: AccountSettings, account: String,
    close: () -> Unit, save: (String, String, ByteArray) -> Unit) {
    var blocked by remember { mutableStateOf<List<String>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var retry by remember { mutableIntStateOf(0) }
    var adding by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(retry) {
        loading = true
        blocked = settings.blocked(state.account.id)
        loading = false
    }
    val people = remember(blocked, adding, state.contacts) {
        if (!adding) blocked.orEmpty() else {
            val excluded = blocked.orEmpty().mapTo(hashSetOf(), state.contacts::canonicalKey)
            state.contacts.all.filter { it.saved && isPersonJid(it.id) && state.contacts.canonicalKey(it.id) !in excluded }
                .map { it.id }
        }
    }
    val action = if (adding) R.string.wa_block else R.string.wa_unblock
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.wa_blocked)) }, text = {
        Column {
            Text(account)
            val jid = target
            when {
                loading -> LoadingIndicator()
                blocked == null -> TextButton({ retry++ }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.link_retry)) }
                jid != null -> Text(state.contacts.displaySender(jid), style = MaterialTheme.typography.titleLarge)
                else -> {
                    TextButton({ adding = !adding }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(if (adding) R.string.wa_blocked else R.string.wa_block))
                    }
                    if (people.isEmpty()) Text(stringResource(if (adding) R.string.contacts_empty else R.string.wa_empty))
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(people) { person ->
                            TextButton({ target = person }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
                                Text(state.contacts.displaySender(person))
                            }
                        }
                    }
                }
            }
        }
    }, confirmButton = {
        target?.let { person ->
            TextButton({ save(if (adding) "block" else "unblock", person, byteArrayOf()) }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(action))
            }
        }
    }, dismissButton = { CancelButton(close) })
}
