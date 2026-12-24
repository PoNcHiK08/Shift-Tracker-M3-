package com.vkurylo.shifttracker.ui

import android.app.Application
import android.os.Looper
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vkurylo.shifttracker.R
import com.vkurylo.shifttracker.domain.calc.PeriodForecast
import com.vkurylo.shifttracker.domain.model.Bonus
import com.vkurylo.shifttracker.domain.model.BonusWithJob
import com.vkurylo.shifttracker.domain.model.EarningsMode
import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.domain.model.PaySettings
import com.vkurylo.shifttracker.domain.model.PayType
import com.vkurylo.shifttracker.domain.model.Payout
import com.vkurylo.shifttracker.domain.model.ReceivedPart
import com.vkurylo.shifttracker.domain.model.Shift
import com.vkurylo.shifttracker.domain.model.ShiftWithJob
import com.vkurylo.shifttracker.domain.model.ThemeMode
import com.vkurylo.shifttracker.domain.model.UserPreferences
import com.vkurylo.shifttracker.domain.repository.BonusRepository
import com.vkurylo.shifttracker.domain.repository.DeletedJob
import com.vkurylo.shifttracker.domain.repository.JobEntries
import com.vkurylo.shifttracker.domain.repository.JobRepository
import com.vkurylo.shifttracker.domain.repository.PreferencesRepository
import com.vkurylo.shifttracker.domain.repository.ShiftRepository
import com.vkurylo.shifttracker.ui.calendar.CalendarViewModel
import com.vkurylo.shifttracker.ui.calendar.ForecastLine
import com.vkurylo.shifttracker.ui.calendar.MONTH_TILE_AMOUNT
import com.vkurylo.shifttracker.ui.calendar.MONTH_TILE_FORECAST
import com.vkurylo.shifttracker.ui.calendar.MonthStrip
import com.vkurylo.shifttracker.ui.components.LocalSnackbarController
import com.vkurylo.shifttracker.ui.components.SnackbarController
import com.vkurylo.shifttracker.ui.summary.PayoutEditorViewModel
import com.vkurylo.shifttracker.ui.summary.SUMMARY_FORECAST_TAG
import com.vkurylo.shifttracker.ui.summary.SummaryPeriod
import com.vkurylo.shifttracker.ui.summary.SummaryScreen
import com.vkurylo.shifttracker.ui.summary.SummaryViewModel
import com.vkurylo.shifttracker.ui.theme.ShiftTrackerTheme
import com.vkurylo.shifttracker.ui.util.Formatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/**
 * The forecast on screen: the calendar's month tile shows what is earned so far with "Forecast: X" (the month in
 * progress) or "Planned: X" (a month still to come) under it and nothing in a past month; Summary → Month shows
 * planned and the forecast under what is earned, and each job's split. The split follows the clock, and moves when a
 * shift ends.
 */
@RunWith(AndroidJUnit4::class)
// Tall enough that Summary's "By job" rows are laid out under the totals card.
@Config(application = Application::class, sdk = [35], qualifiers = "en-rUS-w411dp-h1800dp")
class MonthForecastUiTest {
    @get:Rule val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val zone = ZoneId.systemDefault()
    private val month = YearMonth.now(zone)

    /** A clock the test moves. */
    private class MovableClock(var now: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = now
    }

    private fun at(day: Int, h: Int, m: Int = 0): Instant = month.atDay(day).atTime(h, m).atZone(zone).toInstant()

    private val clock = MovableClock(at(15, 12))

    // 30 zł/h; 20 €/h; a 4 000 zł salary.
    private val cafe = Job(id = 1, name = "Cafe", hourlyRateGrosze = 3_000, color = 0)
    private val bar = Job(id = 2, name = "Bar", hourlyRateGrosze = 2_000, color = 0, currency = "EUR")
    private val office = Job(
        id = 3, name = "Office", hourlyRateGrosze = 0, color = 0,
        payHistory = listOf(PaySettings(null, PayType.FIXED_MONTHLY, 400_000)),
        firstEntry = month.minusMonths(3).atDay(1), lastEntry = month.plusMonths(3).atDay(1),
    )
    private val jobs = listOf(cafe, bar, office)

    private fun shift(id: Long, job: Job, date: LocalDate, from: Int, to: Int) = ShiftWithJob(
        Shift(id = id, jobId = job.id, date = date, start = LocalTime.of(from, 0), end = LocalTime.of(to, 0), hourlyRateGrosze = job.hourlyRateGrosze),
        job,
    )

