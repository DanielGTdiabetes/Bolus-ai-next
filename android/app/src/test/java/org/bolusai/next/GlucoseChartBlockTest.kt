package org.bolusai.next

import org.bolusai.dexcomg7.GlucoseChartGap
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.insulin.DoseHistoryLog
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.InMemoryDoseLedger
import org.bolusai.meallog.InMemoryMealLog
import org.bolusai.meallog.MealHistoryLog
import org.bolusai.meallog.MealNote
import org.bolusai.next.ui.ChartDot
import org.bolusai.next.ui.ChartMarker
import org.bolusai.next.ui.ChartTick
import org.bolusai.next.ui.GlucoseChartBlock
import org.bolusai.next.ui.GlucoseChartData
import org.bolusai.next.ui.GlucoseHeading
import org.bolusai.next.ui.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** What Inicio composes for the glucose chart. Synthetic values only. */
class GlucoseChartBlockTest {
    private val utc = ZoneId.of("UTC")
    private val title = UiText(R.string.glucose_chart_title, listOf(3))

    /** Window 01:30 to 04:30 UTC. */
    private val from = 5_400_000L
    private val to = 16_200_000L

    private fun series(points: List<GlucoseChartPoint>, gaps: List<GlucoseChartGap> = emptyList(), excluded: Int = 0) =
        GlucoseChartPresentation.Series(from, to, points, gaps, excluded)

    @Test fun eachRealReadingIsOneDotAtItsTimeAndValueOnLabelledScales() {
        val view = GlucoseChartBlock.view(series(listOf(
            GlucoseChartPoint(from, 100), GlucoseChartPoint(10_800_000L, 175), GlucoseChartPoint(to, 250))), utc)
        val plot = requireNotNull(view.plot)
        // Scale 100..250 in steps of 50; time across the three hours.
        assertEquals(listOf(ChartDot(0f, 0f), ChartDot(0.5f, 0.5f, GlucoseHeading.NEAR_LIMIT),
            ChartDot(1f, 1f, GlucoseHeading.OUT_OF_RANGE)), plot.dots)
        assertEquals(listOf(ChartTick(0f, "100"), ChartTick(1f / 3f, "150"), ChartTick(2f / 3f, "200"), ChartTick(1f, "250")),
            plot.valueTicks)
        // Whole hours of the window in the given zone.
        assertEquals(listOf(ChartTick(1f / 6f, "02:00"), ChartTick(0.5f, "03:00"), ChartTick(5f / 6f, "04:00")), plot.timeTicks)
        assertEquals(title, view.title)
        assertEquals(listOf(UiText(R.string.glucose_chart_range, listOf("01:30", "04:30", 3))), view.lines)
    }

    /** ADR 0103: a touch on the chart reads each real dot, in order, with its value and its time; nothing in between. */
    @Test fun eachDotReadsItsOwnValueAndTime() {
        val plot = requireNotNull(GlucoseChartBlock.view(series(listOf(
            GlucoseChartPoint(from, 100), GlucoseChartPoint(10_800_000L, 175), GlucoseChartPoint(to, 250))), utc).plot)
        assertEquals(listOf("100 mg/dL · 01:30", "175 mg/dL · 03:00", "250 mg/dL · 04:30"), plot.readouts)
        assertEquals(plot.dots.size, plot.readouts.size)
    }

    /** ADR 0102: the band is the stretch between the alert limits the dots are coloured with, cut to the scale. */
    @Test fun theBandSpansTheAlertLimitsCutToTheScale() {
        // Scale 100..250: 70 is below it, so the band starts at the bottom; 180 is 80/150 up.
        val plot = requireNotNull(GlucoseChartBlock.view(series(listOf(
            GlucoseChartPoint(from, 100), GlucoseChartPoint(to, 250))), utc).plot)
        assertEquals(org.bolusai.next.ui.ChartBand(0f, 80f / 150f), plot.band)
        // Scale 200..300 lies wholly above 180: no band.
        assertEquals(null, requireNotNull(GlucoseChartBlock.view(series(listOf(
            GlucoseChartPoint(from, 200), GlucoseChartPoint(to, 300))), utc).plot).band)
    }

