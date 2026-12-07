package org.bolusai.next.report

import org.bolusai.basal.BasalLogRead
import org.bolusai.dexcomg7.AmbulatoryGlucoseProfile
import org.bolusai.dexcomg7.ComputeAmbulatoryGlucoseProfile
import org.bolusai.dexcomg7.ComputeGlucoseStatistics
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.GlucoseManagementIndicator
import org.bolusai.dexcomg7.GlucoseStatistics
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealLogRead
import org.bolusai.next.stats.StatsRangeRead
import org.bolusai.next.ui.GlucoseStatsText
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The period the user chooses for the clinic report (ADR 0099). */
internal sealed interface ReportPeriodChoice {
    /** The [days] whole calendar days that end yesterday: today, still in progress, is left out. */
    data class LastDays(val days: Int) : ReportPeriodChoice

    /** From [from] to [to], both included; [to] may be today, which then counts up to the instant of generation. */
    data class Dates(val from: LocalDate, val to: LocalDate) : ReportPeriodChoice
}

/**
 * The choices of the period (ADR 0099). The lengths are technical options of a query, not clinical parameters.
 *
 * **Decisión pendiente D1** (ADR 0099): which period, if any, the report starts with, and its definitive content.
 * Until the owner decides, [PRESELECTED] is null and nothing is chosen: the user picks a period before any file is
 * made. Fixing it is a change of this one line, with its test (`ClinicReportTest.nothingIsPreselected…`).
 */
internal object ClinicReportPeriods {
    val LAST_DAYS: List<Int> = listOf(7, 14, 30, 90)

    /** Decisión pendiente D1: null, no preselected period. */
    val PRESELECTED: ReportPeriodChoice? = null

    /** Technical bound of a period chosen by dates, so a report is read and drawn in bounded time; not clinical. */
    const val MAX_DAYS: Long = 366

    const val DATES_REVERSED = "report.period.dates_reversed"
    const val FUTURE_DAY = "report.period.future_day"
    const val TOO_LONG = "report.period.too_long"
    const val NOT_A_LENGTH = "report.period.not_an_offered_length"
}

/** A resolved period: calendar [days] in [zone], read from [fromEpochMs] (included) to [toEpochMs] (excluded). */
internal data class ReportPeriod(
    val choice: ReportPeriodChoice,
    val from: LocalDate,
    val to: LocalDate,
    val zone: ZoneId,
    val fromEpochMs: Long,
    val toEpochMs: Long,
) {
    val days: List<LocalDate> get() = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.toList()

    companion object {
        sealed interface Resolution {
            data class Resolved(val period: ReportPeriod) : Resolution
            data class Rejected(val code: String) : Resolution
        }

        fun start(date: LocalDate, zone: ZoneId): Long = date.atStartOfDay(zone).toInstant().toEpochMilli()

        /** The period of [choice] at [nowEpochMs] in [zone], or why it cannot be a report. */
        fun resolve(choice: ReportPeriodChoice, nowEpochMs: Long, zone: ZoneId): Resolution {
            val today = Instant.ofEpochMilli(nowEpochMs).atZone(zone).toLocalDate()
            val (from, to) = when (choice) {
                is ReportPeriodChoice.LastDays -> {
                    if (choice.days !in ClinicReportPeriods.LAST_DAYS) {
                        return Resolution.Rejected(ClinicReportPeriods.NOT_A_LENGTH)
                    }
                    today.minusDays(choice.days.toLong()) to today.minusDays(1)
                }
                is ReportPeriodChoice.Dates -> choice.from to choice.to
            }
            return when {
                from.isAfter(to) -> Resolution.Rejected(ClinicReportPeriods.DATES_REVERSED)
                to.isAfter(today) -> Resolution.Rejected(ClinicReportPeriods.FUTURE_DAY)
                java.time.temporal.ChronoUnit.DAYS.between(from, to) + 1 > ClinicReportPeriods.MAX_DAYS ->
                    Resolution.Rejected(ClinicReportPeriods.TOO_LONG)
                else -> Resolution.Resolved(ReportPeriod(choice, from, to, zone, start(from, zone),
                    minOf(start(to.plusDays(1), zone), nowEpochMs)))
            }
        }
    }
}

/** How much of a calendar day a log that has a start covers. */
internal sealed interface DayCoverage {
    data object Complete : DayCoverage

    /** The log had not started by the end of the day: nothing is known of it, never «0». */
    data object NotTracked : DayCoverage

    /** Only part of the day is known: the log started at [startedAtEpochMs] that day, or the day was still in progress. */
    data class Partial(val startedAtEpochMs: Long?, val inProgress: Boolean) : DayCoverage

