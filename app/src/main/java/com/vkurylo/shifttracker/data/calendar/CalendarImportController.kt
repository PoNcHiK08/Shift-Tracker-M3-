package com.vkurylo.shifttracker.data.calendar

import com.vkurylo.shifttracker.di.ApplicationScope
import com.vkurylo.shifttracker.domain.calendar.JobMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Calendar import as Settings and the app see it: turning it on and off, the calendar, the default job and the jobs'
 * extra names; when it runs ([CalendarImporter], [CalendarImportScheduler]).
 */
@Singleton
class CalendarImportController @Inject constructor(
    private val importer: CalendarImporter,
    private val prefs: CalendarImportPreferences,
    private val scheduler: CalendarImportScheduler,
    private val source: CalendarSource,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    val settings: Flow<CalendarImportSettings> = prefs.settings

    fun hasPermission(): Boolean = source.hasPermission()

    suspend fun calendars(): List<DeviceCalendar> = source.calendars()

    /** The calendar list's refresh button: the phone's calendar accounts are asked to sync. */
    suspend fun requestCalendarSync(): Int = source.requestSync()

    /** While collected: each change to the phone's calendars. */
    fun calendarChanges(): Flow<Unit> = source.calendarChanges()

    /** At app start: the background jobs are queued again if import is on (WorkManager may have lost them). */
    fun start() {
        scope.launch { if (prefs.current().enabled) scheduler.start() }
    }

    /** The app came to the foreground: an import (at most once a minute). */
    fun onForeground() = importer.onForeground()

    /** An import now (pull-to-refresh, "Import now"); null when import is off. */
    suspend fun runNow(): CalendarImportRun? = importer.run()

    /**
     * Turns import on, with the permission granted. A calendar and default job not chosen yet are the only ones there
     * are, if so; otherwise Settings asks for them. Imports at once when it can.
     */
    suspend fun enable(jobIds: List<Long>) {
        val calendars = source.calendars()
        prefs.update { current ->
            val calendar = calendars.firstOrNull { it.id == current.calendarId } ?: calendars.singleOrNull()
            current.copy(
                enabled = true,
                calendarId = calendar?.id ?: current.calendarId,
                calendarName = calendar?.name ?: current.calendarName,
                defaultJobId = current.defaultJobId?.takeIf { it in jobIds } ?: jobIds.singleOrNull(),
                lastRun = null,
            )
        }
        scheduler.start()
        importer.run()
    }

    /** Turns import off: imported shifts stay as they are, they just stop following the calendar. */
    suspend fun disable() {
        prefs.update { it.copy(enabled = false) }
        scheduler.stop()
    }

    suspend fun setCalendar(calendar: DeviceCalendar) {
        prefs.update { it.copy(calendarId = calendar.id, calendarName = calendar.name) }
        importer.run()
    }

    suspend fun setDefaultJob(jobId: Long) {
        prefs.update { it.copy(defaultJobId = jobId) }
        importer.run()
    }

    suspend fun setAliases(aliases: Map<Long, String>) {
        prefs.update { current -> current.copy(aliases = aliases.mapValues { JobMatcher.normalizeAliases(it.value) }.filterValues { it.isNotEmpty() }) }
        importer.run()
    }
}
