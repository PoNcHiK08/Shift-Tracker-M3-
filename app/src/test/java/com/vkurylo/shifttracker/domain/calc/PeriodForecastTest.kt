package com.vkurylo.shifttracker.domain.calc

import com.vkurylo.shifttracker.domain.model.Bonus
import com.vkurylo.shifttracker.domain.model.BonusWithJob
import com.vkurylo.shifttracker.domain.model.EarningsMode
import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.domain.model.PaySettings
import com.vkurylo.shifttracker.domain.model.PayType
import com.vkurylo.shifttracker.domain.model.Payout
import com.vkurylo.shifttracker.domain.model.PayoutWithJob
import com.vkurylo.shifttracker.domain.model.ReceivedPart
import com.vkurylo.shifttracker.domain.model.Shift
import com.vkurylo.shifttracker.domain.model.ShiftWithJob
import com.vkurylo.shifttracker.domain.model.TimedRate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.util.TimeZone

/**
 * The month's money split by time: earned (over), planned (still to come) and the forecast (both). Only what is in the
 * app counts, worked out by the same rules as the month totals; time moves money from planned to earned and never
 * changes the forecast. Warsaw time: clocks go back on 25 October 2026 (03:00 → 02:00).
 */
class PeriodForecastTest {
    private val warsaw = ZoneId.of("Europe/Warsaw")
    private lateinit var previousZone: TimeZone

