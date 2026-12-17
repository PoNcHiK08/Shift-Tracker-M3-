package com.vkurylo.shifttracker.domain.calendar

import com.vkurylo.shifttracker.domain.model.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JobMatcherTest {

    private val bk = Job(id = 1, name = "BK", hourlyRateGrosze = 1, color = 0)
    private val bkMall = Job(id = 2, name = "BK Mall", hourlyRateGrosze = 1, color = 0)
    private val shop = Job(id = 3, name = "Сільпо", hourlyRateGrosze = 1, color = 0)
    private val matcher = JobMatcher(listOf(bk, bkMall, shop), mapOf(shop.id to "Silpo; магазин\n", bk.id to " ,Burger King, "))

    @Test
    fun `a name counts as a whole word in any case`() {
        assertEquals(bk, matcher.match("bk 16-01"))
        assertEquals(bk, matcher.match("Zmiana (BK)"))
        assertEquals(bk, matcher.match("BK-rano"))
        assertNull(matcher.match("BKX"))
        assertNull(matcher.match("abk"))
        assertNull(matcher.match("B K"))
        assertNull(matcher.match(""))
        assertNull(matcher.match(null))
    }

    @Test
    fun `the longest matching name wins, spaces inside it may vary`() {
        assertEquals(bkMall, matcher.match("BK Mall nocka"))
        assertEquals(bkMall, matcher.match("bk   mall"))
        assertEquals(bk, matcher.match("BK, potem Mall"))
    }

    @Test
    fun `extra names work like the job's own, in Cyrillic and Polish too`() {
        assertEquals(bk, matcher.match("Burger king wieczór"))
        assertEquals(shop, matcher.match("сільпо"))
        assertEquals(shop, matcher.match("Магазин зранку"))
        assertEquals(shop, matcher.match("silpo"))
    }

    @Test
    fun `between names of the same length the one earlier in the title wins`() {
        val a = Job(id = 10, name = "AA", hourlyRateGrosze = 1, color = 0)
        val b = Job(id = 11, name = "BB", hourlyRateGrosze = 1, color = 0)
        assertEquals(b, JobMatcher(listOf(a, b)).match("BB then AA"))
    }

    @Test
    fun `extra names are tidied for saving`() {
        assertEquals("Burger King, bk2", JobMatcher.normalizeAliases(" Burger King ;bk2,, burger king\n"))
        assertEquals("", JobMatcher.normalizeAliases(" , ;"))
    }
}
