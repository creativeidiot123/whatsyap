@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package com.ankit.whatsyap

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.location.LocationManagerCompat
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.*

@Composable
internal fun ToolSheet(title: Int, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = LocalWaColors.current.elevatedBar) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.headlineSmallEmphasized)
            content()
        }
    }
}

@Composable
internal fun SheetAction(label: Int, enabled: Boolean, onClick: () -> Unit) =
    Button(onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = enabled, shapes = ButtonDefaults.shapes()) { Text(stringResource(label)) }

// ---- Where we are, without Google services

private val PLACE_ACCESS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

@Composable
internal fun PlaceSheet(dismiss: () -> Unit, send: (String) -> Unit) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(PLACE_ACCESS.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) }
    var asked by remember { mutableStateOf(allowed) }
    var attempt by remember { mutableIntStateOf(0) }
    var place by remember { mutableStateOf<Location?>(null) }
    var searching by remember { mutableStateOf(true) }
    val name = rememberTextFieldState()
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        allowed = result.values.any { it }
        asked = true
    }
    LaunchedEffect(allowed, attempt) {
        if (!allowed) return@LaunchedEffect ask.launch(PLACE_ACCESS)
        searching = true
        place = findPlace(context)
        searching = false
    }
    ToolSheet(R.string.place_title, dismiss) {
        val found = place
        when {
            found != null -> {
                Text(stringResource(R.string.place_found, found.accuracy.toInt().coerceAtLeast(1)), color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(name, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.place_name)) },
                    inputTransformation = InputTransformation.maxLengthReject(100), lineLimits = TextFieldLineLimits.SingleLine,
                    shape = RoundedCornerShape(WhatsYapRadius.Large))
            }
            asked && (!allowed || !searching) -> {
                Text(stringResource(R.string.place_off), color = MaterialTheme.colorScheme.error)
                TextButton({ attempt++ }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.link_retry)) }
            }
            else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LoadingIndicator()
                Text(stringResource(R.string.place_finding))
            }
        }
        SheetAction(R.string.place_title, found != null) { found?.let { send(placeNote(it.latitude, it.longitude, name.text.toString())) } }
    }
}

internal fun placeNote(latitude: Double, longitude: Double, name: String) =
    "location\n" + "%.6f,%.6f".format(Locale.ROOT, latitude, longitude) + "\n" + name.replace('\n', ' ').trim()

/** The first good answer of any source. A recent known place is better than nothing. */
@android.annotation.SuppressLint("MissingPermission")
private suspend fun findPlace(context: Context): Location? {
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    val sources = buildList {
        if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
        add(LocationManager.GPS_PROVIDER)
        add(LocationManager.NETWORK_PROVIDER)
    }.filter { it in manager.allProviders && manager.isProviderEnabled(it) }
    suspend fun ask(source: String): Location? = suspendCancellableCoroutine { waiting ->
        val stop = CancellationSignal()
        waiting.invokeOnCancellation { stop.cancel() }
        try {
            LocationManagerCompat.getCurrentLocation(manager, source, stop, androidx.core.content.ContextCompat.getMainExecutor(context)) { if (waiting.isActive) waiting.resume(it) }
        } catch (_: SecurityException) { waiting.resume(null) } // Approximate access can't use every source.
    }
    val fresh = withTimeoutOrNull(20_000) {
        firstAnswer(sources, ::ask)
    }
    return fresh ?: sources.mapNotNull { source -> try { manager.getLastKnownLocation(source) } catch (_: SecurityException) { null } }
        .filter { SystemClock.now() - it.time < 5 * 60_000L }.maxByOrNull { it.time }
}

private suspend fun firstAnswer(sources: List<String>, ask: suspend (String) -> Location?): Location? = coroutineScope {
    val answers = kotlinx.coroutines.channels.Channel<Location?>(sources.size.coerceAtLeast(1))
    val jobs = sources.map { launch { answers.send(ask(it)) } }
    try {
        repeat(sources.size) { answers.receive()?.let { return@coroutineScope it } }
        null
    } finally { jobs.forEach { it.cancel() } }
}

// ---- Contact cards

private const val MAX_CARDS = 10

internal fun contactNote(people: List<Pair<String, String>>) =
    "contact\n" + people.take(MAX_CARDS).joinToString("\n") { (name, phone) -> name.replace('\n', ' ').trim() + "\n" + phone }

