package com.ankit.whatsyap

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppThemePreference(val key: String) {
    SYSTEM("system"),
    LIGHT("light"),
    AMOLED("amoled"),
    NOIR_GOLD("noir_gold");

    companion object {
        fun fromKey(value: String?): AppThemePreference =
            entries.firstOrNull { it.key == value } ?: SYSTEM
    }
}

data class AppPrefs(
    val theme: AppThemePreference = AppThemePreference.SYSTEM,
    val haptics: Boolean = true,
    val alertText: Boolean = true,
    val quietClosedChats: Boolean = true,
)

@Composable
internal fun AppThemePreference.resolveThemeMode(): WhatsYapThemeMode = when (this) {
    AppThemePreference.SYSTEM -> if (isSystemInDarkTheme()) WhatsYapThemeMode.NOIR_GOLD else WhatsYapThemeMode.LIGHT
    AppThemePreference.LIGHT -> WhatsYapThemeMode.LIGHT
    AppThemePreference.AMOLED -> WhatsYapThemeMode.AMOLED
    AppThemePreference.NOIR_GOLD -> WhatsYapThemeMode.NOIR_GOLD
}

internal class AppPreferencesStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<AppPrefs> = _state.asStateFlow()

    private fun read(): AppPrefs = AppPrefs(
        theme = AppThemePreference.fromKey(prefs.getString(KEY_THEME, null)),
        haptics = prefs.getBoolean(KEY_HAPTICS, true),
        alertText = prefs.getBoolean(KEY_ALERT_TEXT, true),
        quietClosedChats = prefs.getBoolean(KEY_QUIET_CLOSED, true),
    )

    fun setTheme(value: AppThemePreference) {
        prefs.edit().putString(KEY_THEME, value.key).apply()
        _state.value = _state.value.copy(theme = value)
    }

    fun setHaptics(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HAPTICS, enabled).apply()
        _state.value = _state.value.copy(haptics = enabled)
    }

    fun setAlertText(show: Boolean) {
        prefs.edit().putBoolean(KEY_ALERT_TEXT, show).apply()
        _state.value = _state.value.copy(alertText = show)
    }

    /** Whether closing a chat tells WhatsApp to stop saying who is online there. */
    fun setQuietClosedChats(on: Boolean) {
        prefs.edit().putBoolean(KEY_QUIET_CLOSED, on).apply()
        _state.value = _state.value.copy(quietClosedChats = on)
    }

    /** Link previews are fetched by this phone, so an account can switch them off. */
    fun previews(account: String) = !prefs.getBoolean(KEY_NO_PREVIEWS + account, false)
    fun setPreviews(account: String, on: Boolean) = prefs.edit().putBoolean(KEY_NO_PREVIEWS + account, !on).apply()

    companion object {
        // Read by the alert worker, which has no screen and no model.
        fun alertText(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_ALERT_TEXT, true)
        // Read a moment after a chat closed, when its screen may be gone.
        fun quietClosedChats(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_QUIET_CLOSED, true)
        /** Up to 1.1.0 the Unread filter had a switch of its own. [ChatFilterStore] starts from what it was set to. */
        fun showedUnread(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_SHOW_UNREAD, false)
        private const val FILE = "whatsyap_prefs"
        private const val KEY_QUIET_CLOSED = "quiet_closed_chats"
        private const val KEY_ALERT_TEXT = "alert_text"
        private const val KEY_NO_PREVIEWS = "no_previews_"
        private const val KEY_THEME = "theme"
        private const val KEY_HAPTICS = "haptics"
        private const val KEY_SHOW_UNREAD = "show_unread_filter"
    }
}

@Composable
internal fun AccountOptionsMenu(
    expanded: Boolean,
    account: Account,
    isFiltered: Boolean,
    onDismiss: () -> Unit,
    onToggleFilter: () -> Unit,
    onEdit: () -> Unit,
    onReconnect: () -> Unit,
    onUnlink: () -> Unit,
    onHide: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(if (isFiltered) R.string.account_show_all else R.string.account_filter_only)) },
            onClick = { onDismiss(); onToggleFilter() },
            leadingIcon = { Icon(Icons.Rounded.FilterList, null) },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.edit_account)) },
            onClick = { onDismiss(); onEdit() },
            leadingIcon = { Icon(Icons.Rounded.Edit, null) },
        )
        if (onHide != null) DropdownMenuItem(
            text = { Text(stringResource(R.string.filter_hide)) },
            onClick = { onDismiss(); onHide() },
            leadingIcon = { Icon(Icons.Rounded.VisibilityOff, null) },
        )
        if (account.live) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.account_reconnect)) },
                onClick = { onDismiss(); onReconnect() },
                leadingIcon = { Icon(Icons.Rounded.Refresh, null) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.link_unlink), color = scheme.error) },
                onClick = { onDismiss(); onUnlink() },
                leadingIcon = { Icon(Icons.Rounded.LinkOff, null, tint = scheme.error) },
            )
        }
    }
}

@Composable
internal fun UnlinkAccountDialog(
    account: Account,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(account.label) },
        text = { Text(stringResource(R.string.link_confirm)) },
        confirmButton = {
            TextButton(onClick = onConfirm, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.link_unlink), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.account_cancel))
            }
        },
    )
}

@Composable
internal fun ThemePickerDialog(
    current: AppThemePreference,
    onSelect: (AppThemePreference) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_appearance)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                AppThemePreference.entries.forEach { option ->
                    val selected = option == current
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .selectable(selected, role = Role.RadioButton) { onSelect(option) }
                            .padding(vertical = 12.dp, horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(themeLabel(option), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.close))
            }
        },
    )
}

@Composable
internal fun themeLabel(preference: AppThemePreference): String = stringResource(
    when (preference) {
        AppThemePreference.SYSTEM -> R.string.settings_theme_system
        AppThemePreference.LIGHT -> R.string.settings_theme_light
        AppThemePreference.AMOLED -> R.string.settings_theme_amoled
        AppThemePreference.NOIR_GOLD -> R.string.settings_theme_noir_gold
    }
)
