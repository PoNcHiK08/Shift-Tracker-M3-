package com.vkurylo.shifttracker.data.calendar

import android.util.Log
import androidx.room.withTransaction
import com.vkurylo.shifttracker.data.local.ParentChildRule
import com.vkurylo.shifttracker.data.local.ShiftDatabase
import com.vkurylo.shifttracker.data.local.WallClock
import com.vkurylo.shifttracker.data.local.stamped
import com.vkurylo.shifttracker.data.local.toDomain
import com.vkurylo.shifttracker.data.local.toEntity
import com.vkurylo.shifttracker.di.ApplicationScope
import com.vkurylo.shifttracker.domain.calendar.CalendarImportPlan
import com.vkurylo.shifttracker.domain.calendar.CalendarImportPlanner
import com.vkurylo.shifttracker.domain.calendar.CalendarLink
import com.vkurylo.shifttracker.domain.calendar.StoredShift
import com.vkurylo.shifttracker.domain.repository.JobRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/** One import run: its status, and what it changed (null: nothing). */
data class CalendarImportRun(val status: CalendarImportStatus, val change: CalendarImportChange?)

/**
 * Brings the chosen calendar's events into the shifts, one way (see CalendarImportPlanner for the rules): on app
 * start and return to the app, on pull-to-refresh, when the phone's calendar changes and every 15 minutes
 * ([CalendarImportScheduler]). Runs never overlap. Its writes are ordinary local changes: cloud sync uploads them,
 * and the calendar, summary, forecast and widget follow them, by themselves.
 */
@Singleton
class CalendarImporter internal constructor(
    private val source: CalendarSource,
    private val prefs: CalendarImportPreferences,
    private val db: ShiftDatabase,
    private val jobs: JobRepository,
    private val clock: WallClock,
    private val scope: CoroutineScope,
    private val zone: () -> ZoneId,
) {
    @Inject constructor(
        source: CalendarSource,
        prefs: CalendarImportPreferences,
        db: ShiftDatabase,
        jobs: JobRepository,
        clock: WallClock,
        @ApplicationScope scope: CoroutineScope,
    ) : this(source, prefs, db, jobs, clock, scope, ZoneId::systemDefault)

    private val mutex = Mutex()

    /** Imports now if it is on; null when it is off. */
    suspend fun run(): CalendarImportRun? = mutex.withLock {
        val settings = prefs.current()
        if (!settings.enabled) return@withLock null
        val now = clock.nowMillis()
        val run = try {
            import(settings, now)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            CalendarImportRun(CalendarImportStatus(now, CalendarImportProblem.NO_PERMISSION), null)
        } catch (e: Exception) {
            Log.e(TAG, "Calendar import failed", e)
            CalendarImportRun(CalendarImportStatus(now, CalendarImportProblem.FAILED, "${e.javaClass.simpleName}: ${e.message}"), null)
        }
        prefs.update { it.copy(lastRun = run.status, lastChange = run.change ?: it.lastChange) }
        run
    }

    /** The app came to the foreground (also when it starts): an import, unless one ran less than a minute ago. */
    fun onForeground() {
        scope.launch {
            val settings = prefs.current()
            val last = settings.lastRun?.at
            if (settings.enabled && (last == null || clock.nowMillis() - last >= FOREGROUND_MIN_INTERVAL_MS)) run()
        }
    }

    private suspend fun import(settings: CalendarImportSettings, now: Long): CalendarImportRun {
        fun problem(problem: CalendarImportProblem) = CalendarImportRun(CalendarImportStatus(now, problem), null)

        if (!source.hasPermission()) return problem(CalendarImportProblem.NO_PERMISSION)
        val calendar = source.calendars().firstOrNull { it.id == settings.calendarId } ?: return problem(CalendarImportProblem.NO_CALENDAR)
        val liveJobs = jobs.observeJobs().first()
        val defaultJob = liveJobs.firstOrNull { it.id == settings.defaultJobId } ?: return problem(CalendarImportProblem.NO_JOB)

        val zone = zone()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val window = today.minusDays(DAYS_BACK)..today.plusDays(DAYS_AHEAD)
        val occurrences = source.occurrences(
            calendar.id,
            window.start.atStartOfDay(zone).toInstant().toEpochMilli(),
            window.endInclusive.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
        )
        val (instances, waiting) = CalendarKeys.instances(calendar, occurrences)
        val calendarKey = CalendarKeys.calendarKey(calendar, prefs.installId())

        // Read, plan and write in one transaction: an edit made meanwhile can't be overwritten.
        val plan = db.withTransaction {
            val stored = db.shiftDao().calendarImportCandidates(window.start.toEpochDay(), window.endInclusive.toEpochDay())
                .map { StoredShift(it.shift.toDomain(), it.shift.syncId, deleted = it.shift.deleted || it.jobDeleted) }
            val planned = CalendarImportPlanner.plan(
                calendarKey, instances, stored, liveJobs, defaultJob, settings.aliases, window, zone, removeGone = waiting == 0,
            )
            apply(planned, clock.nowMillis())
            planned
        }
        if (!plan.isEmpty) {
            Log.i(
                TAG,
                "Calendar import: ${plan.added.size} added, ${plan.changed.size + plan.linked.size} updated, ${plan.removed.size} removed, " +
                    "${plan.kept.size} kept as changed by hand",
            )
        }
        // What the user sees change; a shift kept as the user made it only got its new event's key.
        val updated = plan.changed.size + plan.linked.size
        val change = if (plan.added.isEmpty() && updated == 0 && plan.removed.isEmpty()) {
            null
        } else {
            CalendarImportChange(now, plan.added.size, updated, plan.removed.size)
        }
        return CalendarImportRun(CalendarImportStatus(now, skipped = plan.skipped, waiting = waiting), change)
    }

    /**
     * Each change stamped like any local write (newer `updated_at`, waiting to sync), so the other phones and the web
     * get it. Removals keep their link.
     */
    private suspend fun apply(plan: CalendarImportPlan, now: Long) {
        if (plan.isEmpty) return
        val dao = db.shiftDao()
        for (shift in plan.added + plan.changed + plan.linked) {
            val existing = if (shift.id != 0L) dao.getAny(shift.id) else CalendarLink.syncIdOf(shift.externalUid)?.let { dao.getBySyncId(it) }
            val syncId = existing?.syncId ?: CalendarLink.syncIdOf(shift.externalUid) ?: continue
            dao.upsert(shift.toEntity().copy(id = existing?.id ?: 0, syncId = syncId).stamped(existing, now))
        }
        // Kept as the user made it, under the new calendar's event: only the link changes, a tombstone stays deleted.
        for (shift in plan.kept) {
            val existing = dao.getAny(shift.id) ?: continue
            dao.upsert(existing.copy(externalUid = shift.externalUid).stamped(existing, now).copy(deleted = existing.deleted))
        }
        for (id in plan.removed) dao.markDeleted(id, now)
        ParentChildRule.enforce(db.jobDao())
    }

    companion object {
        const val TAG = "CalendarImport"

        /** The events imported: from this many days back ... */
        const val DAYS_BACK = 30L

        /** ... to this many days ahead. */
        const val DAYS_AHEAD = 60L

        const val FOREGROUND_MIN_INTERVAL_MS = 60_000L
    }
}