    @Test fun theValueScaleIsNeverNarrowerThanItsMinimumAndNeverConverted() {
        val flat = requireNotNull(GlucoseChartBlock.view(series(listOf(GlucoseChartPoint(10_800_000L, 123))), utc).plot)
        assertEquals(listOf("100", "150", "200"), flat.valueTicks.map { it.label })
        assertEquals(listOf(ChartDot(0.5f, 0.23f)), flat.dots)
        // The limits of the producer interval stay inside the scale.
        val wide = requireNotNull(GlucoseChartBlock.view(series(listOf(
            GlucoseChartPoint(from, 1), GlucoseChartPoint(to, 400))), utc).plot)
        assertEquals("0", wide.valueTicks.first().label)
        assertEquals("400", wide.valueTicks.last().label)
        assertEquals(listOf(ChartDot(0f, 1f / 400f, GlucoseHeading.OUT_OF_RANGE), ChartDot(1f, 1f, GlucoseHeading.OUT_OF_RANGE)),
            wide.dots)
    }

    /** ADR 0080: each reading is coloured with the limits of the glucose alerts, as «Glucosa futura»; nothing else changes. */
    @Test fun eachReadingTakesTheColourOfWhereItStands() {
        val values = listOf(69, 70, 90, 91, 159, 160, 179, 180)
        val plot = requireNotNull(GlucoseChartBlock.view(series(values.mapIndexed { i, v ->
            GlucoseChartPoint(from + i * 600_000L, v) }), utc).plot)
        assertEquals(listOf(GlucoseHeading.OUT_OF_RANGE, GlucoseHeading.NEAR_LIMIT, GlucoseHeading.NEAR_LIMIT,
            GlucoseHeading.IN_RANGE, GlucoseHeading.IN_RANGE, GlucoseHeading.NEAR_LIMIT, GlucoseHeading.NEAR_LIMIT,
            GlucoseHeading.OUT_OF_RANGE), plot.dots.map { it.heading })
    }

    @Test fun timeLabelsFollowTheZoneOfTheDevice() {
        val plot = requireNotNull(GlucoseChartBlock.view(series(listOf(GlucoseChartPoint(10_800_000L, 123))),
            ZoneId.of("Asia/Kolkata")).plot)
        // 01:30 UTC is 07:00 in a zone half an hour off: its whole hours fall on the edges and the middle.
        assertEquals(listOf(ChartTick(0f, "07:00"), ChartTick(1f / 3f, "08:00"), ChartTick(2f / 3f, "09:00"),
            ChartTick(1f, "10:00")), plot.timeTicks)
    }

    @Test fun gapsAreNamedAndExcludedReadingsCounted() {
        val point = listOf(GlucoseChartPoint(10_800_000L, 123))
        val gaps = listOf(GlucoseChartGap(from, 7_200_000L), GlucoseChartGap(7_500_000L, 9_000_000L),
            GlucoseChartGap(9_300_000L, 10_800_000L), GlucoseChartGap(10_800_000L, to))
        assertEquals(listOf(
            UiText(R.string.glucose_chart_range, listOf("01:30", "04:30", 1)),
            UiText(R.string.glucose_chart_gaps, listOf("01:30–02:00, 02:05–02:30, 02:35–03:00")),
            UiText(R.string.glucose_chart_excluded, listOf(2)),
        ), GlucoseChartBlock.view(series(point, gaps.take(3), excluded = 2), utc).lines)
        assertEquals(UiText(R.string.glucose_chart_gaps_more, listOf("01:30–02:00, 02:05–02:30, 02:35–03:00", 1)),
            GlucoseChartBlock.view(series(point, gaps), utc).lines[1])
    }

    @Test fun withoutPointsNothingIsDrawnAndTheReasonIsSaid() {
        assertEquals(GlucoseChartData(title, null, listOf(UiText(R.string.glucose_chart_empty, listOf(3)))),
            GlucoseChartBlock.view(series(emptyList(), listOf(GlucoseChartGap(from, to))), utc))
        assertEquals(listOf(UiText(R.string.glucose_chart_empty, listOf(3)), UiText(R.string.glucose_chart_excluded, listOf(4))),
            GlucoseChartBlock.view(series(emptyList(), excluded = 4), utc).lines)
        val blocked = GlucoseChartBlock.view(GlucoseChartPresentation.Unavailable(NoReadingCause.DURABLE_BLOCK,
            "dexcom_reception.producer_version_changed"), utc)
        assertNull(blocked.plot)
        assertEquals(listOf(
            UiText(R.string.glucose_chart_unavailable),
            UiText(R.string.dexcom_reading_code, listOf("dexcom_presentation.durable_block")),
            UiText(R.string.dexcom_reading_code, listOf("dexcom_reception.producer_version_changed")),
        ), blocked.lines)
        assertEquals(GlucoseChartData(title, null, listOf(UiText(R.string.dexcom_reading_reading))),
            GlucoseChartBlock.view(null, utc))
    }

