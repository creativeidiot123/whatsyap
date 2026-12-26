package com.ankit.whatsyap

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

// Opt in only on a disposable emulator. The composer and viewer use an isolated
// writer with an in-memory Room database. No WhatsApp session or socket is needed.
class MediaFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext

    private fun find(node: AccessibilityNodeInfo, label: String): AccessibilityNodeInfo? {
        if (node.text?.startsWith(label) == true || node.contentDescription?.startsWith(label) == true ||
            node.actionList.any { it.label?.startsWith(label) == true }) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            find(child, label)?.let { return it }
        }
        return null
    }

    private fun describe(node: AccessibilityNodeInfo): String = buildString {
        append("[${node.className} ${node.text ?: node.contentDescription ?: ""} click=${node.isClickable} on=${node.isEnabled}")
        for (i in 0 until node.childCount) append(node.getChild(i)?.let(::describe) ?: " null")
        append("]")
    }

    private suspend fun click(label: String) {
        // Compose exposes virtual accessibility nodes. Walk those nodes directly
        // because the platform text search can skip the Compose subtree.
        val automation = instrumentation.uiAutomation
        repeat(80) {
            val root = automation.rootInActiveWindow
            var node = root?.let { find(it, label) }
            while (node != null && !node.isClickable) node = node.parent
            if (node != null && node.isEnabled && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            delay(150)
        }
        fail("Missing enabled control $label in ${automation.rootInActiveWindow?.let(::describe)}")
    }

    @Test fun galleryOpensAndSavesTheTappedMessageWithoutFetchingItsNeighbor() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("mediaUi") == "true")
        val activity = instrumentation.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val db = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
        val account = Account("web-test-ui-${java.util.UUID.randomUUID()}", "Local QA")
        val chat = Chat("chat", "Local QA")
        val files = MediaFiles(app, account.id)
        val image = android.graphics.Bitmap.createBitmap(320, 240, android.graphics.Bitmap.Config.ARGB_8888)
        val file = files.receivedFile(chat.id, "photo")
        file.parentFile!!.mkdirs()
        file.outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
        image.recycle()
        val spec = MediaSpec(MediaKind.Photo, "image/jpeg", "", file.length(), ticket = "AQ==", caption = "Local photo")
        val photo = Message(chat.id, "photo", 100, "Photo", "sender", Delivery.Incoming, media = spec)
        val next = photo.copy(id = "uncached", time = 101)
        val saved = CompletableDeferred<String>()
        var fetches = 0
        val owner = AccountWriter(account, db.store(), SystemClock, object : ChatSignals {
            override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = false
            override suspend fun fetch(message: Message, ticket: ByteArray, path: String, progress: (Long) -> Unit): Boolean {
                fetches++
                return false
            }
        })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val saves = MediaSaves(app, scope) { owner }
        try {
            db.store().receive(listOf(photo, next).map { ChatEvent.Received(it, chat.title, false) }, 102)
            instrumentation.runOnMainSync {
                activity.setContent {
                    MaterialTheme {
                        var current by remember { mutableStateOf<String?>(null) }
                        MediaTile(account.id, photo, {}, { current = photo.id }, {}) { owner }
                        current?.let { id ->
                            MediaGallery(account.id, chat, ContactBook.Empty, listOf(next, photo), id, { owner },
                                { current = it }, {
                                    saved.complete(it.id)
                                    saves.prepare(ThreadKey(account.id, chat.id), listOf(it))
                                })
                        }
                        SaveDialog(saves)
                    }
                }
            }
            // The label must still be there once the picture has loaded.
            delay(1500)
            click(app.getString(R.string.media_open))
            click(app.getString(R.string.media_save))
            assertEquals(photo.id, withTimeout(5000) { saved.await() })
            assertEquals(SaveState.Confirm(1, file.length(), 0), withTimeout(5000) {
                saves.state.first { it is SaveState.Confirm }
            })
            click(app.getString(android.R.string.cancel))
            click(app.getString(R.string.full_screen_status_viewer_back))
            assertEquals(0, fetches)
            assertFalse(files.file(next).exists())
        } finally {
            scope.cancel()
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
            file.delete()
            db.close()
        }
    }

    @Test fun recordQueueDownloadAndPlay() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("mediaUi") == "true")
        assumeTrue(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        assumeTrue((0..3).none { File(app.noBackupFilesDir, "web-$it/session.db").exists() })
        val activity = instrumentation.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val db = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
        val account = Account("web-test-ui-${java.util.UUID.randomUUID()}", "Local QA")
        val chat = Chat("123@g.us", "Local group", groupChat = true)
        val store = db.store()
        val files = MediaFiles(app, account.id)
        val played = CompletableDeferred<String>()
        val cancelled = CompletableDeferred<Unit>()
        var attempts = 0
        val recording = mutableListOf<Boolean>()
        val writer = AccountWriter(account, store, SystemClock, object : ChatSignals {
            override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String): Boolean {
                if (action == ChatAction.Played) played.complete("$chat/$sender/$ids")
                return true
            }
            override suspend fun fetch(message: Message, ticket: ByteArray, path: String, progress: (Long) -> Unit): Boolean {
                if (++attempts == 1) {
                    progress(requireNotNull(message.media).size / 2)
                    try { awaitCancellation() } finally { cancelled.complete(Unit) }
                }
                val outgoing = requireNotNull(store.nextPending(media = true).first())
                files.file(outgoing).copyTo(File(path), overwrite = true)
                return true
            }
        })
        try {
            store.initialize(listOf(chat to emptyList()))
            instrumentation.runOnMainSync {
                activity.setContent {
                    val messages by remember { store.history(chat.id, 5) }.collectAsState(emptyList())
                    MaterialTheme {
                        val received = messages.find { !it.mine }
                        if (received == null) {
                            val actions = rememberMediaComposer(account, chat, ContactBook.Empty, null, null, {}, { recording.add(it) }) { writer }
                            androidx.compose.foundation.layout.Column {
                                if (actions.voice.mode != VoiceRecorder.Mode.Idle) VoiceBar(actions.voice, remember { HoldDrag() })
                                Button(onClick = { actions.voice.start(held = false) }) { Text("Record fixture") }
                                Button(onClick = { actions.voice.send() }) { Text("Send fixture") }
                            }
                        } else MediaTile(account.id, received, {}, {}, {}) { writer }
                    }
                }
            }
            click("Record fixture")
            click(app.getString(R.string.media_pause))
            // Leaving asks first, and keeping it goes on with the same recording.
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            click(app.getString(R.string.voice_keep))
            click(app.getString(R.string.voice_resume))
            delay(2500)
            click("Send fixture")
            val outgoing = withTimeout(10_000) { store.nextPending(media = true).filterNotNull().first() }
            assertEquals(listOf(true, false), recording)
            val note = requireNotNull(outgoing.media)
            assertEquals(MediaKind.Voice, note.kind)
            assertEquals(64, note.previewBytes().size)
            val incoming = outgoing.copy(id = "incoming", author = "42@lid", delivery = Delivery.Incoming,
                media = note.copy(ticket = byteArrayOf(1).base64()))
            store.receive(listOf(ChatEvent.Received(incoming, chat.title, true)), SystemClock.now())
            click(app.getString(R.string.media_play))
            click(app.getString(android.R.string.cancel))
            withTimeout(5000) { cancelled.await() }
            assertFalse(played.isCompleted)
            assertFalse(files.file(incoming).exists())
            click(app.getString(R.string.media_play))
            assertEquals("123@g.us/42@lid/incoming", withTimeout(5000) { played.await() })
            assertEquals(note.size, files.file(incoming).length())
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
            for (row in store.history(chat.id, 5).first()) files.file(row).delete()
            db.close()
        }
    }
}
