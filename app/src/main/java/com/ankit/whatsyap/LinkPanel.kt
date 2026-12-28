@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.WriterException
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun linkWords(status: LinkStatus): String {
    val until = status.until.takeIf { it > SystemClock.now() }?.let { momentWords(it) }
    return if (until != null) stringResource(when (status.phase) {
        LinkPhase.Cooling -> R.string.link_wait_until
        LinkPhase.Online -> R.string.link_online_no_new_chats
        else -> R.string.link_offline_no_new_chats
    }, until) else stringResource(when (status.phase) {
        LinkPhase.Online -> R.string.link_online
        LinkPhase.Offline -> R.string.home_offline
        LinkPhase.Cooling -> R.string.link_wait
        LinkPhase.Outdated -> R.string.link_outdated
        LinkPhase.Unlinked -> R.string.link_removed
        LinkPhase.LocalOnly -> R.string.link_local_only
        LinkPhase.Blocked -> R.string.link_signed_out
        LinkPhase.Failed -> R.string.link_error
        LinkPhase.Unavailable -> R.string.link_unavailable
        else -> R.string.account_loading
    })
}

@Composable
internal fun LinkPanel(linked: LinkedAccounts) {
    val slots by linked.links.collectAsStateWithLifecycle()
    val limited by linked.host.limited.collectAsStateWithLifecycle()
    if (slots.any { it.phase == LinkPhase.Online || it.phase == LinkPhase.Offline }) NotificationAccess()
    if (limited) Text(stringResource(R.string.link_limited), style = MaterialTheme.typography.bodySmall)
    var selected by remember { mutableStateOf<Int?>(null) }
    var connecting by remember { mutableStateOf(false) }
    val empty = slots.indexOfFirst { it.phase in listOf(LinkPhase.Empty, LinkPhase.Unlinked, LinkPhase.LocalOnly) }
    if (empty >= 0) {
        FilledTonalButton({ selected = empty }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.link_title))
        }
    }
    slots.forEachIndexed { index, status ->
        if (status.phase == LinkPhase.Empty) return@forEachIndexed
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.link_account, index + 1), style = MaterialTheme.typography.titleSmall)
                Text(linkWords(status), style = MaterialTheme.typography.bodySmall)
            }
            when (status.phase) {
                LinkPhase.Online, LinkPhase.Offline -> TextButton({ selected = index }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.link_unlink))
                }
                LinkPhase.Failed -> TextButton({
                    if (status.saved) linked.connect(index) else selected = index
                }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.link_retry))
                }
                LinkPhase.Blocked -> TextButton({ linked.remove(index) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.link_remove))
                }
                else -> Unit
            }
        }
    }
    val index = selected ?: return
    val current = slots[index]
    val unlink = current.phase == LinkPhase.Online || current.phase == LinkPhase.Offline
    var useQr by remember(index) { mutableStateOf(false) }
    var requestedPhone by remember(index) { mutableStateOf(false) }
    val phoneInput = remember(index) { TextFieldState() }
    val phoneDigits = pairingPhoneDigits(phoneInput.text.toString())
    fun dismiss() {
        if (connecting) linked.cancel(index)
        phoneInput.clearText()
        selected = null
        connecting = false
        useQr = false
        requestedPhone = false
    }
    // A pairing request belongs to the visible dialog. Never cancel an authenticated session.
    DisposableEffect(index) {
        onDispose { if (connecting) linked.cancel(index) }
    }
    // Keep phone-number pairing alive when the user switches to WhatsApp to enter the 8-digit code.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (!connecting || useQr) dismiss() }
    LaunchedEffect(current.phase) {
        if (connecting && current.phase !in listOf(LinkPhase.Opening, LinkPhase.Pairing)) dismiss()
    }
    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text(stringResource(R.string.link_account, index + 1)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    connecting && useQr -> {
                        val qr = current.qr
                        Text(stringResource(R.string.link_scan))
                        when {
                            qr?.qrExhausted == true -> Text(stringResource(R.string.link_qr_expired))
                            qr == null || qr.code.isBlank() -> LoadingIndicator()
                            else -> key(qr.code, qr.expiresAt) { PairingCode(qr) }
                        }
                        TextButton({
                            useQr = false
                            requestedPhone = false
                        }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.link_use_phone)) }
                    }
                    connecting -> {
                        PhonePairingBody(
                            pairing = current.qr,
                            requestedPhone = requestedPhone,
                            phoneInput = phoneInput,
                            phoneDigits = phoneDigits,
                            onRequestCode = { digits ->
                                requestedPhone = true
                                linked.requestPairCode(index, digits)
                            },
                            onSwitchToQr = {
                                useQr = true
                                requestedPhone = false
                                linked.cancelPairCode(index)
                            },
                        )
                    }
                    unlink -> Text(stringResource(R.string.link_confirm))
                    else -> {
                        Text(stringResource(R.string.link_warning))
                        Text(stringResource(R.string.link_background))
                        Text(stringResource(R.string.link_scope))
                        if (!useQr) {
                            PairingPhoneField(phoneInput)
                            TextButton({ useQr = true }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.link_use_qr)) }
                        } else {
                            TextButton({ useQr = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.link_use_phone)) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (!connecting) Button(
                enabled = unlink || useQr || phoneDigits != null,
                shapes = ButtonDefaults.shapes(),
                onClick = {
                    when {
                        unlink -> {
                            linked.unlink(index)
                            dismiss()
                        }
                        useQr -> {
                            connecting = true
                            requestedPhone = false
                            linked.connect(index)
                        }
                        phoneDigits != null -> {
                            connecting = true
                            requestedPhone = true
                            linked.connect(index, phoneDigits)
                        }
                    }
                },
            ) {
                Text(stringResource(when {
                    unlink -> R.string.link_unlink
                    useQr -> R.string.link_title
                    else -> R.string.link_get_code
                }))
            }
        },
        dismissButton = { TextButton(::dismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.account_cancel)) } },
    )
}

