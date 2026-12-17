package com.vkurylo.shifttracker.data.calendar

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vkurylo.shifttracker.data.local.ShiftDatabase
import com.vkurylo.shifttracker.data.local.WallClock
import com.vkurylo.shifttracker.data.repository.JobDetailsSource
import com.vkurylo.shifttracker.data.repository.RoomJobRepository
import com.vkurylo.shifttracker.data.repository.RoomShiftRepository
import com.vkurylo.shifttracker.domain.calendar.CalendarLink
import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.domain.model.Shift
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Calendar import from end to end on a real (in-memory) database: what the calendar brings, what is written, and
 * what cloud sync then has to upload.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class CalendarImporterTest {

    private val zone = ZoneId.of("Europe/Warsaw")
    private val today = LocalDate.of(2026, 12, 17)
    private val calendar = DeviceCalendar(7, "Zmiany", "me@example.com", "com.google", 0, remoteId = "abc@group.calendar.google.com")


    private lateinit var db: ShiftDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var prefs: CalendarImportPreferences
    private lateinit var importer: CalendarImporter
    private lateinit var shifts: RoomShiftRepository
    private lateinit var jobs: RoomJobRepository
    private val source = FakeCalendarSource(listOf(calendar))
    private var now = LocalDateTime.of(today, LocalTime.NOON).atZone(zone).toInstant().toEpochMilli()
    private var bk = 0L
    private var office = 0L

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ShiftDatabase::class.java).allowMainThreadQueries().build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = File.createTempFile("calendar_import", ".preferences_pb").also { it.delete() }
        prefs = CalendarImportPreferences(PreferenceDataStoreFactory.create(scope = scope) { file })
        val clock = WallClock { now }
        val details = JobDetailsSource(db.paySettingsDao())
        jobs = RoomJobRepository(db, db.jobDao(), db.paySettingsDao(), details, clock)
        shifts = RoomShiftRepository(db, db.shiftDao(), details, clock)
        importer = CalendarImporter(source, prefs, db, jobs, clock, scope) { zone }
        bk = jobs.upsert(Job(name = "BK", hourlyRateGrosze = 3100, color = 1))
        office = jobs.upsert(Job(name = "Biuro", hourlyRateGrosze = 4500, color = 2))
        prefs.update { it.copy(enabled = true, calendarId = calendar.id, defaultJobId = office) }
    }

    @After
    fun tearDown() {
        db.close()
        scope.cancel()
    }

    private fun millis(date: LocalDate, time: String) = LocalDateTime.of(date, LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli()

    private fun event(id: Long, date: LocalDate, start: String, end: String, title: String = "Zmiana", remoteId: String? = "evt$id") =
        EventOccurrence(
            eventId = id,
            remoteId = remoteId,
            recurring = false,
            title = title,
            beginMillis = millis(date, start),
            endMillis = millis(if (LocalTime.parse(end) > LocalTime.parse(start)) date else date.plusDays(1), end),
            allDay = false,
        )

    private suspend fun live(): List<Shift> = shifts.getAllShifts()

    /** As if cloud sync had uploaded everything. */
    private fun uploaded() {
        db.openHelper.writableDatabase.execSQL("UPDATE shifts SET dirty = 0")
        db.openHelper.writableDatabase.execSQL("UPDATE jobs SET dirty = 0")
    }

    private suspend fun waitingUploads() = db.syncDao().dirty().count

    @Test
    fun anOvernightEventIsOneShiftOnItsFirstDayAndGoesToTheCloud() = runBlocking {
        source.occurrences = listOf(event(1, today, "16:00", "01:30", "BK"))

        val run = importer.run()!!

        val shift = live().single()
        assertEquals(today, shift.date)
        assertEquals(LocalTime.of(16, 0) to LocalTime.of(1, 30), shift.start to shift.end)
        assertEquals(bk, shift.jobId)
        assertTrue(CalendarLink.isLinked(shift.externalUid))
        assertEquals(CalendarImportChange(now, added = 1), run.change)
        assertNull(run.status.problem)
        // Waiting for cloud sync, under the sync id every phone gives this event.
        val row = db.shiftDao().getAny(shift.id)!!
        assertTrue(row.dirty)
        assertEquals(CalendarLink.syncIdOf(shift.externalUid), row.syncId)
        // The window: 30 days back to 60 days ahead, whole days in the phone's zone.
        assertEquals(millis(today.minusDays(30), "00:00") to millis(today.plusDays(61), "00:00"), source.lastRange)
    }

    @Test
    fun importingAgainWithoutChangesWritesNothing() = runBlocking {
        source.occurrences = listOf(event(1, today, "16:00", "01:30"), event(2, today.plusDays(1), "08:00", "16:00"))
        importer.run()
        uploaded()
        val before = db.shiftDao().getAll()

        now += 60_000
        val run = importer.run()!!

        assertNull(run.change)
        assertEquals(before, db.shiftDao().getAll())
        assertEquals(0, waitingUploads())
        assertEquals(2, live().size)
    }

    @Test
    fun aChangedEventUpdatesItsShiftAndADeletedOneDeletesIt() = runBlocking {
        source.occurrences = listOf(event(1, today, "16:00", "01:30"), event(2, today.plusDays(1), "08:00", "16:00"))
        importer.run()
        uploaded()
        val first = live().first { it.date == today }

        now += 60_000
        source.occurrences = listOf(event(1, today, "17:00", "02:00"))
        val run = importer.run()!!

        assertEquals(CalendarImportChange(now, updated = 1, removed = 1), run.change)
        val after = live().single()
        assertEquals(first.id, after.id)
        assertEquals(LocalTime.of(17, 0) to LocalTime.of(2, 0), after.start to after.end)
        // One update and one tombstone wait for the cloud.
        assertEquals(2, waitingUploads())
    }

    @Test
    fun shiftsEnteredByHandAreNeverTouched() = runBlocking {
        val mine = shifts.upsert(Shift(jobId = bk, date = today, start = LocalTime.of(6, 0), end = LocalTime.of(14, 0), hourlyRateGrosze = 3100, note = "ręcznie"))
        uploaded()
        source.occurrences = listOf(event(1, today.plusDays(1), "16:00", "01:30"))
        importer.run()
        source.occurrences = emptyList()
        importer.run()

        val row = db.shiftDao().getAny(mine)!!
        assertFalse(row.deleted)
        assertFalse(row.dirty)
        assertNull(row.externalUid)
    }

    @Test
    fun aShiftByHandAtTheSameTimeIsLinkedNotDoubled() = runBlocking {
        val mine = shifts.upsert(Shift(jobId = office, date = today, start = LocalTime.of(8, 0), end = LocalTime.of(16, 0), hourlyRateGrosze = 4500, note = "moja"))
        source.occurrences = listOf(event(1, today, "08:00", "16:00"))

        val run = importer.run()!!

        assertEquals(CalendarImportChange(now, updated = 1), run.change)
        val shift = live().single()
        assertEquals(mine, shift.id)
        assertEquals("moja", shift.note)
        assertTrue(CalendarLink.isLinked(shift.externalUid))
    }

    @Test
    fun aShiftDeletedByHandIsNotImportedAgain() = runBlocking {
        source.occurrences = listOf(event(1, today, "16:00", "01:30"))
        importer.run()
        val imported = live().single()

        now += 60_000
        shifts.delete(imported)
        now += 60_000
        importer.run()

        assertTrue(live().isEmpty())
        assertEquals(CalendarLink.detach(imported.externalUid), db.shiftDao().getAny(imported.id)!!.externalUid)
    }

    @Test
    fun undoOfThatDeleteLinksTheShiftAgain() = runBlocking {
        source.occurrences = listOf(event(1, today, "16:00", "01:30"))
        importer.run()
        val imported = live().single()
        shifts.delete(imported)

        shifts.upsert(imported)
        source.occurrences = listOf(event(1, today, "18:00", "01:30"))
        importer.run()

        assertEquals(LocalTime.of(18, 0), live().single().start)
    }

    @Test
    fun anEventNotSyncedYetWaitsAndHoldsBackRemovals() = runBlocking {
        source.occurrences = listOf(event(1, today, "16:00", "01:30"))
        importer.run()

        // The event's details can't be read for a moment (no remote id): nothing is deleted for it.
        source.occurrences = listOf(event(1, today, "16:00", "01:30", remoteId = null), event(2, today.plusDays(2), "08:00", "16:00", remoteId = null))
        val run = importer.run()!!

        assertNull(run.change)
        assertEquals(2, run.status.waiting)
        assertEquals(1, live().size)
    }

    @Test
    fun withoutPermissionCalendarOrJobNothingChangesAndSettingsSayWhy() = runBlocking {
        source.occurrences = listOf(event(1, today, "16:00", "01:30"))

        source.granted = false
        assertEquals(CalendarImportProblem.NO_PERMISSION, importer.run()!!.status.problem)
        source.granted = true

        source.calendars = emptyList()
        assertEquals(CalendarImportProblem.NO_CALENDAR, importer.run()!!.status.problem)
        source.calendars = listOf(calendar)

        jobs.delete(jobs.getJob(office)!!)
        assertEquals(CalendarImportProblem.NO_JOB, importer.run()!!.status.problem)

        assertTrue(live().isEmpty())
        assertEquals(CalendarImportProblem.NO_JOB, prefs.current().lastRun?.problem)
    }

    @Test
    fun offItDoesNothing() = runBlocking {
        prefs.update { it.copy(enabled = false) }
        source.occurrences = listOf(event(1, today, "16:00", "01:30"))

        assertNull(importer.run())
        assertTrue(live().isEmpty())
    }

    @Test
    fun theLastChangeStaysShownAfterQuietRuns() = runBlocking {
        source.occurrences = listOf(event(1, today, "16:00", "01:30"))
        importer.run()
        val changedAt = now

        now += 15 * 60_000
        importer.run()

        val settings = prefs.current()
        assertEquals(CalendarImportChange(changedAt, added = 1), settings.lastChange)
        assertEquals(now, settings.lastRun?.at)
    }

    @Test
    fun twoPhonesWithTheSameGoogleCalendarMakeOneRecordPerEvent() = runBlocking {
        // Another phone: a different row id for the same calendar and event, the same remote ids.
        val other = calendar.copy(id = 3)
        assertEquals(CalendarKeys.calendarKey(calendar, "install-a"), CalendarKeys.calendarKey(other, "install-b"))
        val here = event(1, today, "16:00", "01:30")
        val there = here.copy(eventId = 99)
        assertEquals(CalendarKeys.eventKey(calendar, here), CalendarKeys.eventKey(other, there))
        // A calendar only on the phone: never the same key on two phones.
        val local = calendar.copy(accountType = "LOCAL", remoteId = null)
        assertFalse(CalendarKeys.calendarKey(local, "install-a") == CalendarKeys.calendarKey(local, "install-b"))
    }

    @Test
    fun switchingToANewShiftsCalendarKeepsTheShiftsWithoutDoubles() = runBlocking {
        // Imported from the main calendar first, the overnight one with the user's break.
        val main = calendar.copy(id = 1, name = "me@example.com", remoteId = "me@example.com")
        source.calendars = listOf(main, calendar)
        prefs.update { it.copy(calendarId = main.id) }
        source.occurrences = listOf(event(1, today, "16:00", "01:30", "BK"), event(2, today.plusDays(1), "08:00", "16:00"))
        importer.run()
        val overnight = live().single { it.date == today }
        shifts.upsert(overnight.copy(unpaidBreakMinutes = 30))
        uploaded()

        // "Shifts" chosen, with the same shifts moved there (new event ids) and one more.
        prefs.update { it.copy(calendarId = calendar.id) }
        source.occurrences = listOf(
            event(11, today, "16:00", "01:30", "BK"),
            event(12, today.plusDays(1), "08:00", "16:00"),
            event(13, today.plusDays(2), "12:00", "20:00"),
        )
        val run = importer.run()!!

        assertEquals(CalendarImportChange(now, added = 1, updated = 2), run.change)
        val after = live().sortedBy { it.date }
        assertEquals(3, after.size)
        assertEquals(overnight.id, after.first().id)
        assertEquals(30, after.first().unpaidBreakMinutes)
        val newKey = CalendarKeys.calendarKey(calendar, prefs.installId())
        assertTrue(after.all { CalendarLink.parse(it.externalUid)!!.calendarKey == newKey && CalendarLink.isLinked(it.externalUid) })
        // Three records to upload, none deleted.
        assertEquals(3, waitingUploads())
        assertTrue(db.shiftDao().getAll().none { it.deleted })
    }
}
