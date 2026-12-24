package com.vkurylo.shifttracker.domain.calc

import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.domain.model.Shift
import com.vkurylo.shifttracker.domain.model.ShiftWithJob
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class ShiftOverlapTest {
    private val day = LocalDate.of(2026, 12, 24)
    private val job = Job(id = 1, name = "BK", hourlyRateGrosze = 3000, color = 1)

    private fun shift(id: Long, start: String, end: String, date: LocalDate = day) =
        ShiftWithJob(Shift(id = id, jobId = 1, date = date, start = LocalTime.parse(start), end = LocalTime.parse(end), hourlyRateGrosze = 3000), job)

    private fun overlaps(start: String, end: String, vararg others: ShiftWithJob, ownId: Long? = null, date: LocalDate = day) =
        ShiftOverlap.find(date, LocalTime.parse(start), LocalTime.parse(end), ownId, others.toList()).map { it.shift.id }

    @Test
    fun anySharedMinuteCountsAndTouchingEndsDoNot() {
        val other = shift(1, "10:00", "14:00")
        assertEquals(listOf(1L), overlaps("13:59", "18:00", other))
        assertEquals(listOf(1L), overlaps("08:00", "10:01", other))
        assertEquals("inside it", listOf(1L), overlaps("11:00", "12:00", other))
        assertEquals("around it", listOf(1L), overlaps("08:00", "20:00", other))
        assertEquals("the same times", listOf(1L), overlaps("10:00", "14:00", other))
        assertEquals(emptyList<Long>(), overlaps("14:00", "18:00", other))
        assertEquals(emptyList<Long>(), overlaps("08:00", "10:00", other))
    }

    @Test
    fun shiftsPastMidnightReachTheNextDay() {
        val yesterday = shift(1, "18:30", "01:30", day.minusDays(1))
        assertEquals(listOf(1L), overlaps("01:00", "06:00", yesterday))
        assertEquals(emptyList<Long>(), overlaps("01:30", "06:00", yesterday))
        val tomorrow = shift(2, "05:00", "09:00", day.plusDays(1))
        assertEquals(listOf(2L), overlaps("22:00", "06:00", tomorrow))
        assertEquals(emptyList<Long>(), overlaps("22:00", "05:00", tomorrow))
        assertEquals("the same evening, but a day later", emptyList<Long>(), overlaps("18:30", "01:30", yesterday))
        assertEquals("equal times last 24 hours", listOf(2L), overlaps("08:00", "08:00", tomorrow))
    }

    @Test
    fun theShiftItselfIsLeftOutAndTheRestAreInOrder() {
        val own = shift(1, "08:00", "16:00")
        val late = shift(2, "15:00", "20:00")
        val night = shift(3, "22:00", "09:00", day.minusDays(1))
        assertEquals(listOf(3L, 2L), overlaps("08:00", "16:00", own, late, night, ownId = 1))
    }
}
