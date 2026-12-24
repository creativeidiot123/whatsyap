package com.ankit.whatsyap

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** "Reply" and "Mark as read" on a message alert. Not exported, so only our own PendingIntents get here. */
class AlertActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = ThreadKey(intent.getStringExtra(ACCOUNT) ?: return, intent.getStringExtra(CHAT) ?: return)
        val reply = if (intent.action == REPLY)
            RemoteInput.getResultsFromIntent(intent)?.getCharSequence(TEXT)?.toString()?.trim().orEmpty() else null
        if (reply?.isEmpty() == true) return
        val app = context.applicationContext as WebApp
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                val done = withTimeoutOrNull(LIMIT_MS) { handle(app, key, reply) } == true
                if (done) app.getSystemService(NotificationManager::class.java)?.cancel(key.alertToken(), ALERT_ID)
                else if (reply != null) Toast.makeText(app, R.string.alert_reply_failed, Toast.LENGTH_LONG).show()
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun handle(app: WebApp, key: ThreadKey, reply: String?): Boolean {
        val writer = app.sessions.awaitWriter(key.accountId) ?: return false
        return try {
            // Queued in the database, so it is sent once the account is online again.
            if (reply != null) writer.send(key, reply, reply = null)
            writer.store.readVisible(key.chatId, writer.store.unreadIds(key.chatId))
            true
        } catch (_: IllegalStateException) {
            false // Read-only by now, or the database is closing.
        } catch (_: IllegalArgumentException) {
            false // Too long for one message.
        }
    }

    companion object {
        private const val REPLY = "reply"
        private const val READ = "read"
        private const val TEXT = "text"
        private const val ACCOUNT = "account"
        private const val CHAT = "chat"
        private const val LIMIT_MS = 8_000L // Android allows a receiver about ten seconds.

        private fun intent(context: Context, key: ThreadKey, action: String) =
            Intent(context, AlertActions::class.java).setAction(action)
                .setData(Uri.fromParts("whatsyap", key.alertToken(), action)) // Keeps chats apart.
                .putExtra(ACCOUNT, key.accountId).putExtra(CHAT, key.chatId)

        fun markRead(context: Context, key: ThreadKey): NotificationCompat.Action {
            val run = PendingIntent.getBroadcast(context, 0, intent(context, key, READ), PendingIntent.FLAG_IMMUTABLE)
            return NotificationCompat.Action.Builder(0, context.getString(R.string.chat_action_mark_read), run)
                .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
                .setShowsUserInterface(false).build()
        }

        fun reply(context: Context, key: ThreadKey): NotificationCompat.Action {
            // Android writes the typed text into this one, so it has to be mutable. It is explicit.
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val run = PendingIntent.getBroadcast(context, 0, intent(context, key, REPLY), flags)
            val label = context.getString(R.string.ui_full_screen_media_viewer_reply)
            return NotificationCompat.Action.Builder(0, label, run)
                .addRemoteInput(RemoteInput.Builder(TEXT).setLabel(label).build())
                .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                .setAllowGeneratedReplies(true)
                .setShowsUserInterface(false).build()
        }
    }
}
