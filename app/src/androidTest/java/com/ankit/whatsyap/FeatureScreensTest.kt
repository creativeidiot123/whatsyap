package com.ankit.whatsyap

import android.content.Intent
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

// Opens every feature screen once on a disposable emulator, with a made-up server and an in-memory database.
// Set the shots argument to true to keep a picture of each.
class FeatureScreensTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as android.app.Application
    private val account = Account("web-test-screens", "Local QA")

    private fun shows(node: AccessibilityNodeInfo, label: String): Boolean =
        node.text?.contains(label) == true || node.contentDescription?.contains(label) == true ||
            (0 until node.childCount).any { i -> node.getChild(i)?.let { shows(it, label) } == true }

    private fun shoot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("shots") != "true") return
        val folder = requireNotNull(app.getExternalFilesDir("shots"))
        File(folder, "$name.png").outputStream().use {
            instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 90, it)
        }
    }

    private suspend fun await(name: String, label: String) {
        repeat(60) {
            if (instrumentation.uiAutomation.rootInActiveWindow?.let { shows(it, label) } == true) {
                delay(700)
                shoot(name)
                return
            }
            delay(100)
        }
        shoot("$name-failed")
        fail("$name never showed $label")
    }

    private val server = object : ChatSignals {
        override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = true
        override suspend fun fetch(message: Message, ticket: ByteArray, path: String, progress: (Long) -> Unit) = false
        override suspend fun ask(request: JSONObject): Any? = when (request.getString("do")) {
            "audience" -> JSONObject().put("mode", "unknown").put("count", 12)
            "posts" -> JSONObject().put("before", JSONObject.NULL).put("posts", JSONArray()
                .put(JSONObject("""{"id":"A","server":2,"at":1766570000000,"text":"The museum opens late on Friday.","views":1200,"reactions":[["👍",14],["❤️",3]]}""")))
            else -> JSONObject()
        }
    }

    private fun card(id: String, note: String = "", link: String = "", votes: String = "", text: String = id, reactions: String = "") =
        Message("1@g.us", id, 1766570000000, text, "42@lid", Delivery.Incoming, note = note, link = link, votes = votes, reactions = reactions)

    // A recording ends after its sending has begun, so the first lock goes before the second.
    @Test fun theScreenTurnsAgainAfterOverlappingLocks() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        val activity = instrumentation.startActivitySync(
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            var first by mutableStateOf(true)
            var second by mutableStateOf(false)
            fun step(change: () -> Unit): Int {
                instrumentation.runOnMainSync(change)
                Thread.sleep(500)
                return activity.requestedOrientation
            }
            val locked = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED
            assertEquals(locked, step { activity.setContent { if (first) KeepOrientation(); if (second) KeepOrientation() } })
            assertEquals(locked, step { second = true })
            assertEquals(locked, step { first = false })
            assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, step { second = false })
        } finally { instrumentation.runOnMainSync { activity.finish() } }
    }

    private fun node(label: String): AccessibilityNodeInfo {
        fun search(node: AccessibilityNodeInfo): AccessibilityNodeInfo? =
            if (node.text?.toString() == label || node.contentDescription?.toString() == label) node
            else (0 until node.childCount).firstNotNullOfOrNull { i -> node.getChild(i)?.let(::search) }
        repeat(60) {
            instrumentation.uiAutomation.rootInActiveWindow?.let(::search)?.let { return it }
            Thread.sleep(100)
        }
        throw AssertionError("Missing $label")
    }

    // An account's filter has a long press, so it is not built from the same button as the others.
    @Test fun filtersLineUpAndTheSelectionCountIsNotCutOff() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        val activity = instrumentation.startActivitySync(
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            val message = Message("1@g.us", "a", 1766570000000, "Hi", "42@lid", Delivery.Incoming)
            instrumentation.runOnMainSync {
                activity.setContent { MaterialTheme {
                    Column(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.White).safeDrawingPadding()) {
                        MessageSelectionBar(listOf(message), true, {}, {}, {}, false, {}, {}, false, null, {}, null, {}, {}, null, {})
                        HomeFilterButtonGroup(listOf(HomeFilterSegment("a", "Groups", false, {}),
                            HomeFilterSegment("b", "Account 1", false, {}, androidx.compose.material.icons.Icons.Rounded.Person, onLongClick = {})))
                    }
                } }
            }
            val bounds = listOf("Groups", "Account 1").map { android.graphics.Rect().also(node(it)::getBoundsInScreen) }
            node(app.getString(R.string.ui_chat_1_selected))
            Thread.sleep(500)
            shoot("filters")
            val picture = instrumentation.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
            val edges = bounds.map { box ->
                (box.top - 40..box.bottom).first { y -> picture.getPixel(box.centerX(), y) != android.graphics.Color.WHITE }
            }
            assertEquals(edges[0].toFloat(), edges[1].toFloat(), 1f)
        } finally { instrumentation.runOnMainSync { activity.finish() } }
    }

    @Test fun everyNewScreenOpens() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        val db = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
        val writer = AccountWriter(account, db.store(), SystemClock, server)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val posts = StatusPosts(app, scope, { writer }, { _, _ -> })
        val channels = Channels(app, scope, { writer }, { _, _ -> })
        val state = AccountState(account, true, emptyList())
        val picture = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff3f7d6e.toInt()) }
        var screen by mutableStateOf<@Composable () -> Unit>({})
        val activity = instrumentation.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        suspend fun open(name: String, label: String, content: @Composable () -> Unit) {
            instrumentation.runOnMainSync { screen = content }
            await(name, label)
        }
        fun words(id: Int) = app.getString(id)
        try {
            instrumentation.runOnMainSync {
                activity.setContent { WhatsYapTheme {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) { key(screen) { screen() } }
                } }
            }
            open("cards", "Lunch?") {
                LazyColumn(Modifier.safeDrawingPadding().padding(8.dp)) {
                    for (message in listOf(
                        card("poll", requireNotNull(pollNote("Lunch?", listOf("Pizza", "Sushi"), single = true))),
                        card("place", placeNote(48.137154, 11.576124, "Marienplatz")),
                        card("contact", contactNote(listOf("Ada Lovelace" to "+4915112345678"))),
                        card("link", link = LinkCard("https://example.org/a", "Example page", "A short description", "").encode(), text = "https://example.org/a"),
                    )) item { Bubble(account.id, message, group = true, first = true, last = true, onRetry = null, onReply = {}, onQuote = {},
                        card = CardActions(vote = { _, _ -> }, openContact = {})) }
                }
            }
            open("poll_create", words(R.string.poll_question)) { PollSheet({}) {} }
            open("contacts", words(R.string.contacts_from_phone)) { ContactsSheet(state, {}) {} }
            open("emoji", "👍") { EmojiSheet(null, {}) {} }
            open("reactions", words(R.string.reactions_title)) { ReactionsSheet("""{"42@lid":"👍"}""", ContactBook.Empty, null) {} }
            val chats = AccountState(account, true, listOf("Ada" to false, "Chess" to true, "Hiking" to true).mapIndexed { i, (name, group) ->
                ChatSummary(Chat("$i@${if (group) "g.us" else "s.whatsapp.net"}", name, group, updated = 9L - i), null, null, null)
            })
            fun row(name: String) = generateSequence(node(name)) { it.parent }.firstOrNull { it.isClickable || !it.isEnabled }
            open("forward_once", words(R.string.forward_one_group)) {
                ChatPickerSheet(R.string.message_forward_title, listOf(chats), forwardLimit(listOf(card("m").copy(forwarded = 1))), {}) {}
            }
            row("Chess")!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            delay(700)
            shoot("forward_once_picked")
            fun usable() = listOf("Ada", "Chess", "Hiking").map { name -> row(name)!!.let { it.refresh() && it.isEnabled } }
            withTimeoutOrNull(5_000) { while (usable() != listOf(true, true, false)) delay(100) }
            assertEquals(listOf(true, true, false), usable())
            open("forward_many", app.resources.getQuantityString(R.plurals.pick_limit, 1, 1)) {
                ChatPickerSheet(R.string.message_forward_title, listOf(chats), forwardLimit(listOf(card("m").copy(forwarded = 5))), {}) {}
            }
            open("stickers", words(R.string.stickers_make)) { StickerSheet(account.id, { writer }, noMedia(scope), {}) }
            open("sticker_finish", words(R.string.stickers_save)) { StickerFinish(picture) {} }
            open("editor", words(R.string.edit_draw)) { PhotoEditor(picture, false, {}) {} }
            val guild = ThreadKey(account.id, "9@g.us")
            val chess = CommunityGroup("7@g.us", "Chess Club for everyone in the neighbourhood", 31)
            open("join_list", words(R.string.community_join_requested)) {
                LazyColumn(Modifier.safeDrawingPadding()) {
                    otherGroups(guild, listOf(chess, chess.copy(id = "8@g.us", title = "Book Swap")),
                        mapOf(ThreadKey(account.id, "8@g.us") to GroupJoin.Requested)) {}
                }
            }
            open("join_refused", words(R.string.community_join_refused)) { JoinGroupSheet(guild, chess, GroupJoin.Refused, {}) {} }
            open("status_text", String.format(app.resources.configuration.locales[0], "%d", 12)) { TextStatusComposer(account, posts) {} }
            val channel = Channel(account.id, "1@newsletter", "City news", "What is on", 5300, "abc", Channel.Role.Admin)
            instrumentation.runOnMainSync { channels.show(channel) }
            open("channel", "The museum") { channels.open.collectAsState().value?.let { ChannelPage(it, channels) } }
            open("status_view", "Good morning") {
                StatusViewer(StatusThread(account, "42@lid", listOf(Status("s", "42@lid", "Good morning", 0xff7a4b9d.toInt(), 1766570000000, Long.MAX_VALUE))),
                    ContactBook.Empty, false, posts, {}, null) {}
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            scope.cancel()
            db.close()
        }
    }

    private fun noMedia(scope: CoroutineScope) = MediaActions({}, {}, VoiceRecorder(app, scope, {}, { _, _ -> }, {}), { false }, {}, { _, _ -> })
}
