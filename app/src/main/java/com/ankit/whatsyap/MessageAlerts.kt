package com.ankit.whatsyap

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException

@Composable
internal fun NotificationAccess() {
    if (Build.VERSION.SDK_INT < 33) return
    val context = LocalContext.current
    var granted by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    if (!granted) TextButton({ request.launch(Manifest.permission.POST_NOTIFICATIONS) }, shapes = ButtonDefaults.shapes()) {
        Text(stringResource(R.string.enable_alerts))
    }
}

internal class MessageAlerts(private val context: Context, private val account: String, private val slot: Int,
    private val readOnly: (String) -> Boolean = { false }) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    // One bounded, ordered inbox per session. Never retain message bodies while
    // Android is handling notification requests. Backpressure only on a full queue.
    private class Batch(val ids: Map<String, List<String>>, val prune: Boolean)
    private val pending = Channel<Batch>(16)
    private var channelReady = false

    suspend fun enqueue(fresh: List<MessageRef>, events: List<ChatEvent>) {
        val affected = fresh.groupBy({ it.chatId }, { it.id }).toMutableMap()
        fun touch(chat: String, alias: String?) {
            affected.putIfAbsent(chat, emptyList())
            alias?.let { affected.putIfAbsent(it, emptyList()) }
        }
        for (event in events) {
            when (event) {
                is ChatEvent.Revoked -> touch(event.chatId, event.alias)
                is ChatEvent.Update -> if (event.kind in 11..13 || event.kind in 16..17 || event.kind == 64)
                    touch(event.chat, event.alias)
                is ChatEvent.ReadHere -> touch(event.chat, event.alias)
                is ChatEvent.HiddenHere -> touch(event.chat, event.alias)
                is ChatEvent.Edit -> touch(event.chat, event.alias)
                else -> Unit
            }
        }
        if (affected.isEmpty()) return
        val prune = events.any { it is ChatEvent.Revoked || it is ChatEvent.HiddenHere || it is ChatEvent.Update && it.kind in 16..17 }
        try { pending.send(Batch(affected, prune)) } catch (_: ClosedSendChannelException) { }
    }

    fun close() { pending.close() }

    suspend fun consume(store: ChatStore) {
        try {
            for (batch in pending) {
                try {
                    if (batch.prune) MediaFiles(context, account).prune(store)
                    post(store, batch.ids)
                }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: RuntimeException) {
                    android.util.Log.w("WhatsYap", "Could not update message notifications")
                }
            }
        } finally { close() }
    }

    private suspend fun post(store: ChatStore, batch: Map<String, List<String>>) {
        val service = manager ?: return
        if (!service.areNotificationsEnabled()) return
        for ((id, ids) in batch) {
            val chat = store.find(id) ?: continue
            val key = ThreadKey(account, id)
            val token = key.alertToken()
            if (VisibleConversation.key == key || chat.unread == 0 || chat.mutedUntil > SystemClock.now() ||
                chat.archived || chat.locked) {
                service.cancel(token, ALERT_ID)
                // The launcher must not name a chat that the app itself hides.
                if (chat.locked) optionalWork("shortcut cleanup") {
                    ShortcutManagerCompat.removeLongLivedShortcuts(context, listOf(shortcutId(slot, token)))
                }
                continue
            }
            val fresh = ids.isNotEmpty() && store.anyUnread(id, ids, SystemClock.now())
            // An edit or a deletion only rewrites an alert that is still showing, without a sound.
            if (!fresh && service.activeNotifications.none { it.tag == token }) continue
            val rows = store.unreadMessages(id, SystemClock.now())
            if (rows.isEmpty()) service.cancel(token, ALERT_ID)
            else optionalWork("message alert") { service.notify(token, ALERT_ID, build(store, chat, key, rows, fresh)) }
        }
    }

    private suspend fun build(
        store: ChatStore, chat: Chat, key: ThreadKey, rows: List<Message>, fresh: Boolean,
    ): Notification {
        if (!channelReady) {
            manager?.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.messages_channel),
                NotificationManager.IMPORTANCE_DEFAULT))
            channelReady = true
        }
        val token = key.alertToken()
        val label = store.appearance().first()?.label ?: context.getString(R.string.link_account, slot + 1)
        val intent = Intent(context, MainActivity::class.java).setAction(token)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        // Also what a locked screen shows when the owner hides sensitive content.
        val plain = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(label)
            .setContentText(context.getString(R.string.new_message))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setSilent(!fresh)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        if (!AppPreferencesStore.alertText(context))
            return plain.setVisibility(NotificationCompat.VISIBILITY_SECRET).build()

        val contacts = ContactBook(store.contactsFor(rows.map { it.author } + chat.id))
        val title = contacts.displayChatTitle(chat)
        val style = NotificationCompat.MessagingStyle(
            Person.Builder().setName(context.getString(R.string.nav_you)).build())
            .setGroupConversation(chat.groupChat)
            .setConversationTitle(title.takeIf { chat.groupChat })
        for (row in rows) {
            val name = if (chat.groupChat) contacts.displaySender(row.author) else title
            style.addMessage(context.resources.messageWords(row, contacts).plainStyle(contacts), row.time,
                Person.Builder().setName(name).setKey(contacts.canonicalKey(row.author)).build())
        }
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setStyle(style)
            .setSubText(label)
            .setWhen(rows.last().time).setShowWhen(true)
            .setNumber(chat.unread)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(plain.build())
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setSilent(!fresh)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE))
            .addAction(AlertActions.markRead(context, key))
        if (!readOnly(chat.id)) builder.addAction(AlertActions.reply(context, key))
        // Android files an alert under Conversations only when it has a long-lived shortcut.
        optionalWork("chat shortcut") {
            val shortcut = ShortcutInfoCompat.Builder(context, shortcutId(slot, token))
                .setLongLived(true).setShortLabel(title.take(40).ifBlank { label }).setIntent(intent)
                .setPerson(Person.Builder().setName(title).build())
                .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher)).build()
            ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
            builder.setShortcutInfo(shortcut)
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL = "messages"
        private fun shortcutId(slot: Int, token: String) = "$slot:$token"

        /** Takes chat names out of the launcher, for one account or for all of them. */
        fun forget(context: Context, slot: Int? = null) = optionalWork("shortcut cleanup") {
            val ids = ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }
                .filter { slot == null || it.startsWith("$slot:") }
            if (ids.isNotEmpty()) ShortcutManagerCompat.removeLongLivedShortcuts(context, ids)
        }
    }
}

internal const val ALERT_ID = 2

class RestoreAccounts : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // An update kills the process, and nothing else would start it again until the next open.
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if ((0..3).none { File(context.noBackupFilesDir, "web-$it/session.db").isFile }) return
        try {
            context.startForegroundService(Intent(context, WebService::class.java).setAction(Intent.ACTION_BOOT_COMPLETED))
        } catch (_: IllegalStateException) {
            // Foreground launch will restore sessions if Android refused background execution.
        } catch (_: SecurityException) { }
    }
}