    // Earned by the 15th: 240 zł (10th) and 80 € (11th). Planned: 240 zł (20th), 240 zł (22nd), 100 € (25th), the salary.
    private val shifts = listOf(
        shift(1, cafe, month.atDay(10), 8, 16),
        shift(2, bar, month.atDay(11), 18, 22),
        shift(3, cafe, month.atDay(20), 8, 16),
        shift(4, cafe, month.atDay(22), 8, 16),
        shift(5, bar, month.atDay(25), 18, 23),
        // Next month: 120 € planned.
        shift(6, bar, month.plusMonths(1).atDay(5), 10, 16),
    )
    private val bonuses = listOf(BonusWithJob(Bonus(id = 1, jobId = 1, date = month.atDay(15), amountGrosze = 5_000), cafe))
    private val payouts = FakePayoutRepository(jobs)

    private val prefs = MutableStateFlow(UserPreferences(ThemeMode.SYSTEM, true, EarningsMode.GROSS))
    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    @After
    fun tearDown() = scope.cancel()

    private val shiftRepository = object : ShiftRepository {
        override fun observeShifts(from: LocalDate, to: LocalDate): Flow<List<ShiftWithJob>> =
            flowOf(shifts.filter { !it.shift.date.isBefore(from) && !it.shift.date.isAfter(to) })
        override suspend fun getShift(id: Long): Shift? = null
        override suspend fun getAllShifts(): List<Shift> = emptyList()
        override suspend fun upsert(shift: Shift): Long = 0
        override suspend fun importFromCalendar(shifts: List<Shift>) = Unit
        override suspend fun delete(shift: Shift) = Unit
    }
    private val bonusRepository = object : BonusRepository {
        override fun observeBonuses(from: LocalDate, to: LocalDate): Flow<List<BonusWithJob>> =
            flowOf(bonuses.filter { !it.bonus.date.isBefore(from) && !it.bonus.date.isAfter(to) })
        override suspend fun getBonus(id: Long): Bonus? = null
        override suspend fun upsert(bonus: Bonus): Long = 0
        override suspend fun delete(bonus: Bonus) = Unit
    }
    private val jobRepository = object : JobRepository {
        override fun observeJobs(): Flow<List<Job>> = flowOf(jobs)
        override suspend fun getJob(id: Long): Job? = null
        override suspend fun upsert(job: Job): Long = 0
        override suspend fun save(job: Job, pay: PaySettings): Long = 0
        override suspend fun delete(job: Job): DeletedJob? = null
        override suspend fun restore(deleted: DeletedJob) = Unit
        override suspend fun entries(jobId: Long) = JobEntries()
        override suspend fun entryCount(jobId: Long): Int = 0
        override suspend fun latestCurrency(): String? = null
    }
    private val preferencesRepository = object : PreferencesRepository {
        override val preferences: Flow<UserPreferences> = prefs
        override suspend fun setThemeMode(mode: ThemeMode) = Unit
        override suspend fun setDynamicColor(enabled: Boolean) = Unit
        override suspend fun setEarningsMode(mode: EarningsMode) { prefs.value = prefs.value.copy(earningsMode = mode) }
    }

    private fun <T> StateFlow<T>.awaitValue(condition: (T) -> Boolean): T {
        scope.launch { collect {} } // keeps the WhileSubscribed flow running
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition(value) && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue("timed out at $value", condition(value))
        return value
    }

    private fun calendar() = CalendarViewModel(SavedStateHandle(), shiftRepository, bonusRepository, jobRepository, preferencesRepository, payouts, clock)

    private fun summary(anchor: LocalDate, period: SummaryPeriod = SummaryPeriod.MONTH) = SummaryViewModel(
        SavedStateHandle(mapOf("period" to period.name, "anchor" to anchor.toEpochDay())),
        shiftRepository, bonusRepository, jobRepository, preferencesRepository, payouts, clock,
    )

    private fun money(minor: Long, currency: String) = Formatters.money(minor, currency, Locale.getDefault())

    @Test
    fun theCalendarTileSplitsTheMonthInProgressAndSaysPlannedForAMonthStillToComeAndNothingForAPastOne() {
        val vm = calendar()
        val now = vm.uiState.awaitValue { it.forecast != null }
        val forecast = now.forecast!!
        assertEquals(ForecastLine.FORECAST, now.forecastLine)
        assertEquals("240 zł + today's 50 zł bonus", 29_000L, forecast.earned["PLN"])
        assertEquals(8_000L, forecast.earned["EUR"])
        assertEquals("two shifts and the salary", 448_000L, forecast.planned["PLN"])
        assertEquals(10_000L, forecast.planned["EUR"])
        assertEquals("the tile's totals are the forecast", now.monthSummary.totalEarnings, forecast.forecast)
        assertEquals(477_000L, forecast.forecast["PLN"])
        assertEquals(18_000L, forecast.forecast["EUR"])

        vm.showMonth(month.plusMonths(1))
        val next = vm.uiState.awaitValue { it.month == month.plusMonths(1) && it.forecast?.from == month.plusMonths(1).atDay(1) }
        assertEquals(ForecastLine.PLANNED, next.forecastLine)
        assertEquals(12_000L, next.forecast!!.planned["EUR"])
        assertEquals(400_000L, next.forecast!!.planned["PLN"])

        vm.showMonth(month.minusMonths(1))
        val previous = vm.uiState.awaitValue { it.month == month.minusMonths(1) && it.forecast?.from == month.minusMonths(1).atDay(1) }
        assertEquals("only the salary, earned", ForecastLine.NONE, previous.forecastLine)
        assertEquals(400_000L, previous.forecast!!.earned["PLN"])
    }

