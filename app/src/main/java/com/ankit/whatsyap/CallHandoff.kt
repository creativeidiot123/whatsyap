package com.ankit.whatsyap

import android.Manifest
import android.app.Activity
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class CallKind { Voice, Video }

internal enum class WhatsAppApp(
    val packageName: String,
    val voiceMime: String,
    val videoMime: String,
    val displayName: String,
) {
    Standard(
        packageName = "com.whatsapp",
        voiceMime = "vnd.android.cursor.item/vnd.com.whatsapp.voip.call",
        videoMime = "vnd.android.cursor.item/vnd.com.whatsapp.video.call",
        displayName = "WhatsApp",
    ),
    Business(
        packageName = "com.whatsapp.w4b",
        voiceMime = "vnd.android.cursor.item/vnd.com.whatsapp.w4b.voip.call",
        videoMime = "vnd.android.cursor.item/vnd.com.whatsapp.w4b.video.call",
        displayName = "WhatsApp Business",
    );

    fun mimeType(kind: CallKind): String = when (kind) {
        CallKind.Voice -> voiceMime
        CallKind.Video -> videoMime
    }
}

/** Contacts holds WhatsApp's call entry for a person. WhatsApp's call screen only opens for apps with the phone permission. */
internal val CALL_PERMISSIONS = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)

internal fun canCallDirectly(context: Context): Boolean =
    CALL_PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

internal enum class CallLaunchResult { DirectCall, ChatFallback, AppFallback, Failed }

/** What to tell someone whose tap opened WhatsApp without starting the call. */
internal fun callNotice(result: CallLaunchResult, hasNumber: Boolean, hasAccess: Boolean): Int? = when (result) {
    CallLaunchResult.DirectCall, CallLaunchResult.Failed -> null
    CallLaunchResult.ChatFallback, CallLaunchResult.AppFallback ->
        if (hasNumber && !hasAccess) R.string.call_needs_access else R.string.call_not_started
}

internal class CallActions(
    val voice: () -> Unit,
    val video: () -> Unit,
)

private data class PendingAppChoice(
    val kind: CallKind,
    val digits: String?,
    val options: List<Pair<WhatsAppApp, Long?>>,
)

/** Extracts normalized international phone digits from a phone JID or E.164 string, or null for groups/@lid. */
internal fun callPhoneDigits(value: String?): String? {
    val trimmed = value?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val raw = when {
        trimmed.endsWith("@s.whatsapp.net") -> trimmed.substringBefore("@").substringBefore(":")
        trimmed.startsWith("+") -> trimmed
        else -> return null
    }
    val digits = raw.filter(Char::isDigit)
    return digits.takeIf { it.length in 6..15 }
}

