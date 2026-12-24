package com.vkurylo.shifttracker.domain.calc

import com.vkurylo.shifttracker.domain.model.ShiftWithJob
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** Which shifts share time with another one, read off the clock face (their breaks don't matter). */
object ShiftOverlap {
    /** A shift lasts at most 24 hours, so only those starting this many days before or after can reach another one. */
    const val DAYS_AROUND = 1L

    /**
     * Those of [others] that share time with a shift on [date] from [start] to [end], earliest first. One that starts
     * just when the other ends shares none. The shift itself, [ownId], is left out.
     */
    fun find(date: LocalDate, start: LocalTime, end: LocalTime, ownId: Long?, others: List<ShiftWithJob>): List<ShiftWithJob> {
        val (from, to) = span(date, start, end)
        return others.filter { other ->
            val (otherFrom, otherTo) = other.shift.let { span(it.date, it.start, it.end) }
            other.shift.id != ownId && from < otherTo && otherFrom < to
        }.sortedWith(compareBy({ it.shift.date }, { it.shift.start }, { it.shift.id }))
    }

    private fun span(date: LocalDate, start: LocalTime, end: LocalTime): Pair<LocalDateTime, LocalDateTime> =
        date.atTime(start) to (if (ShiftCalculator.isOvernight(start, end)) date.plusDays(1) else date).atTime(end)
}
