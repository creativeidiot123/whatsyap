package com.ankit.whatsyap

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ProfilePage(
    accounts: List<AccountState>, selected: String?, picker: () -> Unit, storage: () -> Unit,
    prefs: AppPrefs, change: PrefChanges, openAccount: (String) -> Unit, tool: (HomeTool) -> Unit,
    settings: AccountSettings, visible: Boolean,
) {
    val profiles by settings.profiles.state.collectAsStateWithLifecycle()
    val saves by settings.saves.collectAsStateWithLifecycle()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = visible && lifecycle == Lifecycle.State.RESUMED
    Column(Modifier.fillMaxSize().readable().padding(horizontal = 16.dp)) {
        Text(stringResource(R.string.nav_you), Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.displaySmallEmphasized)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 106.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (accounts.isEmpty()) {
                FilledTonalButton(picker, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.link_title)) }
            }
            accounts.filter { selected == null || it.account.id == selected }.forEach { state ->
                val id = state.account.id
                key(id) {
                    val saving = saves[id]?.result == SaveResult.Saving
                    LaunchedEffect(active, state.online, saving) {
                        if (active && state.online && !saving) {
                            settings.identity(id)?.let { settings.profiles.refresh(id, it) }
                        }
                    }
                    val profile = profiles[id]
                    ProfileCard(state, profile?.identity, profile) { openAccount(id) }
                }
            }
            if (accounts.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SettingsRow(Icons.Rounded.Star, stringResource(R.string.starred_title), null) { tool(HomeTool.Starred) }
                SettingsRow(Icons.Rounded.QrCode2, stringResource(R.string.my_code_title), null) { tool(HomeTool.MyCode) }
            }
            SettingsList(accounts, prefs, picker, storage, change, openAccount)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ProfileCard(state: AccountState, identity: ProfileIdentity?, profile: AccountProfile?, edit: (() -> Unit)? = null) {
    val photo = profile?.photo
    var expanded by remember(state.account.id, photo) { mutableStateOf(false) }
    if (expanded && photo != null) {
        val close = { expanded = false }
        ProfilePhotoDialog(close) { ZoomablePhoto(photo, close, {}) }
    }
    val number = identity?.number.orEmpty()
    val name = identity?.name.orEmpty().ifBlank { state.account.label }
    val shape = MaterialTheme.shapes.extraLarge
    Surface(if (edit == null) Modifier else Modifier.clip(shape).clickable(onClick = edit), shape,
        MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (photo == null) Avatar(name, 112) else {
                Image(photo.asImageBitmap(), stringResource(R.string.wa_photo),
                    Modifier.size(112.dp).clip(CircleShape).clickable { expanded = true },
                    contentScale = ContentScale.Crop)
            }
            Text(name, style = MaterialTheme.typography.headlineSmallEmphasized.copy(textDirection = TextDirection.Content), textAlign = TextAlign.Center)
            if (number.isNotBlank()) Text("+$number", style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr))
            profile?.about?.takeIf { it.isNotBlank() }?.let { about ->
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                Text(stringResource(R.string.wa_about), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
                Text(about, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content), textAlign = TextAlign.Center)
            }
            if (!state.online) Text(stringResource(R.string.home_offline))
        }
    }
}
