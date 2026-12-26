package com.ankit.whatsyap

import android.graphics.Bitmap
import androidx.room.Room
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Profile photos survive a restart of the app, and missed attachments are caught up with.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SavedMediaTest {
    private val app = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
    private val account = "web-saved-test"
    private val day = 86_400_000L
    private val ana = "17@lid"
    private val group = "12@g.us"
    private val jpeg = ByteArrayOutputStream().also {
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it)
    }.toByteArray()

    @After fun close() { db.close(); app.cacheDir.listFiles().orEmpty().forEach { it.deleteRecursively() } }

    private var wall = 1_000 * day
    private var asked = 0
    private var reply: ProfileReply? = ProfileReply(null, "1", jpeg, 0)
    private val link = MutableStateFlow<WebState>(WebState.Online)
    /** What a new start of the app has: empty memory and the same folder. */
    private fun started(): PeerProfiles {
        var clock = 0L
        return PeerProfiles({ clock.also { clock += 1_000 } }, link = link, faces = SavedFaces(File(app.cacheDir, "faces-$account")) { wall }) { _, _, _ -> asked++; reply }
    }

    @Test fun aPhotoIsAskedForOnceADayAcrossRestartsAndShownOffline() = runBlocking {
        assertNotNull(started().photo(ana, false, false))
        assertNotNull(started().photo(ana, false, false))
        assertEquals(1, asked)
        link.value = WebState.Offline
        wall += 2 * day
        val offline = started()
        assertFalse(offline.online)
        assertNotNull(offline.photo(ana, false, false))
        assertEquals(1, asked)
        // A failed request must not take the saved photo away.
        link.value = WebState.Online
        reply = null
        assertNotNull(started().photo(ana, false, false))
        assertEquals(2, asked)
        // Only WhatsApp's answer that there is no photo does.
        reply = ProfileReply(null, "", null, 0)
        assertNull(started().photo(ana, false, false))
        assertNull(started().saved(ana, false, false, ""))
        assertEquals(3, asked)
        assertNull(started().photo(ana, false, false))
        assertEquals(3, asked)
    }

    @Test fun aPhotoStaysOnScreenWhileANewerOneIsAskedFor() = runBlocking {
        var clock = 0L
        val profiles = PeerProfiles({ clock }) { _, _, _ -> reply }
        assertNull(profiles.peek(group, false, false, ""))
        val shown = profiles.photo(group, false, false)
        assertEquals(true, profiles.peek(group, false, false, "")?.fresh)
        clock = 900_000L
        val old = requireNotNull(profiles.peek(group, false, false, ""))
        assertSame(shown, old.bitmap)
        assertFalse(old.fresh)
    }

    @Test fun leavingAGroupAndUnlinkingRemoveTheirPhotos() = runBlocking {
        val profiles = started()
        profiles.photo(ana, false, false, group)
        profiles.photo(group, false, false)
        profiles.photo(ana, false, false)
        profiles.forgetGroup(group)
        assertNull(started().saved(ana, false, false, group))
        assertNull(started().saved(group, false, false, ""))
        assertNotNull(started().saved(ana, false, false, ""))
        SavedFaces.tidy(app.cacheDir, wall + 29 * day)
        assertNotNull(started().saved(ana, false, false, ""))
        SavedFaces.tidy(app.cacheDir, wall + 31 * day)
        assertNull(started().saved(ana, false, false, ""))
        profiles.photo(ana, false, false, "13@g.us")
        SavedFaces.remove(app.cacheDir, account)
        assertFalse(File(app.cacheDir, "faces-$account").exists())
    }

    private fun attachment(id: String, time: Long, delivery: Delivery = Delivery.Incoming, ticket: String? = "AAAA") = ChatEvent.Received(
        Message(group, id, time, "Photo", if (delivery == Delivery.Incoming) ana else "You", delivery,
            media = MediaSpec(MediaKind.Photo, "image/jpeg", "p", 3, ticket = ticket)), "Team", true, historical = true)

    @Test fun recentFilesThatAreMissingAreWantedNewestFirst() = runBlocking {
        val now = SystemClock.now()
        val files = MediaFiles(app, account)
        db.store().receive(listOf(attachment("old", now - 8 * day), attachment("a", now - 6 * day), attachment("b", now - 2 * day),
            attachment("mine", now - day, Delivery.Sent), attachment("sent here", now - day, Delivery.Sent, ticket = null),
            attachment("have", now - day / 2)), now)
        files.receivedFile(group, "have").apply { parentFile!!.mkdirs(); writeText("abc") }
        assertEquals(listOf("mine", "b", "a"), files.wanted(db.store(), now).map { it.id })
        val key = MediaCache.key(account, group)
        MediaCache.setDays(app, key, 3)
        assertEquals(listOf("mine", "b"), files.wanted(db.store(), now).map { it.id })
        // What somebody cleared by hand doesn't come back by itself.
        MediaCache.clear(app, key)
        assertTrue(files.wanted(db.store(), now).isEmpty())
    }

    @Test fun missedArrivalsAreCaughtUpAndAFailureIsTriedTwice() = runBlocking {
        withTimeout(5_000) {
            val callbacks = WebCallbacks(db.store()).apply { update(3, 0, "") }
            assertEquals(WebState.Online, callbacks.state.value)
            val seen = mutableListOf<String>()
            var missing = listOf("b", "a")
            suspend fun CoroutineScope.online() = launch(start = CoroutineStart.UNDISPATCHED) {
                callbacks.cacheWhileOnline({ missing.map { MessageRef(group, it) } }) { ref ->
                    seen.add(ref.id)
                    if (ref.id == "a") throw java.io.IOException("offline")
                }
            }
            val first = online()
            assertEquals(listOf("b", "a"), seen)
            // Eighteen at once is more than the queue holds, so the rest comes from the list.
            missing = listOf("late")
            repeat(20) { checkNotNull(callbacks.downloads)(MessageRef(group, "n$it")) }
            while ("late" !in seen) yield()
            first.cancelAndJoin()
            missing = listOf("a")
            repeat(3) { online().also { yield() }.cancelAndJoin() }
            assertEquals(2, seen.count { it == "a" })
        }
    }

    @Test fun aFullCacheOrALostConnectionNeverUsesUpAFile() = runBlocking {
        withTimeout(5_000) {
            val callbacks = WebCallbacks(db.store()).apply { update(3, 0, "") }
            val seen = mutableListOf<String>()
            var problem: Exception? = CacheFull()
            suspend fun CoroutineScope.online() = launch(start = CoroutineStart.UNDISPATCHED) {
                callbacks.cacheWhileOnline({ listOf(MessageRef(group, "a")) }) { ref ->
                    seen.add(ref.id)
                    if (ref.id == "a") problem?.let { throw it }
                }
            }
            val worker = online()
            // Each new arrival is a reason to look once more, and only one.
            repeat(3) { checkNotNull(callbacks.downloads)(MessageRef(group, "n$it")); yield() }
            assertEquals(4, seen.count { it == "a" })
            worker.cancelAndJoin()
            callbacks.update(4, 0, "")
            problem = java.io.IOException("offline")
            repeat(3) { online().also { yield() }.cancelAndJoin() }
            assertEquals(7, seen.count { it == "a" })
            // A file somebody stopped stays stopped.
            callbacks.update(3, 0, "")
            problem = CancellationException("stopped")
            repeat(3) { online().also { yield() }.cancelAndJoin() }
            assertEquals(8, seen.count { it == "a" })
        }
    }

    @Test fun recentHistoryIsQueuedAndOldHistoryIsNot() = runBlocking {
        val now = SystemClock.now()
        val queue = mutableListOf<MessageRef>()
        db.store().receive(listOf(attachment("new", now - day), attachment("old", now - 30 * day)), now, queue)
        assertEquals(listOf(MessageRef(group, "new")), queue)
    }
}
