package org.bolusai.next.report

import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalLogState
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealLogState
import org.bolusai.next.stats.StatsRangeRead
import org.bolusai.next.stats.StatsRangeValues
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Synthetic logs and readings for the clinic report tests (ADR 0099). No real data. */
internal object ClinicReportFixtures {
    val zone: ZoneId = ZoneId.of("Europe/Madrid")
    val now: Long = at(2026, 12, 6, 10, 0)
    val declared = StatsRangeRead.Read(StatsRangeValues(70, 180, 250))

    fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    fun period(choice: ReportPeriodChoice): ReportPeriod =
        (ReportPeriod.resolve(choice, now, zone) as ReportPeriod.Companion.Resolution.Resolved).period

    /** 1 to 6 December 2026, today (the 6th) up to now. */
    val firstWeek: ReportPeriod get() = period(ReportPeriodChoice.Dates(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 6)))

    private var ids = 0
    private fun id() = "e${ids++}"

    fun dose(units: String, takenAt: Long) =
        DoseEvent.Dose(id(), takenAt, "test", units, DoseOrigin.USER_NOTE, null)

    fun meal(carbs: String, takenAt: Long, name: String? = null, fiber: String? = null, fat: String? = null,
             protein: String? = null) = MealEvent.Meal(id(), takenAt, "test", carbs, fiber, fat, protein, name, null)

    fun basal(units: String, date: LocalDate, hour: Int = 22) = BasalEvent.Dose(id(),
        at(date.year, date.monthValue, date.dayOfMonth, hour, 0), "test", units,
        at(date.year, date.monthValue, date.dayOfMonth, hour, 0), date.toString())

    fun ledger(since: Long?, doses: List<DoseEvent.Dose>, voided: List<DoseEvent.Dose> = emptyList()) =
        LedgerRead.Available(LedgerState(since, doses, voided))

    fun meals(since: Long?, meals: List<MealEvent.Meal>, voided: List<MealEvent.Meal> = emptyList()) =
        MealLogRead.Available(MealLogState(since, meals, voided))

    fun basalLog(doses: List<BasalEvent.Dose>) = BasalLogRead.Available(BasalLogState(doses, emptyList(), emptyList()))

    /** One reading every five minutes over [period] with the value [value] gives for each instant. */
    fun chart(period: ReportPeriod, value: (Long) -> Int): GlucoseChartPresentation.Series =
        GlucoseChartPresentation.Series(period.fromEpochMs, period.toEpochMs,
            generateSequence(period.fromEpochMs) { it + 300_000L }.takeWhile { it <= period.toEpochMs }
                .map { GlucoseChartPoint(it, value(it)) }.toList(), emptyList(), 0)

    /** A small report with every section filled. */
    fun report(chartValue: (Long) -> Int = { 150 }, mealList: List<MealEvent.Meal> = emptyList()): ClinicReport {
        val period = firstWeek
        return BuildClinicReport.build(period, now, chart(period, chartValue), declared,
            ledger(at(2026, 11, 1, 0, 0), listOf(dose("4.5", at(2026, 12, 3, 8, 0)))),
            basalLog(listOf(basal("20", LocalDate.of(2026, 12, 3)))),
            meals(at(2026, 11, 1, 0, 0), mealList))
    }
}
