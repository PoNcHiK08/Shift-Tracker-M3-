package com.vkurylo.shifttracker.ui.shift

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.vkurylo.shifttracker.di.ApplicationScope
import com.vkurylo.shifttracker.domain.calc.ShiftCalculator
import com.vkurylo.shifttracker.domain.calc.ShiftOverlap
import com.vkurylo.shifttracker.domain.calendar.CalendarLink
import com.vkurylo.shifttracker.domain.model.Currencies
import com.vkurylo.shifttracker.domain.model.EarningsMode
import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.domain.model.payFor
import com.vkurylo.shifttracker.domain.model.Shift
import com.vkurylo.shifttracker.domain.model.ShiftPay
import com.vkurylo.shifttracker.domain.model.ShiftWithJob
import com.vkurylo.shifttracker.domain.model.TimedRate
import com.vkurylo.shifttracker.domain.model.currentRates
import com.vkurylo.shifttracker.domain.model.paysHourly
import com.vkurylo.shifttracker.domain.repository.JobRepository
import com.vkurylo.shifttracker.domain.repository.ShiftRepository
import com.vkurylo.shifttracker.ui.navigation.EditShiftRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.vkurylo.shifttracker.domain.model.TextLimits
import java.time.LocalDate
import java.time.LocalTime
import javax.inject.Inject

data class EditShiftUiState(
    val loading: Boolean = true,
    val isNew: Boolean = true,
    /** The stored shift being edited; null for a new one. */
    val shiftId: Long? = null,
    val jobs: List<Job> = emptyList(),
    val jobId: Long? = null,
    val date: LocalDate = LocalDate.now(),
    val start: LocalTime = LocalTime.of(8, 0),
    val end: LocalTime = LocalTime.of(16, 0),
    val breakMinutes: String = "0",
    val note: String = "",
    /** Rates saved with the shift (snapshot). */
    val rateGrosze: Long = 0,
    val secondRate: TimedRate? = null,
    val showErrors: Boolean = false,
    val confirmDelete: Boolean = false,
    /** Save was pressed and is being written: a second press must not store the shift again. */
    val saving: Boolean = false,
    /** What the form held when it opened (or as the stored shift is): closing asks first once it differs. */
    val baseline: ShiftDraft? = null,
    /** The user set the start or end: a new shift's times no longer follow the job picked. */
    val timesSetByUser: Boolean = false,
    /** Imported from the phone's calendar and still linked: a new day, time or job set here detaches it (see [CalendarLink.detach]). */
    val fromCalendar: Boolean = false,
    /** The stored shifts on the days around [date], to say which of them this one overlaps. */
    val nearby: List<ShiftWithJob> = emptyList(),
) {
    /** Stored shifts that share time with this one: a warning only, both can be right. */
    val overlaps: List<ShiftWithJob> get() = ShiftOverlap.find(date, start, end, shiftId, nearby)

    /** What Save would store, as far as the user can change it. */
    val draft: ShiftDraft
        get() = ShiftDraft(jobId, date, start, end, breakValue?.toString() ?: breakMinutes.trim(), note.trim(), rateGrosze, secondRate)

    /** Something differs from what is saved: closing would lose it. */
    val hasChanges: Boolean get() = !loading && baseline != null && draft != baseline

    val selectedJob: Job? get() = jobs.firstOrNull { it.id == jobId }

    /** The shift's currency: its job's. */
    val currency: String get() = selectedJob?.currency ?: Currencies.DEFAULT

    /** The job is paid a monthly salary in the shift's month: the shift only logs hours. */
    val fixedPay: Boolean get() = selectedJob?.paysHourly(date) == false
    val breakValue: Int? get() = breakMinutes.trim().ifEmpty { "0" }.toIntOrNull()?.takeIf { it in 0..1440 }
    /** Real time on the phone's clocks, as the saved shift counts it (see [ShiftCalculator]). */
    val durationMinutes: Long get() = ShiftCalculator.durationMinutes(date, start, end)
    val pay: ShiftPay get() = ShiftCalculator.pay(date, start, end, breakValue ?: 0, rateGrosze, secondRate)
    val paidMinutes: Long get() = pay.paidMinutes
    val earningsGrosze: Long get() = pay.earningsGrosze

    /** The preview's earnings, gross or after the job's deductions in the shift's month. */
    fun earningsIn(mode: EarningsMode): Long =
        if (mode == EarningsMode.NET) ShiftCalculator.net(earningsGrosze, selectedJob?.payFor(date)?.deductionBp ?: 0) else earningsGrosze
    val isOvernight: Boolean get() = ShiftCalculator.isOvernight(start, end)
    val breakTooLong: Boolean get() = (breakValue ?: 0) >= durationMinutes
    val jobMissing: Boolean get() = selectedJob == null
    /** The job's current rate differs from the snapshot stored on an existing shift. */
    val rateOutdated: Boolean
        get() = !isNew && selectedJob != null && !fixedPay &&
            (selectedJob!!.hourlyRateGrosze != rateGrosze || selectedJob!!.secondRate != secondRate)
    /** A note saved before the length limit, still over it: shorten it to save. */
    val noteTooLong: Boolean get() = note.length > TextLimits.MAX_LENGTH
    val canSave: Boolean get() = !jobMissing && breakValue != null && !breakTooLong && !noteTooLong
}

