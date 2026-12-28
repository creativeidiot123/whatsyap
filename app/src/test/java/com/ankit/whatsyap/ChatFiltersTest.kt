package com.ankit.whatsyap

import android.content.Context
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ChatFiltersTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val home = Account("web-0-a", "Home")
    private val work = Account("web-1-b", "Work")
    private val ada = "491510001@s.whatsapp.net"
    private val hidden = "42@lid"
    private val team = "1@g.us"
    private val own = ChatFilter.new().copy(name = "Family")

    private fun state(account: Account, vararg chats: Chat, contacts: ContactBook = ContactBook.Empty) =
        AccountState(account, true, chats.map { ChatSummary(it, null, null, null) }, contacts = contacts)

    private val states = listOf(
        state(home, Chat(ada, "Ada", unread = 2, updated = 9), Chat("5@g.us", "Walks", groupChat = true, updated = 8),
            Chat("6@g.us", "Old", groupChat = true, archived = true, unread = 1, updated = 7)),
        state(work, Chat(team, "Team", groupChat = true, unread = 3, updated = 6, mutedUntil = Long.MAX_VALUE),
            Chat("8@g.us", "Launch", groupChat = true, unread = 1, updated = 5), Chat("7@s.whatsapp.net", "Grace", updated = 4),
            Chat("9@s.whatsapp.net", "Secret", locked = true, unread = 1, updated = 3)),
    )

    private fun shown(filter: ChatFilter, query: String = "", from: List<AccountState> = states) =
        filterRows(inbox(from, null), filter, query).map { it.chat.title }

    private fun clear() {
        for (file in listOf("chat_filters", "whatsyap_prefs")) context.getSharedPreferences(file, 0).edit().clear().commit()
    }
    @Before fun before() = clear()
    @After fun after() = clear()

    @Test fun theFiltersOfTheAppKeepWorkingAsBefore() {
        assertEquals(listOf("Ada", "Walks", "Team", "Launch", "Grace"), shown(ChatFilter.All))
        assertEquals(listOf("Walks", "Team", "Launch"), shown(ChatFilter.Groups))
        assertEquals(listOf("Ada", "Grace"), shown(ChatFilter.People))
        assertEquals(listOf("Ada", "Team", "Launch"), shown(ChatFilter.Unread))
        assertEquals(listOf("Old"), shown(ChatFilter.Archived.copy(hidden = true)))
        // A search also finds archived chats, but only those the filter lets through.
        assertEquals(listOf("Old"), shown(ChatFilter.Groups, "old"))
        assertTrue(shown(ChatFilter.People, "old").isEmpty())
    }

    @Test fun conditionsAddUpAndPickedChatsComeOnTop() {
        val filter = own.copy(kind = FilterKind.Groups, accounts = setOf(work.id), unread = true, unmuted = true)
        assertEquals(listOf("Launch"), shown(filter))
        assertEquals(listOf("Ada", "Launch"), shown(filter.copy(always = setOf(ThreadKey(home.id, ada)))))
        assertTrue(shown(filter.copy(never = setOf(ThreadKey(work.id, "8@g.us")))).isEmpty())
        assertEquals(listOf("Grace"), shown(own.copy(kind = FilterKind.Picked, always = setOf(ThreadKey(work.id, "7@s.whatsapp.net")))))
        // The same chat in the other account was not picked.
        assertTrue(shown(own.copy(kind = FilterKind.Picked, always = setOf(ThreadKey(home.id, "7@s.whatsapp.net")))).isEmpty())
    }

    @Test fun aPickedChatThatIsLockedOrArchivedLaterStaysAway() {
        val all = setOf(ThreadKey(work.id, "9@s.whatsapp.net"), ThreadKey(home.id, "6@g.us"))
        assertTrue(shown(own.copy(kind = FilterKind.Picked, always = all)).isEmpty())
    }

    @Test fun aPickedPersonIsStillFoundUnderTheirOtherAddress() {
        val book = ContactBook(listOf(Contact(ada, alias = hidden, savedName = "Ada")))
        val filter = own.copy(kind = FilterKind.Picked, always = setOf(ThreadKey(home.id, hidden)))
        val merged = listOf(state(home, Chat(ada, "Ada"), contacts = book))
        assertEquals(listOf("Ada"), shown(filter, from = merged))
        val before = listOf(state(home, Chat(hidden, "Ada"), contacts = book))
        assertEquals(listOf("Ada"), shown(filter.copy(always = setOf(ThreadKey(home.id, ada))), from = before))
        assertTrue(filter.always.without(inbox(merged, null).single()).isEmpty())
    }

    @Test fun anAccountsFilterKnowsWhichAccountsItReaches() {
        assertTrue(ChatFilter.Groups.reaches(home.id))
        assertFalse(own.copy(accounts = setOf(work.id)).reaches(home.id))
        assertTrue(own.copy(accounts = setOf(work.id), always = setOf(ThreadKey(home.id, ada))).reaches(home.id))
        assertFalse(own.copy(kind = FilterKind.Picked).reaches(home.id))
    }

    @Test fun aNewAccountGetsItsOwnPlaceAndTheOthersKeepTheirs() {
        val store = ChatFilterStore(context)
        val one = listOf(home.id)
        store.change(one) { row -> row.map { if (it.account == home.id) it.copy(hidden = true) else it }.moved(ChatFilter.of(home.id).id, -4) }
        val row = filterRow(store.state.value, listOf(home.id, work.id))
        assertEquals(listOf(home.id, null, null, null, null, work.id), row.map { it.account })
        assertEquals(listOf(true, false), row.filter { it.account != null }.map { it.hidden })
        // While an account is still opening a change must not lose its place.
        store.change(emptyList()) { it.with(own) }
        assertTrue(filterRow(store.state.value, one).single { it.account == home.id }.hidden)
        assertEquals(own, store.state.value[1])
        // Work comes second. Home and Work are away while the row changes, and both stand where they were.
        store.change(listOf(home.id, work.id)) { it.moved(ChatFilter.of(work.id).id, -4) }
        val order = store.state.value.map { it.id }
        assertEquals(listOf(home.id, work.id), store.state.value.mapNotNull { it.account })
        store.change(emptyList()) { all -> all.map { it.copy(hidden = true) } }
        assertEquals(order, store.state.value.map { it.id })
    }

    @Test fun everythingSurvivesARestart() {
        val filter = own.copy(kind = FilterKind.People, accounts = setOf(home.id), unread = true, unmuted = true, hidden = true,
            always = setOf(ThreadKey(work.id, team)), never = setOf(ThreadKey(home.id, ada)))
        val store = ChatFilterStore(context)
        store.change(listOf(home.id)) { it.with(filter).map { place -> if (place.id == ChatFilter.GROUPS) place.copy(name = "Crowds") else place } }
        val again = ChatFilterStore(context).state.value
        assertEquals(store.state.value, again)
        assertEquals(filter, again.first())
        assertEquals("Crowds", again.single { it.id == ChatFilter.GROUPS }.name)
        store.change(listOf(home.id)) { row -> row.filter { it.id != filter.id } }
        assertTrue(ChatFilterStore(context).state.value.none { it.own })
    }

    @Test fun unlinkingLeavesNoChatsOfThatAccountBehind() {
        val store = ChatFilterStore(context)
        store.change(listOf(home.id, work.id)) {
            it.with(own.copy(always = setOf(ThreadKey(work.id, team), ThreadKey(home.id, ada)), never = setOf(ThreadKey(work.id, "8@g.us"))))
        }
        store.forget("web-1-")
        val saved = context.getSharedPreferences("chat_filters", 0).getString("filters", null)!!
        assertFalse(saved.contains(work.id))
        assertFalse(saved.contains(team))
        assertEquals(setOf(ThreadKey(home.id, ada)), ChatFilterStore(context).state.value.first().always)
        assertTrue(store.state.value.any { it.account == home.id })
        // A filter made for that account must not turn into one for every chat.
        store.change(listOf(home.id)) { it.with(ChatFilter.new().copy(name = "Work", accounts = setOf(work.id))) }
        store.forget("web-1-")
        assertTrue(shown(store.state.value.first(), from = states.take(1)).isEmpty())
    }

    @Test fun theOldUnreadSwitchIsTakenOver() {
        fun unread() = ChatFilterStore(context).state.value.single { it.id == ChatFilter.UNREAD }
        assertTrue(unread().hidden)
        context.getSharedPreferences("whatsyap_prefs", 0).edit().putBoolean("show_unread_filter", true).commit()
        assertFalse(unread().hidden)
    }

    @Test fun damagedOrNewerDataFallsBack() {
        val prefs = context.getSharedPreferences("chat_filters", 0)
        prefs.edit().putString("filters", "[{").commit()
        assertEquals(4, ChatFilterStore(context).state.value.size)
        prefs.edit().putString("filters", """[{"id":"own/1","name":"A","kind":"Later"},{"id":"own/1","name":"B"}]""").commit()
        val read = ChatFilterStore(context).state.value
        assertEquals(FilterKind.All, read.first().kind)
        assertEquals(listOf("own/1", "groups", "people", "unread", "archived"), read.map { it.id })
    }

    @Test fun theEditorSavesOnlyWhatItShows() {
        assertFalse(ChatFilter.new().complete)
        assertTrue(ChatFilter.Groups.complete)
        assertFalse(own.copy(kind = FilterKind.Picked).complete)
        val switched = own.copy(name = " Family ", kind = FilterKind.Picked, unread = true, accounts = setOf(home.id),
            always = setOf(ThreadKey(home.id, ada)), never = setOf(ThreadKey(work.id, team))).tidy()
        assertEquals(own.copy(kind = FilterKind.Picked, always = setOf(ThreadKey(home.id, ada))), switched)
        assertTrue(switched.complete)
    }

    @Test fun movingStopsAtTheEndsAndKeepsLateArrivals() {
        val row = listOf(ChatFilter.Groups, ChatFilter.People, ChatFilter.Unread)
        assertEquals(row, row.moved(ChatFilter.GROUPS, -1))
        assertEquals(listOf("people", "groups", "unread"), row.moved(ChatFilter.GROUPS, 1).map { it.id })
        assertEquals(listOf("unread", "groups", "people"), row.inOrder(listOf("unread", "groups")).map { it.id })
    }
}
