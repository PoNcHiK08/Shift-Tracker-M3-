package com.vkurylo.shifttracker.ui.settings

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.vkurylo.shifttracker.R
import com.vkurylo.shifttracker.data.calendar.CalendarImportController
import com.vkurylo.shifttracker.data.calendar.CalendarImportPreferences
import com.vkurylo.shifttracker.data.calendar.CalendarImportScheduler
import com.vkurylo.shifttracker.data.calendar.CalendarImporter
import com.vkurylo.shifttracker.data.calendar.DeviceCalendar
import com.vkurylo.shifttracker.data.calendar.EventOccurrence
import com.vkurylo.shifttracker.data.calendar.FakeCalendarSource
import com.vkurylo.shifttracker.data.local.ShiftDatabase
import com.vkurylo.shifttracker.data.local.WallClock
import com.vkurylo.shifttracker.data.repository.JobDetailsSource
import com.vkurylo.shifttracker.data.repository.RoomJobRepository
import com.vkurylo.shifttracker.data.repository.RoomShiftRepository
import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.ui.theme.ShiftTrackerTheme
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
import org.junit.Rule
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
 * Settings → Calendar import: the permission is asked for only when the switch is turned on; turning it on asks for
 * the calendar, then the default job; the jobs' calendar names; and what it says when the permission is gone.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class CalendarImportSettingsTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val zone = ZoneId.systemDefault()
    private val zmiany = DeviceCalendar(7, "Zmiany", "me@example.com", "com.google", 0xFF33AA55.toInt(), remoteId = "abc@group.calendar.google.com")
    private val moje = DeviceCalendar(3, "me@example.com", "me@example.com", "com.google", 0xFF3366CC.toInt(), remoteId = "me@example.com")
    private val source = FakeCalendarSource(listOf(moje, zmiany))

    /** Made on the web after import was set up: on the phone only once Google Calendar has synced it. */
    private val shiftsCalendar = DeviceCalendar(9, "Shifts", "me@example.com", "com.google", 0xFFAA3355.toInt(), remoteId = "shifts@group.calendar.google.com")
    private val grafik = DeviceCalendar(11, "Grafik", "me@example.com", "com.google", 0xFF5533AA.toInt(), remoteId = "grafik@group.calendar.google.com")

    private lateinit var db: ShiftDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var prefs: CalendarImportPreferences
    private lateinit var shifts: RoomShiftRepository
    private lateinit var controller: CalendarImportController
    private lateinit var viewModel: CalendarImportViewModel
    private val models = mutableListOf<CalendarImportViewModel>()
    private var bk = 0L
    private var office = 0L

    private val context get() = composeRule.activity
    private fun text(id: Int) = context.getString(id)

    @Before
    fun setUp() = runBlocking {
        val app = composeRule.activity.application
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        db = Room.inMemoryDatabaseBuilder(app, ShiftDatabase::class.java).allowMainThreadQueries().build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = File.createTempFile("calendar_import", ".preferences_pb").also { it.delete() }
        prefs = CalendarImportPreferences(PreferenceDataStoreFactory.create(scope = scope) { file })
        val clock = WallClock { System.currentTimeMillis() }
        val details = JobDetailsSource(db.paySettingsDao())
        val jobs = RoomJobRepository(db, db.jobDao(), db.paySettingsDao(), details, clock)
        shifts = RoomShiftRepository(db, db.shiftDao(), details, clock)
        bk = jobs.upsert(Job(name = "BK", hourlyRateGrosze = 3100, color = 1))
        office = jobs.upsert(Job(name = "Biuro", hourlyRateGrosze = 4500, color = 2))
        val importer = CalendarImporter(source, prefs, db, jobs, clock, scope) { zone }
        controller = CalendarImportController(importer, prefs, CalendarImportScheduler(app), source, scope)
        viewModel = CalendarImportViewModel(controller, jobs).also(models::add)
    }

    @After
    fun tearDown() {
        // Not in a ViewModelStore: its collectors would outlive this test's database.
        models.forEach { it.viewModelScope.cancel() }
        db.close()
        scope.cancel()
    }

    /** Settings as the user gets to tap it: loaded. */
    private fun show() {
        composeRule.setContent {
            ShiftTrackerTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) { CalendarImportSettings(viewModel) }
            }
        }
        waitUntil { !viewModel.uiState.value.loading }
    }

    private fun waitFor(tag: String) = waitUntil {
        composeRule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    /** Lets the main thread run what the view model, DataStore and Room post to it until [condition] holds. */
    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue("timed out", System.currentTimeMillis() < deadline)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        composeRule.waitForIdle()
    }

    private fun settings() = runBlocking { prefs.current() }

    private fun requestedPermissions(): List<String> =
        shadowOf(composeRule.activity).lastRequestedPermission?.requestedPermissions?.toList().orEmpty()

    private fun tonight(title: String): EventOccurrence {
        val day = LocalDate.now(zone)
        return EventOccurrence(
            eventId = 1,
            remoteId = "evt1",
            recurring = false,
            title = title,
            beginMillis = LocalDateTime.of(day, LocalTime.of(16, 0)).atZone(zone).toInstant().toEpochMilli(),
            endMillis = LocalDateTime.of(day.plusDays(1), LocalTime.of(1, 30)).atZone(zone).toInstant().toEpochMilli(),
            allDay = false,
        )
    }

    @Test
    fun thePermissionIsAskedForOnlyWhenTheSwitchIsTurnedOn() {
        source.granted = false
        show()
        composeRule.onNodeWithText(text(R.string.calendar_import_summary), useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag(CALENDAR_IMPORT_SWITCH).assertIsOff()
        composeRule.waitForIdle()
        assertTrue("nothing asked for when Settings opens", requestedPermissions().isEmpty())

        composeRule.onNodeWithTag(CALENDAR_IMPORT_SWITCH).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(Manifest.permission.READ_CALENDAR), requestedPermissions())
        // Not on until the permission is granted.
        assertFalse(settings().enabled)
        composeRule.onNodeWithTag(CALENDAR_IMPORT_SWITCH).assertIsOff()
    }

    @Test
    fun turningItOnAsksForTheCalendarThenTheJobAndImports() {
        source.occurrences = listOf(tonight("BK"))
        show()

        composeRule.onNodeWithTag(CALENDAR_IMPORT_SWITCH).performClick()
        // Two calendars on the phone: which one?
        waitFor(CALENDAR_IMPORT_OPTION + "Zmiany")
        composeRule.onNodeWithTag(CALENDAR_IMPORT_OPTION + "Zmiany").performClick()
        // Two jobs: which one takes events without a job's name?
        waitFor(CALENDAR_IMPORT_OPTION + "Biuro")
        composeRule.onNodeWithTag(CALENDAR_IMPORT_OPTION + "Biuro").performClick()

        waitUntil { settings().defaultJobId == office && !viewModel.uiState.value.running }
        assertEquals(zmiany.id, settings().calendarId)
        assertEquals("Zmiany", settings().calendarName)
        assertTrue(requestedPermissions().isEmpty())
        composeRule.onNodeWithTag(CALENDAR_IMPORT_SWITCH).assertIsOn()
        composeRule.onNodeWithText("Zmiany", useUnmergedTree = true).assertExists()
        // "BK" in the title: BK's shift, 16:00–01:30 on its first day.
        waitUntil { runBlocking { shifts.getAllShifts() }.isNotEmpty() }
        val shift = runBlocking { shifts.getAllShifts() }.single()
        assertEquals(bk, shift.jobId)
        assertEquals(LocalDate.now(zone), shift.date)
        // And it waits for the calendar to change, with the 15-minute fallback.
        val work = WorkManager.getInstance(context)
        assertEquals(WorkInfo.State.ENQUEUED, work.getWorkInfosForUniqueWork(CalendarImportScheduler.CHANGE_WORK).get().single().state)
        assertEquals(WorkInfo.State.ENQUEUED, work.getWorkInfosForUniqueWork(CalendarImportScheduler.PERIODIC_WORK).get().single().state)
        composeRule.onNode(hasText(text(R.string.calendar_import_last_change).substringBefore("("), substring = true), useUnmergedTree = true)
            .assertExists()
    }

    @Test
    fun turningItOffStopsTheJobsAndKeepsTheShifts() {
        runBlocking { prefs.update { it.copy(enabled = true, calendarId = zmiany.id, calendarName = zmiany.name, defaultJobId = office) } }
        source.occurrences = listOf(tonight("Nocka"))
        runBlocking { controller.runNow() }
        show()
        composeRule.onNodeWithTag(CALENDAR_IMPORT_SWITCH).assertIsOn()

        composeRule.onNodeWithTag(CALENDAR_IMPORT_SWITCH).performClick()

        waitUntil { !settings().enabled }
        composeRule.onNodeWithTag(CALENDAR_IMPORT_SWITCH).assertIsOff()
        composeRule.onNodeWithTag(CALENDAR_IMPORT_CALENDAR).assertDoesNotExist()
        assertEquals(1, runBlocking { shifts.getAllShifts() }.size)
        val work = WorkManager.getInstance(context)
        assertTrue(work.getWorkInfosForUniqueWork(CalendarImportScheduler.CHANGE_WORK).get().all { it.state == WorkInfo.State.CANCELLED })
    }

    @Test
    fun aJobsCalendarNamesAreSavedAndUsed() {
        runBlocking { prefs.update { it.copy(enabled = true, calendarId = zmiany.id, calendarName = zmiany.name, defaultJobId = office) } }
        show()

        composeRule.onNodeWithTag(CALENDAR_IMPORT_NAMES).performClick()
        waitFor(CALENDAR_IMPORT_NAME_FIELD + "BK")
        composeRule.onNodeWithTag(CALENDAR_IMPORT_NAME_FIELD + "BK").performTextInput("Burger King, burger king; bk2")
        composeRule.onNodeWithText(text(R.string.save)).performClick()

        // Saved, and the import that follows is done (it resumes on the main thread this test then blocks).
        waitUntil { settings().aliases[bk] != null && !viewModel.uiState.value.running }
        assertEquals("Burger King, bk2", settings().aliases[bk])
        assertNull(settings().aliases[office])

        source.occurrences = listOf(tonight("Burger King nocka"))
        runBlocking { controller.runNow() }
        assertEquals(bk, runBlocking { shifts.getAllShifts() }.single().jobId)
    }

    @Test
    fun theCalendarListIsReadAgainEachTimeItOpensAndFollowsThePhone() {
        runBlocking { prefs.update { it.copy(enabled = true, calendarId = zmiany.id, calendarName = zmiany.name, defaultJobId = office) } }
        show()

        composeRule.onNodeWithTag(CALENDAR_IMPORT_CALENDAR).performClick()
        waitFor(CALENDAR_IMPORT_OPTION + "Zmiany")
        composeRule.onNodeWithTag(CALENDAR_IMPORT_OPTION + "Shifts").assertDoesNotExist()
        composeRule.onNodeWithText(text(R.string.cancel)).performClick()
        // Closed: nothing watches the phone's calendars any more.
        waitUntil { viewModel.uiState.value.dialog == null && source.changes.subscriptionCount.value == 0 }

        // Synced to the phone since: opened again, the list is read again and has it.
        source.calendars = source.calendars + shiftsCalendar
        composeRule.onNodeWithTag(CALENDAR_IMPORT_CALENDAR).performClick()
        waitFor(CALENDAR_IMPORT_OPTION + "Shifts")

        // While it is open, a calendar that lands on the phone is listed at once.
        waitUntil { source.changes.subscriptionCount.value == 1 }
        source.calendars = source.calendars + grafik
        source.changes.tryEmit(Unit)
        waitFor(CALENDAR_IMPORT_OPTION + "Grafik")
        assertEquals(0, source.syncRequests)
    }

    @Test
    fun theRefreshButtonAsksForASyncAndReadsTheListAgain() {
        runBlocking { prefs.update { it.copy(enabled = true, calendarId = zmiany.id, calendarName = zmiany.name, defaultJobId = office) } }
        show()
        composeRule.onNodeWithTag(CALENDAR_IMPORT_CALENDAR).performClick()
        waitFor(CALENDAR_IMPORT_OPTION + "Zmiany")
        source.onSync = { source.calendars = source.calendars + shiftsCalendar }

        composeRule.onNodeWithTag(CALENDAR_IMPORT_REFRESH).performClick()

        waitFor(CALENDAR_IMPORT_OPTION + "Shifts")
        assertEquals(1, source.syncRequests)
        waitUntil { !viewModel.uiState.value.refreshing }
        composeRule.onNodeWithTag(CALENDAR_IMPORT_REFRESH).assertIsEnabled()
        composeRule.onNodeWithText(text(R.string.calendar_import_calendar_sync_hint), useUnmergedTree = true).assertExists()
        // Picked, it is the calendar imported from.
        composeRule.onNodeWithTag(CALENDAR_IMPORT_OPTION + "Shifts").performClick()
        waitUntil { settings().calendarId == shiftsCalendar.id && !viewModel.uiState.value.running }
        assertEquals("Shifts", settings().calendarName)
    }

    @Test
    fun withThePermissionTakenAwayItSaysSoAndOffersToAllowAgain() {
        runBlocking { prefs.update { it.copy(enabled = true, calendarId = zmiany.id, calendarName = zmiany.name, defaultJobId = office) } }
        source.granted = false
        show()

        composeRule.onNodeWithText(text(R.string.calendar_import_no_permission), useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag(CALENDAR_IMPORT_NOW).assertIsNotEnabled()
        composeRule.onNodeWithTag(CALENDAR_IMPORT_GRANT).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(Manifest.permission.READ_CALENDAR), requestedPermissions())
    }

    @Test
    fun withNoJobsItCannotBeTurnedOn() {
        val empty = runBlocking {
            db.clearAllTables()
            CalendarImportViewModel(controller, RoomJobRepository(db, db.jobDao(), db.paySettingsDao(), JobDetailsSource(db.paySettingsDao()), WallClock.System))
        }.also(models::add)
        viewModel = empty
        show()

        composeRule.onNodeWithText(text(R.string.calendar_import_no_jobs), useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag(CALENDAR_IMPORT_SWITCH).assertIsNotEnabled()
    }
}