/** The parts of a shift the editor changes. */
data class ShiftDraft(
    val jobId: Long?,
    val date: LocalDate,
    val start: LocalTime,
    val end: LocalTime,
    val breakMinutes: String,
    val note: String,
    val rateGrosze: Long,
    val secondRate: TimedRate?,
)

/** The state with its current form as the unchanged one. */
private fun EditShiftUiState.pristine(): EditShiftUiState = copy(baseline = draft)

sealed interface EditShiftEvent {
    data object Saved : EditShiftEvent
    data class Deleted(val shift: Shift) : EditShiftEvent

    /** Opened for a shift that is gone (deleted here or by sync): the editor closes instead of becoming a new one. */
    data object Missing : EditShiftEvent
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class EditShiftViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val shiftRepository: ShiftRepository,
    private val jobRepository: JobRepository,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    private val route = savedStateHandle.toRoute<EditShiftRoute>()
    private var original: Shift? = null

    private val _uiState = MutableStateFlow(EditShiftUiState(isNew = route.shiftId == 0L))
    val uiState: StateFlow<EditShiftUiState> = _uiState.asStateFlow()

    private val _events = Channel<EditShiftEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    init {
        viewModelScope.launch {
            val jobs = jobRepository.observeJobs().first()
            val existing = if (route.shiftId != 0L) shiftRepository.getShift(route.shiftId) else null
            if (route.shiftId != 0L && existing == null) {
                // Stays "loading" (Save does nothing) until the screen closes.
                _events.send(EditShiftEvent.Missing)
                return@launch
            }
            original = existing
            val loaded = if (existing != null) {
                EditShiftUiState(
                    loading = false,
                    isNew = false,
                    shiftId = existing.id,
                    jobs = jobs,
                    jobId = existing.jobId,
                    date = existing.date,
                    start = existing.start,
                    end = existing.end,
                    breakMinutes = existing.unpaidBreakMinutes.toString(),
                    note = existing.note.orEmpty(),
                    rateGrosze = existing.hourlyRateGrosze,
                    secondRate = existing.secondRate,
                    fromCalendar = CalendarLink.isLinked(existing.externalUid),
                )
            } else {
                val job = jobs.singleOrNull() ?: jobs.firstOrNull()
                val (start, end) = defaultTimes(job?.id)
                EditShiftUiState(
                    loading = false,
                    isNew = true,
                    jobs = jobs,
                    jobId = job?.id,
                    start = start,
                    end = end,
                    date = route.dateEpochDay.takeIf { it != EditShiftRoute.NO_DATE }?.let(LocalDate::ofEpochDay) ?: LocalDate.now(),
                    rateGrosze = job?.hourlyRateGrosze ?: 0,
                    secondRate = job?.secondRate,
                )
            }
            _uiState.value = loaded.pristine()
        }
        followNearbyShifts()
        // Keep the job list fresh (e.g. after creating a job from this screen).
        viewModelScope.launch {
            jobRepository.observeJobs().collect { jobs ->
                val before = _uiState.value
                _uiState.update { state ->
                    val keepJob = state.jobId != null && jobs.any { it.id == state.jobId }
                    val jobId = if (keepJob) state.jobId else jobs.firstOrNull()?.id
                    val keepRates = keepJob || !state.isNew
                    val untouched = state.baseline != null && state.draft == state.baseline
                    val next = state.copy(
                        jobs = jobs,
                        jobId = jobId,
                        rateGrosze = if (keepRates) state.rateGrosze else jobs.firstOrNull()?.hourlyRateGrosze ?: 0,
                        secondRate = if (keepRates) state.secondRate else jobs.firstOrNull()?.secondRate,
                    )
                    // A job picked for the user (the first one created from here) is not a change of theirs.
                    if (untouched) next.pristine() else next
                }
                val after = _uiState.value
                if (after.isNew && !after.loading && after.jobId != before.jobId) followJobTimes(after.jobId)
            }
        }
    }

    /** Follows the shifts around the day in the form, for [EditShiftUiState.overlaps]. */
    private fun followNearbyShifts() {
        viewModelScope.launch {
            _uiState.filter { !it.loading }.map { it.date }.distinctUntilChanged()
                .flatMapLatest { shiftRepository.observeShifts(it.minusDays(ShiftOverlap.DAYS_AROUND), it.plusDays(ShiftOverlap.DAYS_AROUND)) }
                // Once Save is writing, the new shift itself turns up here: it must not warn about itself.
                .collect { shifts -> _uiState.update { if (it.saving) it else it.copy(nearby = shifts) } }
        }
    }