    @Test
    fun whenAShiftEndsItsPayMovesFromPlannedToEarnedAndTheForecastStaysTheSame() {
        clock.now = at(20, 7, 59)
        val vm = calendar()
        val before = vm.uiState.awaitValue { it.forecast != null }.forecast!!
        assertEquals(at(20, 16), before.nextChangeAt)

        // The 20th's shift ends at 16:00; the screen works the month out again then, by itself.
        clock.now = at(20, 16, 0).plusSeconds(1)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofHours(9))
        val after = vm.uiState.awaitValue { it.forecast!!.earned["PLN"] > before.earned["PLN"] }.forecast!!
        assertEquals(before.earned["PLN"] + 24_000, after.earned["PLN"])
        assertEquals(before.planned["PLN"] - 24_000, after.planned["PLN"])
        assertEquals(before.forecast, after.forecast)
    }

    @Test
    fun receivedPayForAJobMonthCountsWhatArrivedAsEarnedWithTheMarker() {
        runBlockingUpsert(Payout(jobId = 1, month = month, amountMinor = 70_000))
        val forecast = calendar().uiState.awaitValue { it.forecast?.total?.receivedPart == ReceivedPart.PART }.forecast!!
        val cafe = forecast.perJob.single { it.job.id == 1L }
        assertEquals(70_000L, cafe.earnedMinor)
        assertEquals(0L, cafe.plannedMinor)
        assertEquals(ReceivedPart.ALL, cafe.receivedPart)
        assertEquals("only the salary is planned in złoty", 400_000L, forecast.planned["PLN"])
    }

    private fun runBlockingUpsert(payout: Payout) = kotlinx.coroutines.runBlocking { payouts.upsert(payout) }

    @Test
    fun theTileShowsWhatIsEarnedWithTheForecastLineAndAnEmptyLineInAPastMonth() {
        val forecast = PeriodForecast.of(month, shifts, bonuses, jobs, EarningsMode.GROSS, emptyList(), clock.now, zone)
        var line by mutableStateOf(ForecastLine.FORECAST)
        composeRule.setContent {
            ShiftTrackerTheme(darkTheme = false, dynamicColor = false) {
                MonthStrip(forecast.total, defaultCurrency = "PLN", forecast = forecast, forecastLine = line)
            }
        }
        // Largest first: 290 zł, then 80 €.
        composeRule.onNodeWithTag(MONTH_TILE_AMOUNT, useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText(money(29_000, "PLN")).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.forecast_value, money(477_000, "PLN"))).assertIsDisplayed()
        // Another currency gets a line of its own under the label.
        composeRule.onNodeWithText(money(18_000, "EUR")).assertIsDisplayed()

        line = ForecastLine.NONE
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.forecast_value, money(477_000, "PLN"))).assertDoesNotExist()
        // The line stays (empty), so the strip keeps its height: measured in MonthStripLayoutTest, with real text.
        composeRule.onNodeWithTag(MONTH_TILE_FORECAST).assertExists()

        line = ForecastLine.PLANNED
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.planned_value, money(448_000, "PLN"))).assertIsDisplayed()
    }

    @Test
    fun summaryMonthShowsPlannedAndTheForecastUnderWhatIsEarnedAndEachJobsSplit() {
        val vm = summary(month.atDay(15))
        val editor = PayoutEditorViewModel(payouts, CoroutineScope(Dispatchers.Unconfined))
        composeRule.setContent {
            val scope = rememberCoroutineScope()
            CompositionLocalProvider(LocalSnackbarController provides SnackbarController(SnackbarHostState(), scope)) {
                ShiftTrackerTheme(darkTheme = false, dynamicColor = false) {
                    SummaryScreen(viewModel = vm, payoutEditor = editor)
                }
            }
        }
        composeRule.waitUntil(5_000) { vm.uiState.value.forecast != null }
        composeRule.onNodeWithTag(SUMMARY_FORECAST_TAG).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.planned)).assertIsDisplayed()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.planned_shifts, 3, 3)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.forecast)).assertIsDisplayed()
        composeRule.onNodeWithText(money(477_000, "PLN")).assertIsDisplayed()
        composeRule.onNodeWithText(money(448_000, "PLN")).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.including_bonuses, money(5_000, "PLN"))).assertIsDisplayed()
        // Cafe: 290 zł earned (with the bonus), 480 zł planned.
        composeRule.onNodeWithText(context.getString(R.string.job_earned_planned, money(29_000, "PLN"), money(48_000, "PLN")))
            .assertTextEquals(context.getString(R.string.job_earned_planned, money(29_000, "PLN"), money(48_000, "PLN")))
    }

    @Test
    fun summaryShowsNoForecastForAPastMonthAndOneForAMonthStillToCome() {
        val past = summary(month.minusMonths(1).atDay(10)).uiState.awaitValue { !it.loading }
        assertNull(past.forecast)
        val ahead = summary(month.plusMonths(1).atDay(10)).uiState.awaitValue { it.forecast != null }
        assertNotNull(ahead.forecast)
        assertEquals(0L, ahead.forecast!!.earned["EUR"])
        assertEquals(12_000L, ahead.forecast!!.planned["EUR"])
        assertEquals(ahead.summary.totalEarnings, ahead.forecast!!.forecast)
    }

    @Test
    fun aYearInProgressIsSplitLikeAMonthAndItsMonthsSayWhatIsStillPlanned() {
        val year = summary(month.atDay(15), SummaryPeriod.YEAR).uiState.awaitValue { it.forecast != null }
        val forecast = year.forecast!!
        assertEquals("the year's total is the forecast, as before", year.summary.totalEarnings, forecast.forecast)
        assertEquals(forecast.forecast["PLN"], forecast.earned["PLN"] + forecast.planned["PLN"])
        // This year's salaries of the months over (the job's first entry is three months back) and what's earned this month.
        val salariesEarned = (1L..3L).count { month.minusMonths(it).year == month.year } * 400_000L
        assertEquals(29_000L + salariesEarned, forecast.earned["PLN"])

        val current = year.breakdown.single { it.date == month.atDay(1) }
        assertEquals(448_000L, current.planned["PLN"])
        assertEquals("the month's amount is still its whole total", 477_000L, current.earnings["PLN"])
        assertEquals(false, current.allPlanned)
        if (month.monthValue > 1) assertTrue(year.breakdown.first().planned.isEmpty)
        if (month.monthValue < 12) assertTrue(year.breakdown.single { it.date == month.plusMonths(1).atDay(1) }.allPlanned)
    }

    @Test
    fun aWeekInProgressIsSplitTooAndAPastWeekIsNot() {
        clock.now = at(20, 12)
        val week = summary(month.atDay(20), SummaryPeriod.WEEK).uiState.awaitValue { it.forecast != null }
        // The 20th's 08–16 is going on: 240 zł planned that day.
        assertTrue(week.breakdown.single { it.date == month.atDay(20) }.allPlanned)
        assertEquals(week.summary.totalEarnings, week.forecast!!.forecast)
        assertTrue(week.forecast!!.planned["PLN"] >= 24_000L)

        val past = summary(month.atDay(10), SummaryPeriod.WEEK).uiState.awaitValue { !it.loading }
        assertNull(past.forecast)
        assertTrue(past.breakdown.all { it.planned.isEmpty })
    }

    @Test
    fun hoursAndShiftsCountWhatIsOverWithTheWholeMonthUnderThem() {
        val forecast = PeriodForecast.of(month, shifts, bonuses, jobs, EarningsMode.GROSS, emptyList(), clock.now, zone)
        composeRule.setContent {
            ShiftTrackerTheme(darkTheme = false, dynamicColor = false) {
                MonthStrip(forecast.total, defaultCurrency = "PLN", forecast = forecast, forecastLine = ForecastLine.FORECAST)
            }
        }
        // Over: 8 + 4 h in two shifts; the month has 8 + 4 + 8 + 8 + 5 h in five.
        composeRule.onNodeWithText("12").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.of_total, "33")).assertIsDisplayed()
        composeRule.onNodeWithText("2").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.of_total, "5")).assertIsDisplayed()
    }

    @Test
    fun theNewDayMovesTheCurrentPeriodOnButNotOneTheUserWentTo() {
        val today = LocalDate.now()
        val current = SummaryViewModel(SavedStateHandle(), shiftRepository, bonusRepository, jobRepository, preferencesRepository, payouts, clock)
        val nextMonth = YearMonth.from(today).plusMonths(1)
        current.dayStarted(nextMonth.atDay(1))
        current.uiState.awaitValue { it.range.from == nextMonth.atDay(1) }

        val elsewhere = SummaryViewModel(SavedStateHandle(), shiftRepository, bonusRepository, jobRepository, preferencesRepository, payouts, clock)
        elsewhere.previous()
        elsewhere.dayStarted(nextMonth.atDay(1))
        elsewhere.uiState.awaitValue { it.range.from == nextMonth.minusMonths(2).atDay(1) }
    }
}
