package com.vkurylo.shifttracker.ui.shift

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vkurylo.shifttracker.R
import com.vkurylo.shifttracker.data.local.ShiftDatabase
import com.vkurylo.shifttracker.data.local.WallClock
import com.vkurylo.shifttracker.data.repository.JobDetailsSource
import com.vkurylo.shifttracker.data.repository.RoomJobRepository
import com.vkurylo.shifttracker.data.repository.RoomShiftRatesRepository
import com.vkurylo.shifttracker.data.repository.RoomShiftRepository
import com.vkurylo.shifttracker.data.sync.SafetyBackup
import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.domain.model.Shift
import com.vkurylo.shifttracker.ui.components.LocalSnackbarController
import com.vkurylo.shifttracker.ui.components.SnackbarController
import com.vkurylo.shifttracker.ui.theme.ShiftTrackerTheme
import com.vkurylo.shifttracker.ui.util.Formatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/** The shift editor names the stored shifts that share time with the one in the form, and still lets it be saved. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h2400dp")
class ShiftOverlapWarningTest {
    @get:Rule val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), ShiftDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val clock = WallClock { 1_000_000L }
    private val details = JobDetailsSource(db.paySettingsDao())
    private val jobs = RoomJobRepository(db, db.jobDao(), db.paySettingsDao(), details, clock)
    private val shifts = RoomShiftRepository(db, db.shiftDao(), details, clock)
    private val appScope = CoroutineScope(Dispatchers.Unconfined)

    private val day = LocalDate.of(2026, 12, 24)
    private var bk = 0L
    private var cafe = 0L

    @Before
    fun setUp() = runBlocking {
        bk = jobs.upsert(Job(name = "Burger King", hourlyRateGrosze = 3_000, color = 1))
        cafe = jobs.upsert(Job(name = "Cafe", hourlyRateGrosze = 3_000, color = 2))
    }

    @After
    fun tearDown() {
        appScope.cancel()
        db.close()
    }

    private fun stored(job: Long, date: LocalDate, start: String, end: String): Long = runBlocking {
        shifts.upsert(Shift(jobId = job, date = date, start = LocalTime.parse(start), end = LocalTime.parse(end), hourlyRateGrosze = 3_000))
    }

    private fun settle(until: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!until() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue("timed out", until())
    }

    private fun editor(id: Long = 0): EditShiftViewModel =
        EditShiftViewModel(SavedStateHandle(mapOf("shiftId" to id, "dateEpochDay" to day.toEpochDay())), shifts, jobs, appScope)
            .also { vm -> settle { !vm.uiState.value.loading } }

    private fun EditShiftViewModel.overlapIds() = uiState.value.overlaps.map { it.shift.id }

    @Test
    fun theWarningFollowsTheTimesAndTheDay() {
        val night = stored(cafe, day.minusDays(1), "20:00", "02:00")
        val evening = stored(bk, day, "18:30", "01:30")
        val vm = editor()
        vm.setStart(LocalTime.of(10, 0)); vm.setEnd(LocalTime.of(19, 0))
        settle { vm.overlapIds() == listOf(evening) }
        vm.setEnd(LocalTime.of(18, 30))
        assertEquals("one starts as the other ends", emptyList<Long>(), vm.overlapIds())
        vm.setStart(LocalTime.of(1, 0)); vm.setEnd(LocalTime.of(19, 0))
        assertEquals(listOf(night, evening), vm.overlapIds())

        vm.setDate(day.plusDays(10))
        settle { vm.uiState.value.nearby.isEmpty() }
        assertEquals(emptyList<Long>(), vm.overlapIds())
        vm.setDate(day)
        settle { vm.overlapIds() == listOf(night, evening) }
    }

    @Test
    fun aStoredShiftDoesNotOverlapItself() {
        val own = stored(bk, day, "10:00", "18:00")
        val other = stored(cafe, day, "17:00", "20:00")
        val vm = editor(own)
        settle { vm.uiState.value.nearby.size == 2 }
        assertEquals(listOf(other), vm.overlapIds())
    }

    @Test
    fun itCanStillBeSavedAndTheNewShiftDoesNotWarnAboutItself() {
        stored(bk, day, "10:00", "18:00")
        val vm = editor()
        vm.setStart(LocalTime.of(17, 0)); vm.setEnd(LocalTime.of(20, 0))
        settle { vm.overlapIds().size == 1 }
        vm.save()
        settle { runBlocking { shifts.getAllShifts() }.size == 2 }
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertEquals(1, vm.overlapIds().size)
    }

    @Test
    fun theScreenNamesTheShiftAndItsDayWhenItIsAnother() {
        stored(cafe, day.minusDays(1), "20:00", "02:00")
        stored(bk, day, "18:30", "01:30")
        val vm = editor()
        composeRule.setContent {
            val scope = rememberCoroutineScope()
            CompositionLocalProvider(LocalSnackbarController provides SnackbarController(SnackbarHostState(), scope)) {
                ShiftTrackerTheme(darkTheme = false, dynamicColor = false) {
                    EditShiftScreen(
                        onClose = {}, onManageJobs = {}, viewModel = vm,
                        applyRate = ApplyRateViewModel(RoomShiftRatesRepository(db, db.shiftDao(), clock), SafetyBackup { }, appScope),
                    )
                }
            }
        }
        vm.setStart(LocalTime.of(10, 0)); vm.setEnd(LocalTime.of(16, 0))
        settle { vm.uiState.value.nearby.size == 2 }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OVERLAP_WARNING).assertDoesNotExist()

        vm.setEnd(LocalTime.of(19, 0))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OVERLAP_WARNING)
            .assertTextContains(context.getString(R.string.shift_overlap_one))
            .assertTextContains("Burger King · 18:30–01:30")
            .assertTextContains(context.getString(R.string.shift_overlap_hint))

        vm.setStart(LocalTime.of(1, 0))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OVERLAP_WARNING)
            .assertTextContains(context.getString(R.string.shift_overlap_many))
            .assertTextContains("Cafe · ${Formatters.shortDate(day.minusDays(1), Locale.getDefault())} · 20:00–02:00")
            .assertTextContains("Burger King · 18:30–01:30")
    }
}
