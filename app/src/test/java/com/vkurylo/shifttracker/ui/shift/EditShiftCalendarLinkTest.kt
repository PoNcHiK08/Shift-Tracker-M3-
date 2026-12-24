package com.vkurylo.shifttracker.ui.shift

import android.content.Context
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vkurylo.shifttracker.data.calendar.CalendarImportPreferences
import com.vkurylo.shifttracker.data.calendar.CalendarImporter
import com.vkurylo.shifttracker.data.calendar.DeviceCalendar
import com.vkurylo.shifttracker.data.calendar.EventOccurrence
import com.vkurylo.shifttracker.data.calendar.FakeCalendarSource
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * A shift imported from the phone's calendar and then given another day, time or job in the app is the user's own: the
 * calendar no longer updates or removes it. Saved unchanged, or with another break, note or rate only, it stays linked;
 * deleted in the app, it is not brought back.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class EditShiftCalendarLinkTest {
    private val zone = ZoneId.of("Europe/Warsaw")
    private val today = LocalDate.of(2026, 12, 17)
    private val calendar = DeviceCalendar(7, "Zmiany", "me@example.com", "com.google", 0, remoteId = "abc@group.calendar.google.com")
    private val source = FakeCalendarSource(listOf(calendar))
    private var now = LocalDateTime.of(today, LocalTime.NOON).atZone(zone).toInstant().toEpochMilli()

    private lateinit var db: ShiftDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var shifts: RoomShiftRepository
    private lateinit var jobs: RoomJobRepository
    private lateinit var importer: CalendarImporter
    private lateinit var prefs: CalendarImportPreferences
    private var bk = 0L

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
        prefs.update { it.copy(enabled = true, calendarId = calendar.id, defaultJobId = bk) }
    }

    @After
    fun tearDown() {
        db.close()
        scope.cancel()
    }

    private fun millis(date: LocalDate, time: String) = LocalDateTime.of(date, LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli()

    private fun event(start: String, end: String, remoteId: String = "evt1") = EventOccurrence(
        eventId = 1,
        remoteId = remoteId,
        recurring = false,
        title = "BK",
        beginMillis = millis(today, start),
        endMillis = millis(if (LocalTime.parse(end) > LocalTime.parse(start)) today else today.plusDays(1), end),
        allDay = false,
    )

    private fun importEvent(start: String, end: String): Shift = runBlocking {
        source.occurrences = listOf(event(start, end))
        importer.run()
        shifts.getAllShifts().single()
    }

    private fun idle(until: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!until() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue("timed out", until())
    }

    private fun editor(id: Long): EditShiftViewModel =
        EditShiftViewModel(SavedStateHandle(mapOf("shiftId" to id)), shifts, jobs, scope).also { vm ->
            idle { !vm.uiState.value.loading }
        }

    private fun stored(id: Long): Shift? = runBlocking { shifts.getShift(id) }

    @Test
    fun editedByHandItNoLongerFollowsTheCalendar() = runBlocking {
        val imported = importEvent("16:00", "23:00")
        val vm = editor(imported.id)
        assertTrue("the screen says it comes from the calendar", vm.uiState.value.fromCalendar)

        vm.setEnd(LocalTime.of(22, 0))
        vm.save()
        idle { stored(imported.id)?.end == LocalTime.of(22, 0) }
        val edited = stored(imported.id)!!
        assertFalse(CalendarLink.isLinked(edited.externalUid))
        assertTrue(CalendarLink.parse(edited.externalUid)!!.detached)

        // The event's time changes: the shift keeps the user's.
        importEvent("17:00", "23:30")
        assertEquals(LocalTime.of(16, 0) to LocalTime.of(22, 0), stored(imported.id)!!.let { it.start to it.end })
        // The event is deleted: the shift stays.
        source.occurrences = emptyList()
        importer.run()
        assertEquals(edited, stored(imported.id))
        assertEquals(1, shifts.getAllShifts().size)
    }

    @Test
    fun aBreakAndANoteLeaveItLinkedAndANewTimeInTheCalendarKeepsThem() {
        val imported = importEvent("16:00", "23:00")
        val vm = editor(imported.id)
        vm.setNote("kasa 2")
        vm.setBreak("30")
        vm.save()
        idle { stored(imported.id)?.note == "kasa 2" }
        assertTrue(CalendarLink.isLinked(stored(imported.id)!!.externalUid))

        val moved = importEvent("17:00", "23:30")
        assertEquals(imported.id, moved.id)
        assertEquals(LocalTime.of(17, 0) to LocalTime.of(23, 30), moved.start to moved.end)
        assertEquals(30, moved.unpaidBreakMinutes)
        assertEquals("kasa 2", moved.note)
        assertTrue(CalendarLink.isLinked(moved.externalUid))
    }

    @Test
    fun anotherDayOrJobDetachesItLikeAnotherTime() {
        val other = runBlocking { jobs.upsert(Job(name = "Kawiarnia", hourlyRateGrosze = 3000, color = 2)) }
        val imported = importEvent("16:00", "23:00")
        val vm = editor(imported.id)
        idle { vm.uiState.value.jobs.size == 2 }
        vm.selectJob(vm.uiState.value.jobs.single { it.id == other })
        vm.save()
        idle { stored(imported.id)?.jobId == other }
        assertFalse(CalendarLink.isLinked(stored(imported.id)!!.externalUid))

        runBlocking { shifts.upsert(imported) }
        val again = editor(imported.id)
        again.setDate(today.plusDays(1))
        again.save()
        idle { stored(imported.id)?.date == today.plusDays(1) }
        assertFalse(CalendarLink.isLinked(stored(imported.id)!!.externalUid))
    }

    @Test
    fun savedUnchangedItStaysLinked() = runBlocking {
        val imported = importEvent("16:00", "23:00")
        val vm = editor(imported.id)
        now += 60_000
        vm.save()
        // Written (as is): only the time of the change moved on.
        idle { runBlocking { db.shiftDao().getAny(imported.id)!!.updatedAt } == now }
        assertEquals(imported, stored(imported.id))

        val moved = importEvent("17:00", "23:00")
        assertEquals(LocalTime.of(17, 0), moved.start)
        assertTrue(CalendarLink.isLinked(moved.externalUid))
    }

    @Test
    fun deletedInTheAppItIsNotBroughtBackButUndoLinksItAgain() = runBlocking {
        val imported = importEvent("16:00", "23:00")
        val vm = editor(imported.id)
        vm.delete()
        idle { stored(imported.id) == null }

        importer.run()
        assertNull("not brought back", stored(imported.id))
        assertTrue(shifts.getAllShifts().isEmpty())

        // Undo (the snackbar) puts it back as it was: linked, following the calendar again.
        vm.undoDelete(imported)
        idle { stored(imported.id) != null }
        assertTrue(CalendarLink.isLinked(stored(imported.id)!!.externalUid))
        val moved = importEvent("18:00", "23:00")
        assertEquals(imported.id, moved.id)
        assertEquals(LocalTime.of(18, 0), moved.start)
    }

    @Test
    fun aShiftEnteredByHandIsNotMarkedAsFromTheCalendar() {
        val id = runBlocking { shifts.upsert(Shift(jobId = bk, date = today, start = LocalTime.of(8, 0), end = LocalTime.of(16, 0), hourlyRateGrosze = 3100)) }
        val vm = editor(id)
        assertFalse(vm.uiState.value.fromCalendar)
        vm.setNote("x")
        vm.save()
        idle { stored(id)?.note == "x" }
        assertNull(stored(id)!!.externalUid)
    }

    /** "Shifts" chosen after the main calendar, with the event copied there (a new event id). */
    private fun switchToShifts(start: String, end: String): List<Shift> = runBlocking {
        val shiftsCalendar = calendar.copy(id = 8, name = "Shifts", remoteId = "shifts@group.calendar.google.com")
        source.calendars = listOf(calendar, shiftsCalendar)
        prefs.update { it.copy(calendarId = shiftsCalendar.id) }
        source.occurrences = listOf(event(start, end, remoteId = "evt-copy"))
        now += 60_000
        importer.run()
        shifts.getAllShifts()
    }

    @Test
    fun editedInTheEditorThenCalendarsSwitchedItIsKeptAndNotDoubled() = runBlocking {
        val imported = importEvent("18:00", "01:30")
        val vm = editor(imported.id)
        vm.setEnd(LocalTime.of(1, 0))
        vm.save()
        idle { stored(imported.id)?.end == LocalTime.of(1, 0) }

        val after = switchToShifts("18:00", "01:30")

        // One shift, the user's 18:00–01:00, now holding the new calendar's event and still detached.
        val kept = after.single()
        assertEquals(imported.id, kept.id)
        assertEquals(LocalTime.of(18, 0) to LocalTime.of(1, 0), kept.start to kept.end)
        val link = CalendarLink.parse(kept.externalUid)!!
        assertTrue(link.detached)
        assertEquals(CalendarLink.storedEventKey("evt-copy"), link.eventKey)
        // Waiting to sync, so the other phones and the web get the new link.
        assertTrue(db.shiftDao().getAny(kept.id)!!.dirty)
        // Imported again, and with the event changed: still the user's one shift.
        importer.run()
        source.occurrences = listOf(event("17:00", "02:00", remoteId = "evt-copy"))
        importer.run()
        assertEquals(listOf(kept), shifts.getAllShifts())
    }

    @Test
    fun deletedInTheEditorThenCalendarsSwitchedItStaysDeleted() = runBlocking {
        val imported = importEvent("18:00", "01:30")
        val vm = editor(imported.id)
        vm.delete()
        idle { stored(imported.id) == null }

        assertTrue(switchToShifts("18:00", "01:30").isEmpty())
        val tombstone = db.shiftDao().getAny(imported.id)!!
        assertTrue(tombstone.deleted)
        assertTrue(tombstone.dirty)
        assertEquals(CalendarLink.storedEventKey("evt-copy"), CalendarLink.parse(tombstone.externalUid)!!.eventKey)
        // No other record: the event wasn't imported again.
        assertEquals(listOf(imported.id), db.shiftDao().calendarImportCandidates(Long.MIN_VALUE, Long.MAX_VALUE).map { it.shift.id })
    }
}
