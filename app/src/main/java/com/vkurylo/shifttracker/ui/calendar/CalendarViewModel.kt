package com.vkurylo.shifttracker.ui.calendar

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vkurylo.shifttracker.domain.calc.PeriodForecast
import com.vkurylo.shifttracker.domain.model.BonusWithJob
import com.vkurylo.shifttracker.domain.model.Currencies
import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.domain.model.MonthSummary
import com.vkurylo.shifttracker.domain.model.PayoutWithJob
import com.vkurylo.shifttracker.domain.model.ShiftWithJob
import com.vkurylo.shifttracker.domain.model.forWholeMonths
import com.vkurylo.shifttracker.domain.model.onDays
import com.vkurylo.shifttracker.domain.repository.BonusRepository
import com.vkurylo.shifttracker.domain.repository.JobRepository
import com.vkurylo.shifttracker.domain.repository.PayoutRepository
import com.vkurylo.shifttracker.domain.repository.PreferencesRepository
import com.vkurylo.shifttracker.domain.repository.ShiftRepository
import com.vkurylo.shifttracker.ui.util.tickingAt
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import javax.inject.Inject

data class CalendarUiState(
    val month: YearMonth = YearMonth.now(),
    /** Shifts of the visible month and its neighbours (for the pager), keyed by date. */
    val shiftsByDate: Map<LocalDate, List<ShiftWithJob>> = emptyMap(),
    val bonusesByDate: Map<LocalDate, List<BonusWithJob>> = emptyMap(),
    /** The visible month's bonuses for the whole month: counted in [monthSummary], shown in their own row. */
    val monthBonuses: List<BonusWithJob> = emptyList(),
    /** The visible month's totals; a job with received pay for the month counts that instead of its calculated pay. */
    val monthSummary: MonthSummary = MonthSummary.EMPTY,
    /** The visible month's money split into earned and planned ([monthSummary] is its total); null while loading. */
    val forecast: PeriodForecast? = null,
    /** The month tile's line under the amount: the forecast, what is planned, or nothing. */
    val forecastLine: ForecastLine = ForecastLine.NONE,
    val jobs: List<Job> = emptyList(),
    /** Shown for zero totals (no entries): the latest job's currency. */
    val defaultCurrency: String = Currencies.DEFAULT,
    /** The day shown in the panel under the grid; always inside [month]. */
    val selectedDate: LocalDate = LocalDate.now(),
    val loading: Boolean = true,
)

/** What the month tile says under what is earned. */
enum class ForecastLine {
    /** Nothing: a past month (or nothing in the app for the month). */
    NONE,

    /** "Forecast: X": the month in progress, with something still to come. */
    FORECAST,

    /** "Planned: X": a month that hasn't started yet. */
    PLANNED;

    companion object {
        fun of(forecast: PeriodForecast): ForecastLine = when {
            forecast.planned.isEmpty -> NONE
            forecast.from.isAfter(forecast.today) -> PLANNED
            // Also a past month in the hours its last night shift still runs into the next one.
            else -> FORECAST
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CalendarViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    shiftRepository: ShiftRepository,
    bonusRepository: BonusRepository,
    jobRepository: JobRepository,
    preferencesRepository: PreferencesRepository,
    payoutRepository: PayoutRepository,
    private val clock: Clock = Clock.systemUTC(),
) : ViewModel() {

    private val month = MutableStateFlow(YearMonth.now())
    private val selectedDate = savedStateHandle.getStateFlow(KEY_SELECTED, LocalDate.now().toEpochDay())

    /** The day it was when last looked (see [dayStarted]); saved with the selection, so both come back together. */
    private val lastToday = savedStateHandle.getStateFlow(KEY_TODAY, LocalDate.now().toEpochDay())

    private data class Window(
        val month: YearMonth,
        val shifts: List<ShiftWithJob>,
        val bonuses: List<BonusWithJob>,
        /** Payouts for the visible month only: they count in its totals, never on a day. */
        val payouts: List<PayoutWithJob>,
    )

    // The visible month plus its neighbours, so the pager can render adjacent months while swiping.
    private val around = month.flatMapLatest { m ->
        val from = m.minusMonths(1).atDay(1)
        val to = m.plusMonths(1).atEndOfMonth()
        combine(
            shiftRepository.observeShifts(from, to),
            bonusRepository.observeBonuses(from, to),
            payoutRepository.observePayouts(m, m),
        ) { shifts, bonuses, payouts ->
            Window(m, shifts, bonuses, payouts)
        }
    }

    val uiState: StateFlow<CalendarUiState> = combine(
        around,
        jobRepository.observeJobs(),
        selectedDate.map(LocalDate::ofEpochDay),
        preferencesRepository.preferences.map { it.earningsMode },
    ) { window, jobs, selected, mode ->
        val m = window.month
        val monthBonuses = window.bonuses.filter { YearMonth.from(it.bonus.date) == m }
        CalendarUiState(
            month = m,
            shiftsByDate = window.shifts.groupBy { it.shift.date },
            // Bonuses for a whole month have no day: not in the grid or the day panel, only in the month's totals.
            bonusesByDate = window.bonuses.onDays().groupBy { it.bonus.date },
            monthBonuses = monthBonuses.forWholeMonths(),
            jobs = jobs,
            defaultCurrency = Currencies.defaultFor(jobs),
            selectedDate = selected,
            loading = false,
        ) to { now: Instant -> PeriodForecast.of(m, window.shifts, window.bonuses, jobs, mode, window.payouts, now) }
    }
        // The month's money is worked out at the current moment, and again when a shift ends or a new day starts.
        .flatMapLatest { (state, forecastAt) ->
            tickingAt(clock, PeriodForecast::nextChangeAt, forecastAt).map { forecast ->
                state.copy(
                    monthSummary = forecast.total,
                    forecast = forecast,
                    forecastLine = ForecastLine.of(forecast),
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CalendarUiState())

    /** Called when the pager settles on a month; keeps the selected day inside it. */
    fun showMonth(value: YearMonth) {
        month.value = value
        val selected = LocalDate.ofEpochDay(selectedDate.value)
        if (YearMonth.from(selected) != value) {
            val today = LocalDate.now()
            val newSelection = if (YearMonth.from(today) == value) {
                today
            } else {
                // Same day of the month, like most calendar apps (31 Jan -> 28 Feb).
                value.atDay(selected.dayOfMonth.coerceAtMost(value.lengthOfMonth()))
            }
            savedStateHandle[KEY_SELECTED] = newSelection.toEpochDay()
        }
    }

    fun selectDate(date: LocalDate) {
        savedStateHandle[KEY_SELECTED] = date.toEpochDay()
    }

    /**
     * It is [today] now. When a new day has started since the last call (the app stayed in memory overnight) and the day
     * selected was that last day, the selection moves on to the new one; another day the user picked stays. Returns
     * whether it moved.
     */
    fun dayStarted(today: LocalDate): Boolean {
        val last = LocalDate.ofEpochDay(lastToday.value)
        if (last == today) return false
        savedStateHandle[KEY_TODAY] = today.toEpochDay()
        if (selectedDate.value != last.toEpochDay()) return false
        selectDate(today)
        return true
    }


    private companion object {
        const val KEY_SELECTED = "selectedDate"
        const val KEY_TODAY = "today"
    }
}
