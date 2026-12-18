package com.vkurylo.shifttracker.domain.calendar

import com.vkurylo.shifttracker.domain.calc.ShiftCalculator
import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.domain.model.Shift
import com.vkurylo.shifttracker.domain.model.currentRates
import com.vkurylo.shifttracker.domain.model.withRates
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** One occurrence of an event in the chosen calendar (a recurring event has one per date). */
data class CalendarInstance(
    /** Unique in the calendar; the same on every phone for a synced calendar (see CalendarSource). */
    val eventKey: String,
    val title: String?,
    val beginMillis: Long,
    val endMillis: Long,
    val allDay: Boolean = false,
)

/** A shift as stored: also deleted ones (tombstones), which still carry their link. */
data class StoredShift(val shift: Shift, val syncId: String, val deleted: Boolean = false)

/**
 * What one import changes. [added] are new shifts (id 0) and shifts the calendar brings back (a tombstone's id);
 * [changed] got a new day, time or job; [linked] are shifts entered by hand, or from a calendar chosen before, that
 * now follow an event; [kept] are shifts changed or deleted by hand under a calendar chosen before that now hold the
 * chosen calendar's event, still detached: only their link is written, a deleted one stays deleted. [removed] are the
 * ids of shifts whose event is gone. Nothing else is written.
 */
data class CalendarImportPlan(
    val added: List<Shift> = emptyList(),
    val changed: List<Shift> = emptyList(),
    val linked: List<Shift> = emptyList(),
    val removed: List<Long> = emptyList(),
    /** Events that can't be a shift: all-day, no time or longer than 24 hours, or no job for them. */
    val skipped: Int = 0,
    val kept: List<Shift> = emptyList(),
) {
    val writes: Int get() = added.size + changed.size + linked.size + removed.size + kept.size
    val isEmpty: Boolean get() = writes == 0
}

/**
 * Turns the chosen calendar's events into shifts, one way: the calendar is read, never written.
 *
 * - An event is a shift on the day it starts: 16:00–01:30 is one shift from 16:00 that day to 01:30 the next.
 *   Its job is the one its title names ([JobMatcher]), otherwise [defaultJob]. All-day events, events without
 *   time and events over 24 hours are skipped.
 * - Only events that start within [window] count, and only shifts within it can be removed: what lies
 *   outside isn't looked at.
 * - A shift linked to an event ([CalendarLink]) follows it: a new day, time or job updates it (a new job also
 *   brings that job's current rates; the break is kept, cut down if it no longer fits), a deleted event deletes it.
 *   Its note, rates and break are otherwise the user's.
 * - A shift entered by hand (or from a .ics file) is never changed, except that one with the same day, start and
 *   end as an event that has no shift yet is linked to it instead of getting a duplicate.
 * - After switching calendars, the new calendar's events (copies or moved ones, with new ids) take over the shifts of
 *   the calendar chosen before on the same day at a time that overlaps theirs, instead of doubling them: one still
 *   linked follows the new event from then on; one changed by hand there stays as the user made it and only holds
 *   the new event, detached, so it is neither updated nor doubled; one deleted by hand there at the event's very times
 *   stays deleted and keeps the new event out. One that the old calendar's import removed because its event was moved out of it comes back
 *   as the same record.
 *   (Phones of one account with import on should choose the same calendar: two calendars would take such shifts
 *   from each other.)
 * - A detached shift (changed or deleted by hand) keeps its event from ever being imported again, and is never
 *   updated or removed by the calendar: the user's version wins.
 * - Two linked shifts for one event (two phones imported it before syncing) become one, chosen the same way on
 *   every phone; the others are removed.
 * - Running it again with nothing changed in the calendar changes nothing.
 */
object CalendarImportPlanner {

    private val MAX_LENGTH: Duration = Duration.ofHours(24)

