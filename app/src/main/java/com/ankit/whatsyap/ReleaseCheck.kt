package com.ankit.whatsyap

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

private const val LATEST_RELEASE = "https://github.com/creativeidiot123/whatsyap/releases/latest"
private const val CHECK_EVERY_MS = 24 * 60 * 60 * 1000L
private const val KEY_ASKED_AT = "asked_at"

/** Asks GitHub at most once a day, and only when the app is opened, whether a newer WhatsYap is out. */
internal class ReleaseCheck(
    private val scope: CoroutineScope,
    val installed: String,
    private val saved: SharedPreferences,
    private val clock: Clock = SystemClock,
    private val allowed: () -> Boolean,
    private val latest: suspend () -> String?,
) {
    constructor(app: Application, scope: CoroutineScope) : this(scope, appVersionName(app),
        app.getSharedPreferences("release_check", Context.MODE_PRIVATE),
        allowed = { !isDebugBuild(app) && isOnline(app) }, latest = ::latestRelease)

    private val _newer = MutableStateFlow<String?>(null)
    /** The version to offer, until the user answers. */
    val newer = _newer.asStateFlow()

    fun check() {
        val now = clock.now()
        // A time in the future means the phone's clock was set back.
        if (now - saved.getLong(KEY_ASKED_AT, 0) in 0 until CHECK_EVERY_MS || !allowed()) return
        // Counted before the answer, so a failing request isn't repeated on every open either.
        saved.edit().putLong(KEY_ASKED_AT, now).apply()
        scope.launch {
            optionalWork("update check") { latest()?.takeIf { isNewerRelease(it, installed) }?.let { _newer.value = it } }
        }
    }

    fun answered() { _newer.value = null }
}

/** The link redirects to the page of the newest full release, so its address says the version. */
private suspend fun latestRelease(): String? = runInterruptible(Dispatchers.IO) {
    val connection = URL(LATEST_RELEASE).openConnection() as HttpURLConnection
    try {
        connection.requestMethod = "HEAD"
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        // The default one names the phone model.
        connection.setRequestProperty("User-Agent", "WhatsYap")
        val code = connection.responseCode
        if (code != 200) throw java.io.IOException("HTTP $code")
        releaseVersion(connection.url.toString())
    } finally { connection.disconnect() }
}

private val RELEASE_PAGE = Regex("""https://github\.com/[^/]+/[^/]+/releases/tag/v?(\d+\.\d+(?:\.\d+)?)""")
private val VERSION = Regex("""(\d+)\.(\d+)(?:\.(\d+))?(-.+)?""")

/** Null for anything but a full release, such as v1.2.0-pre.1 or a list without releases. */
internal fun releaseVersion(page: String): String? = RELEASE_PAGE.matchEntire(page)?.groupValues?.get(1)

internal fun isNewerRelease(release: String, installed: String): Boolean {
    fun numbers(version: String) = VERSION.matchEntire(version)?.groupValues?.subList(1, 4)?.map { it.ifEmpty { "0" }.toIntOrNull() ?: return null }
    val theirs = numbers(release) ?: return false
    val ours = numbers(installed) ?: return false
    val difference = theirs.zip(ours) { a, b -> a.compareTo(b) }.firstOrNull { it != 0 }
    // A test build such as 1.2.0-pre.1 comes before 1.2.0.
    return if (difference == null) '-' in installed else difference > 0
}

// A debug build can't be updated with the signed APK. Neither can a fast one, but that one is there to try this on.
private fun isDebugBuild(app: Application) = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

private fun isOnline(app: Application): Boolean {
    val manager = app.getSystemService(ConnectivityManager::class.java) ?: return false
    return try {
        manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    } catch (_: SecurityException) { false } // Some Android versions throw this by mistake.
}

@Composable
internal fun ReleaseDialog(version: String, installed: String, close: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.release_title)) },
        text = { Text(stringResource(R.string.release_body, version, installed), Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(onClick = { close(); openLink(context, LATEST_RELEASE) }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.release_get))
            }
        },
        dismissButton = {
            TextButton(onClick = close, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.release_later)) }
        },
    )
}
