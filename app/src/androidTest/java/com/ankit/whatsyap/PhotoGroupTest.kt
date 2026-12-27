package com.ankit.whatsyap

import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK
import android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

// A chat with many pictures sent together, on a disposable emulator. The shots argument keeps pictures.
class PhotoGroupTest {
    private val run = InstrumentationRegistry.getInstrumentation()
    private val app = run.targetContext.applicationContext as android.app.Application
    private val dark = InstrumentationRegistry.getArguments().getString("dark") == "true"

    private fun nodes(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        if (node.isVisibleToUser) yield(node)
        for (i in 0 until node.childCount) node.getChild(i)?.let { yieldAll(nodes(it)) }
    }

    private fun all(label: String) = run.uiAutomation.rootInActiveWindow?.let { root ->
        nodes(root).filter { it.text?.contains(label) == true || it.contentDescription?.contains(label) == true }.toList()
    }.orEmpty()

    private suspend fun await(label: String): AccessibilityNodeInfo {
        repeat(80) { all(label).firstOrNull()?.let { return it }; delay(100) }
        shoot("failed")
        throw AssertionError("Missing $label")
    }

    /** The word for a photo is also a part of the group's name, so a single one needs all of its label. */
    private fun single(label: String) = all(label).filter { it.contentDescription?.toString() == label }

    private suspend fun press(label: String, action: Int = ACTION_CLICK, at: Int? = null) {
        repeat(80) {
            var node = if (at == null) all(label).firstOrNull() else single(label).getOrNull(at)
            while (node != null && node.actionList.none { it.id == action }) node = node.parent
            if (node?.performAction(action) == true) return
            delay(100)
        }
        shoot("failed")
        fail("Can't press $label")
    }

