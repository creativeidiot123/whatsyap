package com.ankit.whatsyap

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp

internal const val ACCOUNT_NAME_LIMIT = 32
private val palette = listOf(
    0xFF1E88E5, 0xFFE53935, 0xFF8E24AA, 0xFFF4511E,
    0xFF00897B, 0xFF6D4C41, 0xFFD81B60, 0xFF3949AB
).map { it.toInt() }

internal fun accountColor(account: Account): Color? {
    if (account.color == 0) return null
    if (account.color != null) return Color(account.color)
    if (account.first) return null
    val index = when (account.id) {
        "personal" -> 0
        "work" -> 1
        else -> account.id.removePrefix("web-").substringBefore('-').toIntOrNull() ?: account.id.hashCode()
    }
    return Color(palette[Math.floorMod(index, palette.size)])
}

internal fun Modifier.accountAccent(account: Account): Modifier =
    accountColor(account)?.let { accountEdgeStripe(it) } ?: this

private fun Int.hex() = toUInt().toString(16).takeLast(6).uppercase()

internal fun parseAccountColor(value: String): Int? {
    val digits = value.trim().removePrefix("#")
    if (!digits.matches(Regex("[0-9a-fA-F]{6}"))) return null
    return digits.toInt(16) or 0xFF000000.toInt()
}

@Composable
internal fun AccountEditor(account: Account, dismiss: () -> Unit, save: (String, Int?) -> Unit) {
    val nameField = rememberTextFieldState(account.label)
    val hexField = rememberTextFieldState(account.color?.takeUnless { it == 0 }?.hex().orEmpty())
    val name = nameField.text.toString()
    val hex = hexField.text.toString()
    var hideAccent by rememberSaveable(account.id) { mutableStateOf(account.color == 0) }
    val noColor = hideAccent && hex.isEmpty()
    val automatic = hex.isEmpty() && !noColor
    val parsed = parseAccountColor(hex)
    val invalid = !automatic && !noColor && parsed == null
    val color = if (noColor) 0 else parsed
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.edit_account)) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    state = nameField, inputTransformation = InputTransformation.maxLengthReject(ACCOUNT_NAME_LIMIT),
                    label = { Text(stringResource(R.string.account_name)) },
                    lineLimits = TextFieldLineLimits.SingleLine, isError = name.isBlank(), modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(20.dp))
                Text(stringResource(R.string.account_color), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(automatic, { hideAccent = false; hexField.setTextAndPlaceCursorAtEnd("") },
                        label = { Text(stringResource(R.string.account_auto)) })
                    FilterChip(noColor, { hideAccent = true; hexField.setTextAndPlaceCursorAtEnd("") },
                        label = { Text(stringResource(R.string.account_none)) })
                }
                for (row in palette.chunked(4)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        for (swatch in row) {
                            val selected = color == swatch
                            val label = stringResource(R.string.account_swatch, swatch.hex())
                            Box(Modifier.size(48.dp).selectable(selected, role = Role.RadioButton) {
                                hideAccent = false
                                hexField.setTextAndPlaceCursorAtEnd(swatch.hex())
                            }.semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                                Box(Modifier.size(38.dp)
                                    .border(2.dp, if (selected) scheme.onSurface else Color.Transparent, CircleShape)
                                    .padding(4.dp).background(Color(swatch), CircleShape),
                                    contentAlignment = Alignment.Center) {
                                    if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(20.dp),
                                        tint = Color(swatch).contrastingContentColor())
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    state = hexField,
                    inputTransformation = InputTransformation {
                        if (length > 0 && asCharSequence()[0] == '#') replace(0, 1, "")
                        if (length > 6) revertAllChanges()
                    },
                    label = { Text(stringResource(R.string.account_custom)) },
                    prefix = { Text("#") }, placeholder = { Text("RRGGBB") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    trailingIcon = {
                        accountColor(account.copy(color = color))?.takeUnless { invalid }?.let {
                            Box(Modifier.size(24.dp).background(it, CircleShape)
                                .border(1.dp, scheme.outlineVariant, CircleShape))
                        }
                    },
                    lineLimits = TextFieldLineLimits.SingleLine, isError = invalid, modifier = Modifier.fillMaxWidth()
                )
                if (invalid) Text(stringResource(R.string.account_hex_error),
                    color = scheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { save(name.trim(), color) }, shapes = ButtonDefaults.shapes(), enabled = name.isNotBlank() && !invalid) {
                Text(stringResource(R.string.account_save))
            }
        },
        dismissButton = { TextButton(onClick = dismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.account_cancel)) } }
    )
}

/** Rename and unlink, for every place that lists accounts. */
@Composable
internal fun AccountDialogs(
    accounts: List<AccountState>, editing: String?, unlinking: String?,
    edit: (String, String, Int?) -> Unit, unlink: (String) -> Unit, close: () -> Unit,
) {
    accounts.firstOrNull { it.account.id == editing && !it.loading }?.account?.let { account ->
        AccountEditor(account, close) { name, color -> edit(account.id, name, color); close() }
    }
    accounts.firstOrNull { it.account.id == unlinking }?.account?.let { account ->
        UnlinkAccountDialog(account, onConfirm = { unlink(account.id); close() }, onDismiss = close)
    }
}