    @Before
    fun pinZone() {
        previousZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(warsaw)) // Shift.pay counts real time in the phone's zone
    }

    @After
    fun restoreZone() = TimeZone.setDefault(previousZone)

    private val november = YearMonth.of(2026, 11)

    // 30 zł/h, with a 40 zł/h night window 22:00–06:00 and 10 % deductions.
    private val cafe = Job(
        id = 1, name = "Cafe", hourlyRateGrosze = 3_000, color = 0,
        secondRate = TimedRate(4_000, LocalTime.of(22, 0), LocalTime.of(6, 0)),
        payHistory = listOf(PaySettings(deductionBp = 1_000)),
        firstEntry = LocalDate.of(2026, 1, 1), lastEntry = LocalDate.of(2026, 12, 31),
    )

    // 20 €/h, no deductions.
    private val bar = Job(id = 2, name = "Bar", hourlyRateGrosze = 2_000, color = 0, currency = "EUR")

    // A fixed 5 000 zł salary with 20 % deductions, from January to December.
    private val office = Job(
        id = 3, name = "Office", hourlyRateGrosze = 0, color = 0,
        payHistory = listOf(PaySettings(null, PayType.FIXED_MONTHLY, 500_000, deductionBp = 2_000)),
        firstEntry = LocalDate.of(2026, 1, 5), lastEntry = LocalDate.of(2026, 12, 20),
    )

    /** Hourly jobs only; the salaried office is added where a test is about a salary. */
    private val hourly = listOf(cafe, bar)

    private fun at(date: LocalDate, h: Int, m: Int = 0): Instant = LocalDateTime.of(date, LocalTime.of(h, m)).atZone(warsaw).toInstant()

    private fun shift(id: Long, job: Job, date: LocalDate, from: Int, to: Int, rate: Long = job.hourlyRateGrosze, breakMinutes: Int = 0) =
        ShiftWithJob(
            Shift(
                id = id, jobId = job.id, date = date, start = LocalTime.of(from, 0), end = LocalTime.of(to, 0),
                unpaidBreakMinutes = breakMinutes, hourlyRateGrosze = rate, secondRate = job.secondRate,
            ),
            job,
        )

    private fun bonus(id: Long, job: Job, date: LocalDate, amount: Long, wholeMonth: Boolean = false) =
        BonusWithJob(Bonus(id = id, jobId = job.id, date = date, amountGrosze = amount, wholeMonth = wholeMonth), job)

    private fun forecast(
        now: Instant,
        shifts: List<ShiftWithJob>,
        bonuses: List<BonusWithJob> = emptyList(),
        payouts: List<PayoutWithJob> = emptyList(),
        mode: EarningsMode = EarningsMode.GROSS,
        month: YearMonth = november,
        jobs: List<Job> = hourly,
    ) = PeriodForecast.of(month, shifts, bonuses, jobs, mode, payouts, now, warsaw)

    @Test
    fun `a shift is earned once it has ended, one going on now is planned, and the forecast never moves`() {
        // 10, 12 and 20 November, 08–16 at 30 zł/h: 240 zł each.
        val shifts = listOf(
            shift(1, cafe, november.atDay(10), 8, 16),
            shift(2, cafe, november.atDay(12), 8, 16),
            shift(3, cafe, november.atDay(20), 8, 16),
        )
        val before = forecast(at(november.atDay(12), 7), shifts)
        assertEquals(24_000L, before.earned["PLN"])
        assertEquals(48_000L, before.planned["PLN"])
        assertEquals(2, before.plannedShiftCount)

        // 12 November at noon: the shift is going on, so it is still planned.
        val during = forecast(at(november.atDay(12), 12), shifts)
        assertEquals(24_000L, during.earned["PLN"])
        assertEquals(48_000L, during.planned["PLN"])
        assertEquals("it changes when that shift ends", at(november.atDay(12), 16), during.nextChangeAt)

        val after = forecast(at(november.atDay(12), 16, 1), shifts)
        assertEquals(48_000L, after.earned["PLN"])
        assertEquals(24_000L, after.planned["PLN"])

        // The forecast is the month's total as everywhere else, at every moment.
        val total = PayReconciler.actualSummary(shifts, emptyList(), hourly, listOf(november), EarningsMode.GROSS, emptyList()).totalEarnings
        for (f in listOf(before, during, after)) {
            assertEquals(72_000L, f.forecast["PLN"])
            assertEquals(total, f.forecast)
        }
    }

    @Test
    fun `money in different currencies is never added together`() {
        val shifts = listOf(
            shift(1, cafe, november.atDay(3), 8, 16), // 240 zł, earned
            shift(2, bar, november.atDay(4), 18, 22), // 80 €, earned
            shift(3, bar, november.atDay(25), 18, 23), // 100 €, planned
        )
        val f = forecast(at(november.atDay(15), 12), shifts)
        assertEquals(setOf("PLN", "EUR"), f.forecast.currencies)
        assertEquals(24_000L, f.earned["PLN"])
        assertEquals(8_000L, f.earned["EUR"])
        assertEquals(setOf("EUR"), f.planned.currencies)
        assertEquals(10_000L, f.planned["EUR"])
        assertEquals(18_000L, f.forecast["EUR"])
        assertEquals(24_000L, f.forecast["PLN"])
        val bar = f.perJob.single { it.job.id == 2L }
        assertEquals(8_000L, bar.earnedMinor)
        assertEquals(10_000L, bar.plannedMinor)
        assertEquals(1, bar.plannedShiftCount)
    }

    @Test
    fun `with nothing earned yet the currencies keep the forecast's order`() {
        val shifts = listOf(
            shift(1, bar, november.atDay(20), 18, 22), // 80 €
            shift(2, cafe, november.atDay(21), 8, 16), // 240 zł
        )
        val f = forecast(at(november.atDay(1), 0), shifts)
        assertEquals(listOf("PLN", "EUR"), f.forecast.sortedByValue().map { it.first })
        assertEquals(listOf("PLN", "EUR"), f.earned.sortedByValue().map { it.first })
        assertEquals(listOf(0L, 0L), f.earned.sortedByValue().map { it.second })
    }

    @Test
    fun `a job-month with received pay counts what arrived, all of it earned, with the marker`() {
        val shifts = listOf(
            shift(1, cafe, november.atDay(3), 8, 16), // 240 zł
            shift(2, cafe, november.atDay(25), 8, 16), // 240 zł, still to come
            shift(3, bar, november.atDay(26), 18, 22), // 80 €, still to come, no payouts
        )
        val payouts = listOf(
            PayoutWithJob(Payout(id = 1, jobId = 1, month = november, amountMinor = 30_000), cafe),
            PayoutWithJob(Payout(id = 2, jobId = 1, month = november, amountMinor = 15_000), cafe),
        )
        val f = forecast(at(november.atDay(15), 12), shifts, payouts = payouts)
        val cafe = f.perJob.single { it.job.id == 1L }
        assertEquals("the sum of the payouts replaces the calculated 480 zł", 45_000L, cafe.forecastMinor)
        assertEquals(45_000L, cafe.earnedMinor)
        assertEquals(0L, cafe.plannedMinor)
        assertEquals(ReceivedPart.ALL, cafe.receivedPart)
        assertEquals(45_000L, f.earned["PLN"])
        assertTrue("nothing of that job is planned", "PLN" !in f.planned.currencies)
        assertEquals("other jobs stay calculated", 8_000L, f.planned["EUR"])
        assertEquals(1, f.plannedShiftCount)
    }

    @Test
    fun `net takes each job's deductions off earned and planned alike`() {
        val shifts = listOf(
            shift(1, cafe, november.atDay(3), 8, 16), // 240 zł gross → 216 zł net
            shift(2, cafe, november.atDay(25), 8, 18), // 300 zł gross → 270 zł net
        )
        val f = forecast(at(november.atDay(15), 12), shifts, mode = EarningsMode.NET)
        assertEquals(21_600L, f.earned["PLN"])
        assertEquals(27_000L, f.planned["PLN"])
        assertEquals(48_600L, f.forecast["PLN"])
        val gross = forecast(at(november.atDay(15), 12), shifts)
        assertEquals(54_000L, gross.forecast["PLN"])
    }

    @Test
    fun `a night shift across the end of the month belongs to the month it starts in, earned once it ends`() {
        // 30 November 22:00 – 1 December 06:00: 8 h, all in the 40 zł/h night window = 320 zł, in November.
        val night = shift(1, cafe, november.atEndOfMonth(), 22, 6)
        val december = november.plusMonths(1)

        val running = forecast(at(december.atDay(1), 3), listOf(night))
        assertEquals(32_000L, running.forecast["PLN"])
        assertEquals("still going on at 03:00", 32_000L, running.planned["PLN"])
        assertEquals(0L, running.earned["PLN"])
        assertEquals(at(december.atDay(1), 6), running.nextChangeAt)

        val done = forecast(at(december.atDay(1), 6, 1), listOf(night))
        assertEquals(32_000L, done.earned["PLN"])
        assertFalse(done.hasPlanned)
        assertNull(done.nextChangeAt)

        val inDecember = forecast(at(december.atDay(1), 3), listOf(night), month = december)
        assertTrue("December has nothing of it", inDecember.forecast.isEmpty)
    }

    @Test
    fun `a fixed salary is planned until the month is over and counts with its deductions`() {
        val shifts = listOf(shift(1, office, november.atDay(3), 9, 17)) // hours only
        val jobs = hourly + office
        val during = forecast(at(november.atDay(30), 20), shifts, jobs = jobs)
        assertEquals(500_000L, during.forecast["PLN"])
        assertEquals(500_000L, during.planned["PLN"])
        assertEquals(0L, during.earned["PLN"])

        val over = forecast(at(november.plusMonths(1).atDay(1), 0, 1), shifts, jobs = jobs)
        assertEquals(500_000L, over.earned["PLN"])
        assertFalse(over.hasPlanned)

        val net = forecast(at(november.atDay(30), 20), shifts, mode = EarningsMode.NET, jobs = jobs)
        assertEquals(400_000L, net.planned["PLN"])

        // A month still to come: planned (the job's entries run to December).
        val ahead = forecast(at(november.atDay(10), 12), emptyList(), month = november.plusMonths(1), jobs = jobs)
        assertEquals(500_000L, ahead.planned["PLN"])
        assertEquals(0L, ahead.earned["PLN"])
    }

    @Test
    fun `a bonus for a day is earned on its day, one for the whole month when the month is over`() {
        val bonuses = listOf(
            bonus(1, cafe, november.atDay(15), 5_000), // today
            bonus(2, cafe, november.atDay(16), 7_000), // tomorrow
            bonus(3, cafe, november.atDay(1), 50_000, wholeMonth = true),
        )
        val f = forecast(at(november.atDay(15), 9), emptyList(), bonuses)
        assertEquals(5_000L, f.earned["PLN"])
        assertEquals(57_000L, f.planned["PLN"])
        assertEquals(62_000L, f.forecast["PLN"])
        assertEquals(5_000L, f.earnedBonuses["PLN"])
        assertEquals("the next day starts", at(november.atDay(16), 0), f.nextChangeAt)

        val over = forecast(at(november.plusMonths(1).atDay(2), 9), emptyList(), bonuses)
        assertEquals(62_000L, over.earned["PLN"])
        assertFalse(over.hasPlanned)
    }

    @Test
    fun `the night the clocks go back a planned 22-06 shift is 9 real hours and ends at 06 local time`() {
        val october = YearMonth.of(2026, 10)
        // 24 October 22:00 – 25 October 06:00 at 30 zł/h, 40 zł/h in 22–06: 9 real hours × 40 zł = 360 zł.
        val night = shift(1, cafe, october.atDay(24), 22, 6)
        val before = forecast(at(october.atDay(25), 5, 59), listOf(night), month = october)
        assertEquals(36_000L, before.planned["PLN"])
        assertEquals(36_000L, before.forecast["PLN"])
        assertEquals(LocalDateTime.of(2026, 10, 25, 6, 0).atZone(warsaw).toInstant(), before.nextChangeAt)
        assertEquals("05:00 UTC", Instant.parse("2026-10-25T05:00:00Z"), before.nextChangeAt)

        val after = forecast(Instant.parse("2026-10-25T05:00:01Z"), listOf(night), month = october)
        assertEquals(36_000L, after.earned["PLN"])
        assertFalse(after.hasPlanned)
    }

    @Test
    fun `a planned shift keeps its own saved rate, second-rate window and break`() {
        // Saved at 25 zł/h (the job now pays 30): 18:00–24:00 with 1 h break; 2 h of the 6 in the night window.
        val planned = shift(1, cafe, november.atDay(25), 18, 0, rate = 2_500, breakMinutes = 60)
        val f = forecast(at(november.atDay(15), 12), listOf(planned))
        val expected = ShiftCalculator.pay(november.atDay(25), LocalTime.of(18, 0), LocalTime.MIDNIGHT, 60, 2_500, cafe.secondRate, warsaw)
        // (4 h × 25 + 2 h × 40) × 5/6 = 150 zł.
        assertEquals(15_000L, expected.earningsGrosze)
        assertEquals(expected.earningsGrosze, f.planned["PLN"])
    }

    @Test
    fun `earned only grows through the month while the forecast stays the same`() {
        val shifts = (1..30 step 3).mapIndexed { i, day -> shift(i + 1L, cafe, november.atDay(day), 14, 22) }
        val bonuses = listOf(bonus(1, cafe, november.atDay(10), 10_000), bonus(2, office, november.atDay(1), 20_000, wholeMonth = true))
        var lastEarned = -1L
        val forecasts = (0..31 * 24 step 5).map { hours ->
            forecast(at(november.atDay(1), 0).plusSeconds(hours * 3_600L), shifts, bonuses, jobs = hourly + office)
        }
        forecasts.forEach { f ->
            assertEquals(forecasts.first().forecast, f.forecast)
            assertTrue(f.earned["PLN"] >= lastEarned)
            lastEarned = f.earned["PLN"]
            assertEquals(f.forecast["PLN"], f.earned["PLN"] + f.planned["PLN"])
        }
        assertEquals("all earned once the month is over", forecasts.last().forecast, forecasts.last().earned)
    }

    @Test
    fun `a year counts the salaries of the months over as earned and settles only the months with received pay`() {
        val year = 2026
        val shifts = listOf(
            shift(1, bar, LocalDate.of(year, 10, 5), 8, 16), // 160 €, over
            shift(2, bar, LocalDate.of(year, 11, 20), 8, 16), // 160 €, ahead, in a month with received pay
            shift(3, bar, LocalDate.of(year, 12, 5), 8, 16), // 160 €, ahead
            shift(4, bar, LocalDate.of(year + 1, 1, 5), 8, 16), // next year
        )
        val received = listOf(PayoutWithJob(Payout(id = 1, jobId = 2, month = november, amountMinor = 5_000), bar))
        val f = PeriodForecast.of(
            LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31), shifts, emptyList(), hourly + office,
            EarningsMode.GROSS, received, at(november.atDay(15), 12), warsaw,
        )
        assertEquals("ten salaries", 5_000_000L, f.earned["PLN"])
        assertEquals("November's and December's", 1_000_000L, f.planned["PLN"])
        assertEquals("October's shift and what arrived for November", 21_000L, f.earned["EUR"])
        assertEquals("only December's shift", 16_000L, f.planned["EUR"])
        assertEquals(1, f.plannedShiftCount)
        // Hours are worked or not whatever was paid: November's shift is still ahead.
        assertEquals(8 * 60L, f.workedMinutes)
        assertEquals(1, f.workedShiftCount)
        assertEquals(3, f.total.shiftCount)
    }

    @Test
    fun `a week has shifts and bonuses for its days but no salary`() {
        val monday = LocalDate.of(2026, 11, 9)
        val shifts = listOf(
            shift(1, cafe, monday, 8, 16), shift(2, cafe, monday.plusDays(4), 8, 16), shift(3, cafe, monday.plusDays(7), 8, 16),
        )
        val bonuses = listOf(bonus(1, cafe, monday, 1_000), bonus(2, cafe, november.atDay(9), 70_000, wholeMonth = true))
        val f = PeriodForecast.of(monday, monday.plusDays(6), shifts, bonuses, hourly + office, EarningsMode.GROSS, emptyList(), at(monday.plusDays(1), 12), warsaw)
        assertEquals(25_000L, f.earned["PLN"])
        assertEquals(24_000L, f.planned["PLN"])
        assertEquals(49_000L, f.forecast["PLN"])
    }

    @Test
    fun `earned, planned and the forecast list the currencies in one order`() {
        // Forecast: 300 zł and 160 €. Planned: 60 zł and 160 €.
        val shifts = listOf(
            shift(1, cafe, november.atDay(2), 8, 16), shift(2, cafe, november.atDay(20), 8, 10),
            shift(3, bar, november.atDay(21), 8, 16),
        )
        val f = forecast(at(november.atDay(10), 12), shifts)
        assertEquals(listOf("PLN", "EUR"), f.currencyOrder)
        assertTrue("planned alone would lead with euros", f.planned["EUR"] > f.planned["PLN"])
        listOf(f.earned, f.planned).forEach { assertEquals(listOf("PLN", "EUR"), it.byCurrency.keys.toList()) }
    }
}
