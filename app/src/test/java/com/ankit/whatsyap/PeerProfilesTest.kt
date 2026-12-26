package com.ankit.whatsyap

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class PeerProfilesTest {
    private val group = "12@g.us"
    private val raw = "17@lid\t123@s.whatsapp.net\t1\n18@lid\t\t0\n\nTeam\nHey 👋\n\n19@lid\t\t1"

    @Test fun rosterIncludesSilentMembersAndDoesNotInterpretDescriptionAsMembers() {
        val details = requireNotNull(parseDetails(true, raw))
        assertEquals("Team", details.title)
        assertEquals("Hey 👋\n\n19@lid\t\t1", details.description)
        assertEquals(listOf(GroupMember("17@lid", "123@s.whatsapp.net", true),
            GroupMember("18@lid", null, false)), details.members)
        assertEquals(raw, parseDetails(false, raw)?.description)
        assertEquals(1024, parseDetails(true, (1..1024).joinToString("") { "$it@lid\t\t0\n" } + "\nTeam\n")?.members?.size)
        for (invalid in listOf("", "\nTeam\n", "17@lid\t\t1\n", "0@lid\t\t1\n\nTeam\n",
            "17@lid\tbad\t0\n\nTeam\n", "17@lid\t\t2\n\nTeam\n")) assertNull(parseDetails(true, invalid))
    }

    @Test fun aliasUpdatesDoNotDuplicateMembersOrRouteToAConflictingIdentity() {
        val person = "17@lid"
        val number = "123@s.whatsapp.net"
        val details = requireNotNull(parseDetails(true,
            "$person\t\t1\tself\n$person\t$number\t0\n\nTeam\n"))
        assertEquals(listOf(GroupMember(person, number, admin = true, mine = true)), details.members)
        val phoneFirst = "$number\t$number\t1\n$person\t$number\t0\tself\n"
        val phoneLast = "$person\t$number\t0\tself\n$number\t$number\t1\n"
        for (rows in listOf(phoneFirst, phoneLast)) {
            assertEquals(details.members, parseDetails(true, rows + "\nTeam\n")?.members)
        }
        assertNull(parseDetails(true, "$person\t$number\t0\n18@lid\t$number\t1\n\nTeam\n"))
        assertNull(parseDetails(true, "$person\t$number\t0\n$person\t456@s.whatsapp.net\t0\n\nTeam\n"))
    }

    @Test fun existingDirectChatUsesAccountAndAliasWithoutInventingPhoneNumbers() {
        val state = AccountState(Account("a", "One"), true, listOf(
            ChatSummary(Chat("17@lid", "Person"), null, null, null)
        ), contacts = ContactBook(listOf(Contact("123@s.whatsapp.net", "17@lid", savedName = "Ana"))))
        val members = requireNotNull(parseDetails(true, raw)).members
        val contact = members.first().contact(state).withExistingChat(state)
        assertEquals("a", contact.account.id)
        assertEquals("Ana", contact.displayName)
        assertEquals("17@lid", contact.existingChatId)
        assertEquals("+123", contact.phone)
        assertNull(members.last().contact(state).phone)
    }

    @Test fun duplicateScreensShareOnlyTheirSessionAndExpiredInfoIsReloaded() = runBlocking {
        var clock = 0L
        val requests = AtomicInteger()
        val profiles = PeerProfiles({ clock }) { id, kind, _ ->
            assertEquals(group, id)
            assertEquals(0, kind)
            requests.incrementAndGet()
            ProfileReply(raw, null, null, 0)
        }
        val values = List(12) { async { profiles.details(group) } }.awaitAll()
        assertTrue(values.all { it === values.first() && it != null })
        assertEquals(1, requests.get())
        val other = PeerProfiles({ clock }) { _, _, _ -> null }
        assertNull(other.details(group))
        clock = 120_000L
        assertNotNull(profiles.details(group))
        assertEquals(2, requests.get())
    }

    @Test fun privacyDenialIsCachedAndRateLimitsBlockBothKindsOfReads() = runBlocking {
        var clock = 0L
        val calls = mutableListOf<Int>()
        val profiles = PeerProfiles({ clock }) { _, kind, _ ->
            calls.add(kind)
            ProfileReply(null, "", null, if (calls.size == 2) 900 else 0)
        }
        List(8) { async { profiles.photo("17@lid", false, false) } }.awaitAll()
        assertEquals(listOf(1), calls)
        clock = 900_000L
        assertNull(profiles.photo("17@lid", false, false))
        clock += 899_999L
        assertNull(profiles.details(group))
        assertNull(profiles.photo(group, true, false))
        assertEquals(listOf(1, 1), calls)
        clock++
        assertNull(profiles.photo(group, true, false))
        assertEquals(listOf(1, 1, 3), calls)
    }

    @Test fun groupAccessNeverGrantsPhotoAccessInAnotherContext() = runBlocking {
        var clock = 0L
        val calls = mutableListOf<Pair<Int, String>>()
        val profiles = PeerProfiles({ clock }) { _, kind, context ->
            calls.add(kind to context)
            ProfileReply(null, "", null, 0)
        }
        for (context in listOf(group, "", "34@g.us", group)) {
            profiles.photo("17@lid", false, false, context)
            clock += 1000
        }
        assertEquals(listOf(1 to group, 1 to "", 1 to "34@g.us"), calls)
    }

    @Test fun detailCooldownStopsPhotoWorkAcrossTheSession() = runBlocking {
        var clock = 0L
        var calls = 0
        val profiles = PeerProfiles({ clock }) { _, _, _ ->
            calls++
            ProfileReply(null, null, null, 120)
        }
        assertNull(profiles.details(group))
        clock = 119_999
        assertNull(profiles.photo("17@lid", false, false))
        assertEquals(1, calls)
        clock++
        assertNull(profiles.photo("17@lid", false, false))
        assertEquals(2, calls)
    }

    @Test fun staleFailuresExpireAndDoNotPoll() = runBlocking {
        var clock = 0L
        var calls = 0
        val profiles = PeerProfiles({ clock }) { _, _, _ ->
            if (++calls == 1) null else ProfileReply(raw, null, null, 0)
        }
        assertNull(profiles.details(group))
        clock += 29_999
        assertNull(profiles.details(group))
        assertEquals(1, calls)
        clock++
        assertEquals("Team", profiles.details(group)?.title)
    }

    @Test fun whatAGroupKnowsAboutItsMembersReachesTheContactBookOnce() = runBlocking {
        val rows = "17@lid\t123@s.whatsapp.net\t1\t\t+1∙∙3\n18@lid\t\t1\t\t+55∙∙00\n19@lid\t\t0\t\t@ana\n20@lid\t\t0\tself\t\n\nTeam\n"
        var clock = 0L
        val heard = mutableListOf<List<ChatEvent>>()
        var online = false
        val profiles = PeerProfiles({ clock }, learn = { online.also { ok -> if (ok) heard.add(it) } }) { _, _, _ -> ProfileReply(rows, null, null, 0) }
        val details = requireNotNull(profiles.details(group))
        assertTrue(heard.isEmpty()) // The link was lost, so the same names have to come again.
        online = true
        for (at in listOf(120_000L, 240_000L)) { clock = at; profiles.details(group) }
        val book = ContactBook(heard.single().map { mergeContactSync(emptyList(), it as ChatEvent.ContactSync) })
        assertEquals(listOf("+123", "~+55∙∙00", "~@ana", "~…20"), listOf("17@lid", "18@lid", "19@lid", "20@lid").map(book::displaySender))
        assertTrue(details.members.last().mine)
        val state = AccountState(Account("a", "One"), true, emptyList())
        assertEquals("+55∙∙00", details.members[1].contact(state).displayName)
    }

    // The server shows everyone an admin's number, which used to push their name aside.
    @Test fun anAdminIsNamedLikeEveryoneElseAndTheNumberIsOnlyTheFallback() {
        val details = requireNotNull(parseDetails(true, "17@lid\t123@s.whatsapp.net\t1\t\tAna\n18@lid\t\t0\t\tBen\n" +
            "19@lid\t456@s.whatsapp.net\t1\t\t+4∙∙6\n20@lid\t789@s.whatsapp.net\t1\t\t+789\n21@lid\t321@s.whatsapp.net\t1\n\nTeam\n"))
        val book = ContactBook(details.people.map { mergeContactSync(emptyList(), it) })
        assertEquals(listOf("~Ana", "~Ben", "+456", "+789", "+321"), details.members.map { book.displaySender(it.jid) })
        // The member list says the same before the contact book has heard of anyone.
        val state = AccountState(Account("a", "One"), true, emptyList())
        assertEquals(listOf("Ana", "Ben", "+456", "+789", "+321"), details.members.map { it.contact(state).displayName })
        assertEquals("+123", details.members.first().contact(state).phone)
    }

    @Test fun aGroupThatOnlyKnowsAMaskedNumberDoesNotTakeAnAdminsNameAway() {
        fun heard(row: String) = requireNotNull(parseDetails(true, "$row\n\nTeam\n")).people.single()
        val named = heard("17@lid\t123@s.whatsapp.net\t1\t\tAna")
        val masked = heard("17@lid\t\t0\t\t+1∙∙3")
        for (order in listOf(listOf(named, masked), listOf(masked, named))) {
            val row = order.fold(emptyList<Contact>()) { known, next -> listOf(mergeContactSync(known, next)) }.single()
            assertEquals("~Ana", ContactBook(listOf(row)).displaySender("17@lid"))
        }
    }

    @Test fun aPersonAnswerSplitsWhoFromAbout() {
        val details = requireNotNull(parseDetails(false, "user\t123@s.whatsapp.net\t17@lid\tShop\t\nHey\nyou"))
        assertEquals("Hey\nyou", details.description)
        assertEquals("Shop", ContactBook(details.people.map { mergeContactSync(emptyList(), it) }).displaySender("17@lid"))
        assertNull(parseDetails(false, "user\t\nHey"))
    }

    @Test fun aStandInNeverReplacesANameSomeoneChose() {
        fun name(at: Long, push: String, alias: String? = null) = ChatEvent.ContactSync("17@lid", alias, hasSaved = false, isSaved = false,
            hasPush = true, hasVerified = false, at = at, savedName = "", pushName = push, verifiedName = "")
        val standIn = requireNotNull(parseDetails(true, "17@lid\t\t0\t\t+49∙∙12\n\nTeam\n")).people.single()
        fun shown(vararg events: ChatEvent.ContactSync): String {
            val row = events.fold(emptyList<Contact>()) { known, next -> listOf(mergeContactSync(known, next)) }.single()
            return ContactBook(listOf(row)).displaySender("17@lid")
        }
        // Names from the first history sync carry no time, which is where a stand-in could slip past them.
        assertEquals("~Ana", shown(name(0, "Ana"), standIn))
        assertEquals("~Ana", shown(standIn, name(0, "Ana")))
        assertEquals("~Ana", shown(name(5, "Ana"), standIn))
        assertEquals("~+49∙∙12", shown(standIn))
        // The history knew the number and a roster the hidden address, until something linked the two.
        val halves = listOf(mergeContactSync(emptyList(), standIn), mergeContactSync(emptyList(), name(0, "Ana").copy(jid = "4912@s.whatsapp.net")))
        for (rows in listOf(halves, halves.reversed())) {
            val linked = mergeContactSync(rows, name(-1, "", "4912@s.whatsapp.net").copy(hasPush = false))
            assertEquals("~Ana", ContactBook(listOf(linked)).displaySender("17@lid"))
        }
        assertEquals("~@ana", shown(standIn, name(-1, "@ana")))
        // The whole number beats the one with a hidden middle, in a chat's title too.
        val known = mergeContactSync(listOf(mergeContactSync(emptyList(), standIn)), name(0, "", "4912@s.whatsapp.net").copy(hasPush = false))
        val book = ContactBook(listOf(known))
        assertEquals("+4912", book.displaySender("17@lid"))
        assertEquals("+4912", book.displayChatTitle(Chat("17@lid", "17@lid")))
    }
}
