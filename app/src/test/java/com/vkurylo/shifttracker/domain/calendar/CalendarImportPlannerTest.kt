package com.vkurylo.shifttracker.domain.calendar

import com.vkurylo.shifttracker.domain.calc.ShiftCalculator
import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.domain.model.Shift
import com.vkurylo.shifttracker.domain.model.TimedRate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class CalendarImportPlannerTest {

    private val zone = ZoneId.of("Europe/Warsaw")
    private val today = LocalDate.of(2026, 12, 17)
    private val window = today.minusDays(30)..today.plusDays(60)
    private val cal = "c0ffee000000"

    private val bk = Job(id = 1, name = "BK", hourlyRateGrosze = 3100, color = 0)
    private val office = Job(id = 2, name = "Biuro", hourlyRateGrosze = 4500, color = 0, secondRate = TimedRate(5000, LocalTime.of(22, 0), LocalTime.of(6, 0)))
    private val jobs = listOf(bk, office)

    private fun at(date: LocalDate, time: String) = LocalDateTime.of(date, LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli()

    /** An event from [start] on [date] to [end], on the next day when [end] isn't after [start]. */
    private fun event(key: String, date: LocalDate, start: String, end: String, title: String? = "Zmiana") =
        CalendarInstance(
            eventKey = key,
            title = title,
            beginMillis = at(date, start),
            endMillis = at(if (LocalTime.parse(end) > LocalTime.parse(start)) date else date.plusDays(1), end),
        )

    /** A small store that applies plans the way the repository does, so runs can follow each other. */
    private inner class Store(var shifts: List<StoredShift> = emptyList()) {
        private var nextId = 100L
        var lastPlan = CalendarImportPlan()

        fun import(vararg events: CalendarInstance, default: Job? = office, aliases: Map<Long, String> = emptyMap(), calendar: String = cal): CalendarImportPlan {
            val plan = CalendarImportPlanner.plan(calendar, events.toList(), shifts, jobs, default, aliases, window, zone)
            val byId = shifts.associateBy { it.shift.id }.toMutableMap()
            for (shift in plan.added + plan.changed + plan.linked) {
                if (shift.id == 0L) {
                    val id = nextId++
                    byId[id] = StoredShift(shift.copy(id = id), CalendarLink.syncIdOf(shift.externalUid)!!)
                } else {
                    byId[shift.id] = byId.getValue(shift.id).copy(shift = shift, deleted = false)
                }
            }
            for (id in plan.removed) byId[id] = byId.getValue(id).copy(deleted = true)
            shifts = byId.values.sortedBy { it.shift.id }
            lastPlan = plan
            return plan
        }

        fun live() = shifts.filter { !it.deleted }.map { it.shift }
        fun byHand(shift: Shift) = StoredShift(shift, "manual-${shift.id}").also { shifts = shifts + it }
        fun edit(id: Long, change: (Shift) -> Shift) {
            shifts = shifts.map { if (it.shift.id == id) it.copy(shift = change(it.shift)) else it }
        }
    }

    @Test
    fun `an overnight event is one shift on the day it starts`() {
        val store = Store()
        val plan = store.import(event("e1", today, "16:00", "01:30", "BK"))

        val shift = plan.added.single()
        assertEquals(today, shift.date)
        assertEquals(LocalTime.of(16, 0), shift.start)
        assertEquals(LocalTime.of(1, 30), shift.end)
        assertTrue(shift.isOvernight)
        assertEquals(bk.id, shift.jobId)
        assertEquals(bk.hourlyRateGrosze, shift.hourlyRateGrosze)
        assertEquals(0, shift.unpaidBreakMinutes)
        assertNull(shift.note)
        assertEquals("gcal:$cal:e1", shift.externalUid)
        assertEquals(9 * 60 + 30L, ShiftCalculator.paidMinutes(shift.date, shift.start, shift.end, 0, zone))
    }

    @Test
    fun `importing again with nothing changed writes nothing`() {
        val store = Store()
        val events = arrayOf(event("e1", today, "16:00", "01:30", "BK"), event("e2", today.plusDays(1), "08:00", "16:00"))
        assertEquals(2, store.import(*events).writes)
        val before = store.shifts

        val again = store.import(*events)

        assertTrue(again.isEmpty)
        assertEquals(0, again.skipped)
        assertEquals(before, store.shifts)
        assertEquals(2, store.live().size)
    }

    @Test
    fun `a new time updates the same shift and keeps its break, note and rates`() {
        val store = Store()
        store.import(event("e1", today, "16:00", "01:30", "BK"))
        val id = store.live().single().id
        store.shifts = store.shifts.map { it.copy(shift = it.shift.copy(unpaidBreakMinutes = 30, note = "Kasa", hourlyRateGrosze = 2900)) }

        val plan = store.import(event("e1", today.plusDays(1), "17:00", "02:00", "BK"))

        val shift = plan.changed.single()
        assertEquals(id, shift.id)
        assertEquals(today.plusDays(1), shift.date)
        assertEquals(LocalTime.of(17, 0), shift.start)
        assertEquals(LocalTime.of(2, 0), shift.end)
        assertEquals(30, shift.unpaidBreakMinutes)
        assertEquals("Kasa", shift.note)
        assertEquals(2900, shift.hourlyRateGrosze)
        assertTrue(plan.added.isEmpty() && plan.removed.isEmpty())
    }

    @Test
    fun `a shorter event cuts the break down so it still fits`() {
        val store = Store()
        store.import(event("e1", today, "08:00", "16:00"))
        store.shifts = store.shifts.map { it.copy(shift = it.shift.copy(unpaidBreakMinutes = 45)) }

        val shift = store.import(event("e1", today, "08:00", "08:30")).changed.single()

        assertEquals(29, shift.unpaidBreakMinutes)
    }

    @Test
    fun `a new job in the title moves the shift to it with that job's rates`() {
        val store = Store()
        store.import(event("e1", today, "08:00", "16:00", "BK"))

        val shift = store.import(event("e1", today, "08:00", "16:00", "Biuro")).changed.single()

        assertEquals(office.id, shift.jobId)
        assertEquals(office.hourlyRateGrosze, shift.hourlyRateGrosze)
        assertEquals(office.secondRate, shift.secondRate)
    }

    @Test
    fun `a deleted event deletes its shift`() {
        val store = Store()
        store.import(event("e1", today, "16:00", "01:30"), event("e2", today.plusDays(2), "08:00", "16:00"))
        val e1 = store.live().first { it.externalUid!!.endsWith(":e1") }.id

        val plan = store.import(event("e2", today.plusDays(2), "08:00", "16:00"))

        assertEquals(listOf(e1), plan.removed)
        assertEquals(listOf("gcal:$cal:e2"), store.live().map { it.externalUid })
        // The tombstone keeps its link: deleted because the event went, not by hand.
        assertEquals("gcal:$cal:e1", store.shifts.single { it.shift.id == e1 }.shift.externalUid)
    }

    @Test
    fun `an event that comes back brings its shift back as the same record`() {
        val store = Store()
        store.import(event("e1", today, "16:00", "01:30"))
        val id = store.live().single().id
        store.import()

        val plan = store.import(event("e1", today, "18:00", "02:00"))

        assertEquals(listOf(id), plan.added.map { it.id })
        assertEquals(LocalTime.of(18, 0), store.live().single().start)
    }

    @Test
    fun `shifts entered by hand are never changed or deleted`() {
        val store = Store()
        val mine = Shift(id = 1, jobId = bk.id, date = today, start = LocalTime.of(6, 0), end = LocalTime.of(14, 0), hourlyRateGrosze = 3100, note = "ręcznie")
        val fromIcs = Shift(id = 2, jobId = bk.id, date = today.plusDays(1), start = LocalTime.of(6, 0), end = LocalTime.of(14, 0), hourlyRateGrosze = 3100, externalUid = "abc@google.com")
        store.byHand(mine)
        store.byHand(fromIcs)

        store.import(event("e1", today, "16:00", "01:30"))
        store.import()

        assertEquals(listOf(mine, fromIcs), store.live())
    }

    @Test
    fun `a shift entered by hand at the same day and time is linked instead of doubled`() {
        val store = Store()
        val mine = Shift(id = 1, jobId = bk.id, date = today, start = LocalTime.of(16, 0), end = LocalTime.of(1, 30), unpaidBreakMinutes = 15, hourlyRateGrosze = 3000, note = "moja")
        store.byHand(mine)

        val plan = store.import(event("e1", today, "16:00", "01:30", "BK"))

        assertTrue(plan.added.isEmpty())
        assertEquals(mine.copy(externalUid = "gcal:$cal:e1"), plan.linked.single())
        assertEquals(1, store.live().size)
        // From now on it follows the event.
        assertEquals(LocalTime.of(17, 0), store.import(event("e1", today, "17:00", "01:30", "BK")).changed.single().start)
    }

    @Test
    fun `of two shifts by hand at that time, the one of the event's job is linked`() {
        val store = Store()
        store.byHand(Shift(id = 1, jobId = office.id, date = today, start = LocalTime.of(8, 0), end = LocalTime.of(16, 0), hourlyRateGrosze = 4500))
        store.byHand(Shift(id = 2, jobId = bk.id, date = today, start = LocalTime.of(8, 0), end = LocalTime.of(16, 0), hourlyRateGrosze = 3100))

        val plan = store.import(event("e1", today, "08:00", "16:00", "BK"))

        assertEquals(2L, plan.linked.single().id)
    }

    @Test
    fun `a shift changed by hand is no longer updated, deleted or imported again`() {
        val store = Store()
        store.import(event("e1", today, "16:00", "01:30"))
        val id = store.live().single().id
        store.edit(id) { it.copy(start = LocalTime.of(15, 0), externalUid = CalendarLink.detach(it.externalUid)) }
        val edited = store.live().single()

        assertTrue(store.import(event("e1", today, "18:00", "02:00")).isEmpty)
        assertTrue(store.import().isEmpty)
        assertEquals(listOf(edited), store.live())
        assertEquals("gcal-off:$cal:e1", edited.externalUid)
    }

    @Test
    fun `a shift deleted by hand stays deleted`() {
        val store = Store()
        store.import(event("e1", today, "16:00", "01:30"))
        store.shifts = store.shifts.map { it.copy(deleted = true, shift = it.shift.copy(externalUid = CalendarLink.detach(it.shift.externalUid))) }

        assertTrue(store.import(event("e1", today, "16:00", "01:30")).isEmpty)
        assertTrue(store.live().isEmpty())
    }

    @Test
    fun `the job named in the title, or an extra name of it, otherwise the default job`() {
        val store = Store()
        val plan = store.import(
            event("a", today, "08:00", "16:00", "zmiana bk rano"),
            event("b", today.plusDays(1), "08:00", "16:00", "Burger King"),
            event("c", today.plusDays(2), "08:00", "16:00", "BKX"),
            event("d", today.plusDays(3), "08:00", "16:00", null),
            aliases = mapOf(bk.id to "Burger King, BK2"),
        )

        assertEquals(listOf(bk.id, bk.id, office.id, office.id), plan.added.map { it.jobId })
    }

    @Test
    fun `without a matching name or a default job the event is skipped`() {
        val plan = Store().import(event("a", today, "08:00", "16:00", "Dentysta"), event("b", today, "18:00", "22:00", "BK"), default = null)

        assertEquals(listOf(bk.id), plan.added.map { it.jobId })
        assertEquals(1, plan.skipped)
    }

    @Test
    fun `all-day, zero-length and over-24-hour events are not shifts`() {
        val allDay = CalendarInstance("a", "BK", at(today, "00:00"), at(today.plusDays(1), "00:00"), allDay = true)
        val zero = event("z", today, "08:00", "08:00").copy(endMillis = at(today, "08:00"))
        val long = CalendarInstance("l", "BK", at(today, "08:00"), at(today.plusDays(1), "09:00"))
        val day = CalendarInstance("d", "BK", at(today.plusDays(2), "08:00"), at(today.plusDays(3), "08:00"))

        val plan = Store().import(allDay, zero, long, day)

        assertEquals(3, plan.skipped)
        // Exactly 24 hours is still one shift.
        assertEquals(LocalTime.of(8, 0) to LocalTime.of(8, 0), plan.added.single().let { it.start to it.end })
    }

    @Test
    fun `only the window counts, both for importing and for deleting`() {
        val store = Store()
        val old = Shift(id = 1, jobId = bk.id, date = today.minusDays(40), start = LocalTime.of(8, 0), end = LocalTime.of(16, 0), hourlyRateGrosze = 3100, externalUid = "gcal:$cal:old")
        store.shifts = listOf(StoredShift(old, CalendarLink.syncId(cal, "old")))

        val plan = store.import(
            event("before", today.minusDays(31), "08:00", "16:00"),
            event("first", today.minusDays(30), "08:00", "16:00"),
            event("last", today.plusDays(60), "20:00", "04:00"),
            event("after", today.plusDays(61), "08:00", "16:00"),
        )

        assertEquals(listOf(today.minusDays(30), today.plusDays(60)), plan.added.map { it.date })
        // The old shift's event isn't in the window: it isn't looked at, so it stays.
        assertTrue(plan.removed.isEmpty())
    }

    @Test
    fun `another calendar's shifts are left alone`() {
        val store = Store()
        store.import(event("e1", today, "08:00", "16:00"), calendar = "other")

        val plan = store.import(event("e2", today.plusDays(1), "08:00", "16:00"))

        assertTrue(plan.removed.isEmpty())
        assertEquals(2, store.live().size)
    }

    @Test
    fun `switching to another calendar takes over its shifts at the same times instead of doubling them`() {
        val store = Store()
        // Imported from the main calendar; one got a note in the app, which detached it there.
        store.import(event("m1", today, "16:00", "01:30", "BK"), event("m2", today.plusDays(1), "08:00", "16:00", "BK"), calendar = "main")
        val first = store.live().first { it.date == today }
        store.edit(first.id) { it.copy(note = "zamiana", externalUid = CalendarLink.detach(it.externalUid)) }

        // The same shifts in "Shifts" (moved or copied there, new event ids), and one new.
        val plan = store.import(
            event("s1", today, "16:00", "01:30", "BK"),
            event("s2", today.plusDays(1), "08:00", "16:00", "BK"),
            event("s3", today.plusDays(2), "12:00", "20:00", "BK"),
        )

        assertEquals(2, plan.linked.size)
        assertEquals(1, plan.added.size)
        assertTrue(plan.removed.isEmpty())
        val live = store.live().sortedBy { it.date }
        assertEquals(3, live.size)
        assertEquals(listOf("gcal:$cal:s1", "gcal:$cal:s2", "gcal:$cal:s3"), live.map { it.externalUid })
        assertEquals("zamiana", live.first().note)
        // From now on they follow the new calendar; the old one no longer moves or removes anything.
        assertTrue(store.import(event("s1", today, "16:00", "01:30", "BK"), event("s2", today.plusDays(1), "08:00", "16:00", "BK"), event("s3", today.plusDays(2), "12:00", "20:00", "BK")).isEmpty)
        assertEquals(LocalTime.of(17, 0), store.import(event("s1", today, "17:00", "01:30", "BK"), event("s2", today.plusDays(1), "08:00", "16:00", "BK"), event("s3", today.plusDays(2), "12:00", "20:00", "BK")).changed.single().start)
    }

    @Test
    fun `events moved to the new calendar before it is chosen bring their shifts back as the same records`() {
        val store = Store()
        store.import(event("m1", today, "16:00", "01:30", "BK"), event("m2", today.plusDays(1), "08:00", "16:00", "BK"), calendar = "main")
        val first = store.live().first { it.date == today }
        store.edit(first.id) { it.copy(unpaidBreakMinutes = 30) }
        // Moved out of the main calendar while it is still the chosen one: its import removes them.
        assertEquals(2, store.import(calendar = "main").removed.size)
        assertTrue(store.live().isEmpty())

        val plan = store.import(event("s1", today, "16:00", "01:30", "BK"), event("s2", today.plusDays(1), "08:00", "16:00", "BK"))

        assertEquals(setOf(first.id, first.id + 1), plan.added.map { it.id }.toSet())
        val live = store.live().sortedBy { it.date }
        assertEquals(listOf("gcal:$cal:s1", "gcal:$cal:s2"), live.map { it.externalUid })
        assertEquals(30, live.first().unpaidBreakMinutes)
    }

    @Test
    fun `a shift deleted by hand under the old calendar doesn't come back with the new one`() {
        val store = Store()
        store.import(event("m1", today, "16:00", "23:00", "BK"), calendar = "main")
        val mine = store.live().single()
        store.edit(mine.id) { it.copy(externalUid = CalendarLink.detach(it.externalUid)) }
        store.shifts = store.shifts.map { if (it.shift.id == mine.id) it.copy(deleted = true) else it }

        val plan = store.import(event("s1", today, "16:00", "23:00", "BK"))

        // The new event is a new shift; the one deleted by hand stays deleted.
        assertTrue(plan.added.single().id == 0L)
        assertTrue(store.shifts.single { it.shift.id == mine.id }.deleted)
    }

    @Test
    fun `after switching, the old calendar's shifts without an event in the new one stay as they are`() {
        val store = Store()
        store.import(event("m1", today, "16:00", "23:00", "BK"), calendar = "main")

        val plan = store.import(event("s1", today, "17:00", "23:00", "BK"))

        // Different times: a new shift; the old one is neither moved nor removed.
        assertEquals(1, plan.added.size)
        assertTrue(plan.linked.isEmpty() && plan.removed.isEmpty())
        assertEquals(setOf("gcal:main:m1", "gcal:$cal:s1"), store.live().map { it.externalUid }.toSet())
    }

    @Test
    fun `two phones importing the same event make one record`() {
        val a = Store()
        val b = Store()
        a.import(event("e1", today, "16:00", "01:30"))
        b.import(event("e1", today, "16:00", "01:30"))

        assertEquals(a.shifts.single().syncId, b.shifts.single().syncId)
        assertEquals(CalendarLink.syncId(cal, "e1"), a.shifts.single().syncId)
    }

    @Test
    fun `one event linked twice, by two phones before syncing, keeps one shift, the same one on both`() {
        // Phone A linked a shift entered by hand; phone B, not synced yet, imported the event as a new shift.
        val byHand = StoredShift(Shift(id = 1, jobId = office.id, date = today, start = LocalTime.of(8, 0), end = LocalTime.of(16, 0), hourlyRateGrosze = 4500, note = "moja", externalUid = "gcal:$cal:e1"), "manual-1")
        val imported = StoredShift(Shift(id = 2, jobId = office.id, date = today, start = LocalTime.of(8, 0), end = LocalTime.of(16, 0), hourlyRateGrosze = 4500, externalUid = "gcal:$cal:e1"), CalendarLink.syncId(cal, "e1"))

        for (order in listOf(listOf(byHand, imported), listOf(imported, byHand))) {
            val store = Store(order)
            val plan = store.import(event("e1", today, "08:00", "16:00"))
            assertEquals(listOf(2L), plan.removed)
            assertEquals("moja", store.live().single().note)
        }
    }

    @Test
    fun `a detached shift from another phone removes this phone's linked copy`() {
        val detached = StoredShift(Shift(id = 1, jobId = office.id, date = today, start = LocalTime.of(9, 0), end = LocalTime.of(16, 0), hourlyRateGrosze = 4500, externalUid = "gcal-off:$cal:e1"), "manual-1")
        val linked = StoredShift(Shift(id = 2, jobId = office.id, date = today, start = LocalTime.of(8, 0), end = LocalTime.of(16, 0), hourlyRateGrosze = 4500, externalUid = "gcal:$cal:e1"), CalendarLink.syncId(cal, "e1"))
        val store = Store(listOf(detached, linked))

        val plan = store.import(event("e1", today, "08:00", "16:00"))

        assertEquals(listOf(2L), plan.removed)
        assertEquals(listOf(detached.shift), store.live())
    }

    @Test
    fun `time is read in the phone's zone, also across the clock change`() {
        // The night the clocks go back in Poland (2026-10-25): 22:00 to 06:00 is 9 real hours.
        val night = LocalDate.of(2026, 10, 25).minusDays(1)
        val store = Store()
        val shift = CalendarImportPlanner.plan(
            cal, listOf(event("n", night, "22:00", "06:00")), emptyList(), jobs, office, emptyMap(),
            night.minusDays(1)..night.plusDays(1), zone,
        ).added.single()

        assertEquals(night, shift.date)
        assertEquals(LocalTime.of(22, 0) to LocalTime.of(6, 0), shift.start to shift.end)
        assertEquals(9 * 60L, ShiftCalculator.paidMinutes(shift.date, shift.start, shift.end, 0, zone))
        assertTrue(store.shifts.isEmpty())
    }
}