    /** The color near the top left of the first picture in the group. */
    private suspend fun hue(group: String): Float {
        val box = android.graphics.Rect().also(await(group)::getBoundsInScreen)
        val color = run.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false).getPixel(box.left + box.width() / 10, box.top + box.height() / 10)
        return FloatArray(3).also { Color.colorToHSV(color, it) }[0]
    }

    private fun back() = run.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)

    private suspend fun shoot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("shots") != "true") return
        delay(900)
        File(requireNotNull(app.getExternalFilesDir("shots")), "group_$name${if (dark) "_dark" else ""}.png").outputStream().use {
            run.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 90, it)
        }
    }

    private fun picture(index: Int): Bitmap {
        val wide = index % 3 != 0
        val picture = Bitmap.createBitmap(if (wide) 800 else 600, if (wide) 600 else 800, Bitmap.Config.ARGB_8888)
        val hue = index * 47f % 360
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(0f, 0f, 0f, picture.height.toFloat(), Color.HSVToColor(floatArrayOf(hue, .35f, .95f)),
            Color.HSVToColor(floatArrayOf((hue + 40) % 360, .7f, .5f)), Shader.TileMode.CLAMP)
        Canvas(picture).apply {
            drawPaint(paint)
            paint.shader = null
            paint.color = Color.argb(200, 255, 255, 255)
            drawCircle(picture.width * .7f, picture.height * .3f, 70f, paint)
        }
        return picture
    }

    @Test fun manyPicturesAreOneGridThatOpensAsAPanel() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        val account = Account("web-3-" + "f".repeat(64), "Local QA", 0xff6750a4.toInt())
        val ada = "491510001@s.whatsapp.net"
        val db = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
        val store = db.store()
        val files = MediaFiles(app, account.id)
        val now = SystemClock.now()
        fun words(id: Int, vararg values: Any) = app.getString(id, *values)
        fun photos(count: Int) = app.resources.getQuantityString(R.plurals.album_photos, count, count)
        fun videos(count: Int) = app.resources.getQuantityString(R.plurals.album_videos, count, count)
        fun text(id: String, minutes: Int, body: String) = Message(ada, id, now - minutes * 60_000L, body, ada, Delivery.Incoming)
        // The last one is not on the phone yet, and two are videos.
        val sent = (1..15).map { index ->
            val image = picture(index)
            val id = "p$index"
            val file = files.receivedFile(ada, id)
            file.parentFile!!.mkdirs()
            file.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            val video = index == 3 || index == 9
            val spec = MediaSpec(if (video) MediaKind.Video else MediaKind.Photo, if (video) "video/mp4" else "image/jpeg", "", file.length(),
                seconds = if (video) 42 else 0, ticket = "AQ==", width = image.width, height = image.height, preview = image.thumbnail())
            if (index == 15) file.delete()
            Message(ada, id, now - 600_000 + index * 5_000L, "Photo", ada, Delivery.Incoming, media = spec)
        }
        fun received(rows: List<Message>) = rows.map { ChatEvent.Received(it, "Ada Lovelace", false) }
        store.receive(received(listOf(text("t1", 20, "Here are the pictures from the lake")) + sent.take(4)), now)
        val writer = AccountWriter(account, store, SystemClock, object : ChatSignals {
            override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = false
            override suspend fun fetch(message: Message, ticket: ByteArray, path: String, progress: (Long) -> Unit) = false
        })
        linkedAccounts(app).restored()
        @Suppress("UNCHECKED_CAST")
        val slot = LinkedAccounts::class.java.getDeclaredField("slots").apply { isAccessible = true }
            .get(linkedAccounts(app)).let { (it as List<LinkSlot>).last() }
        assertNull("This device has a linked account", slot.writer)
        val field = LinkSlot::class.java.getDeclaredField("writer").apply { isAccessible = true }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val prefs = AppPreferencesStore(app)
        val theme = prefs.state.value.theme
        run.runOnMainSync {
            prefs.setTheme(if (dark) AppThemePreference.AMOLED else AppThemePreference.LIGHT)
            field.set(slot, writer)
            scope.launch { store.summaries().collect { slot.inbox.value = AccountState(account, true, it) } }
        }
        val activity = run.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            // Her picture has the name as well, and opens something else.
            await("Ada Lovelace")
            repeat(50) {
                var row = all("Ada Lovelace").firstOrNull { it.text != null }
                while (row != null && !row.isClickable) row = row.parent
                if (all(words(R.string.chat_input_placeholder)).isEmpty()) { row?.performAction(ACTION_CLICK); delay(300) }
            }
            await(words(R.string.chat_input_placeholder))
            // Four stay on their own. The fifth turns them into one group, and the rest join it.
            await(words(R.string.media_photo))
            assertTrue(all(photos(4)).isEmpty())
            store.receive(received(sent.drop(4)), now)
            val title = photos(13) + " · " + videos(2)
            await(title)
            assertTrue("Pictures are still on their own", single(words(R.string.media_photo)).isEmpty())
            await("Here are the pictures")
            shoot("chat")

            press(title)
            await(words(R.string.album_save_all))
            shoot("panel")
            // The viewer pages through this group, and closing it returns to the panel.
            press(words(R.string.media_photo), at = 1)
            await(words(R.string.viewer_position, 2, 15))
            shoot("viewer")
            back()
            await(words(R.string.album_save_all))

            press(words(R.string.album_save_all))
            val summary = sent.sumOf { it.media!!.size }.let { android.text.format.Formatter.formatShortFileSize(activity, it) }
            await(words(R.string.export_summary, 15, summary))
            shoot("save")
            press(words(android.R.string.cancel))
            await(words(R.string.album_save_all))

            // Android builds the screen again when the phone is turned. The panel is still there, and Back closes only that.
            assertTrue(run.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_90))
            delay(1_500)
            await(words(R.string.album_save_all))
            shoot("wide")
            // Turned while it asks about saving, the question must not end up behind the panel.
            press(words(R.string.album_save_all))
            await(words(R.string.export_summary, 15, summary))
            assertTrue(run.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0))
            delay(1_500)
            await(words(R.string.export_summary, 15, summary))
            press(words(android.R.string.cancel))
            await(words(R.string.album_save_all))

            // Holding a picture starts a choice, a tap adds another one, and Back only ends the choice.
            press(words(R.string.media_photo), ACTION_LONG_CLICK, at = 0)
            await(words(R.string.inbox_selected_count, 1))
            press(words(R.string.media_photo), at = 1)
            await(words(R.string.inbox_selected_count, 2))
            shoot("choosing")
            back()
            await(words(R.string.album_save_all))
            press(words(R.string.media_photo), ACTION_LONG_CLICK, at = 0)
            await(words(R.string.inbox_selected_count, 1))
            press(words(R.string.media_photo), at = 1)
            await(words(R.string.inbox_selected_count, 2))
            // The rest of the actions are in the chat.
            press(words(R.string.home_menu))
            await(words(R.string.chat_clear_selection))
            assertTrue(all(words(R.string.album_save_all)).isEmpty())
            shoot("selected")
            back()

            // Without its oldest pictures the panel stays, as long as there is enough of the group.
            press(title)
            await(words(R.string.album_save_all))
            store.receive(sent.take(2).map { ChatEvent.Revoked(ada, it.id, now, sender = ada) }, now)
            await(photos(11) + " · " + videos(2))
            await(words(R.string.album_save_all))
            back()
            await(words(R.string.chat_input_placeholder))
            // In the chat the deleted ones are gone from the grid too: the third picture is green, the first was yellow.
            delay(1_000)
            if (app.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_LTR)
                assertEquals("The grid still shows a deleted picture", 3 * 47f, hue(photos(11) + " · " + videos(2)), 20f)

            // When too few are left the panel closes by itself.
            press(photos(11) + " · " + videos(2))
            await(words(R.string.album_save_all))
            store.receive(sent.drop(4).map { ChatEvent.Revoked(ada, it.id, now, sender = ada) }, now)
            repeat(50) { if (all(words(R.string.album_save_all)).isNotEmpty()) delay(100) }
            assertTrue(all(words(R.string.album_save_all)).isEmpty())
        } finally {
            run.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
            run.runOnMainSync {
                activity.finish()
                // Turning the phone replaced the activity.
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).forEach { it.finish() }
                prefs.setTheme(theme)
                scope.cancel()
                slot.inbox.value = null
                field.set(slot, null)
            }
            run.waitForIdleSync()
            sent.forEach { files.file(it).delete() }
            db.close()
        }
    }
}
