package com.ankit.whatsyap

import android.graphics.Bitmap
import java.io.File
import java.util.UUID

/**
 * Small profile photos of one account, kept on this phone so they are there as soon as the app opens. An empty
 * file means the person has no photo we may see. The folder is private and goes when the account is unlinked.
 */
internal class SavedFaces(private val dir: File, private val now: () -> Long = SystemClock::now) {
    class Face(val bitmap: Bitmap?, val fresh: Boolean)

    private fun hash(text: String) = UUID.nameUUIDFromBytes(text.encodeToByteArray()).toString()
    private fun file(jid: String, kind: Int, group: String) =
        File(dir, hash(group.ifEmpty { jid }) + "~" + hash("$jid\u0000$kind\u0000$group"))

    fun read(jid: String, kind: Int, group: String): Face? {
        val file = file(jid, kind, group)
        val age = now() - file.lastModified()
        val bytes = try { file.readBytes() } catch (_: java.io.IOException) { return null }
        val bitmap = decodeProfilePhoto(bytes)
        if (bitmap == null && bytes.isNotEmpty()) return null
        return Face(bitmap, age in 0 until FRESH_MS)
    }

    /** Losing a write only means the photo is asked for again. */
    fun write(jid: String, kind: Int, group: String, jpeg: ByteArray) = optionalWork("save profile photo") {
        dir.mkdirs()
        val part = File.createTempFile("face-", ".part", dir)
        try {
            part.writeBytes(jpeg)
            check(part.setLastModified(now()) && part.renameTo(file(jid, kind, group)))
        } finally { part.delete() }
    }

    /** Everything that was only visible through this group, and the group's own photo. */
    fun forget(group: String) {
        val prefix = hash(group) + "~"
        dir.listFiles().orEmpty().filter { it.name.startsWith(prefix) }.forEach { it.delete() }
    }

    companion object {
        private const val FRESH_MS = 86_400_000L
        private const val KEEP_MS = 30 * 86_400_000L
        private const val MOST = 3_000
        fun of(cache: File, account: String) = SavedFaces(File(cache, "faces-$account"))
        fun remove(cache: File, account: String) = File(cache, "faces-$account").deleteRecursively()

        /** Drops photos and [SavedGroups] nobody has looked up for a month, and the oldest ones beyond a few thousand. */
        fun tidy(cache: File, now: Long) {
            for (dir in cache.listFiles().orEmpty()) if (listOf("faces-web-", SavedGroups.PREFIX + "web-").any(dir.name::startsWith)) {
                dir.listFiles().orEmpty().sortedByDescending { it.lastModified() }.forEachIndexed { index, file ->
                    if (index >= MOST || now - file.lastModified() > KEEP_MS || file.extension == "part") file.delete()
                }
            }
        }
    }
}