    fun plan(
        calendarKey: String,
        instances: List<CalendarInstance>,
        stored: List<StoredShift>,
        jobs: List<Job>,
        defaultJob: Job?,
        aliases: Map<Long, String>,
        window: ClosedRange<LocalDate>,
        zone: ZoneId,
        /** False while some events can't be told apart yet (not synced): then no shift is removed for a gone event. */
        removeGone: Boolean = true,
    ): CalendarImportPlan {
        val matcher = JobMatcher(jobs, aliases)
        var skipped = 0

        // The events as shifts, by event key.
        val wanted = LinkedHashMap<String, Wanted>()
        for (instance in instances) {
            val key = CalendarLink.storedEventKey(instance.eventKey)
            if (key in wanted) continue
            val begin = Instant.ofEpochMilli(instance.beginMillis).atZone(zone)
            val date = begin.toLocalDate()
            if (date !in window) continue
            val length = Duration.ofMillis(instance.endMillis - instance.beginMillis)
            val start = begin.toLocalTime().truncatedTo(ChronoUnit.MINUTES)
            val end = Instant.ofEpochMilli(instance.endMillis).atZone(zone).toLocalTime().truncatedTo(ChronoUnit.MINUTES)
            val noTime = length < Duration.ofMinutes(1) || (start == end && length < MAX_LENGTH)
            val job = matcher.match(instance.title) ?: defaultJob
            if (instance.allDay || noTime || length > MAX_LENGTH || job == null) {
                skipped++
                continue
            }
            wanted[key] = Wanted(CalendarLink.linked(calendarKey, key), CalendarLink.syncId(calendarKey, key), date, start, end, job)
        }

        // This calendar's links, by event key. Other calendars' links and other shifts aren't this import's.
        val byKey = stored
            .mapNotNull { s -> CalendarLink.parse(s.shift.externalUid)?.takeIf { it.calendarKey == calendarKey }?.let { it to s } }
            .groupBy({ it.first.eventKey }, { LinkedShift(it.second, it.first.detached) })
        // Shifts that may already be an event that has none in this calendar yet, the first kind that has one first.
        // Those of a calendar chosen before (e.g. the main one, before "Shifts" with the events moved or copied there)
        // count at a time that overlaps the event's; those entered by hand or from a .ics file only at the same times.
        val previous = stored.mapNotNull { s ->
            CalendarLink.parse(s.shift.externalUid)?.takeIf { it.calendarKey != calendarKey }?.let { s to it.detached }
        }
        val takeOver = listOf(
            // Changed by hand there: the user's version, kept as it is.
            TakeOver.KEEP to previous.filter { (s, detached) -> detached && !s.deleted }.map { it.first },
            // Still linked there: follows the new event.
            TakeOver.LINK to previous.filter { (s, detached) -> !detached && !s.deleted }.map { it.first },
            TakeOver.LINK_SAME_TIME to stored.filter { !it.deleted && CalendarLink.parse(it.shift.externalUid) == null },
            // Deleted by hand there: stays deleted. Only at the same times: an event at another time may be a new
            // shift, better imported (and deleted again) than silently left out.
            TakeOver.KEEP_DELETED to previous.filter { (s, detached) -> detached && s.deleted }.map { it.first },
            // Removed by that calendar's import because its event left it (moved here): comes back as the same record.
            TakeOver.BRING_BACK to previous.filter { (s, detached) -> !detached && s.deleted }.map { it.first },
        )
        val taken = HashSet<Long>()

        val added = mutableListOf<Shift>()
        val changed = mutableListOf<Shift>()
        val linked = mutableListOf<Shift>()
        val kept = mutableListOf<Shift>()
        val removed = mutableListOf<Long>()

        for ((key, event) in wanted) {
            val group = byKey[key].orEmpty()
            val live = group.filter { !it.detached && !it.stored.deleted }
            if (group.any { it.detached }) {
                // Changed or deleted by hand: the event stays out. A linked copy (from another phone) goes.
                live.forEach { removed += it.stored.shift.id }
                continue
            }
            val keeper = live.minWithOrNull(keeperOrder(event.syncId))
            live.filter { it !== keeper }.forEach { removed += it.stored.shift.id }
            if (keeper != null) {
                if (keeper.stored.shift.differsFrom(event)) changed += keeper.stored.shift.following(event)
                continue
            }
            val tombstone = group.filter { it.stored.deleted }.minWithOrNull(keeperOrder(event.syncId))
            if (tombstone != null) {
                // Removed when its event was gone (or on another phone): the event is back.
                added += tombstone.stored.shift.following(event)
                continue
            }
            val found = takeOver.firstNotNullOfOrNull { (how, candidates) -> sameShift(candidates, event, how, taken)?.let { how to it } }
            if (found != null) {
                val (how, shift) = found
                taken += shift.shift.id
                when (how) {
                    TakeOver.KEEP, TakeOver.KEEP_DELETED -> kept += shift.shift.copy(externalUid = CalendarLink.detach(event.link))
                    TakeOver.LINK, TakeOver.LINK_SAME_TIME -> linked += shift.shift.following(event)
                    TakeOver.BRING_BACK -> added += shift.shift.following(event)
                }
                continue
            }
            added += Shift(
                jobId = event.job.id,
                date = event.date,
                start = event.start,
                end = event.end,
                hourlyRateGrosze = event.job.hourlyRateGrosze,
                externalUid = event.link,
                secondRate = event.job.secondRate,
            )
        }

        // Events that are gone (from this calendar, within the window): their linked shifts go too.
        for ((key, group) in byKey) {
            if (!removeGone || key in wanted) continue
            group.filter { !it.detached && !it.stored.deleted && it.stored.shift.date in window }
                .forEach { removed += it.stored.shift.id }
        }

        return CalendarImportPlan(added, changed, linked, removed.distinct(), skipped, kept)
    }

