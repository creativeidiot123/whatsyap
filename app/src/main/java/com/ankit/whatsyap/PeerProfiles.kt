package com.ankit.whatsyap

import android.graphics.Bitmap
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class GroupMember(val jid: String, val phone: String?, val admin: Boolean, val mine: Boolean = false)
internal class PeerDetails(
    val title: String, val description: String, val members: List<GroupMember>,
    val memberCount: Int = members.size, private val flags: Int = 0,
) {
    val announcementsOnly get() = flags and 1 != 0
    val adminsEdit get() = flags and 2 != 0
    val joinApproval get() = flags and 4 != 0
    val partial get() = flags and 8 != 0 || memberCount > members.size
}

private val personId = Regex("[1-9][0-9]*@(s[.]whatsapp[.]net|lid)")
private val phoneId = Regex("[1-9][0-9]*@s[.]whatsapp[.]net")
private val adminValues = setOf("0", "1")

internal fun parseDetails(group: Boolean, raw: String): PeerDetails? {
    if (!group) return PeerDetails("", raw, emptyList())
    val members = linkedMapOf<String, GroupMember>()
    val phones = mutableMapOf<String, String>()
    var start = 0
    var count = 0
    var flags = 0
    if (raw.startsWith("info\t")) {
        val fields = raw.substringBefore('\n').split('\t')
        if (fields.size != 3) return null
        count = fields[1].toIntOrNull()?.takeIf { it >= 0 } ?: return null
        flags = fields[2].toIntOrNull()?.takeIf { it in 0..15 } ?: return null
        start = raw.indexOf('\n') + 1
        if (start == 0) return null
    }
    while (true) {
        val end = raw.indexOf('\n', start)
        if (end < 0) return null
        val row = raw.substring(start, end)
        start = end + 1
        if (row.isEmpty()) break
        val fields = row.split('\t')
        if (fields.size != 3 && (fields.size != 4 || fields[3] != "self")) return null
        if (!personId.matches(fields[0]) || fields[2] !in adminValues) return null
        if (fields[1].isNotEmpty() && !phoneId.matches(fields[1])) return null
        val jid = fields[0]
        val phone = fields[1].ifEmpty { null } ?: jid.takeIf(phoneId::matches) ?: members[jid]?.phone
        if (phoneId.matches(jid) && phone != jid) return null
        // A roster may identify the same person by phone, LID, or both. Never combine conflicting pairs.
        val known = phone?.let(phones::get)
        if (known != null && known != phone && jid != phone && known != jid) return null
        val id = if (jid == phone) known ?: jid else jid
        val previous = members[id]
        if (previous?.phone != null && previous.phone != phone) return null
        val phoneOnly = if (phone != null && phone != id) members.remove(phone) else null
        if (phone != null) phones[phone] = id
        members[id] = GroupMember(id, phone,
            fields[2] == "1" || previous?.admin == true || phoneOnly?.admin == true,
            fields.size == 4 || previous?.mine == true || phoneOnly?.mine == true)
    }
    val end = raw.indexOf('\n', start)
    if (end < 0 || (members.isEmpty() && count == 0)) return null
    return PeerDetails(raw.substring(start, end), raw.substring(end + 1), members.values.toList(), maxOf(count, members.size), flags)
}

internal fun GroupMember.contact(state: AccountState): ContactPickerItem {
    val book = state.contacts
    val known = book.find(jid) ?: phone?.let(book::find)
    val key = known?.id ?: jid
    val alias = if (key == jid) phone?.takeUnless { it == key } ?: known?.alias?.ifBlank { null } else jid
    val number = book.displayPhone(key) ?: phone?.let(::formatPhoneFromJid)
    val title = if (known == null && number != null) number else book.displaySender(key)
    return ContactPickerItem(state.account, key, alias, null, title, number, known?.saved == true)
}

internal fun ContactPickerItem.withExistingChat(state: AccountState): ContactPickerItem {
    val chat = state.summaries.firstOrNull {
        !it.chat.metadataOnly && !it.chat.groupChat && (it.chat.id == jid || it.chat.id == alias)
    }?.chat
    return copy(existingChatId = chat?.id)
}

