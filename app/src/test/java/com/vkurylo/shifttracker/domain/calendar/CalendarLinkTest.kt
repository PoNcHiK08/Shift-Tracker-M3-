package com.vkurylo.shifttracker.domain.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarLinkTest {

    @Test
    fun `linked and detached values read back`() {
        val link = CalendarLink.linked("abc123", "evt_20261217T150000Z")
        assertEquals("gcal:abc123:evt_20261217T150000Z", link)
        assertEquals(CalendarLink.Parsed("abc123", "evt_20261217T150000Z", detached = false), CalendarLink.parse(link))
        assertTrue(CalendarLink.isLinked(link))

        val off = CalendarLink.detach(link)
        assertEquals("gcal-off:abc123:evt_20261217T150000Z", off)
        assertEquals(CalendarLink.Parsed("abc123", "evt_20261217T150000Z", detached = true), CalendarLink.parse(off))
        assertFalse(CalendarLink.isLinked(off))
        assertEquals(off, CalendarLink.detach(off))
    }

    @Test
    fun `an event key with colons stays whole`() {
        assertEquals("a:b@1", CalendarLink.parse(CalendarLink.linked("cal", "a:b@1"))?.eventKey)
    }

    @Test
    fun `other external ids are not calendar imports and are never changed`() {
        for (uid in listOf(null, "", "abc@google.com", "gcal", "gcal:", "gcal:cal", "gcal::x", "gcal:cal:")) {
            assertNull(uid, CalendarLink.parse(uid))
            assertEquals(uid, CalendarLink.detach(uid))
        }
    }

    @Test
    fun `the sync id comes from the event, not its link state or time`() {
        val id = CalendarLink.syncId("cal", "e1")
        assertEquals(id, CalendarLink.syncIdOf("gcal:cal:e1"))
        assertEquals(id, CalendarLink.syncIdOf("gcal-off:cal:e1"))
        assertNotEquals(id, CalendarLink.syncId("cal", "e2"))
        assertNotEquals(id, CalendarLink.syncId("other", "e1"))
        assertNull(CalendarLink.syncIdOf("abc@google.com"))
    }

    @Test
    fun `a very long event key is kept as its hash, the same way every time`() {
        val long = "x".repeat(500)
        val link = CalendarLink.linked("cal", long)
        assertTrue(link.length < 100)
        assertEquals(link, CalendarLink.linked("cal", CalendarLink.storedEventKey(long)))
        assertEquals(CalendarLink.syncId("cal", long), CalendarLink.syncIdOf(link))
    }
}
