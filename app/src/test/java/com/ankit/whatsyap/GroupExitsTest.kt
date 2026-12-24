package com.ankit.whatsyap

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GroupExitsTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = "123-45@g.us"
    private val group = Chat(id, "Team", groupChat = true, parentGroupId = "9@g.us")

    @Test fun onlyOrdinaryGroupsAndTheirRealSiblingsAreEligible() {
        val sibling = group.copy(id = "2@g.us")
        val invalid = listOf(group.copy(isCommunityParent = true), group.copy(metadataOnly = true),
            group.copy(groupChat = false), group.copy(id = "../1@g.us"))
        assertTrue(group.canLeave)
        assertFalse(group.copy(isDefaultSubgroup = true).canLeave)
        assertFalse(invalid.any { it.canLeave })
        val rows = listOf(group, sibling, group.copy(id = "8@g.us", parentGroupId = "")) + invalid.take(3)
        val summaries = rows.map { ChatSummary(it, null, null, null) }
        assertEquals(listOf(sibling), relatedGroups(group, summaries))
        assertTrue(relatedGroups(group.copy(parentGroupId = ""), summaries).isEmpty())
    }

    @Test fun duplicateLeaveIsIgnoredAndOnlyFreshMembershipRestoresWriting() = runBlocking {
        val dir = folder.newFolder()
        val exits = GroupExits(dir)
        val ready = CompletableDeferred<Boolean>()
        val leave = launch(start = CoroutineStart.UNDISPATCHED) { exits.leave(id) { ready.await() } }
        assertEquals(GroupExit.Leaving, exits.states.value[id])
        assertTrue(exits.readOnly(id))
        exits.leave(id) { error("duplicate") }
        ready.complete(true)
        leave.join()
        assertTrue(GroupExits(dir).readOnly(id))
        assertFalse(GroupExits(folder.newFolder()).readOnly(id))
        exits.leave(id) { error("already left") }
        var body = "info\t5\t7\n17@lid\t\t1\n\nTeam\nBody"
        val profiles = PeerProfiles({ 0L }, exits) { _, kind, _ ->
            check(kind == 0)
            ProfileReply(body, null, null, 0)
        }
        assertNull(profiles.photo("17@lid", false, false, id))
        val partial = requireNotNull(profiles.details(id))
        assertTrue(partial.adminsEdit && partial.announcementsOnly && partial.joinApproval && partial.partial)
        assertEquals(5, partial.memberCount)
        body = body.replace("1\n\n", "1\tself\n\n")
        assertSame(partial, profiles.details(id))
        assertTrue(exits.readOnly(id))
        profiles.forgetGroup(id)
        assertTrue(requireNotNull(profiles.details(id)).members.single().mine)
        assertFalse(GroupExits(dir).readOnly(id))
        assertFalse(exits.readOnly(id))
    }

    @Test fun rejectionCancellationAndReceiptFailureHaveDistinctOutcomes() = runBlocking {
        val dir = folder.newFolder()
        val exits = GroupExits(dir)
        exits.leave("../123@g.us") { error("bad address") }
        exits.leave("123@lid") { error("direct chat") }
        exits.leave(id) { false }
        assertEquals(GroupExit.Unconfirmed, exits.states.value[id])
        assertFalse(GroupExits(dir).readOnly(id))
        val pending = launch(start = CoroutineStart.UNDISPATCHED) { exits.leave(id) { awaitCancellation() } }
        pending.cancelAndJoin()
        assertEquals(GroupExit.Unconfirmed, exits.states.value[id])
        val broken = GroupExits(folder.newFile())
        broken.leave(id) { true }
        assertEquals(GroupExit.LeftUnsaved, broken.states.value[id])
        assertTrue(broken.readOnly(id))
    }

    @Test fun inFlightRosterCannotOutliveAnExitOrRestoreMembership() = runBlocking {
        val exits = GroupExits(folder.newFolder())
        val started = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        var calls = 0
        val profiles = PeerProfiles({ 0L }, exits) { _, _, _ ->
            if (++calls == 1) {
                started.complete(Unit)
                check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                ProfileReply("17@lid\t\t1\tself\n\nTeam\nOld", null, null, 0)
            } else null
        }
        val pending = async { profiles.details(id) }
        withTimeout(5000) { started.await() }
        exits.leave(id) { true }
        release.countDown()
        assertNull(pending.await())
        assertNull(profiles.details(id))
        assertEquals(2, calls)
        assertTrue(exits.readOnly(id))
    }

    @Test fun malformedMetadataIsRejected() {
        for (fields in listOf("-1\t1", "1\t16", "2\t", "1\t2\textra")) {
            assertNull(parseDetails(true, "info\t$fields\n17@lid\t\t0\n\nTeam\nBody"))
        }
        assertNull(parseDetails(true, "info\t1\t0\n17@lid\t\t0\tinvalid\n\nTeam\nBody"))
    }
}
