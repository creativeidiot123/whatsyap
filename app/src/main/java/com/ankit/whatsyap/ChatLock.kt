package com.ankit.whatsyap

import android.app.Activity
import android.app.KeyguardManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Stands in for locked chats until the owner passes the phone's own screen lock. */
@Composable
internal fun LockGate(modifier: Modifier = Modifier, unlocked: () -> Unit) {
    val context = LocalContext.current
    val title = stringResource(R.string.locked_chats)
    val prompt = stringResource(R.string.locked_prompt)
    val check = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) unlocked()
    }
    Column(modifier.fillMaxWidth().padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally) {
        Icon(Icons.Rounded.Lock, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
        Text(prompt, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Button({
            // Deprecated in favour of a library, but it still covers every phone and lock type we support.
            @Suppress("DEPRECATION")
            val intent = context.getSystemService(KeyguardManager::class.java)
                ?.createConfirmDeviceCredentialIntent(title, prompt)
            if (intent != null) check.launch(intent)
            else Toast.makeText(context, R.string.locked_no_screen_lock, Toast.LENGTH_LONG).show()
        }, shapes = ButtonDefaults.shapes()) { Text(title) }
    }
}
