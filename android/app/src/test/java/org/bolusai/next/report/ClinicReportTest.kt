package org.bolusai.next.report

import org.bolusai.dexcomg7.AmbulatoryGlucoseProfile
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.GlucoseStatistics
import org.bolusai.dexcomg7.HourProfile
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealLogRead
import org.bolusai.next.report.ClinicReportFixtures.at
import org.bolusai.next.report.ClinicReportFixtures.basal
import org.bolusai.next.report.ClinicReportFixtures.basalLog
import org.bolusai.next.report.ClinicReportFixtures.chart
import org.bolusai.next.report.ClinicReportFixtures.declared
import org.bolusai.next.report.ClinicReportFixtures.dose
import org.bolusai.next.report.ClinicReportFixtures.firstWeek
import org.bolusai.next.report.ClinicReportFixtures.ledger
import org.bolusai.next.report.ClinicReportFixtures.meal
import org.bolusai.next.report.ClinicReportFixtures.meals
import org.bolusai.next.report.ClinicReportFixtures.now
import org.bolusai.next.report.ClinicReportFixtures.zone
import org.bolusai.next.stats.StatsRangeRead
import org.bolusai.next.stats.StatsRangeValues
import org.bolusai.next.ui.ClinicReportCardText
import org.bolusai.next.ui.ClinicReportModel
import org.bolusai.next.ui.ClinicReportOutcome
import org.bolusai.next.ui.HistoryEditing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId

/** ADR 0085: the period, the content and the card of the clinic report. Synthetic data only. */
class ClinicReportTest {
    private fun d(day: Int) = LocalDate.of(2026, 12, day)
    private fun resolve(choice: ReportPeriodChoice, zone: ZoneId = ClinicReportFixtures.zone, at: Long = now) =
        ReportPeriod.resolve(choice, at, zone)

    @Test fun nothingIsPreselectedUntilTheOwnerDecidesPendingDecision10() {
        // Decisión pendiente 10: fixing a default period changes PRESELECTED and this assertion, nothing else.
        assertNull(ClinicReportPeriods.PRESELECTED)
        assertNull(ClinicReportModel().choice)
        val model = ClinicReportModel().apply { choice = ReportPeriodChoice.LastDays(14); reset() }
        assertNull(model.choice)
        assertEquals(listOf(7, 14, 30, 90), ClinicReportPeriods.LAST_DAYS)
    }

    @Test fun lastDaysAreWholeDaysEndingYesterday() {
        val week = (resolve(ReportPeriodChoice.LastDays(7)) as ReportPeriod.Companion.Resolution.Resolved).period
        assertEquals(LocalDate.of(2026, 11, 29), week.from)
        assertEquals(d(5), week.to)
        assertEquals(7, week.days.size)
        assertEquals(at(2026, 11, 29, 0, 0), week.fromEpochMs)
        assertEquals(at(2026, 12, 6, 0, 0), week.toEpochMs)
        val quarter = (resolve(ReportPeriodChoice.LastDays(90)) as ReportPeriod.Companion.Resolution.Resolved).period
        assertEquals(90, quarter.days.size)
        assertEquals(ReportPeriod.Companion.Resolution.Rejected(ClinicReportPeriods.NOT_A_LENGTH),
            resolve(ReportPeriodChoice.LastDays(5)))
    }

    @Test fun datesIncludeBothEndsAndTodayCountsUpToNow() {
        val period = firstWeek
        assertEquals(6, period.days.size)
        assertEquals(at(2026, 12, 1, 0, 0), period.fromEpochMs)
        assertEquals(now, period.toEpochMs)
        assertEquals(ReportPeriod.Companion.Resolution.Rejected(ClinicReportPeriods.DATES_REVERSED),
            resolve(ReportPeriodChoice.Dates(d(5), d(4))))
        assertEquals(ReportPeriod.Companion.Resolution.Rejected(ClinicReportPeriods.FUTURE_DAY),
            resolve(ReportPeriodChoice.Dates(d(5), d(7))))
        assertEquals(ReportPeriod.Companion.Resolution.Rejected(ClinicReportPeriods.TOO_LONG),
            resolve(ReportPeriodChoice.Dates(d(5).minusDays(366), d(5))))
        assertTrue(resolve(ReportPeriodChoice.Dates(d(5).minusDays(365), d(5))) is ReportPeriod.Companion.Resolution.Resolved)
    }

