package com.ankit.whatsyap

import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK
import android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK
import androidx.activity.compose.setContent
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

// Runs the real app over a made-up account on a disposable emulator. The shots argument keeps pictures.
class WholeAppTest {
    private val run = InstrumentationRegistry.getInstrumentation()
    private val app = run.targetContext.applicationContext as android.app.Application
    private val account = Account("web-3-" + "e".repeat(64), "Local QA")
    private val dark = InstrumentationRegistry.getArguments().getString("dark") == "true"
    private val group = "1@g.us"
    private val ada = "491510001@s.whatsapp.net"
    private val grace = "491510002@s.whatsapp.net"
    private val linus = "491510003@s.whatsapp.net"
    private val typing = MutableSharedFlow<PeerPresence>(extraBufferCapacity = 8)
    private val yesterday = java.time.LocalDate.now().minusDays(1).atTime(22, 32).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val stopped = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val chats = FollowedChats { chat, action -> (if (action == ChatAction.Unsubscribe) stopped else asked) += chat; true }
    private val sent = java.util.concurrent.CopyOnWriteArrayList<Pair<String, ChatAction>>()
    private val removed = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val faces = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val photo = java.io.ByteArrayOutputStream().also {
        Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff2e7d32.toInt()) }.compress(Bitmap.CompressFormat.JPEG, 90, it)
    }.toByteArray()
    // Offline, so nothing but closing a chat uses it.
    private fun session(db: ChatStore) = object : WebConnection {
        override val accountId = account.id
        override val store = db
        override val state = MutableStateFlow<WebState>(WebState.Offline)
        override val followed = chats
        override suspend fun start() = false
        override suspend fun network(action: Int) = false
        override suspend fun alias(chat: String): String? = null
        override suspend fun submit(key: ThreadKey, id: String) = Submission.Rejected
        override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String) = false
        override suspend fun setting(key: String, value: String, photo: ByteArray): String? = null
        override suspend fun unlink() = Shutdown.LocalOnly
        // Only a group asked for through its community has a photo here.
        override val peerProfiles = PeerProfiles { jid, kind, through ->
            if (jid == group && kind == 0) ProfileReply("$linus\t\t0\n491510009@s.whatsapp.net\t\t1\tself\n\nCompose Developers\n", null, null, 0)
            else if (through != "9@g.us") null else ProfileReply(null, jid, photo, 0).also { faces += jid }
        }
    }
    private val groups = CompletableDeferred<org.json.JSONArray>()
    private val server = object : ChatSignals {
        override val activity = typing
        // WhatsApp answers a question about someone right away: a group with a number, a person with a time.
        override suspend fun signal(chat: String, action: ChatAction, sender: String, ids: String): Boolean {
            if (action == ChatAction.RevokeMemberMessage) removed += "$chat $sender $ids"
            if (action == ChatAction.Archive || action == ChatAction.Unarchive) sent += chat to action
            if (action == ChatAction.Subscribe) {
                chats.follow(chat)
                typing.tryEmit(
                    if (chat == group) PeerPresence(chat, PeerActivity.Online, count = 12)
                    else PeerPresence(chat, PeerActivity.Offline, yesterday))
            }
            return true
        }
        override suspend fun ask(request: org.json.JSONObject): Any? = when (request.getString("do")) {
            "communities" -> org.json.JSONArray("""[{"id":"9@g.us","title":"Compose Guild","parent":"","members":3},
                {"id":"1@g.us","title":"Compose Developers","parent":"9@g.us","members":1248}]""")
            "subgroups" -> groups.await()
            "join_subgroup" -> {
                assertEquals("9@g.us", request.getString("community"))
                if (request.getString("group") == "7@g.us") "joined" else "pending"
            }
            else -> null
        }
    }

    private fun nodes(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        if (node.isVisibleToUser) yield(node)
        for (i in 0 until node.childCount) node.getChild(i)?.let { yieldAll(nodes(it)) }
    }

    private fun seek(label: String, last: Boolean = false): AccessibilityNodeInfo? = run.uiAutomation.rootInActiveWindow?.let { root ->
        val found = nodes(root).filter { it.text?.contains(label) == true || it.contentDescription?.contains(label) == true }
        if (last) found.lastOrNull() else found.firstOrNull()
    }

    private suspend fun await(label: String, last: Boolean = false): AccessibilityNodeInfo {
        repeat(80) { seek(label, last)?.let { return it }; delay(100) }
        shoot("failed")
        throw AssertionError("Missing $label")
    }

    private suspend fun gone(label: String) {
        repeat(80) { if (seek(label) == null) return; delay(100) }
        shoot("failed")
        fail("Still shows $label")
    }

    private suspend fun press(label: String, action: Int = ACTION_CLICK, last: Boolean = false) {
        repeat(30) {
            var node: AccessibilityNodeInfo? = await(label, last)
            while (node != null && node.actionList.none { it.id == action }) node = node.parent
            if (node?.performAction(action) == true) return
            delay(100)
        }
        fail("Can't press $label")
    }

    private suspend fun pressExactly(label: String) {
        repeat(50) {
            var node = run.uiAutomation.rootInActiveWindow?.let { root ->
                nodes(root).firstOrNull { it.text?.toString() == label || it.contentDescription?.toString() == label }
            }
            while (node != null && !node.isClickable) node = node.parent
            if (node?.performAction(ACTION_CLICK) == true) return
            delay(100)
        }
        shoot("failed")
        fail("Can't press exactly $label")
    }

    private suspend fun type(text: String) {
        repeat(50) {
            val field = run.uiAutomation.rootInActiveWindow?.let { root -> nodes(root).firstOrNull { it.isEditable && it.isFocused } }
            val words = android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
            if (field?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, words) == true) return
            delay(100)
        }
        shoot("failed")
        fail("Can't type $text")
    }

    private fun back() = run.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)

    private fun top(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen).top

    private suspend fun shoot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("shots") != "true") return
        delay(900)
        File(requireNotNull(app.getExternalFilesDir("shots")), "app_$name${if (dark) "_dark" else ""}.png").outputStream().use {
            run.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 90, it)
        }
    }

    private suspend fun fill(store: ChatStore) {
        val now = SystemClock.now()
        fun got(chat: String, title: String, id: String, minutes: Int, text: String, author: String, note: String = "", mine: Boolean = false) =
            ChatEvent.Received(Message(chat, id, now - minutes * 60_000L, text, if (mine) "You" else author,
                if (mine) Delivery.Read else Delivery.Incoming, note = note), title, chat.endsWith("@g.us"))
        fun person(jid: String, lid: String, name: String) = ChatEvent.ContactSync(jid, lid, hasSaved = true, isSaved = true,
            hasPush = false, hasVerified = false, at = now, savedName = name, pushName = "", verifiedName = "")
        store.receive(listOf(
            person(ada, "42@lid", "Ada Lovelace"), person(grace, "43@lid", "Grace Hopper"), person(linus, "44@lid", "Linus Torvalds"),
            got(group, "Compose Developers", "g1", 60, "Has anyone tried the new spring for the filter chips?", grace),
            got(group, "Compose Developers", "g2", 58, "Yes! It feels much better on a small screen.", ada),
            got(group, "Compose Developers", "g3", 50, "I'll try it with the keyboard open too.", "", mine = true),
            got(group, "Compose Developers", "g4", 40, "@491510001 could you look at the tablet layout, too?", linus),
            got(group, "Compose Developers", "g6", 35, "Buy cheap followers here", linus),
            got(group, "Compose Developers", "g5", 30, "The list keeps its position when you go back.", linus),
            got(ada, "Ada Lovelace", "a1", 12, "Photo · At the lake", ada, "photo"),
            got(grace, "Grace Hopper", "h1", 20, "Voice message", grace, "voice"),
            got(linus, "Linus Torvalds", "l1", 25, "See you at six", linus, mine = true),
            got("2@g.us", "Weekend Walks", "w1", 90, "Video", ada, "video"),
            ChatEvent.CommunityMeta("9@g.us", "Compose Guild", isParent = true, parentGroupId = "", isDefaultSubgroup = false, description = "", memberCount = 3),
            ChatEvent.CommunityMeta(group, "Compose Developers", isParent = false, parentGroupId = "9@g.us", isDefaultSubgroup = false, description = "", memberCount = 1248),
        ), now)
        for (id in listOf("g1", "g2", "g4")) store.setPinnedLocal(group, id, Long.MAX_VALUE)
        store.setStarredLocal(group, "g5", true)
    }

    @Suppress("UNCHECKED_CAST")
    private fun slot() = LinkedAccounts::class.java.getDeclaredField("slots").apply { isAccessible = true }
        .get(linkedAccounts(app)).let { (it as List<LinkSlot>).last() }

    @Test fun chatsGroupsTabsAndTyping() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeUi") == "true")
        val db = Room.inMemoryDatabaseBuilder(app, AccountDatabase::class.java).build()
        val store = db.store()
        fill(store)
        val slot = slot()
        linkedAccounts(app).restored() // The slot empties itself once it has looked for a stored account.
        assertNull("This device has a linked account", slot.writer)
        val field = LinkSlot::class.java.getDeclaredField("writer").apply { isAccessible = true }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val prefs = AppPreferencesStore(app)
        val theme = prefs.state.value.theme
        val web = LinkSlot::class.java.getDeclaredField("activeWeb").apply { isAccessible = true }
        val quiet = AppPreferencesStore.quietClosedChats(app)
        run.runOnMainSync {
            prefs.setTheme(if (dark) AppThemePreference.AMOLED else AppThemePreference.LIGHT)
            prefs.setQuietClosedChats(true)
            web.set(slot, session(store))
            field.set(slot, AccountWriter(account, store, SystemClock, server))
            scope.launch {
                combine(store.summaries(), store.contacts()) { rows, people -> AccountState(account, true, rows, contacts = ContactBook(people)) }
                    .collect { slot.inbox.value = it }
            }
        }
        fun words(id: Int, vararg values: Any) = app.getString(id, *values)
        fun writes(chat: String, sender: String = "", activity: PeerActivity = PeerActivity.Typing) =
            assertTrue(typing.tryEmit(PeerPresence(chat, activity, 0, sender)))
        // Left by an earlier run of the app, with an older name for one group.
        SavedGroups(app.cacheDir).write(ThreadKey(account.id, "9@g.us"), org.json.JSONArray(
            """[{"id":"7@g.us","title":"Chess Club","members":31},{"id":"8@g.us","title":"Book Corner"}]"""))
        val activity = run.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            run.runOnMainSync { activity.setContent { WhatsYapApp(alert = null, consumed = {}) } }
            await("At the lake")
            withTimeout(15_000) { while (typing.subscriptionCount.value == 0) delay(50) }
            // The chat is stored under the phone number, and typing comes from the hidden address.
            writes("42@lid")
            await(words(R.string.peer_typing))
            writes(group, "43@lid")
            await(words(R.string.peer_name_typing, "Grace Hopper"))
            shoot("chats")
            writes("42@lid", activity = PeerActivity.Idle)
            gone(words(R.string.peer_typing))

            val tabs = listOf(R.string.nav_chats, R.string.updates, R.string.nav_communities, R.string.nav_you).map {
                Rect().also(await(words(it), last = true)::getBoundsInScreen).centerX()
            }
            assertEquals(tabs.sorted(), tabs)

            press(words(R.string.peer_name_typing, "Grace Hopper"))
            await(words(R.string.pinned_position, 3, 3))
            await(words(R.string.peer_name_typing, "Grace Hopper"))
            shoot("group")
            writes(group, "43@lid", PeerActivity.Idle)
            await(words(R.string.peer_online_count, 12))
            shoot("group_online")
            // What Linus wrote doesn't have his name in it, only his number behind it.
            press(words(R.string.search_messages))
            type("@linus")
            await("1 / 3")
            shoot("search_person")
            press(words(R.string.close))
            gone("1 / 3")
            press(words(R.string.pinned_all))
            delay(1_500)
            val sheet = await(words(R.string.pinned_all), last = true)
            assertTrue("The pinned list is cut off", top(await("Has anyone tried", last = true)) > top(sheet))
            shoot("pinned_list")
            back()
            delay(600)

            // A tap on a sender opens their card.
            pressExactly("Linus Torvalds")
            await("+491510003")
            shoot("member")
            back()
            gone("+491510003")
            // So does a tap on the face beside the message, which has no text of its own.
            repeat(50) {
                if (seek("+491510003") != null) return@repeat
                nodes(requireNotNull(run.uiAutomation.rootInActiveWindow))
                    .firstOrNull { it.text.isNullOrEmpty() && it.contentDescription?.toString() == "Linus Torvalds" && it.isClickable }
                    ?.performAction(ACTION_CLICK)
                delay(300)
            }
            await("+491510003")
            assertNull(seek(words(R.string.peer_no_photo)))
            back()
            gone("+491510003")

            press("keeps its position", ACTION_LONG_CLICK)
            val reactions = await("👍")
            val box = await(words(R.string.chat_input_placeholder))
            assertTrue("The reactions aren't above the text box", top(reactions) in (top(box) - 400)..top(box))
            shoot("selected")
            back()
            gone("👍")
            // This account is an admin of the group, so it can take back what Linus wrote.
            press("cheap followers", ACTION_LONG_CLICK)
            press(words(R.string.message_action_delete))
            await(words(R.string.message_delete_for_everyone))
            shoot("delete_as_admin")
            press(words(R.string.message_delete_for_everyone))
            await(words(R.string.message_deleted))
            gone("cheap followers")
            shoot("deleted_as_admin")
            assertEquals(listOf("$group $linus g6"), removed.toList())
            // Message in the card goes to the chat with that person.
            pressExactly("Linus Torvalds")
            await("+491510003")
            pressExactly(words(R.string.peer_message))
            await("See you at six")
            gone("+491510003")
            val seen = app.lastSeenWords(yesterday, java.time.LocalDate.now())
            await(seen)
            shoot("last_seen")
            press(seen)
            await(words(R.string.chat_info))
            await(seen, last = true)
            shoot("last_seen_info")
            back()
            gone(words(R.string.chat_info))
            assertTrue(typing.tryEmit(PeerPresence("44@lid", PeerActivity.Online)))
            await(words(R.string.link_online))
            gone(seen)
            shoot("online")
            back()
            // The group closed when the chat with the person opened, and that one just now.
            withTimeout(15_000) { while (stopped.size < 2) delay(100) }
            assertEquals(listOf(group, linus), stopped.toList())

            press(words(R.string.nav_communities), last = true)
            await("Compose Guild")
            // WhatsApp hasn't answered yet, but the groups are there already.
            await("Book Corner")
            assertFalse(groups.isCompleted)
            shoot("communities_saved")
            groups.complete(org.json.JSONArray("""[{"id":"1@g.us","title":"Compose Developers","members":1248},
                {"id":"7@g.us","title":"Chess Club","members":31},{"id":"8@g.us","title":"Book Swap","members":0}]"""))
            await("Book Swap")
            // The community's other groups come from the server and stay below the joined one.
            assertTrue(top(await("Chess Club")) > top(await(words(R.string.community_other_groups))))
            assertTrue(top(await(words(R.string.community_other_groups))) > top(await("Compose Developers", last = true)))
            withTimeout(15_000) { while (!faces.containsAll(listOf("7@g.us", "8@g.us"))) delay(100) }
            shoot("communities")
            // Joining a group turns it into a chat, unless an admin has to decide first.
            press("Book Swap")
            press(words(R.string.community_join), last = true)
            await(words(R.string.community_join_waiting))
            shoot("join_requested")
            back()
            gone(words(R.string.community_join_waiting))
            press("Chess Club")
            await(words(R.string.community_join))
            shoot("join")
            press(words(R.string.community_join), last = true)
            // The sheet shows the group's name as well, and would take the Back that follows.
            await(words(R.string.chat_input_placeholder))
            await("Chess Club")
            shoot("joined")
            // A shorter visit asks nothing, so closing the chat would have nothing to stop.
            withTimeout(15_000) { while ("7@g.us" !in asked) delay(100) }
            back()
            await(words(R.string.nav_communities))
            assertTrue(top(await("Chess Club")) < top(await(words(R.string.community_other_groups))))
            withTimeout(15_000) { while (stopped.size < 3) delay(100) }

            // Pinned from here, by the row and from the open chat, the group is pinned in its community only.
            val model = androidx.lifecycle.ViewModelProvider(activity)[InboxModel::class.java]
            suspend fun pins(chats: Boolean, community: Boolean) {
                repeat(300) { if (store.find(group)!!.run { pinned == chats && communityPinned == community }) return; delay(50) }
                shoot("failed")
                store.find(group)!!.run { fail("Wanted pins chats=$chats community=$community, got $pinned $communityPinned") }
            }
            press("Compose Developers", ACTION_LONG_CLICK, last = true)
            press(words(R.string.chat_action_pin))
            pins(chats = false, community = true)
            await(words(R.string.message_info_pinned))
            shoot("community_pinned")
            press("Compose Developers", last = true)
            await(words(R.string.chat_input_placeholder))
            press(words(R.string.chat_menu), last = true)
            press(words(R.string.chat_action_unpin))
            pins(chats = false, community = false)
            press(words(R.string.chat_menu), last = true)
            press(words(R.string.chat_action_pin))
            pins(chats = false, community = true)
            // The menu takes a Back that comes while it closes.
            await(words(R.string.chat_menu))
            back()
            await(words(R.string.nav_communities))
            store.pinInCommunity(group, false)
            // The same group opened from Chats is pinned in Chats only.
            press(words(R.string.nav_chats), last = true)
            gone(words(R.string.community_other_groups)) // Its row is in the community too.
            press("The list keeps its position")
            await(words(R.string.chat_input_placeholder))
            press(words(R.string.chat_menu), last = true)
            press(words(R.string.chat_action_pin))
            pins(chats = true, community = false)
            await(words(R.string.chat_menu))
            back()
            await("At the lake")
            store.pin(group, false)

            // Archiving and undoing it leave the pin alone.
            val walks = ThreadKey(account.id, "2@g.us")
            store.pin(walks.chatId, true)
            run.runOnMainSync { model.archiveAll(listOf(walks), true) }
            withTimeout(15_000) { while (model.extras.undo.value == null) delay(50) }
            assertTrue(store.find(walks.chatId)!!.run { archived && pinned })
            // Undo looks at what is on screen, so wait until the archived chat shows there.
            withTimeout(15_000) { while (model.accounts.value.flatMap { it.summaries }.none { it.chat.id == walks.chatId && it.chat.archived }) delay(50) }
            run.runOnMainSync { model.undoArchive() }
            withTimeout(15_000) { while (store.find(walks.chatId)!!.archived) delay(50) }
            assertTrue(store.find(walks.chatId)!!.pinned)
            assertEquals(listOf(ChatAction.Archive, ChatAction.Unarchive), sent.filter { it.first == walks.chatId }.map { it.second })
            store.pin(walks.chatId, false)
            press(words(R.string.nav_you), last = true)
            await(words(R.string.starred_title))
            shoot("you")
            press(words(R.string.starred_title))
            await("keeps its position")
            shoot("starred")
            back()
            gone("keeps its position")
            // Back while a page still slides in closes that page. The tab below it stays.
            press(account.label)
            delay(100)
            back()
            gone(words(R.string.wa_last))
            await(words(R.string.starred_title))

            // The rows stay under the finger when the selection or search replaces the header.
            press(words(R.string.nav_chats), last = true)
            val row = top(await("At the lake"))
            press("At the lake", ACTION_LONG_CLICK)
            await(words(R.string.chat_clear_selection))
            assertEquals(row, top(await("At the lake")))
            shoot("selecting")
            back()
            gone(words(R.string.chat_clear_selection))
            press(words(R.string.ui_home_appearance_search))
            await(words(R.string.full_screen_status_viewer_back))
            assertEquals(row, top(await("At the lake")))
            type("@linus")
            await("keeps its position")
            shoot("search_person_home")
            press(words(R.string.full_screen_status_viewer_back))

            press(words(R.string.home_menu))
            press(words(R.string.nav_settings))
            await(words(R.string.settings_appearance))
            gone("At the lake")
            shoot("settings")
            press(words(R.string.settings_quiet_closed))
            withTimeout(5_000) { while (AppPreferencesStore.quietClosedChats(app)) delay(50) }
            val before = stopped.toList()
            assertEquals(listOf(group, linus, "7@g.us"), before.take(3))
            shoot("settings_quiet_off")
            back()
            gone(words(R.string.settings_appearance))
            press("At the lake")
            await(words(R.string.chat_input_placeholder))
            delay(1_000)
            back()
            gone(words(R.string.chat_input_placeholder))
            delay(6_000)
            assertEquals("The setting is off", before, stopped.toList())
            prefs.setQuietClosedChats(true)

            // Sideways there is space for the inbox and a chat. From here on Android draws the app's own content.
            assertTrue(run.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_90))
            await(words(R.string.chat_choose))
            press("At the lake")
            await(words(R.string.chat_input_placeholder))
            await(words(R.string.nav_communities))
            shoot("wide")
            // The chat stays open when the phone is turned back and forth, and Back closes only the chat.
            assertTrue(run.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0))
            gone(words(R.string.nav_communities))
            await(words(R.string.chat_input_placeholder))
            assertTrue(run.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_90))
            await(words(R.string.nav_communities))
            await(words(R.string.chat_input_placeholder))
            // Each turn replaced the screen, but the chat is still open.
            delay(6_000)
            assertEquals("The open chat went quiet", before, stopped.toList())
            back()
            await(words(R.string.chat_choose))
            await("At the lake")
            withTimeout(15_000) { while (stopped.size <= before.size) delay(100) }
            assertEquals(before + ada, stopped.toList())
        } finally {
            run.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
            run.runOnMainSync {
                activity.finish()
                // Turning the phone replaced the activity.
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).forEach { it.finish() }
                prefs.setTheme(theme)
                prefs.setQuietClosedChats(quiet)
                web.set(slot, null)
                scope.cancel()
                slot.inbox.value = null
                field.set(slot, null)
            }
            db.close()
            SavedGroups.remove(app.cacheDir, account.id)
        }
    }
}
