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
}
