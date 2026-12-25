package org.bolusai.next.ui

import org.bolusai.meals.DraftField
import org.bolusai.next.application.GlucoseChoice
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.TestCalculationForm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR 0126: the drawings and the placement of the redesign show what there is and never stand in for what is missing. */
class RedesignTest {
    @Test fun aMealWithAFigureMissingHasNoShares() {
        val known = DraftField.Entered("60")
        assertEquals(listOf(60.0, 32.0, 8.5),
            MealFigures.parts(known, DraftField.Entered("32"), DraftField.Entered("8,5")).map { it.size })
        assertTrue(MealFigures.parts(known, DraftField.Missing, DraftField.Entered("8")).isEmpty())
        assertTrue(MealFigures.parts(known, DraftField.Entered("x"), DraftField.Entered("8")).isEmpty())
    }

    @Test fun theStepperMovesByTheDeclaredStepOnly() {
        assertEquals("6,5", AmountStepper.moved("6", "0.5", up = true))
        assertEquals("5,5", AmountStepper.moved("6", "0.5", up = false))
        assertNull("Never down to nothing", AmountStepper.moved("0,5", "0.5", up = false))
        assertEquals("0", AmountStepper.moved("1", "1", up = false, zero = true))
        assertNull("No step, no move", AmountStepper.moved("6", "", up = true))
        assertNull("What is not a number is not moved", AmountStepper.moved("seis", "0.5", up = true))
    }

    @Test fun columnsKeepTheOrderAndEndAsCloseAsTheyCan() {
        assertEquals(1, ColumnSplit.of(listOf(500, 100, 100)))
        assertEquals(2, ColumnSplit.of(listOf(100, 100, 200)))
        assertEquals(3, ColumnSplit.of(listOf(10, 10, 10, 30)))
    }

    @Test fun symbolsUnderTheCurveNeverCoverEachOther() {
        // Alone, each at its time.
        assertEquals(listOf(100f, 300f), MarkerPlaces.of(listOf(100f, 300f), listOf(20f, 20f), 5f, 400f))
        // Three together at the right edge open up towards the left, in their order.
        val places = MarkerPlaces.of(listOf(380f, 385f, 390f), listOf(20f, 20f, 20f), 5f, 400f)
        assertEquals(listOf(290f, 335f, 380f), places)
        assertTrue(places.zipWithNext().all { (a, b) -> b - a >= 45f })
        assertEquals(listOf(20f), MarkerPlaces.of(listOf(2f), listOf(20f), 5f, 400f))
    }

    @Test fun theCurveNeverJoinsWhatWasNotRead() {
        val frame = PlotFrame(100, 200, 0, 1_000)
        val chart = GlucoseChartPlot(listOf(ChartDot(0f, 0f), ChartDot(0.2f, 0.5f), ChartDot(1f, 1f)), emptyList(), emptyList(),
            runs = listOf(0..1, 2..2), frame = frame)
        val curve = requireNotNull(GlucoseCurve.of(chart))
        assertEquals(listOf(0..1, 2..2), curve.runs)
        assertEquals("Each reading at its own time", listOf(0f, 0.2f, 1f), curve.dots.map { it.x })
        assertEquals("Without a band nothing is drawn ahead", emptyList<ChartDot>(), curve.area)
        assertNull(curve.now)
        assertNull("Without its scale there is no curve", GlucoseCurve.of(chart.copy(frame = null)))
    }

    @Test fun theGlucoseCardHasAFigureOnlyForAGlucoseInUse() {
        val form = TestCalculationForm(glucoseChoice = GlucoseChoice.DEXCOM)
        assertEquals("142", BolusLayout.glucoseFigure(form, 0, TestCalculation.DexcomGlucoseAge(142, 60_000, current = true)))
        assertNull(BolusLayout.glucoseFigure(form, 0, TestCalculation.DexcomGlucoseAge(142, 3_600_000, current = false)))
        assertNull(BolusLayout.glucoseFigure(form, 0, null))
        assertNull(BolusLayout.glucoseFigure(form.copy(glucoseChoice = GlucoseChoice.MANUAL, glucoseMgDl = " "), 0, null))
    }

    @Test fun withoutAnInsulinActionThereIsNoCurve() = assertTrue(TestCalculation.actionCurve(null).isEmpty())
}
