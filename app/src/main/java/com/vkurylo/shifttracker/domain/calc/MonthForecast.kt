package com.vkurylo.shifttracker.domain.calc

import com.vkurylo.shifttracker.domain.model.Amounts
import com.vkurylo.shifttracker.domain.model.BonusWithJob
import com.vkurylo.shifttracker.domain.model.EarningsMode
import com.vkurylo.shifttracker.domain.model.Job
import com.vkurylo.shifttracker.domain.model.MonthSummary
import com.vkurylo.shifttracker.domain.model.PayoutWithJob
import com.vkurylo.shifttracker.domain.model.ReceivedPart
import com.vkurylo.shifttracker.domain.model.ShiftWithJob
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** One job's part of a [MonthForecast], in minor units of its currency. */
data class JobForecast(
    val job: Job,
    /** What is over already; for a job-month with received pay, what arrived. */
    val earnedMinor: Long,
    /** The calculated pay of what is still to come. */
    val plannedMinor: Long,
    /** The job's shifts that haven't ended yet (one going on now included). */
    val plannedShiftCount: Int,
    /** Whether the job's month counts what arrived instead of its calculated pay. */
    val receivedPart: ReceivedPart,
) {
    val currency: String get() = job.currency
    val forecastMinor: Long get() = earnedMinor + plannedMinor
}

/**
 * A month's money split by time: earned so far, still planned, and the forecast (the two together). Only what is in
 * the app counts: shifts entered or imported, bonuses, fixed salaries and received pay. Nothing is extrapolated.
 *
 * The forecast is the month's total exactly as the rest of the app counts it ([PayReconciler.actualSummary]: the
 * month of an overnight shift is the month it starts in, Gross or Net per the setting, a job-month with received pay
 * counts what arrived). Time never changes it; it only moves money from planned to earned. Planned is the calculated
 * pay ([ShiftCalculator.summarize], so the rates saved in each shift, the second rate's window, the unpaid break and
 * the real time on the nights the clocks change) of what isn't over at the moment the forecast is made:
 *  - a shift until it ends (a shift going on now is planned);
 *  - a bonus for a day after today;
 *  - a bonus for the whole month and a fixed monthly salary until the month is over.
 * A job-month with received pay has nothing planned: its pay is what arrived, earned (with the Received tag).
 * Currencies are kept apart throughout ([Amounts]).
 */
data class MonthForecast(
    val month: YearMonth,
    /** The month's totals as everywhere else (hours, shifts, received pay); its money is [forecast]. */
    val total: MonthSummary,
    /** The calculated money, hours and shifts of what isn't over yet (no job-month with received pay is in it). */
    val plannedPart: MonthSummary,
    /** When the split changes next by itself (a planned shift ends or a new day starts); null when nothing is planned. */
    val nextChangeAt: Instant?,
    /** The day it was at the moment the forecast was made. */
    val today: LocalDate,
) {
    /** Earned + planned: the month's total. */
    val forecast: Amounts get() = total.totalEarnings

    /** What is still to come, per currency (only currencies with something planned). */
    val planned: Amounts get() = Amounts(plannedPart.calculatedEarnings.byCurrency.filterValues { it != 0L })

    /**
     * What is over already, in every currency of [forecast] (also those with nothing earned yet), in the forecast's
     * order (largest first), so currencies with equal amounts (e.g. nothing yet) keep that order on screen.
     */
    val earned: Amounts
        get() = Amounts(forecast.sortedByValue().associateTo(LinkedHashMap()) { (code, value) -> code to value - plannedPart.calculatedEarnings[code] })

    /** The bonuses inside [earned] (those of job-months with received pay are inside what arrived). */
    val earnedBonuses: Amounts get() = total.countedBonuses - plannedPart.bonuses

    /** Whether anything of the month is still to come. */
    val hasPlanned: Boolean get() = !plannedPart.isEmpty

    val plannedShiftCount: Int get() = plannedPart.shiftCount

    /** Per job, in the order of [MonthSummary.perJob] of [total]. */
    val perJob: List<JobForecast>
        get() {
            val plannedByJob = plannedPart.perJob.associateBy { it.job.id }
            return total.perJob.map { job ->
                val planned = plannedByJob[job.job.id]
                val plannedMinor = planned?.calculatedEarningsMinor ?: 0
                JobForecast(
                    job = job.job,
                    earnedMinor = job.earningsGrosze - plannedMinor,
                    plannedMinor = plannedMinor,
                    plannedShiftCount = planned?.shiftCount ?: 0,
                    receivedPart = job.receivedPart,
                )
            }
        }

    companion object {
        /**
         * The forecast for [month] at [now]. [shifts], [bonuses] and [payouts] may hold other months too (only
         * [month]'s count); [jobs] are all jobs (for their salaries and pay settings).
         */
        fun of(
            month: YearMonth,
            shifts: List<ShiftWithJob>,
            bonuses: List<BonusWithJob>,
            jobs: List<Job>,
            mode: EarningsMode,
            payouts: List<PayoutWithJob>,
            now: Instant,
            zone: ZoneId = ZoneId.systemDefault(),
        ): MonthForecast {
            val monthShifts = shifts.filter { YearMonth.from(it.shift.date) == month }
            val monthBonuses = bonuses.filter { it.bonus.month == month }
            val total = PayReconciler.actualSummary(monthShifts, monthBonuses, jobs, listOf(month), mode, payouts)

            // A job-month with received pay is settled: nothing of it is planned.
            val settled = payouts.filter { it.payout.month == month }.map { it.job.id }.toSet()
            val today = now.atZone(zone).toLocalDate()
            val monthOver = YearMonth.from(today).isAfter(month)
            val endOf = { item: ShiftWithJob -> ShiftCalculator.endsAt(item.shift.date, item.shift.start, item.shift.end, zone) }
            val plannedShifts = monthShifts.filter { it.job.id !in settled && endOf(it).isAfter(now) }
            val plannedBonuses = monthBonuses.filter {
                it.job.id !in settled && if (it.bonus.wholeMonth) !monthOver else it.bonus.date.isAfter(today)
            }
            val plannedPart = ShiftCalculator.summarize(
                shifts = plannedShifts,
                bonuses = plannedBonuses,
                jobs = jobs.filter { it.id !in settled },
                salaryMonths = if (monthOver) emptyList() else listOf(month),
                mode = mode,
            )
            // Shifts move to earned when they end; bonuses and salaries when a day (or the month) is over.
            val nextChangeAt = if (plannedPart.isEmpty) null else {
                val nextDay = today.plusDays(1).atStartOfDay(zone).toInstant()
                (plannedShifts.map(endOf) + nextDay).min()
            }
            return MonthForecast(month, total, plannedPart, nextChangeAt, today)
        }
    }
}
