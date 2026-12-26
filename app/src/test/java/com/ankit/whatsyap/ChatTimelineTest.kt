package com.ankit.whatsyap

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ChatTimelineTest {
    private val first = Message("group", "a", Instant.parse("2026-03-28T22:59:00Z").toEpochMilli(),
        "First", "Ada", Delivery.Incoming)
    private val second = first.copy(id = "b", time = first.time + 60_000)
    private val reply = second.copy(id = "out", delivery = Delivery.Sent)

    @Test fun unreadLineCountsOnlyVisibleIncomingMessages() {
        val history = listOf(reply, second.copy(id = "deleted", revoked = true), second, first)
        assertEquals("b", firstUnreadId(history, 1))
        assertEquals("a", firstUnreadId(history, 2))
        assertNull(firstUnreadId(history, 3))
        assertNull(firstUnreadId(history, 0))
    }

    @Test fun groupsSplitAtLocalMidnightAndOnDirectionOrAuthorChange() {
        val berlin = ZoneId.of("Europe/Berlin")
        val utc = ZoneId.of("UTC")
        assertFalse(second.groupsWith(first, berlin))
        assertTrue(second.groupsWith(first, utc))
        assertFalse(second.groupsWith(reply, utc))
        assertFalse(second.groupsWith(first.copy(author = "Grace"), utc))
        assertFalse(second.groupsWith(null, utc))
    }

    @Test fun daylightSavingChangeDoesNotIntroduceAnotherDatePill() {
        val later = second.copy(time = second.time + 3 * 60 * 60_000)
        assertTrue(later.groupsWith(second, ZoneId.of("Europe/Berlin")))
    }

    @Test fun theJumpButtonShowsOnlyAwayFromTheNewestMessages() {
        assertFalse(isFarFromNewestMessages(2, 180, 600, 60))
        assertTrue(isFarFromNewestMessages(2, 181, 600, 60))
        assertFalse(isFarFromNewestMessages(5, 0, 600, 60))
        assertTrue(isFarFromNewestMessages(5, 1, 600, 60))
    }
}
