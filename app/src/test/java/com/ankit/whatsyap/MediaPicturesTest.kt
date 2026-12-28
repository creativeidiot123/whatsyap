package com.ankit.whatsyap

import android.graphics.Bitmap
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A sandbox of its own and one screen test, for the reason given at AppNavTest. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], instrumentedPackages = ["com.ankit.whatsyap.pictures.sandbox"])
class MediaPicturesTest {
    @get:Rule val folder = TemporaryFolder()

    private fun root(view: View): RootForTest? = view as? RootForTest
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    @Test fun aPictureThatScrollsBackIsThereInTheFirstFrameAndReadOnce() {
        MediaPictures.clear()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val reads = AtomicInteger()
        val picture = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        var shown by mutableStateOf(true)
        var id by mutableStateOf("a")
        val seen = ArrayList<Bitmap?>()
        fun until(done: () -> Boolean) {
            repeat(200) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                if (done()) return
                Thread.sleep(5)
            }
            throw AssertionError("Never happened: $seen")
        }
        try {
            controller.get().setContent {
                if (shown) seen += rememberPicture(id) {
                    reads.incrementAndGet()
                    if (id == "broken") error("not a picture") else picture
                }
            }
            until { seen.lastOrNull() != null }
            assertNull("Read while the frame was built", seen.first())
            // The row leaves the screen and comes back.
            shown = false
            until { true }
            seen.clear()
            shown = true
            until { seen.isNotEmpty() }
            assertSame(picture, seen.first())
            assertEquals(1, reads.get())
            // Another one in the same place never shows the first one's picture, and one that can't be read stays empty.
            seen.clear()
            id = "broken"
            until { reads.get() == 2 }
            until { true }
            assertTrue("$seen", seen.isNotEmpty() && seen.all { it == null })
            assertNull(MediaPictures.peek("broken"))
            // Nothing stays in memory once the app is out of sight.
            assertNotNull(MediaPictures.peek("a"))
            RuntimeEnvironment.getApplication().onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertNull(MediaPictures.peek("a"))

            // The whole tile: a photo that is on this phone doesn't offer its download again when it scrolls back.
            val app = RuntimeEnvironment.getApplication()
            val message = Message("1@g.us", "photo", 1, "", "ada", Delivery.Incoming, media = MediaSpec(MediaKind.Photo, "image/jpeg", "", 3))
            MediaFiles(app, "web-3-test").file(message).apply { requireNotNull(parentFile).mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
            var row by mutableStateOf(true)
            controller.get().setContent { if (row) MediaTile("web-3-test", message, {}, {}, {}) { null } }
            fun offers(): String? {
                fun all(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::all)
                val root = checkNotNull(root(controller.get().window.decorView)).semanticsOwner.unmergedRootSemanticsNode
                return all(root).firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.OnClick)?.label }
            }
            val open = app.getString(R.string.media_open)
            until { offers() == open }
            row = false
            until { offers() == null }
            row = true
            var first: String? = null
            until { first = offers(); first != null }
            assertEquals(open, first)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun aFileThatWasThereStartsAsReadyUntilItIsRemoved() = runBlocking {
        val file = folder.newFile("picture").apply { writeBytes(byteArrayOf(1)) }
        assertEquals(DownloadState.Missing, MediaCache.last(file))
        assertEquals(DownloadState.Ready, MediaCache.observe(file) { file.isFile }.first())
        assertEquals(DownloadState.Ready, MediaCache.last(file))
        val other = folder.newFile("other")
        for (key in listOf(file, file to 1L, other to 1L)) MediaPictures.keep(key, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        MediaCache.remove(file)
        assertEquals(DownloadState.Missing, MediaCache.last(file))
        assertEquals(listOf(false, false, true), listOf(file, file to 1L, other to 1L).map { MediaPictures.peek(it) != null })
        // Android can empty the cache folder by itself. The next look notices.
        file.writeBytes(byteArrayOf(1))
        MediaCache.observe(file) { file.isFile }.first()
        assertTrue(file.delete())
        assertEquals(DownloadState.Missing, MediaCache.observe(file) { file.isFile }.first())
        assertEquals(DownloadState.Missing, MediaCache.last(file))
    }
}