    @Test fun aDayOfTheClockChangeKeepsItsTwentyFiveHours() {
        val period = (resolve(ReportPeriodChoice.Dates(LocalDate.of(2026, 10, 25), LocalDate.of(2026, 10, 25)))
            as ReportPeriod.Companion.Resolution.Resolved).period
        assertEquals(25 * 3_600_000L, period.toEpochMs - period.fromEpochMs)
    }

    @Test fun insulinByDaySaysWhatTheLogsCoverAndNeverFillsAZero() {
        val voided = dose("30", at(2026, 12, 3, 13, 0))
        val report = BuildClinicReport.build(firstWeek, now, chart(firstWeek) { 120 }, declared,
            ledger(at(2026, 12, 2, 12, 0), listOf(
                dose("2", at(2026, 12, 2, 14, 0)),
                dose("4.5", at(2026, 12, 3, 8, 0)), dose("6", at(2026, 12, 3, 21, 0))), voided = listOf(voided)),
            basalLog(listOf(basal("20", d(3)), basal("10", d(4), 8), basal("8", d(4), 22))), null)
        val days = report.insulin.days.associateBy { it.date }
        assertEquals(DayCoverage.NotTracked, days.getValue(d(1)).rapidCoverage)
        assertNull(days.getValue(d(1)).rapid)
        assertEquals(DayCoverage.Partial(at(2026, 12, 2, 12, 0), false), days.getValue(d(2)).rapidCoverage)
        assertEquals(Amount(BigDecimal("2"), 1), days.getValue(d(2)).rapid)
        assertNull(days.getValue(d(2)).total)
        assertEquals(DayCoverage.Complete, days.getValue(d(3)).rapidCoverage)
        assertEquals(Amount(BigDecimal("10.5"), 2), days.getValue(d(3)).rapid)
        assertEquals(BigDecimal("30.5"), days.getValue(d(3)).total)
        // A complete day without doses is a fact of the log: 0 U in 0 doses.
        assertEquals(Amount(BigDecimal.ZERO, 0), days.getValue(d(4)).rapid)
        assertEquals(Amount(BigDecimal("18"), 2), days.getValue(d(4)).basal)
        assertEquals(BigDecimal("18"), days.getValue(d(4)).total)
        // No basal noted is unknown, never 0: no total.
        assertNull(days.getValue(d(5)).basal)
        assertNull(days.getValue(d(5)).total)
        assertEquals(DayCoverage.Partial(null, true), days.getValue(d(6)).rapidCoverage)
        assertEquals(DailyMean(BigDecimal("3.5"), 3), report.insulin.rapidMean)
        assertEquals(DailyMean(BigDecimal("19.0"), 2), report.insulin.basalMean)
        assertEquals(DailyMean(BigDecimal("24.2"), 2), report.insulin.totalMean) // 24.25, ties to even
        assertNull(report.insulin.rapidProblem)
        assertNull(report.insulin.basalProblem)
    }

    @Test fun aLogThatCannotBeUsedSaysWhyAndHasNoFigure() {
        fun insulin(doses: LedgerRead?) =
            BuildClinicReport.build(firstWeek, now, chart(firstWeek) { 120 }, declared, doses, null, null).insulin
        assertEquals(BuildClinicReport.READ_PENDING, insulin(null).rapidProblem)
        assertEquals("dose_ledger.corrupt_row", insulin(LedgerRead.Failed("dose_ledger.corrupt_row")).rapidProblem)
        assertEquals(BuildClinicReport.DOSES_NOT_STARTED, insulin(ledger(null, emptyList())).rapidProblem)
        // ADR 0082: a dose dated after now leaves the daily doses without a sum.
        val future = insulin(ledger(at(2026, 11, 1, 0, 0), listOf(dose("1", now + 60_000L))))
        assertEquals(BuildClinicReport.FUTURE_DOSE, future.rapidProblem)
        assertTrue(future.days.all { it.rapid == null && it.total == null })
        assertEquals(DailyMean(null, 0), future.rapidMean)
        assertEquals(BuildClinicReport.READ_PENDING, insulin(null).basalProblem)
        val means = ClinicReportText.means(BuildClinicReport.build(firstWeek, now, chart(firstWeek) { 120 }, declared,
            null, null, MealLogRead.Failed("meal_log.read_failed")))
        assertTrue(means.all { it.value == null && it.cause!!.startsWith(ClinicReportText.NO_DATA) })
        assertEquals("sin datos suficientes: el registro no se puede leer (meal_log.read_failed)",
            means.single { it.key == "carbs_mean" }.cause)
    }

