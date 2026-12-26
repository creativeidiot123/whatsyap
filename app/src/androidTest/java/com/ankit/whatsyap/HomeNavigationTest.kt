package com.ankit.whatsyap

import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import java.io.ByteArrayOutputStream
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Opt in on a disposable phone emulator whose landscape width activates the two-pane layout.
class HomeNavigationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val automation get() = instrumentation.uiAutomation

    private fun find(node: AccessibilityNodeInfo, label: String, textOnly: Boolean = false): AccessibilityNodeInfo? {
        if (node.isVisibleToUser && (node.text?.toString() == label ||
                (!textOnly && node.contentDescription?.toString() == label))) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            find(child, label, textOnly)?.let { return it }
        }
        return null
    }

    // Rotating is asynchronous. A tap before it ends lands on a screen that is about to be recreated.
    private suspend fun startUpright() {
        assertTrue(automation.setRotation(UiAutomation.ROTATION_FREEZE_0))
        val display = app.getSystemService(android.hardware.display.DisplayManager::class.java)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)
        withTimeoutOrNull(5_000) { while (display.rotation != android.view.Surface.ROTATION_0) delay(50) }
            ?: error("The screen did not turn upright")
        automation.waitForIdle(500, 5_000)
    }

    /** Turning the phone replaces the activity. One that stays open would answer the next test as well. */
    private fun closeApp() = instrumentation.runOnMainSync {
        val open = ActivityLifecycleMonitorRegistry.getInstance()
        for (stage in Stage.entries) if (stage != Stage.DESTROYED) open.getActivitiesInStage(stage).toList().forEach { it.finish() }
    }

    private suspend fun awaitLabel(resource: Int, landscape: Boolean = false, click: Boolean = false) {
        val label = app.getString(resource)
        withTimeoutOrNull(15_000) {
            while (true) {
                val root = automation.rootInActiveWindow
                if (root != null) {
                    val bounds = Rect().also(root::getBoundsInScreen)
                    var node = find(root, label, textOnly = !click)
                    if (node != null && (click || (bounds.width() > bounds.height()) == landscape)) {
                        if (!click) break
                        while (node != null && !node.isClickable) node = node.parent
                        if (node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) break
                    }
                }
                delay(150)
            }
        } ?: error("Missing $label (landscape=$landscape, click=$click)")
    }

    @Test fun ownProfileRendersAndPhotoOpensWithoutAnotherRequest() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        val image = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        image.eraseColor(android.graphics.Color.BLUE)
        val data = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        val account = Account("web-0-test", "Test account")
        val session = object : SettingsSession {
            var requests = 0
            override suspend fun setting(key: String, value: String, photo: ByteArray) = "123456789\nProfile fixture"
            override suspend fun selfProfile(existingPhoto: String): ProfileReply {
                requests++
                return ProfileReply("About fixture", "test-photo", data, 0)
            }
        }
        startUpright()
        val activity = instrumentation.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    val scope = rememberCoroutineScope()
                    val settings = remember { AccountSettings(scope) { session } }
                    MaterialTheme {
                        ProfilePage(listOf(AccountState(account, true, emptyList())), null, {}, {}, AppPrefs(),
                            PrefChanges({}, {}, {}, {}), {}, {}, settings, true)
                    }
                }
            }
            awaitLabel(R.string.wa_about)
            val root = checkNotNull(automation.rootInActiveWindow)
            for (text in listOf("Profile fixture", "+123456789", "About fixture")) {
                assertTrue(text, find(root, text) != null)
            }
            awaitLabel(R.string.wa_photo, click = true)
            awaitLabel(R.string.close, click = true)
            awaitLabel(R.string.wa_about)
            instrumentation.runOnMainSync { assertTrue(session.requests == 1) }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        }
    }

    @Test fun settingsAndOriginTabSurviveLayoutChange() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        try {
            startUpright()
            instrumentation.startActivitySync(Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            awaitLabel(R.string.home_menu, click = true)
            awaitLabel(R.string.nav_settings, click = true)
            awaitLabel(R.string.settings_appearance)
            assertTrue(automation.setRotation(UiAutomation.ROTATION_FREEZE_90))
            awaitLabel(R.string.settings_appearance, landscape = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            awaitLabel(R.string.nav_chats, landscape = true)
            // The chats are there while Settings still slides away.
            fun settings() = automation.rootInActiveWindow?.let { find(it, app.getString(R.string.settings_appearance)) }
            repeat(20) { if (settings() != null) delay(100) }
            assertTrue(settings() == null)
        } finally {
            startUpright() // Otherwise the next test would start sideways.
            closeApp()
            automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        }
    }
}