    /** ADR 0040: every active dose and every meal inside the window is marked at its time; voided doses are not. */
    @Test fun theChartMarksTheDosesAndMealsOfItsWindow() {
        var now = 0L
        val ledger = InMemoryDoseLedger()
        val doses = DoseHistoryLog(ledger, { now }, "test/synthetic")
        val mealStore = InMemoryMealLog()
        val meals = MealHistoryLog(mealStore, { now }, "test/synthetic")
        doses.startTracking("t1")
        meals.startTracking("t1")
        now = from - 3_600_000L
        doses.noteDose("old", "1", DoseOrigin.USER_NOTE, null)
        now = from + 3_600_000L
        doses.noteDose("d1", "2.5", DoseOrigin.USER_NOTE, null)
        now = from + 5_400_000L
        meals.noteMeal("m1", MealNote("45.5"))
        now = from + 7_200_000L
        doses.noteDose("d2", "1", DoseOrigin.USER_NOTE, null)
        doses.voidDose("v1", "d2")
        val presentation = series(listOf(GlucoseChartPoint(10_800_000L, 120)))
        val plot = requireNotNull(GlucoseChartBlock.view(presentation, utc, doses.read(), mealStore.read()).plot)
        assertEquals(listOf(ChartMarker(1f / 3f, ChartMarker.Kind.DOSE, "2,5 U"), ChartMarker(0.5f, ChartMarker.Kind.MEAL, "45,5 g")),
            plot.markers)
        // Without the logs the chart has only its readings.
        assertTrue(requireNotNull(GlucoseChartBlock.view(presentation, utc).plot).markers.isEmpty())

        // ADR 0045: a corrected dose is marked once, at the instant its correction states.
        now = from + 9_000_000L
        val original = (doses.read() as org.bolusai.insulin.LedgerRead.Available).state.doses.single { it.eventId == "d1" }
        doses.correctDose("c1", original, "3", from + 7_200_000L, null)
        assertEquals(listOf(ChartMarker(0.5f, ChartMarker.Kind.MEAL, "45,5 g"), ChartMarker(2f / 3f, ChartMarker.Kind.DOSE, "3 U")),
            requireNotNull(GlucoseChartBlock.view(presentation, utc, doses.read(), mealStore.read()).plot).markers)
    }

    /** ADR 0115: a session is marked at its start, voided and corrected ones are not, and an unreadable log marks nothing. */
    @Test fun eachExerciseInTheWindowIsMarkedAtItsStart() {
        val store = org.bolusai.exercise.InMemoryExerciseLog()
        var now = to
        val log = org.bolusai.exercise.ExerciseHistory(store, { now }, "test/synthetic")
        val presentation = series(listOf(GlucoseChartPoint(10_800_000L, 123)))
        val low = org.bolusai.exercise.ExerciseIntensity.LOW
        log.note("s0", from - 60_000L, 30, low)
        log.note("s1", 10_800_000L, 45, low)
        log.note("s2", from, 20, low)
        log.void("v1", "s2")
        assertEquals(listOf(ChartMarker(0.5f, ChartMarker.Kind.EXERCISE, "45 min")),
            requireNotNull(GlucoseChartBlock.view(presentation, utc, exercise = store.read()).plot).markers)
        now = to
        log.start("s3", low)
        assertEquals("en marcha", requireNotNull(GlucoseChartBlock.view(presentation, utc, exercise = store.read()).plot).markers.last().label)
        assertTrue(requireNotNull(GlucoseChartBlock.view(presentation, utc,
            exercise = org.bolusai.exercise.ExerciseLogRead.Failed("exercise_log.read_failed")).plot).markers.isEmpty())
    }
}