    /**
     * How a shift that is already an event (see [plan]) becomes its shift: [KEEP] and [KEEP_DELETED] only take the
     * event's key, still detached; [LINK] and [LINK_SAME_TIME] follow the event from then on; [BRING_BACK] is a
     * tombstone brought back. [sameTimeOnly]: only a shift at the event's very times, not one that merely overlaps.
     */
    private enum class TakeOver(val sameTimeOnly: Boolean = false) {
        KEEP,
        KEEP_DELETED(sameTimeOnly = true),
        LINK,
        LINK_SAME_TIME(sameTimeOnly = true),
        BRING_BACK,
    }

    /**
     * The shift of [candidates] that is [event]: on its day, at the same times or (unless [how] wants the same
     * times) at a time that overlaps; of those, the same times first, then the event's job, then the longest overlap,
     * then the lowest sync id, so every phone picks the same one.
     */
    private fun sameShift(candidates: List<StoredShift>, event: Wanted, how: TakeOver, taken: Set<Long>): StoredShift? {
        val (eventStart, eventEnd) = span(event.date, event.start, event.end)
        return candidates
            .filter { it.shift.id !in taken && it.shift.date == event.date }
            .map { it to overlapMinutes(span(it.shift.date, it.shift.start, it.shift.end), eventStart to eventEnd) }
            .filter { (s, overlap) -> if (how.sameTimeOnly) s.shift.start == event.start && s.shift.end == event.end else overlap > 0 }
            .minWithOrNull(
                compareBy<Pair<StoredShift, Long>>(
                    { (s, _) -> s.shift.start != event.start || s.shift.end != event.end },
                    { (s, _) -> s.shift.jobId != event.job.id },
                    { (_, overlap) -> -overlap },
                    { (s, _) -> s.syncId },
                ),
            )?.first
    }

    /** From start to end, on the next day when the end isn't after the start (as events and shifts are read). */
    private fun span(date: LocalDate, start: LocalTime, end: LocalTime): Pair<LocalDateTime, LocalDateTime> =
        date.atTime(start) to (if (end > start) date else date.plusDays(1)).atTime(end)

    private fun overlapMinutes(a: Pair<LocalDateTime, LocalDateTime>, b: Pair<LocalDateTime, LocalDateTime>): Long =
        Duration.between(maxOf(a.first, b.first), minOf(a.second, b.second)).toMinutes().coerceAtLeast(0)

    private class Wanted(val link: String, val syncId: String, val date: LocalDate, val start: LocalTime, val end: LocalTime, val job: Job)

    private class LinkedShift(val stored: StoredShift, val detached: Boolean)

    /**
     * Which of several shifts of one event stays: one linked by hand (it may carry the user's note or break) before
     * the one an import created, then the lowest sync id. Every phone picks the same one.
     */
    private fun keeperOrder(importSyncId: String) =
        compareBy<LinkedShift>({ it.stored.syncId == importSyncId }, { it.stored.syncId })

    private fun Shift.differsFrom(event: Wanted) =
        date != event.date || start != event.start || end != event.end || jobId != event.job.id

    /** This shift as the event has it: its day, times, job and link. Note and rates stay (rates: same job). */
    private fun Shift.following(event: Wanted): Shift {
        val rates = if (jobId == event.job.id) this else withRates(event.job.currentRates)
        val length = ShiftCalculator.durationMinutes(event.start, event.end).toInt()
        return rates.copy(
            jobId = event.job.id,
            date = event.date,
            start = event.start,
            end = event.end,
            unpaidBreakMinutes = unpaidBreakMinutes.coerceAtMost(length - 1).coerceAtLeast(0),
            externalUid = event.link,
        )
    }
}
