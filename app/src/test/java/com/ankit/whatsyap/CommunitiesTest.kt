package com.ankit.whatsyap

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommunitiesTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val personal = previewAccounts[0]
    private val work = previewAccounts[1]
    private val databases = mutableMapOf<Account, AccountDatabase>()

    private suspend fun store(account: Account): ChatStore {
        val db = databases.getOrPut(account) { AccountDatabase.open(context, account) }
        return db.store().apply { initialize(sampleChats(account, 10_000_000L)) }
    }

    private fun restart() {
        databases.values.forEach { it.close() }
        databases.clear()
    }

    @After
    fun cleanup() {
        restart()
        previewAccounts.forEach { context.deleteDatabase("preview-${it.id}.db") }
    }

    @Test
    fun communitiesAndGroupsSortPinnedFirstThenNewestMessages() = runBlocking {
        val states = previewAccounts.map { AccountState(it, true, store(it).summaries().first()) }
        val list = communities(states, null)
        // Work's Compose Guild is pinned (first), then Personal's Lake & Family (4m ago), then Personal's Compose Guild (23m ago).
        assertEquals(3, list.size)
        assertEquals(listOf(work.id to "comm-guild", personal.id to "comm-home", personal.id to "comm-guild"),
            list.map { it.account.id to it.id })
        // Within Work's Compose Guild, Compose Developers is pinned + newest, ahead of Analytical Engine Club.
        assertEquals(listOf("compose", "engine"), list[0].groups.map { it.chat.id })
        // Within Lake & Family, Family (4m ago) is ahead of Weekend Walks (61m ago).
        assertEquals(listOf("family", "weekend"), list[1].groups.map { it.chat.id })

        // Pinning Weekend Walks moves it above the newer Family group.
        store(personal).togglePin("weekend")
        // Pinning Personal's older Compose Guild moves it above unpinned Lake & Family.
        store(personal).toggleCommunityPin("comm-guild")

        val updated = previewAccounts.map { AccountState(it, true, store(it).summaries().first()) }
        val reordered = communities(updated, null)
        assertEquals(listOf(work.id to "comm-guild", personal.id to "comm-guild", personal.id to "comm-home"),
            reordered.map { it.account.id to it.id })
        assertEquals(listOf("weekend", "family"), reordered[2].groups.map { it.chat.id })
    }

    @Test
    fun communityParentsStayOutOfMainInboxAndSurviveRestart() = runBlocking {
        val workStore = store(work)
        val personalStore = store(personal)
        // Unpin work's community and pin personal's Lake & Family, then reopen databases.
        workStore.toggleCommunityPin("comm-guild")
        personalStore.toggleCommunityPin("comm-home")
        restart()

        val states = previewAccounts.map { AccountState(it, true, store(it).summaries().first()) }
        // Community parents must never show up in regular inbox rows.
        val rows = inbox(states, null)
        assertTrue(rows.none { it.chat.isCommunityParent })
        assertEquals(11, rows.size)

        val list = communities(states, null)
        assertEquals(personal.id to "comm-home", list.first().account.id to list.first().id)
        assertTrue(list.first().pinned)
        assertFalse(list.first { it.account.id == work.id && it.id == "comm-guild" }.pinned)
    }

    @Test
    fun incomingCommunityMetaLinksSubgroupsAndPreservesLocalPin() = runBlocking {
        val db = store(work)
        val parentId = "900@g.us"
        val subId = "901@g.us"
        // Subgroup arrives before parent metadata; user pins the synthesized community locally.
        db.receive(listOf(
            ChatEvent.Received(Message(subId, "m1", 20_000_000L, "Hello guild", "Ada", Delivery.Incoming), "General", true),
            ChatEvent.CommunityMeta(subId, "General", isParent = false, parentGroupId = parentId, isDefaultSubgroup = true, description = "", memberCount = 12),
        ), 20_000_000L)
        db.toggleCommunityPin(parentId, "General")
        // Later parent metadata arrives from history sync: fills title/description/memberCount without wiping pin.
        db.receive(listOf(
            ChatEvent.CommunityMeta(parentId, "Builders Hub", isParent = true, parentGroupId = "", isDefaultSubgroup = false, description = "Daily builds and notes", memberCount = 84, updated = 20_000_000L),
        ), 20_000_000L)

        val state = AccountState(work, true, db.summaries().first())
        val hub = communities(listOf(state), work.id).single { it.id == parentId }
        assertTrue(hub.pinned)
        assertEquals("Builders Hub", hub.title)
        assertEquals("Daily builds and notes", hub.description)
        assertEquals(84, hub.memberCount)
        assertEquals(listOf(subId), hub.groups.map { it.chat.id })
        assertTrue(hub.groups.single().chat.isDefaultSubgroup)
    }

    @Test
    fun groupSearchMatchesTitlePreviewAndDraft() = runBlocking {
        val personalStore = store(personal)
        personalStore.saveDraft("weekend", "pack raincoat", null)
        val state = AccountState(personal, true, personalStore.summaries().first())
        val home = communities(listOf(state), personal.id).single { it.id == "comm-home" }
        assertEquals(listOf("family"), filterCommunityGroups(home.groups, "sunday").map { it.chat.id })
        assertEquals(listOf("weekend"), filterCommunityGroups(home.groups, "raincoat").map { it.chat.id })
        assertEquals(listOf("weekend"), filterCommunityGroups(home.groups, "WALKS").map { it.chat.id })
        assertTrue(filterCommunityGroups(home.groups, "nonexistent").isEmpty())
    }

    @Test
    fun quietSubgroupAppearsInCommunityButNotMainInboxAndRemotePinDoesNotWipeCommunityPin() = runBlocking {
        val db = store(work)
        val parentId = "777@g.us"
        val quietSubId = "778@g.us"
        db.receive(listOf(
            ChatEvent.CommunityMeta(parentId, "Quiet Guild", isParent = true, parentGroupId = "", isDefaultSubgroup = false, description = "Low traffic", memberCount = 14, updated = 15_000_000L),
            ChatEvent.CommunityMeta(quietSubId, "Rules", isParent = false, parentGroupId = parentId, isDefaultSubgroup = true, description = "", memberCount = 14, updated = 14_000_000L),
        ), 15_000_000L)
        db.toggleCommunityPin(parentId)
        // A remote pin=false update for the community parent must not clear the local community pin.
        db.receive(listOf(ChatEvent.Update(parentId, null, 10, 16_000_000L, "false")), 16_000_000L)

        val state = AccountState(work, true, db.summaries().first())
        val guild = communities(listOf(state), work.id).single { it.id == parentId }
        assertTrue(guild.pinned)
        assertEquals(listOf(quietSubId), guild.groups.map { it.chat.id })
        // Quiet subgroup has no messages yet (metadataOnly = true), so it stays out of the main Chats inbox.
        assertTrue(inbox(listOf(state), work.id).none { it.chat.id == quietSubId || it.chat.id == parentId })
    }

    @Test
    fun groupsNotJoinedAreListedApartAndJoinedOnesNeverAre() {
        fun group(id: String, change: Chat.() -> Chat = { this }) =
            ChatSummary(Chat(id, id, groupChat = true, parentGroupId = "9@g.us").change(), null, null, null)
        val state = AccountState(work, true, listOf(
            ChatSummary(Chat("9@g.us", "School", groupChat = true, isCommunityParent = true), null, null, null),
            group("1@g.us") { copy(updated = 5) }, group("2@g.us") { copy(updated = 90, pinned = true) },
            group("3@g.us") { copy(archived = true) }, group("4@g.us") { copy(locked = true) },
        ), exits = mapOf("2@g.us" to GroupExit.Left))
        val listed = mapOf(ThreadKey(work.id, "9@g.us") to
            listOf("1", "2", "3", "4", "6", "5").map { CommunityGroup("$it@g.us", "Group $it", 8) })
        val school = communities(listOf(state), null, listed).single()
        // A group that was left can be joined again, but only while the community lists it.
        assertEquals(listOf("1@g.us"), school.groups.map { it.chat.id })
        assertEquals(listOf("2@g.us", "5@g.us", "6@g.us"), school.others.map { it.id })
        assertTrue(inbox(listOf(state), null).any { it.chat.id == "2@g.us" })
        // Otherwise it comes after the joined ones, whatever is pinned or newer.
        val unlisted = communities(listOf(state), null).single()
        assertEquals(listOf("1@g.us", "2@g.us"), unlisted.groups.map { it.chat.id })
        assertTrue(unlisted.others.isEmpty())
        assertEquals(4, school.groupCount)
        // An archived one too, but a locked one stays out of sight.
        val gone = communities(listOf(state.copy(exits = mapOf("3@g.us" to GroupExit.Left, "4@g.us" to GroupExit.Left))), null, listed).single()
        assertEquals(listOf("3@g.us", "5@g.us", "6@g.us"), gone.others.map { it.id })
        // Without a stored community, the group that was left still gives it a name instead of a raw id.
        val nameless = state.copy(summaries = state.summaries.filter { it.chat.id == "2@g.us" })
        assertEquals("2@g.us", communities(listOf(nameless), null, listed).single().title)
        // The same community in another account knows nothing of this list.
        assertTrue(communities(listOf(state.copy(account = personal)), null, listed).single().others.isEmpty())
    }
}