    @Test fun mealsKeepUnstatedNutrientsUnknownAndCountOnlyWhatTheLogCovers() {
        val voided = meal("80", at(2026, 12, 3, 14, 0), "anulada")
        val report = BuildClinicReport.build(firstWeek, now, chart(firstWeek) { 120 }, declared, null, null,
            meals(at(2026, 12, 2, 9, 0), listOf(
                meal("40", at(2026, 12, 3, 14, 0), "Lentejas", fiber = "8"),
                meal("25.5", at(2026, 12, 3, 9, 0), null, fiber = "2", fat = "3", protein = "4"),
                meal("0", at(2026, 12, 4, 20, 0), "Café"),
                meal("50", at(2026, 11, 30, 14, 0), "fuera del periodo")), voided = listOf(voided)))
        val meals = report.meals
        assertNull(meals.problem)
        assertEquals(listOf(at(2026, 12, 3, 9, 0), at(2026, 12, 3, 14, 0), at(2026, 12, 4, 20, 0)),
            meals.meals.map { it.takenAtEpochMs })
        val lentils = meals.meals[1]
        assertEquals(BigDecimal("8"), lentils.fiber)
        assertNull(lentils.fat)
        assertNull(lentils.protein)
        val days = meals.days.associateBy { it.date }
        assertNull(days.getValue(d(1)).carbs)
        assertEquals(DayCoverage.NotTracked, days.getValue(d(1)).coverage)
        assertEquals(DayCoverage.Partial(at(2026, 12, 2, 9, 0), false), days.getValue(d(2)).coverage)
        assertEquals(Amount(BigDecimal("65.5"), 2), days.getValue(d(3)).carbs)
        assertEquals(Amount(BigDecimal.ZERO, 1), days.getValue(d(4)).carbs)
        // Complete days: the 3rd, 4th and 5th: (65.5 + 0 + 0) / 3 = 21.83 → 21.8.
        assertEquals(DailyMean(BigDecimal("21.8"), 3), meals.carbsMean)
        assertEquals(BuildClinicReport.MEALS_NOT_STARTED, BuildClinicReport.build(firstWeek, now, chart(firstWeek) { 1 },
            declared, null, null, meals(null, emptyList())).meals.problem)
    }

    @Test fun glucoseReusesTheStatisticsWithTheDeclaredRangeAndAddsGmiAndTheHourlyProfile() {
        // 100 mg/dL from midnight to noon, 200 from noon, local time.
        val report = BuildClinicReport.build(firstWeek, now, chart(firstWeek) {
            if (java.time.Instant.ofEpochMilli(it).atZone(zone).hour < 12) 100 else 200
        }, declared, null, null, null)
        val stats = report.glucose.stats as GlucoseStatistics.Computed
        assertEquals(6, report.glucose.daysWithReadings)
        assertEquals(stats.readings, (report.glucose.profile as AmbulatoryGlucoseProfile.Computed).readings)
        val hours = (report.glucose.profile as AmbulatoryGlucoseProfile.Computed).hours
        assertEquals(10_000L, (hours[8] as HourProfile.Computed).median.hundredthsMgDl)
        assertEquals(20_000L, (hours[13] as HourProfile.Computed).median.hundredthsMgDl)
        val figures = ClinicReportText.glucose(report).associateBy { it.key }
        assertEquals("Tiempo en rango (70–180 mg/dL)", figures.getValue("in_range").label)
        assertEquals("Por encima del rango (> 180 mg/dL)", figures.getValue("above").label)
        assertEquals("Por debajo del rango (< 70 mg/dL)", figures.getValue("below").label)
        assertEquals("0,0", figures.getValue("below").value)
        assertEquals("%", figures.getValue("gmi").unit)
        assertTrue(figures.getValue("mean").base.endsWith("lecturas en 6 de 6 días"))
        assertTrue(figures.values.all { it.cause == null })
        val percents = listOf("in_range", "above").map { BigDecimal(figures.getValue(it).value!!.replace(',', '.')) }
        assertTrue(percents.fold(BigDecimal.ZERO, BigDecimal::add) in BigDecimal("99.9")..BigDecimal("100.1"))
    }

