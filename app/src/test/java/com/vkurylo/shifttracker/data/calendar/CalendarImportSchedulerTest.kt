package com.vkurylo.shifttracker.data.calendar

import android.content.Context
import android.provider.CalendarContract
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/** Calendar import's background jobs: what is queued, with which trigger, and that "off" leaves nothing behind. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class CalendarImportSchedulerTest {

    private lateinit var context: Context
    private lateinit var scheduler: CalendarImportScheduler
    private val workManager get() = WorkManager.getInstance(context)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        scheduler = CalendarImportScheduler(context)
    }

    private fun jobs(name: String) = workManager.getWorkInfosForUniqueWork(name).get()

    @Test
    fun onItWaitsForACalendarChangeAndRunsEvery15Minutes() {
        scheduler.start()

        val change = jobs(CalendarImportScheduler.CHANGE_WORK).single()
        assertEquals(WorkInfo.State.ENQUEUED, change.state)
        val trigger = change.constraints.contentUriTriggers.single()
        assertEquals(CalendarContract.Events.CONTENT_URI, trigger.uri)
        assertTrue("sub-URIs too (each event's own)", trigger.isTriggeredForDescendants)

        val periodic = jobs(CalendarImportScheduler.PERIODIC_WORK).single()
        assertEquals(WorkInfo.State.ENQUEUED, periodic.state)
        assertEquals(TimeUnit.MINUTES.toMillis(15), periodic.periodicityInfo!!.repeatIntervalMillis)
        // Turning import on imports at once; the fallback's first run is a period later.
        assertEquals(TimeUnit.MINUTES.toMillis(15), periodic.initialDelayMillis)
    }

    @Test
    fun startingAgainQueuesNothingTwice() {
        scheduler.start()
        scheduler.start()

        assertEquals(1, jobs(CalendarImportScheduler.CHANGE_WORK).size)
        assertEquals(1, jobs(CalendarImportScheduler.PERIODIC_WORK).size)
    }

    @Test
    fun afterARunTheNextChangeIsWaitedFor() {
        scheduler.start()
        val first = jobs(CalendarImportScheduler.CHANGE_WORK).single().id

        scheduler.waitForNextChange()

        // Queued behind the one that is (in the app: still) running, with the same trigger.
        val queued = jobs(CalendarImportScheduler.CHANGE_WORK)
        assertEquals(2, queued.size)
        val next = queued.single { it.id != first }
        assertEquals(CalendarContract.Events.CONTENT_URI, next.constraints.contentUriTriggers.single().uri)
    }

    @Test
    fun offCancelsBoth() {
        scheduler.start()

        scheduler.stop()

        assertTrue(jobs(CalendarImportScheduler.CHANGE_WORK).all { it.state == WorkInfo.State.CANCELLED })
        assertTrue(jobs(CalendarImportScheduler.PERIODIC_WORK).all { it.state == WorkInfo.State.CANCELLED })
    }
}
