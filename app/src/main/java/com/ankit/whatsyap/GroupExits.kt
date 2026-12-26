package com.ankit.whatsyap

import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class GroupExit { Leaving, Left, LeftUnsaved, Unconfirmed }

internal val Chat.canLeave get() = groupChat && !isCommunityParent && !isDefaultSubgroup &&
    !metadataOnly && groupAddress.matches(id)

internal val GroupExit?.confirmed get() = this == GroupExit.Left || this == GroupExit.LeftUnsaved
internal val GroupExit?.readOnly get() = this == GroupExit.Leaving || confirmed

internal val groupAddress = Regex("[0-9]+(-[0-9]+)?@g[.]us")

// Opened on IO beside the slot database. A marker records an acknowledged exit,
// not general membership. Only a fresh roster or group list with this account in it, or a confirmed join, can undo it.
internal class GroupExits(private val directory: File) {
    private val current = MutableStateFlow(directory.list().orEmpty()
        .filter(groupAddress::matches).associateWith { GroupExit.Left })
    val states = current.asStateFlow()

    fun readOnly(id: String) = current.value[id].readOnly

    suspend fun leave(id: String, request: suspend () -> Boolean) {
        if (!groupAddress.matches(id)) return
        while (true) {
            val before = current.value
            if (before[id].readOnly) return
            if (current.compareAndSet(before, before + (id to GroupExit.Leaving))) break
        }
        var result = GroupExit.Unconfirmed
        try {
            if (request()) {
                result = GroupExit.LeftUnsaved
                directory.mkdirs()
                File(directory, id).createNewFile()
                result = GroupExit.Left
            }
        } catch (_: IOException) {
            // A failed receipt write cannot reverse the server acknowledgement.
        } finally {
            current.update { it + (id to result) }
        }
    }

    fun rejoined(id: String) {
        if (!current.value[id].confirmed) return
        val receipt = File(directory, id)
        if (!receipt.exists() || receipt.delete()) current.update { it - id }
    }
}
