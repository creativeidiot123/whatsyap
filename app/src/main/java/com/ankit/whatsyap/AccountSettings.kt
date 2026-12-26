package com.ankit.whatsyap

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal fun interface SettingsSession {
    suspend fun setting(key: String, value: String, photo: ByteArray): String?
    suspend fun selfProfile(existingPhoto: String): ProfileReply? = null
}

internal val privacyOptions = mapOf(
    "last" to listOf("all", "contacts", "none"),
    "online" to listOf("all", "match_last_seen"),
    "profile" to listOf("all", "contacts", "none"),
    "status" to listOf("all", "contacts", "none"),
    "groupadd" to listOf("all", "contacts"),
    "calladd" to listOf("all", "known", "contacts"),
    "messages" to listOf("all", "contacts"),
    "defense" to listOf("off", "on_standard"),
)

internal val timerOptions = listOf("0", "86400", "604800", "7776000")
internal val previewOptions = listOf("on", "off")

internal fun validSetting(key: String, value: String, photo: ByteArray = byteArrayOf()): Boolean {
    if (key != "photo" && photo.isNotEmpty()) return false
    return when (key) {
        "timer" -> value in timerOptions
        "previews" -> value in previewOptions
        "name", "about" -> value.isNotBlank() && value.codePointCount(0, value.length) <= if (key == "name") 25 else 139
        "photo" -> value.isEmpty() && photo.size in 2..1_048_576 &&
            photo[0] == 0xff.toByte() && photo[1] == 0xd8.toByte()
        "remove_photo" -> value.isEmpty()
        "block", "unblock" -> isPersonJid(value) && value.substringBefore('@').isNotEmpty() &&
            value.substringBefore('@').all { it in '0'..'9' } && value.count { it == '@' } == 1
        else -> value in privacyOptions[key].orEmpty()
    }
}

internal fun parsePrivacy(text: String): Map<String, String> = buildMap {
    for (line in text.lineSequence()) {
        val key = line.substringBefore('=')
        val value = line.substringAfter('=', "")
        val options = privacyOptions[key] ?: continue
        if (value in options || (value == "contact_blacklist" && key in listOf("last", "profile", "status", "groupadd")) ||
            (key == "groupadd" && value == "none")) put(key, value)
    }
}

internal class ProfileIdentity(val number: String, val name: String)

internal enum class SaveResult { Saving, Saved, Unconfirmed }
internal data class SettingsSaveState(val result: SaveResult? = null, val privacyVersion: Int = 0)

// Owned by InboxModel. A confirmed tap survives rotation, never replays and stays bound to its session.
internal class AccountSettings(
    private val scope: CoroutineScope,
    private val elapsed: () -> Long = android.os.SystemClock::elapsedRealtime,
    /** WhatsApp never says how this is set, so the app remembers what was chosen here. */
    private val onPreviews: (String, Boolean) -> Unit = { _, _ -> },
    private val session: (String) -> SettingsSession?,
) {
    private val results = MutableStateFlow<Map<String, SettingsSaveState>>(emptyMap())
    val saves = results.asStateFlow()
    val profiles = AccountProfiles(scope, elapsed, session)

    suspend fun identity(id: String): ProfileIdentity? {
        val raw = read(id, "identity") ?: return null
        if ('\n' !in raw) return null
        val number = raw.substringBefore('\n')
        if (!number.all { it in '0'..'9' }) return null
        return ProfileIdentity(number, raw.substringAfter('\n'))
    }

    suspend fun privacy(id: String) = read(id, "privacy")?.let(::parsePrivacy)

    suspend fun blocked(id: String) = read(id, "blocked")?.lineSequence()
        ?.filter { validSetting("unblock", it) }?.distinct()?.toList()

    private suspend fun read(id: String, key: String): String? {
        val owner = session(id) ?: return null
        return owner.setting(key, "", byteArrayOf()).takeIf { session(id) === owner }
    }

    fun retainAccounts(accounts: List<AccountState>) {
        profiles.retainAccounts(accounts)
        val current = results.value
        for (id in current.keys) {
            if (accounts.none { it.account.id == id }) results.value -= id
        }
    }

    fun dismiss(id: String) {
        val state = results.value[id] ?: return
        if (state.result != SaveResult.Saving) results.value += id to state.copy(result = null)
    }

    fun save(id: String, key: String, value: String, photo: ByteArray = byteArrayOf()) {
        val state = results.value[id] ?: SettingsSaveState()
        if (state.result == SaveResult.Saving) return
        val owner = session(id)
        if (owner == null || !validSetting(key, value, photo)) {
            results.value += id to state.copy(result = SaveResult.Unconfirmed)
            return
        }
        // "on" switches previews off. That counts at once, even if WhatsApp doesn't answer.
        if (key == "previews" && value == "on") onPreviews(id, false)
        val saving = state.copy(result = SaveResult.Saving)
        results.value += id to saving
        scope.launch {
            val ok = session(id) === owner && owner.setting(key, value, photo) == "ok" && session(id) === owner
            if (ok && key == "previews") onPreviews(id, value == "off")
            if (results.value[id] !== saving) return@launch
            if (key == "photo" || key == "remove_photo" || key == "about" || key == "name") {
                profiles.edited(id, key, if (ok) value else null)
            }
            // Refresh only server-readable privacy choices, including ambiguous writes.
            results.value += id to SettingsSaveState(
                result = if (ok) SaveResult.Saved else SaveResult.Unconfirmed,
                privacyVersion = if (key in privacyOptions) state.privacyVersion + 1 else state.privacyVersion,
            )
        }
    }
}

internal class ProfilePhotoDraft(val preview: Bitmap, val bytes: ByteArray)

internal suspend fun prepareProfilePhoto(app: Application, uri: Uri): ProfilePhotoDraft? = withContext(Dispatchers.IO) {
    if (uri.scheme != "content") return@withContext null
    try {
        val tmp = File.createTempFile("profile-", ".part", app.cacheDir)
        try {
            requireNotNull(app.contentResolver.openInputStream(uri)).use { input ->
                tmp.outputStream().use { copyLimited(input, it, 20L * 1024 * 1024) }
            }
            val image = decodePhoto(tmp, 1280)
            val side = minOf(image.width, image.height)
            val square = Bitmap.createBitmap(image, (image.width - side) / 2, (image.height - side) / 2, side, side)
            val scaled = Bitmap.createScaledBitmap(square, 640, 640, true)
            val bytes = ByteArrayOutputStream()
            if (scaled.compress(Bitmap.CompressFormat.JPEG, 90, bytes)) ProfilePhotoDraft(scaled, bytes.toByteArray()) else null
        } finally {
            tmp.delete()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }
}