@Composable
private fun PairingPhoneField(state: TextFieldState) {
    OutlinedTextField(
        state = state,
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        lineLimits = TextFieldLineLimits.SingleLine,
        label = { Text(stringResource(R.string.link_phone)) },
        supportingText = { Text(stringResource(R.string.link_pair_phone_hint)) },
    )
}

@Composable
private fun PhonePairingBody(
    pairing: WebState.Pairing?,
    requestedPhone: Boolean,
    phoneInput: TextFieldState,
    phoneDigits: String?,
    onRequestCode: (String) -> Unit,
    onSwitchToQr: () -> Unit,
) {
    val pairCode = pairing?.pairCode
    val pairExpiresAt = pairing?.pairCodeExpiresAt ?: 0L
    val hasCode = !pairCode.isNullOrBlank()
    var locallyExpired by remember(pairCode, pairExpiresAt) {
        mutableStateOf(hasCode && pairExpiresAt <= SystemClock.now())
    }
    LaunchedEffect(pairCode, pairExpiresAt) {
        if (!hasCode) return@LaunchedEffect
        val remaining = pairExpiresAt - SystemClock.now()
        if (remaining > 0) delay(remaining)
        locallyExpired = true
    }
    val activeCode = if (hasCode && !locallyExpired) pairCode else null
    val issue = when {
        pairing?.pairCodeIssue != null -> pairing.pairCodeIssue
        locallyExpired -> PairCodeIssue.Expired
        else -> null
    }
    var requesting by remember(pairing) { mutableStateOf(false) }

    when {
        activeCode != null -> {
            val code = activeCode
            val context = LocalContext.current
            var copied by remember(code) { mutableStateOf(false) }
            LaunchedEffect(copied) {
                if (copied) {
                    delay(2000)
                    copied = false
                }
            }
            Text(stringResource(R.string.link_code_instructions))
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = formatPairCode(code),
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp, horizontal = 12.dp),
                    )
                }
            }
            FilledTonalButton(
                onClick = {
                    copySensitiveCode(context, code)
                    copied = true
                },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(if (copied) R.string.link_code_copied else R.string.link_copy_code))
            }
        }
        issue != null && !requesting -> {
            Text(
                stringResource(when (issue) {
                    PairCodeIssue.Throttled -> R.string.link_code_throttled
                    PairCodeIssue.Unavailable -> R.string.link_code_unavailable
                    PairCodeIssue.Expired -> R.string.link_code_expired
                    PairCodeIssue.Interrupted -> R.string.link_code_interrupted
                    PairCodeIssue.Failed -> R.string.link_code_error
                }),
                color = MaterialTheme.colorScheme.error,
            )
            if (issue != PairCodeIssue.Unavailable) {
                PairingPhoneField(phoneInput)
                FilledTonalButton(
                    onClick = {
                        phoneDigits?.let {
                            requesting = true
                            onRequestCode(it)
                        }
                    },
                    shapes = ButtonDefaults.shapes(),
                    enabled = phoneDigits != null,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.link_get_code)) }
            }
        }
        !requestedPhone -> {
            PairingPhoneField(phoneInput)
            FilledTonalButton(
                onClick = {
                    phoneDigits?.let {
                        requesting = true
                        onRequestCode(it)
                    }
                },
                shapes = ButtonDefaults.shapes(),
                enabled = phoneDigits != null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.link_get_code)) }
        }
        else -> {
            Text(stringResource(R.string.link_code_waiting))
            LoadingIndicator()
        }
    }
    TextButton(onSwitchToQr, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.link_use_qr)) }
}

private fun copySensitiveCode(context: Context, code: String) {
    val clip = ClipData.newPlainText("WhatsYap", code)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
}

internal fun pairingPhoneDigits(input: String): String? =
    internationalNumber(input.replace("(", "").replace(")", ""))?.drop(1)

internal fun formatPairCode(code: String): String =
    if (code.length == 8) "${code.substring(0, 4)}-${code.substring(4)}" else code

@Composable
private fun PairingCode(qr: WebState.Pairing) {
    val image by produceState<Bitmap?>(null, qr) {
        val bitmap = withContext(Dispatchers.Default) { renderCode(qr.code) }
        val remaining = qr.expiresAt - SystemClock.now()
        if (bitmap != null && remaining > 0) {
            value = bitmap
            delay(remaining)
            value = null
        }
    }
    val bitmap = image
    if (bitmap == null) LoadingIndicator()
    else Image(bitmap.asImageBitmap(), stringResource(R.string.link_scan),
        Modifier.fillMaxWidth().aspectRatio(1f))
}

internal fun renderCode(code: String): Bitmap? {
    if (code.isBlank() || code.length > 2953) return null
    val matrix = try {
        QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 640, 640)
    } catch (_: WriterException) {
        return null
    }
    val pixels = IntArray(matrix.width * matrix.height) { i ->
        if (matrix[i % matrix.width, i / matrix.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
}
