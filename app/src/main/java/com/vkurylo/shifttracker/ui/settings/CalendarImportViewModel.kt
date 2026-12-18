package com.vkurylo.shifttracker.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vkurylo.shifttracker.R
import com.vkurylo.shifttracker.data.calendar.CalendarImportController
import com.vkurylo.shifttracker.data.calendar.CalendarImportProblem
import com.vkurylo.shifttracker.data.calendar.CalendarImportSettings
import com.vkurylo.shifttracker.data.calendar.DeviceCalendar
import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.domain.repository.JobRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

/** Which list Settings shows for calendar import, if any. */
enum class CalendarImportDialog { CALENDAR, JOB, NAMES }

data class CalendarImportUiState(
    val loading: Boolean = true,
    val enabled: Boolean = false,
    val hasPermission: Boolean = false,
    val settings: CalendarImportSettings = CalendarImportSettings(),
    val jobs: List<Job> = emptyList(),
    /** The phone's calendars, loaded for the calendar list (null: not loaded). */
    val calendars: List<DeviceCalendar>? = null,
    val dialog: CalendarImportDialog? = null,
    val running: Boolean = false,
    /** The calendar list's refresh: a sync asked for, the list being read again. */
    val refreshing: Boolean = false,
) {
    val defaultJob: Job? get() = jobs.firstOrNull { it.id == settings.defaultJobId }
}

/**
 * Settings → Calendar import. Turning it on needs READ_CALENDAR, which the screen asks for when the switch is
 * turned on (never before); then a calendar and a default job, each the only one there is or picked from a list.
 */
@HiltViewModel
class CalendarImportViewModel @Inject constructor(
    private val controller: CalendarImportController,
    jobRepository: JobRepository,
) : ViewModel() {

    private val local = MutableStateFlow(Local(hasPermission = controller.hasPermission()))

    private data class Local(
        val hasPermission: Boolean,
        val calendars: List<DeviceCalendar>? = null,
        val dialog: CalendarImportDialog? = null,
        val running: Boolean = false,
        val refreshing: Boolean = false,
    )

    /** Reads the calendar list again each time the phone's calendars change, while the list is open. */
    private var calendarWatch: kotlinx.coroutines.Job? = null

    val uiState: StateFlow<CalendarImportUiState> = combine(controller.settings, jobRepository.observeJobs(), local) { settings, jobs, local ->
        CalendarImportUiState(
            loading = false,
            enabled = settings.enabled,
            hasPermission = local.hasPermission,
            settings = settings,
            jobs = jobs,
            calendars = local.calendars,
            dialog = local.dialog,
            running = local.running,
            refreshing = local.refreshing,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CalendarImportUiState(hasPermission = local.value.hasPermission))

    /** Back on screen: the permission may have changed in the phone's settings. */
    fun checkPermission() = local.update { it.copy(hasPermission = controller.hasPermission()) }

    /** The switch turned on with the permission granted (the screen asks for it first). */
    fun enable() {
        checkPermission()
        if (!controller.hasPermission()) return
        busy {
            val jobs = uiState.value.jobs.map { it.id }.ifEmpty { jobIds() }
            controller.enable(jobs)
            val settings = controller.settings.first()
            // Whatever is still missing is asked for right away: first the calendar, then the job.
            when {
                settings.calendarId == null -> openCalendars()
                settings.defaultJobId == null && jobs.isNotEmpty() -> local.update { it.copy(dialog = CalendarImportDialog.JOB) }
            }
        }
    }

    fun disable() = busy { controller.disable() }

    /**
     * The calendar list: read afresh each time it opens (never the list from before), then again each time the
     * phone's calendars change while it is open, e.g. when Google Calendar syncs a calendar just made.
     */
    fun openCalendars() {
        local.update { it.copy(dialog = CalendarImportDialog.CALENDAR, calendars = null) }
        calendarWatch?.cancel()
        calendarWatch = viewModelScope.launch {
            loadCalendars()
            controller.calendarChanges().collect { loadCalendars() }
        }
    }

    /** The calendar list's refresh button: the calendar accounts are asked to sync, and the list is read again. */
    fun refreshCalendars() {
        if (local.value.refreshing) return
        local.update { it.copy(refreshing = true, calendars = null) }
        viewModelScope.launch {
            try {
                controller.requestCalendarSync()
                loadCalendars()
            } finally {
                local.update { it.copy(refreshing = false) }
            }
        }
    }

    private suspend fun loadCalendars() {
        val calendars = controller.calendars()
        local.update { it.copy(calendars = calendars) }
    }

    fun openJobs() = local.update { it.copy(dialog = CalendarImportDialog.JOB) }

    fun openNames() = local.update { it.copy(dialog = CalendarImportDialog.NAMES) }

    fun closeDialog() {
        calendarWatch?.cancel()
        calendarWatch = null
        local.update { it.copy(dialog = null) }
    }

    fun pickCalendar(calendar: DeviceCalendar) {
        closeDialog()
        busy {
            controller.setCalendar(calendar)
            val settings = controller.settings.first()
            if (settings.defaultJobId == null && uiState.value.jobs.isNotEmpty()) local.update { it.copy(dialog = CalendarImportDialog.JOB) }
        }
    }

    fun pickDefaultJob(job: Job) {
        closeDialog()
        busy { controller.setDefaultJob(job.id) }
    }

    fun saveNames(aliases: Map<Long, String>) {
        closeDialog()
        busy { controller.setAliases(aliases) }
    }

    fun importNow() = busy { controller.runNow() }

    private suspend fun jobIds(): List<Long> = uiState.first { !it.loading }.jobs.map { it.id }

    private fun busy(block: suspend () -> Unit) {
        viewModelScope.launch {
            local.update { it.copy(running = true) }
            try {
                block()
            } finally {
                local.update { it.copy(running = false) }
            }
        }
    }
}

/** The status lines under calendar import's switch: what is missing, or what the last import did. */
internal fun CalendarImportUiState.describe(today: LocalDate = LocalDate.now()): List<UiMessage> {
    if (!enabled) return emptyList()
    val lines = mutableListOf<UiMessage>()
    val run = settings.lastRun
    when {
        !hasPermission || run?.problem == CalendarImportProblem.NO_PERMISSION -> lines += UiMessage(R.string.calendar_import_no_permission)
        settings.calendarId == null -> lines += UiMessage(R.string.calendar_import_need_calendar)
        jobs.isEmpty() -> lines += UiMessage(R.string.calendar_import_no_jobs)
        defaultJob == null -> lines += UiMessage(R.string.calendar_import_need_job)
        run?.problem == CalendarImportProblem.NO_CALENDAR -> lines += UiMessage(R.string.calendar_import_calendar_gone, listOf(settings.calendarName.orEmpty()))
        run?.problem == CalendarImportProblem.FAILED -> lines += UiMessage(R.string.calendar_import_failed, listOf(run.detail.orEmpty()))
        running -> lines += UiMessage(R.string.calendar_import_running)
        run != null -> lines += UiMessage(R.string.calendar_import_checked, listOf(syncTime(run.at, today)))
    }
    if (run?.problem == null) {
        settings.lastChange?.let { change ->
            lines += UiMessage(R.string.calendar_import_last_change, listOf(syncTime(change.at, today), change.added, change.updated, change.removed))
        }
        if (run != null && run.skipped > 0) lines += UiMessage(R.string.calendar_import_skipped, listOf(run.skipped))
        if (run != null && run.waiting > 0) lines += UiMessage(R.string.calendar_import_waiting, listOf(run.waiting))
    }
    return lines
}
