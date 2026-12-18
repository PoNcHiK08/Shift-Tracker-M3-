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
import com.vkurylo.shifttracker.data.sync.CloudAccount
import com.vkurylo.shifttracker.data.sync.FakeRemoteStore
import com.vkurylo.shifttracker.data.sync.InMemorySyncStateStore
import com.vkurylo.shifttracker.data.sync.SignInPlan
import com.vkurylo.shifttracker.data.sync.SyncEngine
import com.vkurylo.shifttracker.domain.calendar.CalendarLink
import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.domain.model.Shift
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Calendar import on two phones of one account, through cloud sync: what one phone changed or deleted by hand
 * (detached, also a tombstone) reaches the other in the shift's link, so the other's import doesn't bring the event
 * in again; and two phones that take a shift over for a new calendar's event agree on it.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class CalendarImportTwoPhonesTest {

    private val zone = ZoneId.of("Europe/Warsaw")
    private val today = LocalDate.of(2026, 12, 17)
    private val cloud = FakeRemoteStore()
    private val account = CloudAccount(uid = "uid-me", email = "me@example.com")

    /** Google's calendars, the same on both phones (local row ids may differ). */
    private val main = DeviceCalendar(1, "me@example.com", "me@example.com", "com.google", 0, remoteId = "me@example.com")
    private val shiftsCalendar = DeviceCalendar(7, "Shifts", "me@example.com", "com.google", 0, remoteId = "shifts@group.calendar.google.com")

    private val phones = mutableListOf<Phone>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() {
        phones.forEach { it.db.close() }
        scope.cancel()
    }

    private fun millis(date: LocalDate, time: String) = LocalDateTime.of(date, LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli()

    /** 18:00–01:30 today: in the main calendar as [remoteId] "evt-main", copied to "Shifts" as "evt-copy". */
    private fun tonight(remoteId: String, start: String = "18:00", end: String = "01:30") = EventOccurrence(
        eventId = remoteId.hashCode().toLong(),
        remoteId = remoteId,
        recurring = false,
        title = "BK",
        beginMillis = millis(today, start),
        endMillis = millis(today.plusDays(1), end),
        allDay = false,
    )

    private inner class Phone {
        val db: ShiftDatabase = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), ShiftDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        var now = LocalDateTime.of(today, LocalTime.NOON).atZone(zone).toInstant().toEpochMilli()
        private val clock = WallClock { now }
        private val details = JobDetailsSource(db.paySettingsDao())
        val jobs = RoomJobRepository(db, db.jobDao(), db.paySettingsDao(), details, clock)
        val shifts = RoomShiftRepository(db, db.shiftDao(), details, clock)
        private val engine = SyncEngine(db, cloud, InMemorySyncStateStore(), { }, clock)
        val source = FakeCalendarSource(listOf(main, shiftsCalendar))
        private val prefs = CalendarImportPreferences(
            PreferenceDataStoreFactory.create(scope = scope) { File.createTempFile("calendar_import", ".preferences_pb").also { it.delete() } },
        )
        private val importer = CalendarImporter(source, prefs, db, jobs, clock, scope) { zone }

        suspend fun signIn() {
            engine.completeSignIn(account, (engine.prepareSignIn(account) as SignInPlan.Ready).choice)
        }

        suspend fun sync() {
            now += 1_000
            engine.sync()
        }

        /** Import on, from [calendar], with BK (as this phone has it) for events without a job's name. */
        suspend fun importFrom(calendar: DeviceCalendar, vararg events: EventOccurrence): CalendarImportRun {
            now += 1_000
            val bk = jobs.observeJobs().first().single { it.name == "BK" }.id
            prefs.update { it.copy(enabled = true, calendarId = calendar.id, defaultJobId = bk) }
            source.occurrences = events.toList()
            return importer.run()!!
        }

        /** Changed in the shift editor: what it saves (see EditShiftViewModel.save). */
        suspend fun editByHand(shift: Shift, change: (Shift) -> Shift) {
            now += 1_000
            shifts.upsert(change(shift).copy(externalUid = CalendarLink.detach(shift.externalUid)))
        }

        suspend fun live() = shifts.getAllShifts()

        /** Every record, tombstones too (all of them here are calendar imports, which this query lists whole). */
        suspend fun rows() = db.shiftDao().calendarImportCandidates(Long.MIN_VALUE, Long.MAX_VALUE).map { it.shift }

        /** The shifts as every phone should have them: by sync id, with times, link and whether deleted. */
        suspend fun view() = rows().map { listOf(it.syncId, it.dateEpochDay, it.startMinute, it.endMinute, it.note, it.externalUid, it.deleted) }
            .sortedBy { it[0] as String }

        suspend fun waitingUploads() = db.syncDao().dirtyShifts().size
    }

    private fun phone() = Phone().also { phones += it }

    /** Phone A with BK and tonight's shift imported from the main calendar, its end changed by hand to 01:00. */
    private suspend fun editedOnPhoneA(): Pair<Phone, Shift> {
        val a = phone()
        a.jobs.upsert(Job(name = "BK", hourlyRateGrosze = 3100, color = 1))
        a.importFrom(main, tonight("evt-main"))
        a.editByHand(a.live().single()) { it.copy(end = LocalTime.of(1, 0)) }
        return a to a.live().single()
    }

    @Test
    fun aShiftChangedByHandIsNotDoubledOnTheOtherPhoneAfterSwitchingCalendars() = runBlocking {
        val (a, mine) = editedOnPhoneA()
        // "Shifts" chosen, the event copied there: the shift changed by hand holds it, still the user's.
        val run = a.importFrom(shiftsCalendar, tonight("evt-copy"))
        assertNull("nothing the user sees changed", run.change)
        val kept = a.live().single()
        assertEquals(mine.copy(externalUid = kept.externalUid), kept)
        assertTrue(CalendarLink.parse(kept.externalUid)!!.detached)
        a.signIn()

        // The other phone gets it from the cloud, then imports the same calendar: no double, nothing written.
        val b = phone()
        b.signIn()
        val bRun = b.importFrom(shiftsCalendar, tonight("evt-copy"))
        assertNull(bRun.change)
        assertEquals(0, b.waitingUploads())
        assertEquals(1, b.live().size)
        assertEquals(LocalTime.of(1, 0), b.live().single().end)
        assertEquals(a.view(), b.view())
    }

    @Test
    fun twoPhonesThatSwitchBeforeSyncingAgreeOnOneShift() = runBlocking {
        val (a, _) = editedOnPhoneA()
        a.signIn()
        val b = phone()
        b.signIn()
        b.importFrom(main, tonight("evt-main"))

        // Both choose "Shifts" and import before either syncs again.
        a.importFrom(shiftsCalendar, tonight("evt-copy"))
        b.importFrom(shiftsCalendar, tonight("evt-copy"))
        // The same link on both: the record they will sync is the same.
        assertEquals(a.view().map { it[5] }, b.view().map { it[5] })
        a.sync()
        b.sync()
        a.sync()

        assertEquals(a.view(), b.view())
        for (phone in listOf(a, b)) {
            val shift = phone.live().single()
            assertEquals(LocalTime.of(18, 0) to LocalTime.of(1, 0), shift.start to shift.end)
            assertTrue(CalendarLink.parse(shift.externalUid)!!.detached)
        }
        assertEquals(1, a.rows().size)
    }

    @Test
    fun aShiftDeletedByHandOnOnePhoneIsNotImportedAgainOnTheOther() = runBlocking {
        val a = phone()
        a.jobs.upsert(Job(name = "BK", hourlyRateGrosze = 3100, color = 1))
        a.importFrom(shiftsCalendar, tonight("evt-copy"))
        a.signIn()
        val b = phone()
        b.signIn()
        assertEquals(1, b.live().size)

        a.now += 1_000
        a.shifts.delete(a.live().single())
        a.sync()
        b.sync()
        b.importFrom(shiftsCalendar, tonight("evt-copy"))
        b.importFrom(shiftsCalendar, tonight("evt-copy", start = "17:00"))

        assertTrue(b.live().isEmpty())
        val tombstone = b.rows().single()
        assertTrue(tombstone.deleted)
        assertTrue(CalendarLink.parse(tombstone.externalUid)!!.detached)
        assertEquals(0, b.waitingUploads())
    }

    @Test
    fun aShiftDeletedByHandBeforeSwitchingStaysDeletedOnBothPhones() = runBlocking {
        val a = phone()
        a.jobs.upsert(Job(name = "BK", hourlyRateGrosze = 3100, color = 1))
        a.importFrom(main, tonight("evt-main"))
        a.now += 1_000
        a.shifts.delete(a.live().single())
        a.importFrom(shiftsCalendar, tonight("evt-copy"))
        assertTrue(a.live().isEmpty())
        a.signIn()

        val b = phone()
        b.signIn()
        b.importFrom(shiftsCalendar, tonight("evt-copy"))

        assertTrue(b.live().isEmpty())
        assertEquals(a.view(), b.view())
        assertEquals(1, b.rows().size)
    }
}
