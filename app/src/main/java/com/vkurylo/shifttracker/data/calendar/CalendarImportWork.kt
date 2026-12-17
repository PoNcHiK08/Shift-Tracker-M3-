package com.vkurylo.shifttracker.data.calendar

import android.content.Context
import android.provider.CalendarContract
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * When calendar import runs in the background, without a foreground service and without polling:
 *
 * - [CalendarChangeWorker]: a one-time job that waits for the phone's calendar to change (a content URI trigger on
 *   CalendarContract.Events, its sub-URIs included). After each run it waits again: the next one is queued behind it.
 * - [CalendarImportWorker]: every 15 minutes (WorkManager's shortest period), in case a change trigger was missed;
 *   it also puts the change trigger back if it is gone.
 *
 * Both only while import is on: turning it off cancels them. Imports that find nothing new write nothing.
 */
@Singleton
class CalendarImportScheduler @Inject constructor(@ApplicationContext private val context: Context) {

    private val workManager get() = WorkManager.getInstance(context)

    /** Import is on: both jobs, unless they are queued already. */
    fun start() {
        workManager.enqueueUniqueWork(CHANGE_WORK, ExistingWorkPolicy.KEEP, changeRequest())
        workManager.enqueueUniquePeriodicWork(
            PERIODIC_WORK,
            ExistingPeriodicWorkPolicy.KEEP,
            // Turning import on imports at once: the first fallback run is a period later.
            PeriodicWorkRequestBuilder<CalendarImportWorker>(PERIOD_MINUTES, TimeUnit.MINUTES)
                .setInitialDelay(PERIOD_MINUTES, TimeUnit.MINUTES)
                .build(),
        )
    }

    /** Waits for the next calendar change: queued behind the running change job, which can't be replaced by itself. */
    fun waitForNextChange() {
        workManager.enqueueUniqueWork(CHANGE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, changeRequest())
    }

    fun stop() {
        workManager.cancelUniqueWork(CHANGE_WORK)
        workManager.cancelUniqueWork(PERIODIC_WORK)
    }

    private fun changeRequest(): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<CalendarChangeWorker>()
            .setConstraints(
                Constraints.Builder()
                    .addContentUriTrigger(CalendarContract.Events.CONTENT_URI, true)
                    // A sync brings changes in bursts: wait until it has been quiet for a few seconds (at most a minute).
                    .setTriggerContentUpdateDelay(5, TimeUnit.SECONDS)
                    .setTriggerContentMaxDelay(1, TimeUnit.MINUTES)
                    .build(),
            )
            .build()

    companion object {
        const val CHANGE_WORK = "calendar-import-on-change"
        const val PERIODIC_WORK = "calendar-import-periodic"
        /** WorkManager's shortest period. */
        const val PERIOD_MINUTES = 15L
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface CalendarImportDependencies {
    fun calendarImporter(): CalendarImporter
    fun calendarImportPreferences(): CalendarImportPreferences
    fun calendarImportScheduler(): CalendarImportScheduler
}

private fun Context.calendarImportDependencies() =
    EntryPointAccessors.fromApplication(applicationContext, CalendarImportDependencies::class.java)

/** The phone's calendar changed: import, then wait for the next change (while import is on). */
class CalendarChangeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val dependencies = applicationContext.calendarImportDependencies()
        dependencies.calendarImporter().run()
        if (dependencies.calendarImportPreferences().current().enabled) dependencies.calendarImportScheduler().waitForNextChange()
        return Result.success()
    }
}

/** Every 15 minutes: import, and make sure the change trigger is waiting. */
class CalendarImportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val dependencies = applicationContext.calendarImportDependencies()
        dependencies.calendarImporter().run()
        if (dependencies.calendarImportPreferences().current().enabled) {
            dependencies.calendarImportScheduler().start()
        } else {
            dependencies.calendarImportScheduler().stop()
        }
        return Result.success()
    }
}