// One instance per live WebSession. No URLs, contact photos or rosters go to disk.
internal class PeerProfiles(
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val exits: GroupExits? = null,
    private val read: (String, Int, String) -> ProfileReply?,
) {
    private class Entry<T>(val value: T?, val until: Long)
    private data class PhotoKey(val jid: String, val kind: Int, val commonGroup: String)
    private val photos = LinkedHashMap<PhotoKey, Entry<Bitmap>>(64, .75f, true)
    private val details = LinkedHashMap<String, Entry<PeerDetails>>(8, .75f, true)
    private val photoLock = Mutex()
    private val detailLock = Mutex()
    private var photoBytes = 0
    private var nextPhoto = 0L
    @Volatile private var blockedUntil = 0L

    @Synchronized private fun observe(reply: ProfileReply?) {
        val seconds = reply?.backoffSeconds ?: 0L
        if (seconds > 0) blockedUntil = maxOf(blockedUntil, now() + seconds * 1000)
    }

    suspend fun details(jid: String): PeerDetails? = withContext(Dispatchers.IO) {
        fun cached() = synchronized(details) { details[jid]?.takeIf { it.until > now() } }
        if (exits?.states?.value?.get(jid) == GroupExit.Leaving) return@withContext null
        cached()?.let { return@withContext it.value }
        detailLock.withLock {
            val exit = exits?.states?.value?.get(jid)
            if (exit == GroupExit.Leaving) return@withLock null
            cached()?.let { return@withLock it.value }
            if (blockedUntil > now()) return@withLock null
            val reply = read(jid, 0, "")
            observe(reply)
            val value = reply?.about?.let { parseDetails(jid.endsWith("@g.us"), it) }
            synchronized(details) {
                if (exits?.states?.value?.get(jid) != exit) return@withLock null
                details[jid] = Entry(value, now() + if (value == null) 30_000 else 120_000)
                if (details.size > 12) details.remove(details.keys.first())
            }
            if (exit.confirmed && value?.members?.any { it.mine } == true) exits?.rejoined(jid)
            value
        }
    }

    fun forgetGroup(jid: String) {
        synchronized(details) { details.remove(jid) }
        synchronized(photos) {
            val rows = photos.iterator()
            while (rows.hasNext()) {
                val (key, entry) = rows.next()
                if (key.jid == jid || key.commonGroup == jid) {
                    photoBytes -= entry.value?.allocationByteCount ?: 0
                    rows.remove()
                }
            }
        }
    }

    // Memory hits are available in the first frame when a recycled row comes back.
    fun peek(jid: String, community: Boolean, full: Boolean, commonGroup: String): Bitmap? =
        synchronized(photos) {
            if (exits?.readOnly(commonGroup.ifEmpty { jid }) == true) return@synchronized null
            photos[PhotoKey(jid, pictureKind(community, full), commonGroup)]?.takeIf { it.until > now() }?.value
        }

    private fun pictureKind(community: Boolean, full: Boolean) = (if (community) 3 else 1) + if (full) 1 else 0

    suspend fun photo(jid: String, community: Boolean, full: Boolean, commonGroup: String = ""): Bitmap? = withContext(Dispatchers.IO) {
        val kind = pictureKind(community, full)
        val key = PhotoKey(jid, kind, commonGroup)
        val group = commonGroup.ifEmpty { jid }
        if (exits?.readOnly(group) == true) return@withContext null
        fun cached() = synchronized(photos) { photos[key]?.takeIf { it.until > now() } }
        cached()?.let { return@withContext it.value }
        photoLock.withLock {
            cached()?.let { return@withLock it.value }
            if (blockedUntil > now()) return@withLock null
            delay(nextPhoto - now())
            coroutineContext.ensureActive()
            if (blockedUntil > now()) return@withLock null
            if (exits?.readOnly(group) == true) return@withLock null
            nextPhoto = now() + 750
            val reply = read(jid, kind, commonGroup)
            observe(reply)
            if (exits?.readOnly(group) == true) return@withLock null
            val bitmap = reply?.jpeg?.let(::decodeProfilePhoto)
            synchronized(photos) {
                if (exits?.readOnly(group) == true) return@withLock null
                val ttl = if (reply?.photoId == null) 60_000L else 900_000L
                val old = photos.put(key, Entry(bitmap, now() + ttl))
                photoBytes += (bitmap?.allocationByteCount ?: 0) - (old?.value?.allocationByteCount ?: 0)
                while (photos.size > 256 || photoBytes > 6 * 1024 * 1024) {
                    photoBytes -= photos.remove(photos.keys.first())?.value?.allocationByteCount ?: 0
                }
            }
            bitmap
        }
    }
}