    @Test fun withoutTheRangeOrWithoutReadingsTheFigureSaysWhy() {
        val undeclared = ClinicReportText.glucose(BuildClinicReport.build(firstWeek, now, chart(firstWeek) { 120 },
            StatsRangeRead.Read(StatsRangeValues.NONE), null, null, null)).associateBy { it.key }
        assertNull(undeclared.getValue("in_range").value)
        assertEquals("sin datos suficientes: sin rango declarado en Estadísticas", undeclared.getValue("in_range").cause)
        assertEquals("sin datos suficientes: sin rango declarado en Estadísticas", undeclared.getValue("above").cause)
        assertEquals("120", undeclared.getValue("mean").value)
        val unusable = ClinicReportText.glucose(BuildClinicReport.build(firstWeek, now, chart(firstWeek) { 120 },
            StatsRangeRead.Unreadable("stats.range.unreadable"), null, null, null)).associateBy { it.key }
        assertEquals("sin datos suficientes: los límites guardados en Estadísticas no se pueden usar " +
            "(stats.range.unreadable)", unusable.getValue("in_range").cause)
        val unavailable = BuildClinicReport.build(firstWeek, now,
            GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "x"), declared, null, null, null)
        assertTrue(ClinicReportText.glucose(unavailable).all { it.value == null && it.cause!!.startsWith("sin datos suficientes") })
        assertNull(unavailable.glucose.gmi)
        val empty = BuildClinicReport.build(firstWeek, now, GlucoseChartPresentation.Series(firstWeek.fromEpochMs,
            firstWeek.toEpochMs, emptyList(), emptyList(), 0), declared, null, null, null)
        assertTrue(ClinicReportText.glucose(empty).all {
            it.value == null && it.cause == "sin datos suficientes: sin lecturas del sensor en el periodo"
        })
        assertTrue(empty.glucose.profile is AmbulatoryGlucoseProfile.NoReadings)
    }

    @Test fun theCardStartsUnchosenAndNamesThePeriod() {
        val (text, usable) = ClinicReportCardText.period(ReportPeriodChoice.LastDays(7), now, zone)
        assertTrue(usable)
        assertEquals("Del 29/11/2026 al 05/12/2026 (7 días, hasta ayer)", text)
        val (future, ok) = ClinicReportCardText.period(ReportPeriodChoice.Dates(d(1), d(9)), now, zone)
        assertFalse(ok)
        assertEquals("El periodo no puede terminar después de hoy (report.period.future_day).", future)
        val model = ClinicReportModel()
        model.fromText = "01/12/2026"
        model.toText = "31/11/2026"
        assertFalse(model.chooseDates())
        assertEquals(ClinicReportOutcome.Rejected(HistoryEditing.DATES_INVALID), model.outcome)
        assertNull(model.choice)
        model.toText = "05/12/2026"
        assertTrue(model.chooseDates())
        assertEquals(ReportPeriodChoice.Dates(d(1), d(5)), model.choice)
        assertNull(model.outcome)
        assertEquals("informe-consulta-20261201-20261206.pdf", ClinicReportExport.fileName(firstWeek, ReportFormat.PDF))
        assertEquals("informe-consulta-20261201-20261206.csv", ClinicReportExport.fileName(firstWeek, ReportFormat.CSV))
    }
}
