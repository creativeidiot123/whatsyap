package com.ankit.whatsyap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.annotation.Keep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Constructed by WebNative.selfProfile. Null preserves a field, empty clears it.
@Keep
internal class ProfileReply(
    val about: String?,
    val photoId: String?,
    val jpeg: ByteArray?,
    val backoffSeconds: Long,
)

internal data class AccountProfile(
    val identity: ProfileIdentity,
    val about: String? = null,
    val photo: Bitmap? = null,
    val photoId: String = "",
    val loading: Boolean = false,
    val refreshAt: Long = 0,
    val blockedUntil: Long = 0,
)

// Main-thread, ViewModel lifetime. Each entry belongs to a full linked-device ID, never a slot.
// Only an explicit visit checks freshness. No timer, polling, disk copy or saved signed URL.
internal class AccountProfiles(
    private val scope: CoroutineScope,
    private val elapsed: () -> Long,
    private val session: (String) -> SettingsSession?,
) {
    private val entries = MutableStateFlow<Map<String, AccountProfile>>(emptyMap())
    val state = entries.asStateFlow()

    fun retainAccounts(accounts: List<AccountState>) {
        for (id in entries.value.keys) {
            if (accounts.none { it.account.id == id }) entries.value -= id
        }
    }

    fun refresh(id: String, identity: ProfileIdentity) {
        val owner = session(id) ?: return
        val cached = entries.value[id]
        if (cached?.loading == true) return
        val current = cached?.copy(identity = identity) ?: AccountProfile(identity)
        if (elapsed() < maxOf(current.refreshAt, current.blockedUntil)) {
            entries.value += id to current
            return
        }
        val pending = current.copy(loading = true)
        entries.value += id to pending
        scope.launch {
            if (entries.value[id] !== pending) return@launch
            val reply = if (session(id) === owner) owner.selfProfile(current.photoId) else null
            val bitmap = reply?.jpeg?.let { withContext(Dispatchers.Default) { decodeProfilePhoto(it) } }
            // An edit, unlink or replacement may have invalidated this read while it was in flight.
            if (entries.value[id] !== pending) return@launch
            entries.value += id to if (session(id) === owner) current.merge(reply, bitmap, elapsed()) else current
        }
    }

    fun edited(id: String, key: String, confirmed: String?) {
        val old = entries.value[id] ?: return
        val updated = when (key) {
            "about" -> old.copy(about = confirmed)
            "photo", "remove_photo" -> old.copy(photo = null, photoId = "")
            "name" -> old.copy(identity = ProfileIdentity(old.identity.number, confirmed.orEmpty()))
            else -> return
        }
        entries.value += id to updated.copy(loading = false, refreshAt = 0)
    }
}

private fun AccountProfile.merge(reply: ProfileReply?, decoded: Bitmap?, now: Long): AccountProfile {
    val id = reply?.photoId
    val cleared = id == ""
    val changed = !id.isNullOrEmpty() && decoded != null
    val unchanged = id == photoId && photo != null
    val complete = reply?.about != null && (cleared || changed || unchanged)
    return copy(
        about = reply?.about ?: about,
        photo = when {
            cleared -> null
            changed -> decoded
            else -> photo
        },
        photoId = if (cleared || changed) id.orEmpty() else photoId,
        refreshAt = now + if (complete) 15 * 60_000L else 60_000L,
        blockedUntil = now + (reply?.backoffSeconds ?: 0L) * 1000L,
    )
}

internal fun decodeProfilePhoto(data: ByteArray): Bitmap? {
    if (data.size !in 1..1_048_576) return null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, options)
    if (options.outMimeType != "image/jpeg" || options.outWidth !in 1..4096 || options.outHeight !in 1..4096) return null
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 768) options.inSampleSize *= 2
    return BitmapFactory.decodeByteArray(data, 0, data.size, options)
}