    fun selectJob(job: Job) {
        val before = _uiState.value
        selectJobState(job)
        if (before.isNew && before.jobId != job.id) followJobTimes(job.id)
    }

    /**
     * A new shift whose times the user hasn't set takes those of [jobId]'s latest shift (08:00–16:00 without one),
     * once they're read, unless the job or the times have changed by then.
     */
    private fun followJobTimes(jobId: Long?) {
        viewModelScope.launch {
            val (start, end) = defaultTimes(jobId)
            _uiState.update { s ->
                if (!s.isNew || s.timesSetByUser || s.jobId != jobId) return@update s
                val untouched = s.baseline != null && s.draft == s.baseline
                val next = s.copy(start = start, end = end)
                // Picked by the app for the user (the first job created from here): still nothing of theirs.
                if (untouched) next.pristine() else next
            }
        }
    }

    private suspend fun defaultTimes(jobId: Long?): Pair<LocalTime, LocalTime> =
        jobId?.let { shiftRepository.latestShiftOf(it) }?.let { it.start to it.end } ?: (DEFAULT_START to DEFAULT_END)

    private fun selectJobState(job: Job) = _uiState.update {
        val saved = original
        when {
            it.jobId == job.id -> it
            // Back to the stored shift's own job: its saved rates, never silently the job's current ones
            // (only "Use current rate" and "Apply to all shifts of this job…" put those on it).
            saved != null && saved.jobId == job.id -> it.copy(jobId = job.id, rateGrosze = saved.hourlyRateGrosze, secondRate = saved.secondRate)
            // A different job: that job's current rate.
            else -> it.copy(jobId = job.id, rateGrosze = job.hourlyRateGrosze, secondRate = job.secondRate)
        }
    }

    fun setDate(date: LocalDate) = _uiState.update { it.copy(date = date) }
    fun setStart(time: LocalTime) = _uiState.update { it.copy(start = time, timesSetByUser = true) }
    fun setEnd(time: LocalTime) = _uiState.update { it.copy(end = time, timesSetByUser = true) }
    fun setBreak(text: String) = _uiState.update { it.copy(breakMinutes = text.filter(Char::isDigit).take(4)) }
    fun setNote(text: String) = _uiState.update { it.copy(note = TextLimits.limitInput(it.note, text)) }
    /** The job's current rates on this shift (the same rates "Apply to all shifts" puts on the others). */
    fun useCurrentRate() = _uiState.update { s ->
        s.selectedJob?.currentRates?.let { s.copy(rateGrosze = it.hourlyRateGrosze, secondRate = it.secondRate) } ?: s
    }

    fun save() {
        val state = _uiState.value
        // Nothing to save before the shift is loaded (or when it turned out to be gone).
        if (state.saving || state.loading) return
        if (!state.canSave) {
            _uiState.update { it.copy(showErrors = true) }
            return
        }
        val job = state.selectedJob ?: return
        val edited = Shift(
            id = original?.id ?: 0,
            jobId = job.id,
            date = state.date,
            start = state.start,
            end = state.end,
            unpaidBreakMinutes = state.breakValue ?: 0,
            hourlyRateGrosze = state.rateGrosze,
            note = state.note.trim().ifEmpty { null },
            externalUid = original?.externalUid,
            secondRate = state.secondRate,
        )
        // Moved to another day, time or job by hand, a shift imported from the phone's calendar is the user's own from
        // now on: the calendar no longer updates or removes it. A break, note or rate isn't the calendar's to change:
        // with only those edited it stays linked, and an import keeps them.
        val moved = original?.let { it.date != edited.date || it.start != edited.start || it.end != edited.end || it.jobId != edited.jobId } ?: false
        val shift = if (moved) edited.copy(externalUid = CalendarLink.detach(edited.externalUid)) else edited
        _uiState.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                shiftRepository.upsert(shift)
            } catch (e: Throwable) {
                // Not saved: Save can be pressed again.
                _uiState.update { it.copy(saving = false) }
                throw e
            }
            _events.send(EditShiftEvent.Saved)
        }
    }

    /** Ignored until the entry is loaded: the loader replaces the whole state and would drop the request. */
    fun requestDelete() = _uiState.update { if (it.loading) it else it.copy(confirmDelete = true) }
    fun cancelDelete() = _uiState.update { it.copy(confirmDelete = false) }

    fun delete() {
        val shift = original ?: return
        _uiState.update { it.copy(confirmDelete = false) }
        viewModelScope.launch {
            shiftRepository.delete(shift)
            _events.send(EditShiftEvent.Deleted(shift))
        }
    }

    /** Called from the snackbar after this screen is gone, hence the app scope. */
    fun undoDelete(shift: Shift) {
        appScope.launch { shiftRepository.upsert(shift) }
    }

    private companion object {
        /** A new shift's times when its job has no shift yet. */
        val DEFAULT_START: LocalTime = LocalTime.of(8, 0)
        val DEFAULT_END: LocalTime = LocalTime.of(16, 0)
    }
}
