package com.ankit.whatsyap

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.activity.compose.setContent
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class AlertDeviceTest {
    private val run = InstrumentationRegistry.getInstrumentation()
    private val app = run.targetContext
    private val account = "web-3-" + "f".repeat(64)
    private val chat = "777@g.us"
    private val key = ThreadKey(account, chat)
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val db = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
    private val dao = db.store()
    private val prefs = AppPreferencesStore(app)
    private val before = AppPreferencesStore.alertText(app)

    @Before fun allow() {
        if (Build.VERSION.SDK_INT >= 33)
            run.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        prefs.setAlertText(true)
    }

    @After fun clean() {
        manager.cancel(key.alertToken(), ALERT_ID)
        MessageAlerts.forget(app, 3)
        prefs.setAlertText(before)
        db.close()
    }

    private fun shown(): Notification? =
        manager.activeNotifications.firstOrNull { it.tag == key.alertToken() }?.notification

    private suspend fun until(what: String, check: () -> Boolean) = try {
        withTimeout(5_000) { while (!check()) delay(50) }
    } catch (_: kotlinx.coroutines.TimeoutCancellationException) { fail("Timed out: $what") }

    private fun named() = androidx.core.content.pm.ShortcutManagerCompat.getDynamicShortcuts(app)
        .any { it.id.startsWith("3:") && it.shortLabel == "Garden" }

    private fun lines() = shown()?.let { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it) }
        ?.messages?.map { it.text.toString() }

    @Test fun aTappedAlertForAMissingChatIsForgotten() = runBlocking {
        val consumed = kotlinx.coroutines.CompletableDeferred<Unit>()
        val activity = run.startActivitySync(android.content.Intent(app, MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            run.runOnMainSync {
                activity.setContent { WhatsYapApp(alert = key.alertToken(), consumed = { consumed.complete(Unit) }) }
            }
            withTimeout(15_000) { consumed.await() }
        } finally { run.runOnMainSync(activity::finish) }
    }

    @Test fun alertFollowsTheChatAndHidesWordsWhenAsked() = runBlocking {
        val alerts = MessageAlerts(app, account, 3)
        val now = SystemClock.now()
        suspend fun take(vararg events: ChatEvent) {
            alerts.enqueue(dao.receive(events.toList(), SystemClock.now()), events.toList())
        }
        fun message(id: String, text: String, at: Long) = ChatEvent.Received(
            Message(chat, id, at, text, "42@lid", Delivery.Incoming), "Garden", true)
        val worker = launch(Dispatchers.Default) { alerts.consume(dao) }
        try {
            take(message("a", "*first*", now), message("b", "second", now + 1))
            until("two messages") { lines() == listOf("first", "second") }
            val alert = shown()!!
            assertEquals(2, alert.actions.size)
            assertEquals(Notification.VISIBILITY_PRIVATE, alert.visibility)
            assertTrue("no shortcut", named())
            assertFalse(alert.publicVersion.extras.toString().contains("second"))

            take(ChatEvent.Edit(chat, null, "b", "changed", "42@lid", now + 5))
            until("edited text") { lines() == listOf("first", "changed") }
            take(ChatEvent.HiddenHere(chat, null, "a", now))
            until("one message left") { lines() == listOf("changed") }
            take(ChatEvent.ReadHere(chat, null, "b"))
            until("read elsewhere") { shown() == null }

            prefs.setAlertText(false)
            MessageAlerts.forget(app)
            assertFalse("chat name left in the launcher", named())
            take(message("c", "private words", now + 10))
            until("a generic alert") { shown() != null }
            assertFalse(shown()!!.extras.toString().contains("private words"))
            take(ChatEvent.Update(chat, null, 64, now + 20, "true"))
            until("locked chat") { shown() == null }

            prefs.setAlertText(true)
            take(ChatEvent.Update(chat, null, 64, now + 30, "false"), message("d", "open again", now + 40))
            until("named again") { shown() != null && named() }
            take(ChatEvent.Update(chat, null, 64, now + 50, "true"))
            until("name of a locked chat gone") { !named() }
        } finally {
            alerts.close()
            worker.join()
        }
    }
}
