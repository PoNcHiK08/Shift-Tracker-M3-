package com.vkurylo.shifttracker.ui.calendar

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vkurylo.shifttracker.MainActivity
import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.domain.repository.BonusRepository
import com.vkurylo.shifttracker.domain.repository.JobRepository
import com.vkurylo.shifttracker.domain.repository.PayoutRepository
import com.vkurylo.shifttracker.domain.repository.PreferencesRepository
import com.vkurylo.shifttracker.domain.repository.ShiftRepository
import com.vkurylo.shifttracker.ui.util.Formatters
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth
import java.util.TimeZone
import javax.inject.Inject

/** The app left in memory overnight: the calendar opens on the new day, unless another day was picked. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = "en-rUS-w411dp-h1200dp")
class CalendarNewDayTest {
    private val hiltRule = HiltAndroidRule(this)
    private val composeRule = createAndroidComposeRule<MainActivity>()

    // The furthest behind first: moving to the zone furthest ahead is a day later at the same moment.
    private val zoneBefore = TimeZone.getDefault().also { TimeZone.setDefault(TimeZone.getTimeZone("Etc/GMT+11")) }

    @get:Rule val rules: RuleChain = RuleChain.outerRule(hiltRule).around(composeRule)

    @Inject lateinit var jobs: JobRepository
    @Inject lateinit var shifts: ShiftRepository
    @Inject lateinit var bonuses: BonusRepository
    @Inject lateinit var payouts: PayoutRepository
    @Inject lateinit var preferences: PreferencesRepository

    @Before
    fun setUp() = hiltRule.inject()

    @After
    fun tearDown() = TimeZone.setDefault(zoneBefore)

    private fun viewModel(handle: SavedStateHandle = SavedStateHandle()) = CalendarViewModel(handle, shifts, bonuses, jobs, preferences, payouts)
    private fun selected(handle: SavedStateHandle) = LocalDate.ofEpochDay(handle.get<Long>("selectedDate")!!)

    @Test
    fun comingBackTheNextDayTheNewDayIsSelected() {
        runBlocking { jobs.upsert(Job(name = "Kawiarnia", hourlyRateGrosze = 3050, color = 1)) }
        val locale = composeRule.activity.resources.configuration.locales[0]
        val yesterday = LocalDate.now()
        fun shown(day: LocalDate) = composeRule.onAllNodesWithText(Formatters.dayTitle(day, locale, false)).fetchSemanticsNodes().isNotEmpty()
        composeRule.waitUntil(10_000) { shown(yesterday) }

        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        TimeZone.setDefault(TimeZone.getTimeZone("Etc/GMT-14"))
        val today = LocalDate.now()
        assertTrue(today > yesterday)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)

        composeRule.waitUntil(10_000) { shown(today) }
        assertFalse(shown(yesterday))
        val month = Formatters.monthYear(YearMonth.from(today), locale)
        composeRule.waitUntil(10_000) { composeRule.onAllNodes(hasText(month)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(composeRule.onAllNodes(hasContentDescription(Formatters.fullDate(today, locale), substring = true)).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun aDayTheUserPickedStaysAndEveryLaterMidnightCounts() {
        val today = LocalDate.now()
        val handle = SavedStateHandle()
        val vm = viewModel(handle)
        assertFalse("the same day", vm.dayStarted(today))
        assertTrue(vm.dayStarted(today.plusDays(1)))
        assertEquals(today.plusDays(1), selected(handle))
        assertTrue(vm.dayStarted(today.plusDays(2)))
        assertEquals(today.plusDays(2), selected(handle))

        vm.selectDate(today.plusDays(9))
        assertFalse(vm.dayStarted(today.plusDays(3)))
        assertEquals(today.plusDays(9), selected(handle))
    }

    @Test
    fun theAppRestoredTheNextDayAfterBeingStoppedMovesOnToo() {
        val yesterday = LocalDate.now().minusDays(1)
        val handle = SavedStateHandle(mapOf("selectedDate" to yesterday.toEpochDay(), "today" to yesterday.toEpochDay()))
        assertTrue(viewModel(handle).dayStarted(LocalDate.now()))
        assertEquals(LocalDate.now(), selected(handle))
    }
}
