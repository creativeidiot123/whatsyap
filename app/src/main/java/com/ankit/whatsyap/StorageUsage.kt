package com.ankit.whatsyap

import android.content.Context
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class StoredAttachment(val position: Long, val chatId: String, val id: String, val media: MediaSpec)

internal data class Retention(val default: Int, val override: Int?)
internal data class ChatUsage(val key: ThreadKey, val title: String, val account: Account, val bytes: Long)
internal data class StorageUsage(
    val bytes: Long, val limit: Int, val wifi: Boolean, val defaultDays: Int,
    val kinds: Map<MediaKind, Long>, val chats: List<ChatUsage>,
)

// Actual files determine usage. Only the detail page needs attachment metadata.
internal suspend fun readStorage(
    context: Context, accounts: List<AccountState>, details: Boolean, writer: (String) -> AccountWriter?,
): StorageUsage = withContext(Dispatchers.IO) {
    val sizes = mutableMapOf<File, Long>()
    for (dir in context.cacheDir.listFiles().orEmpty()) {
        if (!dir.name.startsWith("received-web-") || !dir.isDirectory) continue
        for (file in dir.listFiles().orEmpty()) {
            if (file.extension.isEmpty() && file.isFile) sizes[file] = file.length()
        }
    }
    val total = sizes.values.sum()
    val kinds = mutableMapOf<MediaKind, Long>()
    val chats = mutableListOf<ChatUsage>()
    if (details) for (state in accounts) {
        val account = state.account
        val owner = writer(account.id) ?: continue
        val files = MediaFiles(context, account.id)
        val totals = mutableMapOf<String, Long>()
        var after = 0L
        while (sizes.isNotEmpty()) {
            val page = owner.store.attachmentPage(after)
            if (page.isEmpty()) break
            for (row in page) {
                val bytes = sizes.remove(files.receivedFile(row.chatId, row.id)) ?: continue
                totals[row.chatId] = (totals[row.chatId] ?: 0) + bytes
                val kind = row.media.kind
                kinds[kind] = (kinds[kind] ?: 0) + bytes
            }
            after = page.last().position
        }
        for ((chat) in state.summaries) {
            val bytes = totals[chat.id] ?: continue
            chats.add(ChatUsage(ThreadKey(account.id, chat.id), state.contacts.displayChatTitle(chat), account, bytes))
        }
    }
    StorageUsage(total, MediaCache.limit(context), MediaCache.wifi(context), MediaCache.defaultDays(context),
        kinds, chats.sortedByDescending { it.bytes })
}
