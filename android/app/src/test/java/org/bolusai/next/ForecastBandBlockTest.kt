package org.bolusai.next

import org.bolusai.dexcomg7.ApprovedPermissionSet
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.forecast.BandOutcome
import org.bolusai.engine.forecast.BandPoint
import org.bolusai.engine.forecast.GlucoseOutcomes
import org.bolusai.engine.forecast.GlucoseSample
import org.bolusai.engine.forecast.GlucoseTrend
import org.bolusai.engine.forecast.GlucoseTrendRules
import org.bolusai.engine.forecast.OutcomeContext
import org.bolusai.engine.forecast.OutcomeSeed
import org.bolusai.engine.forecast.OutcomeStatistics
import org.bolusai.engine.forecast.SeedBucket
import org.bolusai.engine.forecast.TrendFit
import org.bolusai.engine.forecast.TrendOutcome
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealLogState
import org.bolusai.engine.forecast.MealPathCell
import org.bolusai.engine.forecast.MealPathRules
import org.bolusai.engine.forecast.MealPathSeed
import org.bolusai.engine.forecast.MealPathStatistics
import org.bolusai.engine.forecast.MealSlot
import org.bolusai.meallog.MealEvent
import org.bolusai.next.forecast.MealPathSeedCodes
import org.bolusai.next.forecast.MealPathSeedIntake
import org.bolusai.next.forecast.MealPathSeedRead
import org.bolusai.next.forecast.OutcomeSeedCodes
import org.bolusai.next.forecast.SeedIntake
import org.bolusai.next.forecast.SeedRead
import org.bolusai.next.ui.ChartDot
import org.bolusai.next.ui.ForecastBandBlock
import org.bolusai.next.ui.ForecastBandData
import org.bolusai.next.ui.ForecastBenchBlock
import org.bolusai.next.ui.GlucoseHeading
import org.bolusai.next.ui.OutcomeHistoryRead
import org.bolusai.next.ui.OutcomeInputs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** ADR 0057: text and geometry of the band and of the bench, with synthetic records only. */
class ForecastBandBlockTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val at = 1_791_799_200_000L // 2026-10-12 12:00 in Madrid
    private val minute = 60_000L
    private val hour = 60 * minute
    private val step = 5 * minute

    private fun ledger(since: Long = at - 30 * 24 * hour, vararg dosesAt: Long): LedgerRead = LedgerRead.Available(LedgerState(since,
        dosesAt.mapIndexed { i, t -> DoseEvent.Dose("d$i", t, "test", "2", DoseOrigin.USER_NOTE, null) }, emptyList()))

    private fun mealLog(since: Long = at - 30 * 24 * hour): MealLogRead = MealLogRead.Available(MealLogState(since, emptyList(), emptyList()))

    private fun reading(mgDl: Int, ageMinutes: Long = 2) = LatestReadingPresentation.Reading(mgDl, at - ageMinutes * minute,
        ageMinutes * minute, at - ageMinutes * minute, ApprovedPermissionSet("adr0023-i2b-2026-10-12", "c".repeat(64)), "abcdef01", "Flat")

    private fun seed(context: OutcomeContext, deltas: List<Int>, to: Long = at - 24 * hour) = OutcomeSeed("bolus_ai", "e48c4ab89675",
        at - 20 * 24 * hour, to, listOf(30, 60, 90, 120).flatMap { h ->
            deltas.groupingBy { it }.eachCount().map { (delta, n) -> SeedBucket(context, h, delta, n) }
        })

    /** What the band reads, with no seed of the meal path (ADR 0093) unless one is given. */
    private fun history(series: GlucoseChartPresentation, seed: SeedIntake,
                        mealSeed: MealPathSeedIntake = MealPathSeedIntake(MealPathSeedRead.None)) = OutcomeHistoryRead(series, seed, mealSeed)

    /** Readings every five minutes that end at [at], rising 1 mg/dL each. */
    private fun series(count: Int) = GlucoseChartPresentation.Series(0, at,
        List(count) { GlucoseChartPoint(at - (count - 1 - it) * step, 100 + it) }, emptyList(), 0)

    private fun view(series: GlucoseChartPresentation?, seed: SeedRead?, latest: LatestReadingPresentation?,
                     doses: LedgerRead? = ledger(), meals: MealLogRead? = mealLog(), glucoseCause: String? = null): ForecastBandData {
        val read = if (series == null || seed == null) null else history(series, SeedIntake(seed))
        val statistics = GlucoseOutcomes.collect(OutcomeInputs.records(read, at, doses, meals), OutcomeInputs.seed(read?.seed?.read))
        val band = GlucoseOutcomes.band(statistics, OutcomeInputs.bandRequest(latest, at, doses, meals))
        assertFalse(band.usableForTreatment)
        return ForecastBandBlock.view(band, glucoseCause, doses, meals, zone)
    }

    @Test fun theBandSaysItsMarginItsCasesAndWhereTheyComeFrom() {
        // Seeded changes 1..21 in a quiet stretch: percentiles 10, 50 and 90 are 3, 11 and 19.
        val data = view(series(1), SeedRead.Loaded(seed(OutcomeContext.QUIET, (1..21).toList()), at), reading(120))
        assertEquals(listOf(
            "Lo que suele pasar en un tramo tranquilo, sin dosis ni comidas en 3 h: a las 2 h, entre 123 y 139 mg/dL (mediana 131).",
            "Basado en 21 situaciones parecidas, todas de datos importados (22/09/2026–11/10/2026).",
            ForecastBandBlock.EXPLANATION), data.lines)
        val plot = requireNotNull(data.plot)
        // Scale 100..200: the band starts at the current glucose and opens to 123 and 139 at every horizon.
        assertEquals(listOf("100", "150", "200"), plot.valueTicks.map { it.label })
        assertEquals(ChartDot(0f, 0.2f), plot.start)
        assertEquals(listOf(0f, 0.25f, 0.5f, 0.75f, 1f), plot.area.take(5).map { it.x })
        assertEquals(listOf(0.2f, 0.39f, 0.39f, 0.39f, 0.39f), plot.area.take(5).map { it.y })
        assertEquals(listOf(0.23f, 0.23f, 0.23f, 0.23f, 0.2f), plot.area.drop(5).map { it.y })
        assertEquals(listOf(listOf(0.2f, 0.31f, 0.31f, 0.31f, 0.31f)), plot.median.map { piece -> piece.map { it.y } })
        assertEquals(listOf("Ahora", "", "13:00", "", "14:00"), plot.timeTicks.map { it.label })
        assertNull(plot.cutHigh)
        assertNull(plot.cutLow)
        assertTrue(data.lines.none { "confianza" in it.lowercase() || "predicción ia" in it.lowercase() })
    }

    @Test fun seededAndOwnCasesAreToldApart() {
        // The seed ends a day ago; the 44 readings of the last hours give 20 own cases at the 2 h horizon.
        val data = view(series(44), SeedRead.Loaded(seed(OutcomeContext.QUIET, List(30) { 0 }), at), reading(143))
        assertEquals("Basado en 50 situaciones parecidas: 30 de datos importados (22/09/2026–11/10/2026) y 20 de Next " +
            "(12/10/2026).", data.lines[1])
        val own = view(series(44), SeedRead.None, reading(143))
        assertEquals("Basado en 20 situaciones parecidas, todas de Next (12/10/2026).", own.lines[1])
        assertEquals("Lo que suele pasar en un tramo tranquilo, sin dosis ni comidas en 3 h: a las 2 h, entre 167 y 167 mg/dL " +
            "(mediana 167).", own.lines[0])
    }

    @Test fun withFewerThanTwentyCasesThereIsNoBandAndItSaysHowManyAreMissing() {
        val short = view(series(43), SeedRead.None, reading(142))
        assertNull(short.plot)
        assertEquals(listOf("Sin banda: faltan 1 situaciones parecidas en un tramo tranquilo, sin dosis ni comidas en 3 h.",
            "Hay 19 de 20, todas de Next."), short.lines)
        val mixed = view(series(43), SeedRead.Loaded(seed(OutcomeContext.JUST_AFTER_EVENT, List(12) { 5 }), at), reading(142),
            doses = ledger(dosesAt = longArrayOf(at - 5 * minute)))
        // Just after a dose: 12 seeded cases and the 2 anchors of the last ten minutes have no reading 2 h later.
        assertEquals(listOf("Sin banda: faltan 8 situaciones parecidas justo después de una dosis o una comida.",
            "Hay 12 de 20, todas de datos importados."), mixed.lines)
        val none = view(series(1), SeedRead.None, reading(142))
        assertEquals("Todavía no hay ninguna de las 20 necesarias.", none.lines[1])
        // A missing case is never drawn as a band of zero width.
        assertTrue(listOf(short, mixed, none).all { it.plot == null })
    }

    @Test fun aBandThatLeavesTheScaleIsCutThereAndMarked() {
        // Changes -60..+40 from 380 mg/dL: the top leaves 400 and is cut where it crosses, not flattened from the start.
        val data = view(series(1), SeedRead.Loaded(seed(OutcomeContext.QUIET, (1..21).map { it * 5 - 65 }), at), reading(380))
        val plot = requireNotNull(data.plot)
        assertEquals(ForecastBandBlock.CUT, data.lines.last())
        assertEquals("Lo que suele pasar en un tramo tranquilo, sin dosis ni comidas en 3 h: a las 2 h, entre 330 y más de 400 mg/dL " +
            "(mediana 370).", data.lines[0])
        assertEquals(listOf("300", "350", "400"), plot.valueTicks.map { it.label })
        assertEquals(1f, plot.cutHigh)
        assertNull(plot.cutLow)
        // Upper edge: 380 -> 410 over the first half hour crosses 400 at two thirds of it, then stays on the edge.
        val upper = plot.area.take(6)
        assertEquals(0.25f * 2 / 3, upper[1].x, 1e-6f)
        assertEquals(listOf(0.8f, 1f, 1f, 1f, 1f, 1f), upper.map { it.y })
        assertTrue(plot.area.all { it.y in 0f..1f })
        // Low side: from 45 mg/dL the bottom leaves 40 and the start stays drawn.
        val low = requireNotNull(view(series(1), SeedRead.Loaded(seed(OutcomeContext.QUIET, (1..21).map { it * 5 - 65 }), at),
            reading(45)).plot)
        assertNotNull(low.start)
        assertNotNull(low.cutLow)
        assertNull(low.cutHigh)
    }

    @Test fun theMedianIsNotDrawnOutsideTheScale() {
        // Every change is +30 from 390: low, median and high all leave the scale in the first half hour.
        val plot = requireNotNull(view(series(1), SeedRead.Loaded(seed(OutcomeContext.QUIET, List(20) { 30 }), at), reading(390)).plot)
        val piece = plot.median.single()
        assertEquals(2, piece.size)
        assertEquals(0.25f / 3, piece.last().x, 1e-6f)
        assertEquals(1f, piece.last().y)
    }

    @Test fun anExpiredReadingIsNotCurrentGlucoseAndTheCardSaysTheRealCause() {
        val loaded = SeedRead.Loaded(seed(OutcomeContext.QUIET, List(20) { 0 }), at)
        val expired = view(series(1), loaded, reading(120, ageMinutes = 11), glucoseCause = "Lectura caducada, hace 11 min")
        assertNull(expired.plot)
        assertEquals(listOf("Sin banda: no hay glucosa actual (Lectura caducada, hace 11 min)."), expired.lines)
        // Ten minutes is still current (owner decision of 2026-11-28).
        assertNotNull(view(series(1), loaded, reading(120, ageMinutes = 10)).plot)
        val none = view(series(1), loaded, LatestReadingPresentation.NoReading(NoReadingCause.NO_READING_RECORDED, null))
        assertEquals(listOf("Sin banda: no hay glucosa actual (glucose.no_reading)."), none.lines)
        assertEquals(listOf("Sin banda: leyendo los datos."), view(series(1), loaded, null).lines)
    }

    @Test fun anUnknownSourceBlocksWithItsOwnCauseAndNeverCountsAsEmpty() {
        val loaded = SeedRead.Loaded(seed(OutcomeContext.QUIET, List(20) { 0 }), at)
        assertEquals(listOf("Sin banda: leyendo los datos."), view(null, null, reading(120)).lines)
        assertEquals(listOf("Sin banda: no se pudieron leer las lecturas guardadas."),
            view(GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "x"), loaded, reading(120)).lines)
        assertEquals(listOf("Sin banda: no se pudo leer la siembra (forecast_seed.read_failed)."),
            view(series(1), SeedRead.Failed(OutcomeSeedCodes.READ_FAILED), reading(120)).lines)
        assertEquals(listOf("Sin banda: no se sabe si hay dosis recientes, registro de dosis no disponible (dose_ledger.read_failed)."),
            view(series(1), loaded, reading(120), doses = LedgerRead.Failed("dose_ledger.read_failed")).lines)
        assertEquals(listOf("Sin banda: no se sabe si hay comidas recientes, registro de comidas sin empezar; se empieza en Historial."),
            view(series(1), loaded, reading(120), meals = MealLogRead.Available(MealLogState(null, emptyList(), emptyList()))).lines)
        assertEquals(listOf("Sin banda: el registro de dosis o el de comidas lleva abierto menos de 3 h y aún no se sabe si es un " +
            "tramo tranquilo."), view(series(1), loaded, reading(120), doses = ledger(since = at - hour)).lines)
    }

    @Test fun theInputsTranslateWithoutInventingAnything() {
        assertEquals(Input.Unavailable(OutcomeInputs.READINGS_PENDING), OutcomeInputs.samples(null))
        assertEquals(Input.Provided(listOf(GlucoseSample(at, 100))), OutcomeInputs.samples(series(1)))
        assertEquals(Input.Unavailable("iob.history.tracking_not_started"),
            OutcomeInputs.doseEvents(LedgerRead.Available(LedgerState(null, emptyList(), emptyList()))))
        assertEquals(Input.Unavailable("cob.history.read_pending"), OutcomeInputs.mealEvents(null))
        assertEquals(Input.Provided(GlucoseSample(at - 2 * minute, 120)), OutcomeInputs.current(reading(120), at))
        assertEquals(Input.Unavailable(OutcomeInputs.CURRENT_EXPIRED), OutcomeInputs.current(reading(120), at + 9 * minute))
    }

    /** Half a wave of one hour; the other half mirrors it around 120 mg/dL, so the wave repeats every two hours. */
    private val half = intArrayOf(120, 131, 139, 150, 158, 149, 163, 160, 148, 141, 128, 123)
    private val ripple = intArrayOf(0, 3, -2, 1, -3, 2, -1)

    private fun wave(i: Int): Int = (i % 24).let { if (it < 12) half[it] else 240 - half[it - 12] }

    /** Synthetic readings every five minutes that end at [at]: the wave of the engine tests (ADR 0076), exact at every horizon. */
    private fun waves(count: Int, value: (Int) -> Int = ::wave) = GlucoseChartPresentation.Series(0, at,
        List(count) { GlucoseChartPoint(at - (count - 1 - it) * step, value(it)) }, emptyList(), 0)

    /** The card as Inicio and Predicción draw it: the trend line when there is one, the band and the cause otherwise. */
    private fun trendView(series: GlucoseChartPresentation, latest: LatestReadingPresentation?, doses: LedgerRead? = ledger(),
                          meals: MealLogRead? = mealLog(), glucoseCause: String? = null, fit: TrendFit? = null): ForecastBandData {
        val read = history(series, SeedIntake(SeedRead.None))
        val records = OutcomeInputs.records(read, at, doses, meals)
        val band = GlucoseOutcomes.band(GlucoseOutcomes.collect(records, OutcomeInputs.seed(read.seed.read)),
            OutcomeInputs.bandRequest(latest, at, doses, meals))
        val line = GlucoseTrend.line(fit ?: GlucoseTrend.fit(records), OutcomeInputs.trendRequest(latest, read, at, doses, meals))
        assertFalse(line.usableForTreatment)
        return ForecastBandBlock.view(line, band, glucoseCause, doses, meals, zone)
    }

    @Test fun theTrendLineIsDrawnFromTheReadingAndTheCardSaysOnlyTheEstimate() {
        // 2400 readings of the wave end at 117 mg/dL, 92 a quarter of an hour before and 91 half an hour before: the wave
        // goes on to 149, 123, 91 and 117, and the line fitted to it says exactly that.
        val data = trendView(waves(2400), reading(117, ageMinutes = 0))
        // Owner decision of 2026-12-05: under the plot, the estimate and nothing else.
        assertEquals(listOf("Hacia dónde va: a las 2 h, alrededor de 117 mg/dL."),
            data.lines)
        val plot = requireNotNull(data.plot)
        // Scale 50..150: the line starts at the reading, at its own time, and passes through 149, 123, 91 and 117.
        assertEquals(listOf("50", "100", "150"), plot.valueTicks.map { it.label })
        assertEquals(listOf("12:00", "", "13:00", "", "14:00"), plot.timeTicks.map { it.label })
        assertEquals(ChartDot(0f, 0.67f), plot.start)
        val median = plot.median.single()
        assertEquals(listOf(0f, 0.25f, 0.5f, 0.75f, 1f), median.map { it.x })
        listOf(0.67f, 0.99f, 0.73f, 0.41f, 0.67f).forEachIndexed { i, y -> assertEquals(y, median[i].y, 1e-4f) }
        assertTrue(data.lines.none { "confianza" in it.lowercase() || "predicción ia" in it.lowercase() })
    }

    @Test fun theMarginOfTheLineIsDrawnAndItsSourceIsNotTextOfTheCard() {
        val rough = waves(2400) { wave(it) + ripple[it % 7] }
        val current = reading(wave(2399) + ripple[2399 % 7], ageMinutes = 0)
        // A dose ten minutes ago: there are far fewer than twenty cases just after an event, so the margin is everybody's.
        // The card draws it and says the estimate; which margin it is belongs to Diagnóstico.
        val after = trendView(rough, current, doses = ledger(dosesAt = longArrayOf(at - 10 * minute)))
        assertEquals(1, after.lines.size)
        assertTrue(after.lines.single().startsWith("Hacia dónde va: a las 2 h, alrededor de "))
        // The margin is not zero any more and the stated glucose sits inside it.
        val drawn = GlucoseTrend.line(GlucoseTrend.fit(OutcomeInputs.records(history(rough, SeedIntake(SeedRead.None)), at,
            ledger(), mealLog())), OutcomeInputs.trendRequest(current, history(rough, SeedIntake(SeedRead.None)), at,
            ledger(), mealLog())).outcome as TrendOutcome.Drawn
        assertTrue(drawn.points.all { it.lowMgDl < it.medianMgDl && it.medianMgDl < it.highMgDl })
        assertEquals(OutcomeContext.QUIET, drawn.marginContext)
        // A log opened an hour ago cannot tell the situation: the line is still drawn, with the margin of every case.
        val unknown = trendView(rough, current, doses = ledger(since = at - hour))
        assertEquals(1, unknown.lines.size)
        val plot = requireNotNull(unknown.plot)
        assertTrue(plot.area.maxOf { it.y } > plot.area.minOf { it.y })
    }

    @Test fun withoutALineTheBandStaysAndTheCardSaysWhy() {
        // 44 readings: the band of 20 own cases is drawn as before and one line says what the trend still needs.
        val few = trendView(series(44), reading(143))
        assertEquals("Lo que suele pasar en un tramo tranquilo, sin dosis ni comidas en 3 h: a las 2 h, entre 167 y 167 mg/dL " +
            "(mediana 167).", few.lines[0])
        assertEquals("Sin línea de tendencia: se ajusta con 7 días de lecturas de este teléfono y hay 0,0.", few.lines.last())
        assertEquals(4, few.lines.size)
        assertNotNull(few.plot)
        assertEquals("Sin línea de tendencia: se ajusta con 7 días de lecturas de este teléfono y hay 6,9.",
            trendView(waves(2040), reading(wave(2039), ageMinutes = 0)).lines.last())
        // A reading without the one of half an hour before: a gap is never filled.
        val gap = waves(2400).let { it.copy(points = it.points.filterNot { p -> p.measuredAtEpochMs == at - 30 * minute }) }
        assertEquals("Sin línea de tendencia: falta la lectura de hace 15 o de hace 30 min.",
            trendView(gap, reading(117, ageMinutes = 0)).lines.last())
        // Readings that never change cannot be fitted.
        assertEquals("Sin línea de tendencia: las lecturas guardadas no varían lo bastante para ajustarla.",
            trendView(waves(2400) { 100 }, reading(100, ageMinutes = 0)).lines.last())
        // Without current glucose the band already says so: the cause is not repeated, and nothing is drawn.
        val expired = trendView(waves(2400), reading(117, ageMinutes = 11), glucoseCause = "Lectura caducada, hace 11 min")
        assertNull(expired.plot)
        assertEquals(listOf("Sin banda: no hay glucosa actual (Lectura caducada, hace 11 min)."), expired.lines)
        // While the first fit is computed the card is the band, with nothing added.
        val pending = trendView(series(44), reading(143), fit = TrendFit.Blocked(listOf(OutcomeInputs.TREND_PENDING)))
        assertEquals(3, pending.lines.size)
    }

    @Test fun diagnosticoListsTheFitOfTheLineAndItsMeasureOnReadingsItDidNotSee() {
        val doses = ledger()
        val meals = mealLog()
        val read = history(waves(3000), SeedIntake(SeedRead.None))
        val records = OutcomeInputs.records(read, at, doses, meals)
        val statistics = GlucoseOutcomes.collect(records, OutcomeInputs.seed(read.seed.read))
        val set = OutcomeInputs.benches(records, statistics, OutcomeInputs.formula(null, at, doses, meals))
        val lines = ForecastBenchBlock.lines(read, statistics, set.persistence, set.median, doses, meals, zone, set.formulas, set.trend)
        val first = lines.indexOfFirst { it.startsWith("Línea de tendencia") }
        assertEquals("Línea de tendencia: se ajusta con las lecturas de los últimos 90 días de este teléfono. No usa dosis, comidas " +
            "ni ajustes y no anuncia hipoglucemias.", lines[first])
        assertEquals("Tendencia · ajuste del 02/10/2026–12/10/2026. Cambio en mg/dL = constante + a × glucosa + b × cambio de 15 min " +
            "+ c × cambio de 30 min.", lines[first + 1])
        assertEquals("Tendencia · 30 min: 2988 casos · constante +240,0 · a −2,000 · b 0,000 · c +1,000 · margen 0,0…0,0", lines[first + 2])
        assertEquals("Tendencia · 120 min: 2970 casos · constante 0,0 · a 0,000 · b 0,000 · c 0,000 · margen 0,0…0,0", lines[first + 5])
        // Both logs are open and empty: every case is a quiet stretch, and the other two situations have none of their own.
        assertEquals("Tendencia · margen a 120 min por situación: tras dosis o comida pocos casos, se usa el de todas · con evento " +
            "en 3 h pocos casos, se usa el de todas · tranquilo 0,0…0,0 (2970 casos)", lines[first + 6])
        assertEquals("Tendencia medida en el último cuarto del periodo, que su ajuste no ve:", lines[first + 7])
        // The wave is exact: on the quarter it did not see the line misses by nothing where «stays as it is» misses.
        assertTrue(lines[first + 8].startsWith("Tendencia · 30 min: ") && "error 0,0 (" in lines[first + 8])
        assertTrue(lines[first + 10].startsWith("Tendencia · 120 min: ") && "error 0,0 (0,0)" in lines[first + 10])
        assertTrue(lines.last().startsWith("Reglas ${GlucoseTrendRules.ID} · huella "))
        assertEquals(first + 12, lines.size)
        assertFalse((set.trend.fit as TrendFit.Fitted).usableForTreatment)
        assertFalse(set.trend.holdout.usableForTreatment)
        // With few readings Diagnóstico says how many there are and measures nothing with the line.
        val short = history(series(44), SeedIntake(SeedRead.None))
        val shortRecords = OutcomeInputs.records(short, at, doses, meals)
        val shortStatistics = GlucoseOutcomes.collect(shortRecords, OutcomeInputs.seed(short.seed.read))
        val shortSet = OutcomeInputs.benches(shortRecords, shortStatistics, OutcomeInputs.formula(null, at, doses, meals))
        val shortLines = ForecastBenchBlock.lines(short, shortStatistics, shortSet.persistence, shortSet.median, doses, meals, zone,
            shortSet.formulas, shortSet.trend)
        assertEquals(listOf("Línea de tendencia: se ajusta con las lecturas de los últimos 90 días de este teléfono. No usa dosis, " +
            "comidas ni ajustes y no anuncia hipoglucemias.", "Tendencia: sin ajustar — hay 14 situaciones de 2016, faltan 2002.", "Reglas glucose-trend-v1"),
            shortLines.takeLast(3))
    }

    @Test fun theBenchOfDiagnosticoListsCasesErrorsAndTheSeed() {
        val doses = ledger()
        val meals = mealLog()
        val read = history(series(44), SeedIntake(SeedRead.Loaded(seed(OutcomeContext.QUIET, List(30) { 0 }), at), importedNow = true))
        val records = OutcomeInputs.records(read, at, doses, meals)
        val statistics = GlucoseOutcomes.collect(records, OutcomeInputs.seed(read.seed.read)) as OutcomeStatistics.Computed
        val lines = ForecastBenchBlock.lines(read, statistics, GlucoseOutcomes.bench(records, GlucoseOutcomes.PERSISTENCE),
            GlucoseOutcomes.bench(records, GlucoseOutcomes.bandMedian(statistics)), doses, meals, zone)
        assertEquals("Siembra: bolus_ai (e48c4ab89675), 22/09/2026–11/10/2026, importada el 12/10/2026 12:00.", lines[0])
        assertEquals("Siembra importada ahora desde el archivo.", lines[1])
        assertEquals("Banda · tras dosis o comida: 0 casos (0 de la siembra, 0 de Next), faltan 20", lines[2])
        assertEquals("Banda · tranquilo: 50 casos (30 de la siembra, 20 de Next)", lines[4])
        assertEquals("Banco de medida con los registros de Next (12/10/2026). Error medio en mg/dL frente a lo que pasó.", lines[5])
        // Rising 1 mg/dL every five minutes: «stays as it is» misses by 6, 12 and 24. The median of the band (30 seeded
        // cases of 0 and the own ones) is 0 at 30 min, so it misses the same there.
        assertEquals("30 min · todo: 38 casos · se queda igual 6,0 · mediana de la banda 0,0 (sesgo 0,0)", lines[6])
        assertEquals("30 min · tras dosis o comida: sin casos", lines[7])
        assertEquals("120 min · tranquilo: 20 casos · se queda igual 24,0 · mediana de la banda 24,0 (sesgo −24,0)", lines[17])
        assertEquals("Sin contar: 0 lecturas con hora repetida, 0 con hora futura, 0 sin situación conocida y 42 horizontes sin lectura.",
            lines[18])
        assertTrue(lines[19].startsWith("Motor ") && "glucose-outcomes-v1" in lines[19] && "huella" in lines[19])
        assertEquals(20, lines.size)
    }

    @Test fun theBenchSaysWhyWhenItCannotMeasure() {
        val read = history(GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "x"), SeedIntake(SeedRead.None,
            OutcomeSeedCodes.FILE_CHECK_FAILED, 5))
        val records = OutcomeInputs.records(read, at, ledger(), mealLog())
        val statistics = GlucoseOutcomes.collect(records, OutcomeInputs.seed(read.seed.read))
        val lines = ForecastBenchBlock.lines(read, statistics, GlucoseOutcomes.bench(records, GlucoseOutcomes.PERSISTENCE), null,
            ledger(), mealLog(), zone)
        assertEquals(listOf("Siembra: no hay. La banda usa solo los registros de Next.",
            "Archivo de siembra rechazado (forecast_seed.file_check_failed, línea 5).",
            "Banda: sin casos — no se pudieron leer las lecturas guardadas.",
            "Banco de medida: sin medir — no se pudieron leer las lecturas guardadas."), lines.take(4))
        val pending = ForecastBenchBlock.lines(null, statistics, GlucoseOutcomes.bench(records, GlucoseOutcomes.PERSISTENCE), null,
            ledger(), mealLog(), zone)
        assertEquals("Siembra: leyendo.", pending.first())
        val drawn = GlucoseOutcomes.band(statistics, OutcomeInputs.bandRequest(reading(120), at, ledger(), mealLog())).outcome
        assertTrue(drawn is BandOutcome.Blocked)
    }

    /** Confirmed synthetic settings: linear curve, DIA 4 h, no peak, sensitivity 48 mg/dL per U, ratio 10 g per U. */
    private fun settings(): org.bolusai.profile.ProfileGateState {
        fun entered(text: String) = org.bolusai.profile.ProfileValue.Entered(org.bolusai.profile.CanonicalDecimal(text))
        val content = org.bolusai.profile.ProfileContent(2, org.bolusai.profile.Setting.Declared(org.bolusai.profile.GlucoseUnit.MG_DL),
            org.bolusai.profile.Setting.Declared(org.bolusai.profile.ProfileTimeZone("Europe/Madrid")),
            listOf(org.bolusai.profile.ParameterSchedule.allDay(org.bolusai.profile.ProfileParameter.CARB_RATIO, entered("10")),
                org.bolusai.profile.ParameterSchedule.allDay(org.bolusai.profile.ProfileParameter.INSULIN_SENSITIVITY, entered("48")),
                org.bolusai.profile.ParameterSchedule.allDay(org.bolusai.profile.ProfileParameter.GLUCOSE_TARGET, entered("110"))),
            mapOf(org.bolusai.profile.ProfileLimit.ROUND_STEP to entered("0.1"), org.bolusai.profile.ProfileLimit.MAX_BOLUS to entered("15"),
                org.bolusai.profile.ProfileLimit.MAX_CORRECTION to entered("5")))
            .withLimit(org.bolusai.profile.ProfileLimit.INSULIN_DIA, entered("4"))
            .withInsulinCurve(org.bolusai.profile.Setting.Declared(org.bolusai.profile.InsulinCurveCode.LINEAR))
        val version = org.bolusai.profile.ProfileVersion(1, content, org.bolusai.profile.ProfileCodec.sha256(content),
            org.bolusai.profile.ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = listOf(org.bolusai.profile.ConfirmationEvent(1, org.bolusai.profile.OperationId("00000000-0000-4000-8000-000000000001"),
            org.bolusai.profile.ConfirmationEventKind.CONFIRM, org.bolusai.profile.ConfirmationContract.CURRENT, 1, version.contentSha256,
            null, 0, 2L, "test/synthetic"))
        return org.bolusai.profile.ProfileGateState.of((org.bolusai.profile.ProfileRecord.validate(listOf(version), events)
            as org.bolusai.profile.ProfileRecordRead.Loaded).record, org.bolusai.profile.TimeZoneRules { true })
    }

    @Test fun theBenchListsEveryFormulaCandidateMeasuredAndNeverDrawn() {
        // One dose of 2 U when the 44 readings start; glucose rises 1 mg/dL every five minutes. With the linear curve
        // and a DIA of 4 h, 0.25 U act every half hour: at 48 mg/dL per U the formula says 12 less, and 6 more happened.
        val doses = ledger(at - 30 * 24 * hour, at - 43 * step)
        val meals = mealLog()
        val read = history(series(44), SeedIntake(SeedRead.None))
        val records = OutcomeInputs.records(read, at, doses, meals)
        val statistics = GlucoseOutcomes.collect(records, OutcomeInputs.seed(read.seed.read))
        val set = OutcomeInputs.benches(records, statistics, OutcomeInputs.formula(settings(), at, doses, meals))
        val lines = ForecastBenchBlock.lines(read, statistics, set.persistence, set.median, doses, meals, zone, set.formulas)
        val first = lines.indexOfFirst { it.startsWith("Fórmulas candidatas") }
        assertEquals("Fórmulas candidatas: se miden y no se dibujan. Usan la sensibilidad, el ratio y la acción de la insulina de los " +
            "ajustes de ahora, también para los días pasados.", lines[first])
        assertEquals("Fórmula completa · curva linear (la de los ajustes) · 30 min: 38 casos · error 18,0 (6,0), sesgo −18,0 · " +
            "tras dosis o comida 18,0 (6,0) · con evento en 3 h 18,0 (6,0) · tranquilo 18,0 (6,0) · hipos anunciadas 0, sin ocurrir 0, " +
            "ocurridas 0, sin anunciar 0", lines[first + 1])
        assertTrue(lines[first + 4].startsWith("Solo insulina · curva linear (la de los ajustes) · 30 min: 38 casos · error 18,0 (6,0)"))
        assertEquals("Fórmula completa · curva walsh: sin medir — falta o no vale un dato de los ajustes " +
            "(profile.insulin_peak.not_configured).", lines[first + 7])
        assertTrue(lines[first + 9].startsWith("Fórmula completa · curva fiasp · 30 min: 38 casos · error "))
        assertEquals("Entre paréntesis, «se queda igual» en los mismos casos. Hipo: menos de 70 mg/dL. Reglas " +
            "forecast-formula-candidates-v1.", lines.last())
        assertTrue(set.formulas.measured.none { it.first.usableForTreatment || it.second.usableForTreatment })
        // While it is being measured Diagnóstico says so, with the seed it already read.
        assertEquals(listOf("Siembra: no hay. La banda usa solo los registros de Next.", "Banco de medida: midiendo."),
            ForecastBenchBlock.measuring(read, zone))
    }

    @Test fun withoutSettingsThereIsNoFormulaAndTheBenchSaysWhy() {
        val doses = ledger()
        val meals = mealLog()
        val read = history(series(44), SeedIntake(SeedRead.None))
        val records = OutcomeInputs.records(read, at, doses, meals)
        val statistics = GlucoseOutcomes.collect(records, OutcomeInputs.seed(read.seed.read))
        val set = OutcomeInputs.benches(records, statistics, OutcomeInputs.formula(null, at, doses, meals))
        assertTrue(set.formulas.measured.isEmpty())
        val lines = ForecastBenchBlock.lines(read, statistics, set.persistence, set.median, doses, meals, zone, set.formulas)
        assertEquals(listOf("Fórmulas: sin medir — leyendo los datos.", "Con los ajustes de ahora las fórmulas no dicen nada — leyendo los datos."),
            lines.takeLast(2))
    }

    /** ADR 0093: a meal log opened a month ago with one meal of [carbs] g eaten [minutesAgo] minutes before [at]. */
    private fun mealLogWith(carbs: String, minutesAgo: Long = 10) = MealLogRead.Available(MealLogState(at - 30 * 24 * hour,
        listOf(MealEvent.Meal("m1", at - minutesAgo * minute, "test", carbs, null, null, null, null, null)), emptyList()))

    /**
     * Synthetic cells of a lunch eaten up to half an hour ago, built against [fit] so the path adds exactly 10 mg/dL at
     * every horizon and the carbohydrates of the meal move nothing: 20 meals of 30 g on average, with variance.
     */
    private fun mealPathAddingTen(fit: TrendFit.Fitted): MealPathStatistics.Computed {
        val n = 20
        val cells = fit.horizons.map { h ->
            val change = n * (h.intercept + 10.0)
            MealPathCell(MealSlot.LUNCH, 0, h.horizonMinutes, n, n, change, 0.0, 0.0, 0.0, n * 30.0, n * 1000.0, n * 30.0 * (h.intercept + 10.0),
                0.0, 0.0, 0.0)
        }
        return MealPathStatistics.Computed("test", MealPathRules.ID, at, cells, cells, null, n, null,
            org.bolusai.engine.forecast.MealPathExclusions(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0), "f".repeat(64))
    }

    @Test fun thePathOfTheLastMealMovesTheLineAndTheCardSaysTheSame() {
        val read = history(waves(2400), SeedIntake(SeedRead.None))
        val meals = mealLogWith("30")
        val records = OutcomeInputs.records(read, at, ledger(), meals)
        val fit = GlucoseTrend.fit(records) as TrendFit.Fitted
        val request = OutcomeInputs.trendRequest(reading(117, ageMinutes = 0), read, at, ledger(), meals)
        val plain = GlucoseTrend.line(fit, request).outcome as TrendOutcome.Drawn
        val withPath = GlucoseTrend.line(fit, request, OutcomeInputs.mealPathInput(mealPathAddingTen(fit), meals, settings()))
        assertFalse(withPath.usableForTreatment)
        val drawn = withPath.outcome as TrendOutcome.Drawn
        val applied = requireNotNull(drawn.mealPath)
        assertEquals(MealSlot.LUNCH, applied.slot)
        assertEquals(0, applied.sinceMinutes)
        plain.points.zip(drawn.points).forEach { (a, b) -> assertEquals(a.medianMgDl + 10.0, b.medianMgDl, 1e-6) }
        // Only the line moves: the card says the estimate in the same words, now 10 mg/dL higher.
        val band = GlucoseOutcomes.band(GlucoseOutcomes.collect(records, OutcomeInputs.seed(read.seed.read)),
            OutcomeInputs.bandRequest(reading(117, ageMinutes = 0), at, ledger(), meals))
        assertEquals(listOf("Hacia dónde va: a las 2 h, alrededor de 117 mg/dL."),
            ForecastBandBlock.view(GlucoseTrend.line(fit, request), band, null, ledger(), meals, zone).lines)
        assertEquals(listOf("Hacia dónde va: a las 2 h, alrededor de 127 mg/dL."),
            ForecastBandBlock.view(withPath, band, null, ledger(), meals, zone).lines)
        // Without the time zone of the settings the slot of the meal is unknown and nothing is added.
        val noZone = GlucoseTrend.line(fit, request, OutcomeInputs.mealPathInput(mealPathAddingTen(fit), meals, null))
        val unzoned = noZone.outcome as TrendOutcome.Drawn
        assertNull(unzoned.mealPath)
        assertNotNull(unzoned.mealPathCause)
        assertEquals(plain.points, unzoned.points)
        // Unreadable carbohydrates are never 0 g nor the usual ones: nothing is added.
        val unreadable = GlucoseTrend.line(fit, request, OutcomeInputs.mealPathInput(mealPathAddingTen(fit), mealLogWith("abc"), settings()))
        assertEquals(plain.points, (unreadable.outcome as TrendOutcome.Drawn).points)
    }

    @Test fun theCarbsOfTheMealLogAreReadWithoutInventingAnything() {
        assertEquals(Input.Unavailable("cob.history.read_pending"), OutcomeInputs.mealCarbs(null))
        assertEquals(Input.Unavailable("cob.history.unreadable"), OutcomeInputs.mealCarbs(MealLogRead.Failed("x")))
        assertEquals(Input.Unavailable("cob.history.tracking_not_started"),
            OutcomeInputs.mealCarbs(MealLogRead.Available(MealLogState(null, emptyList(), emptyList()))))
        val log = (OutcomeInputs.mealCarbs(mealLogWith("42.5")) as Input.Provided).value
        assertEquals(at - 30 * 24 * hour, log.coveredFromEpochMs)
        assertEquals(42.5, log.meals.single().carbsGrams)
        assertNull((OutcomeInputs.mealCarbs(mealLogWith("abc")) as Input.Provided).value.meals.single().carbsGrams)
        assertNull((OutcomeInputs.mealCarbs(mealLogWith("-3")) as Input.Provided).value.meals.single().carbsGrams)
        assertEquals(0.0, (OutcomeInputs.mealCarbs(mealLogWith("0")) as Input.Provided).value.meals.single().carbsGrams)
        assertEquals(MealPathSeedRead.None.let { org.bolusai.engine.forecast.MealPathSeedInput.None }, OutcomeInputs.mealPathSeed(MealPathSeedRead.None))
        assertEquals(org.bolusai.engine.forecast.MealPathSeedInput.Unavailable(MealPathSeedCodes.READ_PENDING), OutcomeInputs.mealPathSeed(null))
        assertEquals(Input.Provided(12), OutcomeInputs.localHour(settings(), at))
        assertTrue(OutcomeInputs.localHour(null, at) is Input.Unavailable)
    }

    @Test fun diagnosticoSaysWhetherThePathIsAddedNowItsSeedAndItsMeasure() {
        val meals = mealLogWith("30")
        val seedCells = listOf(MealPathCell(MealSlot.LUNCH, 0, 30, 21, 63, 210.0, 7560.0, 63.0, 126.0, 2520.0, 105840.0, 8820.0,
            302400.0, 2205.0, 4410.0))
        val intake = MealPathSeedIntake(MealPathSeedRead.Loaded(MealPathSeed("synthetic", "synthetic-0001-abcdef", at - 40 * 24 * hour,
            at - 20 * 24 * hour, seedCells), at), importedNow = true)
        val read = history(waves(3000), SeedIntake(SeedRead.None), intake)
        val records = OutcomeInputs.records(read, at, ledger(), meals)
        val statistics = GlucoseOutcomes.collect(records, OutcomeInputs.seed(read.seed.read))
        val set = OutcomeInputs.benches(records, statistics, OutcomeInputs.formula(null, at, ledger(), meals),
            OutcomeInputs.mealPathRecords(read, at, meals, settings()), OutcomeInputs.mealPathSeed(read.mealPathSeed.read))
        val bench = requireNotNull(set.mealPath)
        assertFalse(bench.holdout.usableForTreatment)
        val fit = set.trend.fit as TrendFit.Fitted
        val request = OutcomeInputs.trendRequest(reading(117, ageMinutes = 0), read, at, ledger(), meals)
        val line = GlucoseTrend.line(fit, request, OutcomeInputs.mealPathInput(mealPathAddingTen(fit), meals, settings()))
        val lines = ForecastBenchBlock.lines(read, statistics, set.persistence, set.median, ledger(), meals, zone, set.formulas, set.trend,
            bench, line, read.mealPathSeed)
        val first = lines.indexOfFirst { it.startsWith("Recorrido de la comida") }
        assertTrue(first > 0)
        assertEquals("Siembra del recorrido: origen synthetic · ref. synthetic-00, 02/09/2026–22/09/2026, importada el 12/10/2026 12:00.",
            lines[first + 1])
        assertEquals("Siembra del recorrido importada ahora desde el archivo.", lines[first + 2])
        assertTrue(lines.any { it.startsWith("Recorrido · ") && "comidas de Next" in it })
        assertTrue(lines.any { it.startsWith("Recorrido · sin contar: ") })
        assertTrue(lines.contains("Recorrido ahora: se suma, comida de 0 a 30 min después · 20 comidas (20 de Next, 0 importadas) · " +
            "comida de 30,0 g frente a 30,0 g habituales · a las 2 h +10,0 mg/dL."))
        assertTrue(lines.any { it.startsWith("Con recorrido · 30 min: ") })
        assertTrue(lines.last().startsWith("Reglas ${MealPathRules.ID} · huella "))
        // No policy warnings and no project names in what Diagnóstico says of the path.
        val path = lines.drop(first)
        assertTrue(path.none { "bolus_ai" in it || "Legacy" in it || "Hermes" in it || "tratamiento" in it })
        // Not added now: the real cause in plain words.
        val noMeal = GlucoseTrend.line(fit, OutcomeInputs.trendRequest(reading(117, ageMinutes = 0), read, at, ledger(), mealLog()),
            OutcomeInputs.mealPathInput(mealPathAddingTen(fit), mealLog(), settings()))
        val without = ForecastBenchBlock.lines(read, statistics, set.persistence, set.median, ledger(), mealLog(), zone, set.formulas,
            set.trend, bench, noMeal, read.mealPathSeed)
        assertTrue(without.contains("Recorrido ahora: no se suma — no hay ninguna comida anotada en las últimas 3 h."))
        // A rejected file and an unreadable store say so, with the line of the file.
        val rejected = ForecastBenchBlock.lines(read, statistics, set.persistence, set.median, ledger(), meals, zone, set.formulas,
            set.trend, bench, line, MealPathSeedIntake(MealPathSeedRead.None, MealPathSeedCodes.FILE_CHECK_FAILED, 7))
        assertTrue(rejected.contains("Siembra del recorrido: no hay. El recorrido usa solo los registros de Next."))
        assertTrue(rejected.contains("Archivo de siembra del recorrido rechazado (meal_path_seed.file_check_failed, línea 7)."))
        val blocked = ForecastBenchBlock.lines(read, statistics, set.persistence, set.median, ledger(), meals, zone, set.formulas,
            set.trend, org.bolusai.next.ui.MealPathBench(MealPathStatistics.Blocked(listOf(OutcomeInputs.MEAL_PATH_PENDING)),
                bench.holdout), null, null)
        assertTrue(blocked.contains("Siembra del recorrido: leyendo."))
        assertTrue(blocked.contains("Recorrido: sin calcular — leyendo los datos."))
        assertTrue(blocked.contains("Recorrido ahora: sin línea de tendencia."))
        assertEquals("no se sabe la hora local de la comida", ForecastBenchBlock.mealCause("meal_path.local_hour_invalid", null, null))
        assertEquals("su tramo tiene menos de 20 comidas", ForecastBenchBlock.mealCause("meal_path.too_few_meals", null, null))
    }

    /**
     * ADR 0080: the colour of the estimate is the furthest its central line goes within 2 h, by the alert limits: red
     * below 70 or from 180 mg/dL, orange from 70 to 90 or from 160 to 179, the usual colour in between.
     */
    @Test fun theEstimateIsRedOutOfRangeAndOrangeNearTheAlertLimits() {
        fun points(vararg medians: Double) = medians.mapIndexed { index, median ->
            BandPoint(30 * (index + 1), 1_000L * index, median - 20, median, median + 20)
        }
        assertEquals(GlucoseHeading.IN_RANGE, ForecastBandBlock.heading(points(120.0, 150.0, 159.9)))
        assertEquals(GlucoseHeading.IN_RANGE, ForecastBandBlock.heading(points(120.0, 100.0, 90.1)))
        assertEquals(GlucoseHeading.NEAR_LIMIT, ForecastBandBlock.heading(points(120.0, 90.0, 100.0)))
        assertEquals(GlucoseHeading.NEAR_LIMIT, ForecastBandBlock.heading(points(120.0, 160.0, 179.9)))
        assertEquals(GlucoseHeading.NEAR_LIMIT, ForecastBandBlock.heading(points(100.0, 85.0, 70.0)))
        assertEquals(GlucoseHeading.OUT_OF_RANGE, ForecastBandBlock.heading(points(100.0, 69.9, 80.0)))
        assertEquals(GlucoseHeading.OUT_OF_RANGE, ForecastBandBlock.heading(points(150.0, 170.0, 180.0)))
        // The furthest point wins: a line that only nears a limit after going out of range is red.
        assertEquals(GlucoseHeading.OUT_OF_RANGE, ForecastBandBlock.heading(points(60.0, 85.0)))
        assertEquals(R.color.glucose_out, GlucoseHeading.OUT_OF_RANGE.ink)
        assertEquals(R.color.glucose_near, GlucoseHeading.NEAR_LIMIT.ink)
        assertEquals(null, GlucoseHeading.IN_RANGE.ink)
        // A card without an estimate never changes colour.
        assertEquals(GlucoseHeading.IN_RANGE, ForecastBandData(null, listOf("Sin banda")).heading)
    }
}
