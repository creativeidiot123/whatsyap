package com.ankit.whatsyap

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SettingsPage(
    accounts: List<AccountState>,
    prefs: AppPrefs,
    onOpenPicker: () -> Unit,
    onOpenStorage: () -> Unit,
    onSetTheme: (AppThemePreference) -> Unit,
    onSetHaptics: (Boolean) -> Unit,
    onSetAlertText: (Boolean) -> Unit,
    settings: AccountSettings,
    back: () -> Unit,
) {
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    val owner = accounts.firstOrNull { it.account.id == target }
    if (owner != null) {
        BackHandler { target = null }
        key(owner.account.id) { WhatsAppSettings(owner, settings) { target = null } }
        return
    }
    if (target != null) LaunchedEffect(target) { target = null }
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var showThemeDialog by rememberSaveable { mutableStateOf(false) }
    var showAboutDialog by rememberSaveable { mutableStateOf(false) }
    var whatsappMissing by rememberSaveable { mutableStateOf(false) }
    var whatsappChooser by remember { mutableStateOf<List<WhatsAppApp>?>(null) }

    var notificationsAllowed by remember { mutableStateOf(areNotificationsAllowed(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationsAllowed = areNotificationsAllowed(context)
    }
    val requestNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsAllowed = areNotificationsAllowed(context)
    }

    val currentLocale = LocalConfiguration.current.locales[0]
    val languageLabel = remember(currentLocale) {
        currentLocale.getDisplayName(currentLocale).replaceFirstChar { it.uppercase(currentLocale) }
    }

    fun openOfficialWhatsApp() {
        val installed = installedWhatsAppApps(context)
        when {
            installed.isEmpty() -> whatsappMissing = true
            installed.size == 1 -> launchOfficialApp(context, installed.single())
            else -> whatsappChooser = installed
        }
    }

    Column(Modifier.fillMaxSize()) {
        SettingsHeader(R.string.nav_settings, back)
        Column(
            Modifier.fillMaxSize()
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(scheme.surface)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (accounts.isNotEmpty()) {
                Text(stringResource(R.string.wa_settings), style = MaterialTheme.typography.titleMediumEmphasized)
                accounts.forEach { state ->
                    SettingsRow(Icons.Rounded.AccountCircle, state.account.label,
                        if (state.online) null else stringResource(R.string.home_offline)) {
                        target = state.account.id
                    }
                }
            }
            SettingsRow(Icons.Rounded.ManageAccounts, stringResource(R.string.ui_home_accounts), null, onOpenPicker)
            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.settings_section_general), style = MaterialTheme.typography.titleMediumEmphasized)
            Spacer(Modifier.height(4.dp))

            SettingsRow(
                icon = Icons.Rounded.Palette,
                title = stringResource(R.string.settings_appearance),
                subtitle = themeLabel(prefs.theme),
                onClick = { showThemeDialog = true },
            )
            SettingsRow(
                icon = Icons.Rounded.Notifications,
                title = stringResource(R.string.settings_notifications),
                subtitle = stringResource(
                    if (notificationsAllowed) R.string.settings_notifications_on else R.string.settings_notifications_off
                ),
                onClick = {
                    if (Build.VERSION.SDK_INT >= 33 && !notificationsAllowed) {
                        requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        openNotificationSettings(context)
                    }
                },
            )
            ListItem(
                content = { Text(stringResource(R.string.settings_alert_text)) },
                supportingContent = { Text(stringResource(R.string.settings_alert_text_desc)) },
                leadingContent = { Icon(Icons.Rounded.Visibility, null) },
                trailingContent = { Switch(checked = prefs.alertText, onCheckedChange = null) },
                colors = ListItemDefaults.colors(containerColor = scheme.surfaceContainer),
                modifier = Modifier.clip(RoundedCornerShape(16.dp))
                    .toggleable(prefs.alertText, role = Role.Switch, onValueChange = onSetAlertText),
            )
            SettingsRow(
                icon = Icons.Rounded.DataUsage,
                title = stringResource(R.string.storage_title),
                subtitle = null,
                onClick = onOpenStorage,
            )
            SettingsRow(
                icon = Icons.Rounded.Translate,
                title = stringResource(R.string.settings_language),
                subtitle = languageLabel,
                onClick = { openLanguageSettings(context) },
            )
            ListItem(
                content = { Text(stringResource(R.string.settings_haptics)) },
                supportingContent = { Text(stringResource(R.string.settings_haptics_desc)) },
                leadingContent = { Icon(Icons.Rounded.Vibration, null) },
                trailingContent = { Switch(checked = prefs.haptics, onCheckedChange = null) },
                colors = ListItemDefaults.colors(containerColor = scheme.surfaceContainer),
                modifier = Modifier.clip(RoundedCornerShape(16.dp))
                    .toggleable(prefs.haptics, role = Role.Switch, onValueChange = onSetHaptics),
            )
            SettingsRow(
                icon = Icons.AutoMirrored.Rounded.OpenInNew,
                title = stringResource(R.string.settings_open_whatsapp),
                subtitle = stringResource(R.string.settings_open_whatsapp_desc),
                onClick = ::openOfficialWhatsApp,
            )
            SettingsRow(
                icon = Icons.Rounded.Info,
                title = stringResource(R.string.settings_about),
                subtitle = stringResource(R.string.settings_version, appVersionName(context)),
                onClick = { showAboutDialog = true },
            )
        }
    }

    if (showThemeDialog) {
        ThemePickerDialog(
            current = prefs.theme,
            onSelect = { onSetTheme(it); showThemeDialog = false },
            onDismiss = { showThemeDialog = false },
        )
    }

    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            title = { Text(stringResource(R.string.settings_about)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.settings_version, appVersionName(context)),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        stringResource(R.string.settings_about_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showAboutDialog = false }) {
                    Text(stringResource(R.string.common_ok))
                }
            },
        )
    }

    whatsappChooser?.let { options ->
        AlertDialog(
            onDismissRequest = { whatsappChooser = null },
            title = { Text(stringResource(R.string.call_choose_app)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.forEach { app ->
                        OutlinedButton(
                            onClick = {
                                whatsappChooser = null
                                launchOfficialApp(context, app)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(app.displayName)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { whatsappChooser = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    if (whatsappMissing) {
        AlertDialog(
            onDismissRequest = { whatsappMissing = false },
            text = { Text(stringResource(R.string.call_whatsapp_missing)) },
            confirmButton = {
                TextButton(onClick = { whatsappMissing = false }) {
                    Text(stringResource(R.string.common_ok))
                }
            },
        )
    }
}

@Composable
internal fun SettingsHeader(title: Int, back: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.full_screen_status_viewer_back))
        }
        Text(stringResource(title), style = MaterialTheme.typography.headlineSmall)
    }
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
) {
    ListItem(
        content = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = subtitle?.let { { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
        leadingContent = { Icon(icon, null) },
        trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick),
    )
}

private fun areNotificationsAllowed(context: Context): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java)
    val channelOk = manager?.areNotificationsEnabled() != false
    if (Build.VERSION.SDK_INT < 33) return channelOk
    return channelOk && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}

private fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    }
    try { context.startActivity(intent) } catch (_: Exception) { }
}

private fun openLanguageSettings(context: Context) {
    val intent = if (Build.VERSION.SDK_INT >= 33) {
        Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null))
    } else {
        Intent(Settings.ACTION_LOCALE_SETTINGS)
    }
    try { context.startActivity(intent) } catch (_: Exception) { }
}

private fun launchOfficialApp(context: Context, app: WhatsAppApp) {
    val launch = context.packageManager.getLaunchIntentForPackage(app.packageName) ?: return
    try { context.startActivity(launch) } catch (_: Exception) { }
}

private fun appVersionName(context: Context): String = try {
    @Suppress("DEPRECATION")
    context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty().ifBlank { "2.0.0" }
} catch (_: Exception) {
    "2.0.0"
}