internal suspend fun resolveCallDigits(
    chatId: String,
    contacts: ContactBook,
    alias: suspend (String) -> String?,
): String? {
    callPhoneDigits(chatId)?.let { return it }
    callPhoneDigits(contacts.displayPhone(chatId))?.let { return it }
    val linked = try {
        alias(chatId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    return callPhoneDigits(linked)
}

internal fun installedWhatsAppApps(context: Context): List<WhatsAppApp> {
    val pm = context.packageManager
    return WhatsAppApp.entries.filter { app ->
        try {
            pm.getPackageInfo(app.packageName, 0)
            true
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * Looks up the Android Contacts data row ID synced by WhatsApp for direct voice/video calling.
 * Runs an exact JID query first, then falls back to normalized digit matching within the MIME type.
 */
internal fun findCallDataId(
    resolver: ContentResolver,
    digits: String,
    app: WhatsAppApp,
    kind: CallKind,
): Long? {
    val mime = app.mimeType(kind)
    val exactJid = "$digits@s.whatsapp.net"
    val projection = arrayOf(ContactsContract.Data._ID, ContactsContract.Data.DATA1)
    try {
        resolver.query(
            ContactsContract.Data.CONTENT_URI,
            projection,
            "${ContactsContract.Data.MIMETYPE} = ? AND ${ContactsContract.Data.DATA1} = ?",
            arrayOf(mime, exactJid),
            null,
        )?.use { cursor ->
            val idCol = cursor.getColumnIndex(ContactsContract.Data._ID)
            if (idCol >= 0 && cursor.moveToFirst()) return cursor.getLong(idCol)
        }
        resolver.query(
            ContactsContract.Data.CONTENT_URI,
            projection,
            "${ContactsContract.Data.MIMETYPE} = ?",
            arrayOf(mime),
            null,
        )?.use { cursor ->
            val idCol = cursor.getColumnIndex(ContactsContract.Data._ID)
            val dataCol = cursor.getColumnIndex(ContactsContract.Data.DATA1)
            if (idCol < 0 || dataCol < 0) return null
            while (cursor.moveToNext()) {
                val raw = cursor.getString(dataCol) ?: continue
                val rowDigits = raw.substringBefore("@").substringBefore(":").filter(Char::isDigit)
                if (rowDigits == digits) return cursor.getLong(idCol)
            }
        }
    } catch (failure: Exception) {
        Log.w("WhatsYap", "Call entry lookup failed: ${failure.javaClass.simpleName}")
    }
    return null
}

internal fun directCallIntent(dataId: Long, app: WhatsAppApp, kind: CallKind, newTask: Boolean): Intent =
    Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(
            ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, dataId),
            app.mimeType(kind),
        )
        setPackage(app.packageName)
        if (newTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

internal fun chatFallbackIntent(digits: String, app: WhatsAppApp, newTask: Boolean): Intent =
    Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits")).apply {
        setPackage(app.packageName)
        if (newTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

internal fun selectCallTarget(options: List<Pair<WhatsAppApp, Long?>>): Pair<WhatsAppApp, Long?>? {
    if (options.isEmpty()) return null
    if (options.size == 1) return options.single()
    val synced = options.filter { it.second != null }
    return if (synced.size == 1) synced.single() else null
}

internal fun launchWhatsAppCall(
    context: Context,
    app: WhatsAppApp,
    kind: CallKind,
    digits: String?,
    directDataId: Long?,
): CallLaunchResult {
    val newTask = context !is Activity
    if (directDataId != null) {
        val started = try {
            context.startActivity(directCallIntent(directDataId, app, kind, newTask))
            true
        } catch (failure: Exception) {
            Log.w("WhatsYap", "Direct call refused: ${failure.javaClass.simpleName}")
            false
        }
        if (started) return CallLaunchResult.DirectCall
    }
    if (digits != null) {
        val started = try {
            context.startActivity(chatFallbackIntent(digits, app, newTask))
            true
        } catch (_: Exception) {
            false
        }
        if (started) return CallLaunchResult.ChatFallback
    }
    val launch = context.packageManager.getLaunchIntentForPackage(app.packageName)
    if (launch != null) {
        if (newTask) launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val started = try {
            context.startActivity(launch)
            true
        } catch (_: Exception) {
            false
        }
        if (started) return CallLaunchResult.AppFallback
    }
    return CallLaunchResult.Failed
}

@Composable
internal fun rememberWhatsAppCaller(
    chatId: String,
    contacts: ContactBook,
    writer: () -> AccountWriter?,
): CallActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentContacts by rememberUpdatedState(contacts)
    val currentWriter by rememberUpdatedState(writer)
    var busy by remember { mutableStateOf<Job?>(null) }
    var pendingKind by rememberSaveable { mutableStateOf<CallKind?>(null) }
    var chooser by remember { mutableStateOf<PendingAppChoice?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    // WhatsApp takes a moment to cover the screen. A second tap in that time would start a second call.
    var leaving by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { leaving = false }

    fun finishLaunch(app: WhatsAppApp, kind: CallKind, digits: String?, dataId: Long?) {
        val result = launchWhatsAppCall(context, app, kind, digits, dataId)
        if (result == CallLaunchResult.Failed) error = R.string.call_open_error else leaving = true
        callNotice(result, digits != null, canCallDirectly(context))?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
        }
    }

    fun dispatch(kind: CallKind, allowDirect: Boolean) {
        if (busy != null) return
        busy = scope.launch {
            try {
                val installed = installedWhatsAppApps(context)
                if (installed.isEmpty()) {
                    error = R.string.call_whatsapp_missing
                    return@launch
                }
                val digits = resolveCallDigits(chatId, currentContacts) { id ->
                    currentWriter()?.phoneAlias(id)
                }
                val options = if (allowDirect && digits != null) {
                    withContext(Dispatchers.IO) {
                        installed.map { app -> app to findCallDataId(context.contentResolver, digits, app, kind) }
                    }
                } else {
                    installed.map { it to null }
                }
                val target = selectCallTarget(options)
                if (target != null) {
                    finishLaunch(target.first, kind, digits, target.second)
                } else {
                    chooser = PendingAppChoice(kind, digits, options)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = R.string.call_open_error
            } finally {
                busy = null
            }
        }
    }

    val callAccess = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val kind = pendingKind ?: return@rememberLauncherForActivityResult
        pendingKind = null
        dispatch(kind, allowDirect = canCallDirectly(context))
    }

    fun start(kind: CallKind) {
        if (busy != null || pendingKind != null || leaving) return
        val installed = installedWhatsAppApps(context)
        if (installed.isEmpty()) {
            error = R.string.call_whatsapp_missing
            return
        }
        if (canCallDirectly(context)) {
            dispatch(kind, allowDirect = true)
            return
        }
        busy = scope.launch {
            try {
                val digits = resolveCallDigits(chatId, currentContacts) { id ->
                    currentWriter()?.phoneAlias(id)
                }
                if (digits != null) {
                    pendingKind = kind
                    callAccess.launch(CALL_PERMISSIONS)
                } else {
                    val options = installed.map { it to null }
                    val target = selectCallTarget(options)
                    if (target != null) {
                        finishLaunch(target.first, kind, null, null)
                    } else {
                        chooser = PendingAppChoice(kind, null, options)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                pendingKind = null
                error = R.string.call_open_error
            } finally {
                busy = null
            }
        }
    }

    chooser?.let { pending ->
        AlertDialog(
            onDismissRequest = { chooser = null },
            title = { Text(stringResource(R.string.call_choose_app)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((app, dataId) in pending.options) {
                        OutlinedButton(
                            onClick = {
                                chooser = null
                                finishLaunch(app, pending.kind, pending.digits, dataId)
                            },
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(app.displayName)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { chooser = null }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    error?.let { reason ->
        AlertDialog(
            onDismissRequest = { error = null },
            text = { Text(stringResource(reason)) },
            confirmButton = {
                TextButton(onClick = { error = null }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.common_ok))
                }
            },
        )
    }

    return remember(chatId) {
        CallActions(
            voice = { start(CallKind.Voice) },
            video = { start(CallKind.Video) },
        )
    }
}
