package com.vkurylo.shifttracker.ui.jobs

import android.app.Application
import android.os.Looper
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vkurylo.shifttracker.R
import com.vkurylo.shifttracker.data.local.ShiftDatabase
import com.vkurylo.shifttracker.data.local.WallClock
import com.vkurylo.shifttracker.data.repository.JobDetailsSource
import com.vkurylo.shifttracker.data.repository.RoomBonusRepository
import com.vkurylo.shifttracker.data.repository.RoomJobRepository
import com.vkurylo.shifttracker.data.repository.RoomPayoutRepository
import com.vkurylo.shifttracker.data.repository.RoomShiftRepository
import com.vkurylo.shifttracker.domain.model.Bonus
import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.domain.model.Payout
import com.vkurylo.shifttracker.domain.model.Shift
import com.vkurylo.shifttracker.ui.components.LocalSnackbarController
import com.vkurylo.shifttracker.ui.components.SnackbarController
import com.vkurylo.shifttracker.ui.theme.ShiftTrackerTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth

/** Deleting a job says everything that goes with it, and Undo brings back the job with exactly that. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-rUS-w411dp-h891dp")
class JobDeleteTest {
    @get:Rule val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val db = Room.inMemoryDatabaseBuilder(context, ShiftDatabase::class.java).allowMainThreadQueries().build()
    private var now = 1_000L
    private val clock = WallClock { now }
    private val details = JobDetailsSource(db.paySettingsDao())
    private val jobs = RoomJobRepository(db, db.jobDao(), db.paySettingsDao(), details, clock)
    private val shifts = RoomShiftRepository(db, db.shiftDao(), details, clock)
    private val bonuses = RoomBonusRepository(db, db.bonusDao(), details, clock)
    private val payouts = RoomPayoutRepository(db, db.payoutDao(), details, clock)
    private val day = LocalDate.of(2026, 12, 10)

    @After
    fun tearDown() = db.close()

    /** Room answers from its own threads: the main looper has to run in between. */
    private fun settle(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
            Thread.sleep(5)
        }
        assertTrue("timed out", condition())
        composeRule.waitForIdle()
    }

    private suspend fun shift(jobId: Long, offset: Long = 0) = shifts.upsert(
        Shift(jobId = jobId, date = day.plusDays(offset), start = LocalTime.of(8, 0), end = LocalTime.of(16, 0), hourlyRateGrosze = 3_000, externalUid = "gcal:a:$offset"),
    )

    @Test
    fun aJobWithOnlyABonusSaysSoAndUndoBringsBothBack() {
        val job = runBlocking { jobs.upsert(Job(name = "Cafe", hourlyRateGrosze = 3_000, color = 1)) }
        val bonus = runBlocking { bonuses.upsert(Bonus(jobId = job, date = day, amountGrosze = 5_000)) }
        val vm = JobsViewModel(jobs, CoroutineScope(Dispatchers.Unconfined))
        composeRule.setContent {
            val scope = rememberCoroutineScope()
            val host = remember { SnackbarHostState() }
            CompositionLocalProvider(LocalSnackbarController provides SnackbarController(host, scope)) {
                ShiftTrackerTheme(darkTheme = false, dynamicColor = false) {
                    JobsScreen(onBack = {}, viewModel = vm)
                    SnackbarHost(host)
                }
            }
        }
        val deleteCafe = context.getString(R.string.delete_job_named, "Cafe")
        settle { composeRule.onAllNodes(hasText("Cafe")).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithContentDescription(deleteCafe).performClick()
        settle { vm.uiState.value.pendingDelete != null }
        composeRule.onNodeWithText("Deleted with it: 1 bonus.").assertIsDisplayed()

        composeRule.onNodeWithText(context.getString(R.string.delete)).performClick()
        settle { composeRule.onAllNodes(hasText(context.getString(R.string.undo))).fetchSemanticsNodes().isNotEmpty() }
        assertNull(runBlocking { jobs.getJob(job) })
        assertNull(runBlocking { bonuses.getBonus(bonus) })

        composeRule.onNodeWithText(context.getString(R.string.undo)).performClick()
        settle { runBlocking { bonuses.getBonus(bonus) } != null }
        assertEquals("Cafe", runBlocking { jobs.getJob(job) }!!.name)
    }

    @Test
    fun undoBringsBackWhatWentWithTheJobAndNothingDeletedBefore() = runBlocking {
        val job = jobs.upsert(Job(name = "Cafe", hourlyRateGrosze = 3_000, color = 1))
        val kept = shift(job)
        val goneBefore = shift(job, 1)
        val payout = payouts.upsert(Payout(jobId = job, month = YearMonth.from(day), amountMinor = 100_000))
        shifts.delete(shifts.getShift(goneBefore)!!)
        val before = shifts.getShift(kept)
        assertEquals(2, jobs.entries(job).total)

        now += 100
        val deleted = jobs.delete(jobs.getJob(job)!!)!!
        val tombstone = db.shiftDao().getAny(kept)!!
        assertTrue(tombstone.deleted)
        jobs.restore(deleted)

        assertEquals("as it was, still linked to its event", before, shifts.getShift(kept))
        assertNull(shifts.getShift(goneBefore))
        assertEquals(100_000L, payouts.getPayout(payout)!!.amountMinor)
        // A change of its own: newer than the deletion, waiting to sync, so it wins on the other phones too.
        val restored = db.shiftDao().getAny(kept)!!
        assertTrue(restored.dirty && restored.updatedAt > tombstone.updatedAt)
        assertTrue(db.jobDao().getAny(job)!!.let { !it.deleted && it.dirty })
        assertNull("a job already deleted has nothing to undo", jobs.delete(Job(id = 99, name = "x", hourlyRateGrosze = 0, color = 0)))
    }
}
