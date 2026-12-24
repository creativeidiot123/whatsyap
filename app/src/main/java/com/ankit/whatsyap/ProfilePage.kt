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
    openSettings: () -> Unit, settings: AccountSettings, visible: Boolean,
) {
    val profiles by settings.profiles.state.collectAsStateWithLifecycle()
    val saves by settings.saves.collectAsStateWithLifecycle()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = visible && lifecycle == Lifecycle.State.RESUMED
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.nav_you), Modifier.weight(1f), style = MaterialTheme.typography.displaySmallEmphasized)
            Box {
                HomeHeaderButton({ menu = true }, stringResource(R.string.home_menu)) {
                    Icon(Icons.Rounded.MoreVert, null)
                }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.ui_home_accounts)) }, { menu = false; picker() },
                        leadingIcon = { Icon(Icons.Rounded.ManageAccounts, null) })
                    DropdownMenuItem({ Text(stringResource(R.string.storage_title)) }, { menu = false; storage() },
                        leadingIcon = { Icon(Icons.Rounded.DataUsage, null) })
                    DropdownMenuItem({ Text(stringResource(R.string.nav_settings)) }, { menu = false; openSettings() },
                        leadingIcon = { Icon(Icons.Rounded.Settings, null) })
                }
            }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 106.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (accounts.isEmpty()) {
                FilledTonalButton(picker, Modifier.fillMaxWidth()) { Text(stringResource(R.string.link_title)) }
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
                    ProfileCard(state, profile?.identity, profile)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ProfileCard(state: AccountState, identity: ProfileIdentity?, profile: AccountProfile?) {
    val photo = profile?.photo
    var expanded by remember(state.account.id, photo) { mutableStateOf(false) }
    if (expanded && photo != null) {
        val close = { expanded = false }
        ProfilePhotoDialog(close) { ZoomablePhoto(photo, close, {}) }
    }
    val number = identity?.number.orEmpty()
    val name = identity?.name.orEmpty().ifBlank { state.account.label }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (photo == null) Avatar(name, 112) else {
                Image(photo.asImageBitmap(), stringResource(R.string.wa_photo),
                    Modifier.size(112.dp).clip(CircleShape).clickable { expanded = true },
                    contentScale = ContentScale.Crop)
            }
            Text(name, style = MaterialTheme.typography.headlineSmallEmphasized.copy(textDirection = TextDirection.Content), textAlign = TextAlign.Center)
            if (number.isNotBlank()) Text("+$number", style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr))
            if (name != state.account.label) Text(state.account.label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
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