@Composable
internal fun ContactsSheet(state: AccountState, dismiss: () -> Unit, send: (String) -> Unit) {
    val context = LocalContext.current
    val term = rememberTextFieldState()
    val query = term.text.toString()
    val chosen = rememberSaveable(saver = listSaver<SnapshotStateMap<String, String>, String>(
        { map -> map.flatMap { listOf(it.key, it.value) } }, { raw -> mutableStateMapOf(*raw.chunked(2) { it[0] to it[1] }.toTypedArray()) },
    )) { mutableStateMapOf() } // Number to name.
    var noNumber by remember { mutableStateOf(false) }
    val people = remember(state.contacts, state.summaries, query) {
        contactPickerItems(listOf(state), null, query).mapNotNull { item ->
            item.phone?.let(::internationalNumber)?.let { it to item.displayName }
        }.distinctBy { it.first }
    }
    // The system picker gives access to the one chosen contact only.
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        val found = runCatching {
            context.contentResolver.query(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NORMALIZED_NUMBER, Phone.NUMBER), null, null, null)?.use {
                if (!it.moveToFirst()) null else {
                    val number = (it.getString(1) ?: it.getString(2)).orEmpty().filter { c -> c.isDigit() || c == '+' }
                    internationalNumber(number)?.let { phone -> phone to (it.getString(0)?.ifBlank { null } ?: phone) }
                }
            }
        }.getOrNull()
        noNumber = found == null
        if (found != null && chosen.size < MAX_CARDS) chosen[found.first] = found.second
    }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = LocalWaColors.current.elevatedBar) {
        Column(Modifier.fillMaxWidth().imePadding().padding(start = 20.dp, end = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.contacts_send_title), style = MaterialTheme.typography.headlineSmallEmphasized)
            OutlinedTextField(term, Modifier.fillMaxWidth(), shape = CircleShape, lineLimits = TextFieldLineLimits.SingleLine,
                leadingIcon = { Icon(Icons.Rounded.Search, null) }, placeholder = { Text(stringResource(R.string.ui_home_appearance_search)) })
            if (noNumber) Text(stringResource(R.string.contacts_no_number), color = MaterialTheme.colorScheme.error)
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                item {
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(WhatsYapRadius.Large)).clickable {
                        noNumber = false
                        optionalWork("contact picker") { pick.launch(Intent(Intent.ACTION_PICK, Phone.CONTENT_URI)) }
                    }.heightIn(min = 56.dp).padding(horizontal = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Contacts, null, Modifier.size(40.dp).padding(8.dp), tint = MaterialTheme.colorScheme.primary)
                        Text(stringResource(R.string.contacts_from_phone))
                    }
                }
                val extra = chosen.entries.filter { (phone, _) -> people.none { it.first == phone } }.map { it.key to it.value }
                items(extra + people, key = { it.first }, contentType = { "person" }) { (phone, name) ->
                    val on = phone in chosen
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(WhatsYapRadius.Large))
                        .toggleable(on, enabled = on || chosen.size < MAX_CARDS, role = Role.Checkbox) {
                            if (it) chosen[phone] = name else chosen.remove(phone)
                        }.heightIn(min = 56.dp).padding(horizontal = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Avatar(name, 40)
                        Column(Modifier.weight(1f)) {
                            Text(name, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Text(phone, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Checkbox(on, null)
                    }
                }
            }
            SheetAction(R.string.contacts_send_title, chosen.isNotEmpty()) { send(contactNote(chosen.map { it.value to it.key })) }
        }
    }
}

// ---- Polls

private const val MAX_OPTIONS = 12

@Composable
internal fun PollSheet(dismiss: () -> Unit, send: (String) -> Unit) {
    val question = rememberTextFieldState()
    val options = rememberSaveable(saver = listSaver<SnapshotStateList<TextFieldState>, String>(
        { list -> list.map { it.text.toString() } }, { raw -> raw.map { TextFieldState(it) }.toMutableStateList() },
    )) { mutableStateListOf(TextFieldState(), TextFieldState()) }
    var many by rememberSaveable { mutableStateOf(false) }
    val names = options.map { it.text.toString().trim() }.filter { it.isNotEmpty() }
    val note = pollNote(question.text.toString(), names, single = !many)
    // There is always one empty line to write the next option in.
    LaunchedEffect(options.last().text.isNotBlank()) {
        if (options.last().text.isNotBlank() && options.size < MAX_OPTIONS) options += TextFieldState()
    }
    ToolSheet(R.string.poll_create, dismiss) {
        OutlinedTextField(question, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.poll_question)) },
            inputTransformation = InputTransformation.maxLengthReject(255), lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
            shape = RoundedCornerShape(WhatsYapRadius.Large))
        options.forEachIndexed { index, option ->
            OutlinedTextField(option, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.poll_option, index + 1)) },
                inputTransformation = InputTransformation.maxLengthReject(100), lineLimits = TextFieldLineLimits.SingleLine,
                shape = RoundedCornerShape(WhatsYapRadius.Large))
        }
        if (names.distinct().size != names.size) Text(stringResource(R.string.poll_same), color = MaterialTheme.colorScheme.error)
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(WhatsYapRadius.Large)).toggleable(many, role = Role.Switch) { many = it }
            .heightIn(min = 56.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Text(stringResource(R.string.poll_allow_many), Modifier.weight(1f))
            Switch(many, null)
        }
        SheetAction(R.string.poll_create, note != null) { note?.let(send) }
    }
}