    companion object {
        fun of(date: LocalDate, since: Long, generatedAtEpochMs: Long, zone: ZoneId): DayCoverage {
            val start = ReportPeriod.start(date, zone)
            val end = ReportPeriod.start(date.plusDays(1), zone)
            if (since >= end || since > generatedAtEpochMs) return NotTracked
            val started = since.takeIf { it > start }
            val inProgress = generatedAtEpochMs < end
            return if (started == null && !inProgress) Complete else Partial(started, inProgress)
        }
    }
}

/** An exact sum and how many entries it adds. */
internal data class Amount(val total: BigDecimal, val entries: Int)

/** A mean of whole days and how many days it is over; null [mean] when no day qualifies. */
internal data class DailyMean(val mean: BigDecimal?, val days: Int) {
    companion object {
        /** One decimal, ties to even: a presentation rule of the report, not a dose. */
        fun of(values: List<BigDecimal>): DailyMean = if (values.isEmpty()) DailyMean(null, 0) else
            DailyMean(values.fold(BigDecimal.ZERO, BigDecimal::add).divide(BigDecimal(values.size), 1, RoundingMode.HALF_EVEN),
                values.size)
    }
}

internal data class InsulinDay(
    val date: LocalDate,
    /** Null when the rapid-acting record is not readable for the report; then [rapidCoverage] is null too. */
    val rapid: Amount?,
    val rapidCoverage: DayCoverage?,
    /** Basal doses noted for this day, or null when none is noted (never «0»; the basal log has no start mark). */
    val basal: Amount?,
) {
    /** Rapid plus basal, only for a day whose rapid record is complete and that has basal noted. */
    val total: BigDecimal?
        get() = if (rapidCoverage == DayCoverage.Complete && rapid != null && basal != null) rapid.total + basal.total else null
}

internal data class InsulinSection(
    /** Why the rapid-acting record cannot be used, or null. */
    val rapidProblem: String?,
    /** Why the basal log cannot be used, or null. */
    val basalProblem: String?,
    val days: List<InsulinDay>,
) {
    val rapidMean: DailyMean get() = DailyMean.of(days.filter { it.rapidCoverage == DayCoverage.Complete }.mapNotNull { it.rapid?.total })
    val basalMean: DailyMean get() = DailyMean.of(days.mapNotNull { it.basal?.total })
    val totalMean: DailyMean get() = DailyMean.of(days.mapNotNull { it.total })
}

/** [carbs] is null on a day the meal log did not cover at all. */
internal data class CarbDay(val date: LocalDate, val carbs: Amount?, val coverage: DayCoverage)

/** One meal of the list: as noted. A nutrient that was not stated stays null, never «0». */
internal data class ReportMeal(
    val takenAtEpochMs: Long,
    val name: String?,
    val carbs: BigDecimal,
    val fiber: BigDecimal?,
    val fat: BigDecimal?,
    val protein: BigDecimal?,
)

internal data class MealSection(val problem: String?, val days: List<CarbDay>, val meals: List<ReportMeal>) {
    val carbsMean: DailyMean get() = DailyMean.of(days.filter { it.coverage == DayCoverage.Complete }.mapNotNull { it.carbs?.total })
}

internal data class GlucoseSection(
    val stats: GlucoseStatistics,
    val gmi: GlucoseManagementIndicator.Gmi?,
    val profile: AmbulatoryGlucoseProfile,
    /** Calendar days of the period with at least one counted reading. */
    val daysWithReadings: Int,
    /** Why the declared limits of «Estadísticas» cannot be used, or null. */
    val rangeProblem: String?,
)

/** Everything the clinic report says. Built from local reads only; nothing is filled in, estimated or sent. */
internal data class ClinicReport(
    val period: ReportPeriod,
    val generatedAtEpochMs: Long,
    val glucose: GlucoseSection,
    val insulin: InsulinSection,
    val meals: MealSection,
)

/**
 * Pure assembly of the clinic report (ADR 0099). The glucose figures are the shared statistics of «Estadísticas» with
 * the limits the user declared there; the insulin and the meals are the local logs, summed exactly from the canonical
 * texts. An unread, unreadable or not started log, a day it did not cover and a nutrient that was not stated are
 * shown as such, never as «0».
 */
internal object BuildClinicReport {
    const val READ_PENDING = "report.log.read_pending"
    const val DOSES_NOT_STARTED = "report.doses.tracking_not_started"
    const val MEALS_NOT_STARTED = "report.meals.tracking_not_started"
    const val FUTURE_DOSE = "report.doses.future_dose"
    const val FUTURE_BASAL = "report.basal.future_dose"
    const val FUTURE_MEAL = "report.meals.future_meal"

