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

/** One job's part of a [PeriodForecast], in minor units of its currency. */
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
 * A period's money split by time: earned so far, still planned, and the forecast (the two together). The period is a
 * month, a week or a year. Only what is in the app counts: shifts entered or imported, bonuses, fixed salaries and
 * received pay. Nothing is extrapolated.
 *
 * The forecast is the period's total exactly as the rest of the app counts it ([PayReconciler.actualSummary]: the
 * day of an overnight shift is the day it starts, Gross or Net per the setting, a job-month with received pay
 * counts what arrived). Time never changes it; it only moves money from planned to earned. Planned is the calculated
 * pay ([ShiftCalculator.summarize], so the rates saved in each shift, the second rate's window, the unpaid break and
 * the real time on the nights the clocks change) of what isn't over at the moment the forecast is made:
 *  - a shift until it ends (a shift going on now is planned);
 *  - a bonus for a day after today;
 *  - a bonus for a whole month and a fixed monthly salary until that month is over.
 * A job-month with received pay has nothing planned: its pay is what arrived, earned (with the Received tag).
 * Currencies are kept apart throughout ([Amounts]).
 */
data class PeriodForecast(
    /** First day of the period. */
    val from: LocalDate,
    /** Last day of the period. */
    val to: LocalDate,
    /** The period's totals as everywhere else (hours, shifts, received pay); its money is [forecast]. */
    val total: MonthSummary,
    /** The calculated money, hours and shifts of what isn't over yet (no job-month with received pay is in it). */
    val plannedPart: MonthSummary,
    /** Every shift that isn't over yet, also those of job-months with received pay: their hours are still to come. */
    val upcoming: List<ShiftWithJob>,
    /** When the split changes next by itself (a planned shift ends or a new day starts); null when nothing is planned. */
    val nextChangeAt: Instant?,
    /** The day it was at the moment the forecast was made. */
    val today: LocalDate,
) {
    /** Earned + planned: the period's total. */
    val forecast: Amounts get() = total.totalEarnings

    /**
     * The order currencies are shown in for every figure of the period (the largest forecast first), so the same line
     * is the same currency in earned, planned and the forecast.
     */
    val currencyOrder: List<String> get() = forecast.sortedByValue().map { it.first }

    /** What is still to come, per currency (only currencies with something planned), in [currencyOrder]. */
    val planned: Amounts get() = Amounts(plannedPart.calculatedEarnings.byCurrency.filterValues { it != 0L }).inOrder(currencyOrder)

    /**
     * What is over already, in every currency of [forecast] (also those with nothing earned yet), in [currencyOrder].
     */
    val earned: Amounts
        get() = Amounts(currencyOrder.associateWithTo(LinkedHashMap()) { forecast[it] - plannedPart.calculatedEarnings[it] })

    /** The bonuses inside [earned] (those of job-months with received pay are inside what arrived). */
    val earnedBonuses: Amounts get() = total.countedBonuses - plannedPart.bonuses

    /** Whether any money of the period is still to come. */
    val hasPlanned: Boolean get() = !plannedPart.isEmpty

    val plannedShiftCount: Int get() = plannedPart.shiftCount

    /** Paid minutes of the shifts that are over. */
    val workedMinutes: Long get() = total.totalPaidMinutes - upcoming.sumOf { it.shift.paidMinutes }

    /** Shifts that are over. */
    val workedShiftCount: Int get() = total.shiftCount - upcoming.size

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
        /** The forecast for a whole [month] at [now]. */
        fun of(
            month: YearMonth,
            shifts: List<ShiftWithJob>,
            bonuses: List<BonusWithJob>,
            jobs: List<Job>,
            mode: EarningsMode,
            payouts: List<PayoutWithJob>,
            now: Instant,
            zone: ZoneId = ZoneId.systemDefault(),
        ): PeriodForecast = of(month.atDay(1), month.atEndOfMonth(), shifts, bonuses, jobs, mode, payouts, now, zone)

        /**
         * The forecast for the days [from]..[to] at [now]. [shifts], [bonuses] and [payouts] may hold other days too
         * (only the period's count); [jobs] are all jobs (for their salaries and pay settings). Salaries, bonuses for a
         * whole month and received pay belong to months, so they count for the whole months of the period: a week has none.
         */
        fun of(
            from: LocalDate,
            to: LocalDate,
            shifts: List<ShiftWithJob>,
            bonuses: List<BonusWithJob>,
            jobs: List<Job>,
            mode: EarningsMode,
            payouts: List<PayoutWithJob>,
            now: Instant,
            zone: ZoneId = ZoneId.systemDefault(),
        ): PeriodForecast {
            val months = ShiftCalculator.wholeMonths(from, to)
            val days = from..to
            val periodShifts = shifts.filter { it.shift.date in days }
            val periodBonuses = bonuses.filter { if (it.bonus.wholeMonth) it.bonus.month in months else it.bonus.date in days }
            val total = PayReconciler.actualSummary(periodShifts, periodBonuses, jobs, months, mode, payouts)

            // A job-month with received pay is settled: nothing of it is planned.
            val settled = payouts.filter { it.payout.month in months }.map { it.job.id to it.payout.month }.toSet()
            val today = now.atZone(zone).toLocalDate()
            val isOver = { month: YearMonth -> YearMonth.from(today).isAfter(month) }
            val endOf = { item: ShiftWithJob -> ShiftCalculator.endsAt(item.shift.date, item.shift.start, item.shift.end, zone) }
            val upcoming = periodShifts.filter { endOf(it).isAfter(now) }
            val plannedBonuses = periodBonuses.filter {
                (it.job.id to it.bonus.month) !in settled && if (it.bonus.wholeMonth) !isOver(it.bonus.month) else it.bonus.date.isAfter(today)
            }
            val plannedPart = ShiftCalculator.summarize(
                shifts = upcoming.filter { (it.job.id to YearMonth.from(it.shift.date)) !in settled },
                bonuses = plannedBonuses,
                jobs = jobs,
                salaryMonths = months.filterNot(isOver),
                mode = mode,
                salaryCounts = { job, month -> (job.id to month) !in settled },
            )
            // Shifts move to earned when they end; bonuses and salaries when a day (or the month) is over.
            val nextChangeAt = if (plannedPart.isEmpty && upcoming.isEmpty()) null else {
                val nextDay = today.plusDays(1).atStartOfDay(zone).toInstant()
                (upcoming.map(endOf) + nextDay).min()
            }
            return PeriodForecast(from, to, total, plannedPart, upcoming, nextChangeAt, today)
        }
    }
}
