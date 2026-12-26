package com.ankit.whatsyap

import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun SaveDialog(saves: MediaSaves) {
    val state by saves.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var folderError by remember { mutableStateOf(false) }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) saves.save(uri)
    }
    val cancel = @Composable {
        TextButton(onClick = saves::cancel, shapes = ButtonDefaults.shapes()) { Text(stringResource(android.R.string.cancel)) }
    }
    when (val current = state) {
        null -> Unit
        SaveState.Checking, is SaveState.Saving -> AlertDialog(
            onDismissRequest = saves::cancel,
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (current is SaveState.Saving)
                        Text(stringResource(R.string.export_progress, current.index, current.count))
                    LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = cancel,
        )
        is SaveState.Confirm -> AlertDialog(
            onDismissRequest = saves::cancel,
            title = { Text(stringResource(R.string.media_save)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.export_summary, current.count,
                        Formatter.formatShortFileSize(context, current.bytes)))
                    if (current.download > 0) Text(stringResource(R.string.export_missing,
                        Formatter.formatShortFileSize(context, current.download)))
                    Text(stringResource(if (Build.VERSION.SDK_INT >= 29) R.string.export_destination else R.string.export_folder))
                    if (folderError) Text(stringResource(R.string.export_folder_error), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (Build.VERSION.SDK_INT >= 29) saves.save()
                    else try { folder.launch(null) } catch (_: Exception) { folderError = true }
                }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.media_save)) }
            },
            dismissButton = cancel,
        )
        is SaveState.Result -> AlertDialog(
            onDismissRequest = saves::cancel,
            text = {
                Column {
                    Text(if (current.saved == 1 && current.failed == 0) stringResource(R.string.media_saved)
                        else stringResource(R.string.export_done, current.saved))
                    if (current.failed > 0) Text(stringResource(R.string.export_failed, current.failed))
                }
            },
            confirmButton = { TextButton(saves::cancel, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.close)) } },
            dismissButton = {
                if (current.failed > 0) TextButton(saves::retry, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.media_retry)) }
            },
        )
    }
}