    fun build(
        period: ReportPeriod,
        generatedAtEpochMs: Long,
        chart: GlucoseChartPresentation,
        range: StatsRangeRead?,
        doses: LedgerRead?,
        basal: BasalLogRead?,
        meals: MealLogRead?,
    ): ClinicReport = ClinicReport(period, generatedAtEpochMs, glucose(period, chart, range),
        insulin(period, generatedAtEpochMs, doses, basal), meals(period, generatedAtEpochMs, meals))

    private fun date(epochMs: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()

    private fun sum(texts: List<String>): Amount = Amount(texts.fold(BigDecimal.ZERO) { s, t -> s + BigDecimal(t) }, texts.size)

    private fun glucose(period: ReportPeriod, chart: GlucoseChartPresentation, range: StatsRangeRead?): GlucoseSection {
        val (thresholds, problem) = GlucoseStatsText.thresholds(range)
        val stats = ComputeGlucoseStatistics.compute(chart, thresholds)
        val profile = ComputeAmbulatoryGlucoseProfile.compute(chart) {
            Instant.ofEpochMilli(it).atZone(period.zone).hour
        }
        val days = (chart as? GlucoseChartPresentation.Series)?.points?.map { date(it.measuredAtEpochMs, period.zone) }
            ?.distinct()?.size ?: 0
        return GlucoseSection(stats, (stats as? GlucoseStatistics.Computed)?.let(GlucoseManagementIndicator::of),
            profile, days, problem)
    }

    private fun insulin(period: ReportPeriod, now: Long, doses: LedgerRead?, basal: BasalLogRead?): InsulinSection {
        val ledger = when (doses) {
            null -> null to READ_PENDING
            is LedgerRead.Failed -> null to doses.code
            is LedgerRead.Available -> when {
                doses.state.trackingSinceEpochMs == null -> null to DOSES_NOT_STARTED
                // ADR 0082: a dose dated after now would count in a day that is not over; nothing is summed then.
                doses.state.doses.any { it.takenAtEpochMs > now } -> null to FUTURE_DOSE
                else -> doses.state to null
            }
        }
        val basalState = when (basal) {
            null -> null to READ_PENDING
            is BasalLogRead.Failed -> null to basal.code
            is BasalLogRead.Available -> if (basal.state.doses.any { it.takenAtEpochMs > now }) null to FUTURE_BASAL
            else basal.state to null
        }
        val rapidByDay = ledger.first?.doses?.groupBy { date(it.takenAtEpochMs, period.zone) }.orEmpty()
        // ADR 0082: the basal of a day is every dose in force noted for that day.
        val basalByDay = basalState.first?.doses?.groupBy { it.effectiveDate }.orEmpty()
        val days = period.days.map { day ->
            val state = ledger.first
            val coverage = state?.trackingSinceEpochMs?.let { DayCoverage.of(day, it, now, period.zone) }
            InsulinDay(day,
                rapid = if (state == null || coverage == DayCoverage.NotTracked) null
                else sum(rapidByDay[day].orEmpty().map { it.unitsText }),
                rapidCoverage = coverage,
                basal = basalByDay[day.toString()]?.let { list -> sum(list.map { it.unitsText }) })
        }
        return InsulinSection(ledger.second, basalState.second, days)
    }

    private fun meals(period: ReportPeriod, now: Long, read: MealLogRead?): MealSection {
        val state = when (read) {
            null -> return MealSection(READ_PENDING, emptyList(), emptyList())
            is MealLogRead.Failed -> return MealSection(read.code, emptyList(), emptyList())
            is MealLogRead.Available -> read.state
        }
        val since = state.trackingSinceEpochMs ?: return MealSection(MEALS_NOT_STARTED, emptyList(), emptyList())
        if (state.meals.any { it.takenAtEpochMs > now }) return MealSection(FUTURE_MEAL, emptyList(), emptyList())
        val inPeriod = state.meals.filter { it.takenAtEpochMs >= period.fromEpochMs && it.takenAtEpochMs < period.toEpochMs }
            .sortedBy { it.takenAtEpochMs }
        val byDay = inPeriod.groupBy { date(it.takenAtEpochMs, period.zone) }
        val days = period.days.map { day ->
            val coverage = DayCoverage.of(day, since, now, period.zone)
            CarbDay(day, if (coverage == DayCoverage.NotTracked) null else sum(byDay[day].orEmpty().map { it.carbsText }), coverage)
        }
        return MealSection(null, days, inPeriod.map { meal ->
            ReportMeal(meal.takenAtEpochMs, meal.name, BigDecimal(meal.carbsText), meal.fiberText?.let(::BigDecimal),
                meal.fatText?.let(::BigDecimal), meal.proteinText?.let(::BigDecimal))
        })
    }
}
