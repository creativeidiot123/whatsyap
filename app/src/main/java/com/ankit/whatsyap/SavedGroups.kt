package com.ankit.whatsyap

import java.io.File
import org.json.JSONArray
import org.json.JSONException

/**
 * What WhatsApp last said about the groups of each community, as it was said. It lets them show at once after
 * a restart. These are copies like [SavedFaces]: losing one only means asking again.
 */
internal class SavedGroups(private val cache: File) {
    /** By community. */
    fun read(account: String): Map<String, JSONArray> =
        File(cache, PREFIX + account).listFiles().orEmpty().filter { groupAddress.matches(it.name) }.mapNotNull { file ->
            try { file.name to JSONArray(file.readText()) }
            catch (_: java.io.IOException) { null }
            catch (_: JSONException) { null }
        }.toMap()

    fun write(community: ThreadKey, groups: JSONArray) = optionalWork("save community groups") {
        if (!groupAddress.matches(community.chatId)) return@optionalWork
        val dir = File(cache, PREFIX + community.accountId).apply { mkdirs() }
        val part = File.createTempFile("groups-", ".part", dir)
        try {
            part.writeText(groups.toString())
            check(part.renameTo(File(dir, community.chatId)))
        } finally { part.delete() }
    }

    companion object {
        const val PREFIX = "groups-"
        fun remove(cache: File, account: String) = File(cache, PREFIX + account).deleteRecursively()
    }
}
