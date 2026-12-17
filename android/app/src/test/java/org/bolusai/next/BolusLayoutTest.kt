package org.bolusai.next

import org.bolusai.engine.candidate.ExerciseIntensity
import org.bolusai.next.application.CarbsChoice
import org.bolusai.next.application.GlucoseChoice
import org.bolusai.next.application.FallbackIob
import org.bolusai.next.application.TestCalculationForm
import org.bolusai.next.ui.AfterDose
import org.bolusai.next.ui.BolusLayout
import org.bolusai.next.ui.TestCalculationModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Folding layout of Bolo (owner request 2026-12-04): presentation defaults only, never a value of the calculation. */
class BolusLayoutTest {
    @Test fun aChosenMealFoldsTheHandTypedCarbohydrates() {
        assertTrue(BolusLayout.carbsOpen(TestCalculationForm(carbsChoice = CarbsChoice.MANUAL)))
        assertFalse(BolusLayout.carbsOpen(TestCalculationForm(carbsChoice = CarbsChoice.MEAL_SELECTION)))
        assertEquals("De la comida elegida", BolusLayout.carbsSummary(TestCalculationForm(carbsChoice = CarbsChoice.MEAL_SELECTION)))
        assertEquals("A mano · 60 g", BolusLayout.carbsSummary(TestCalculationForm(carbs = "60")))
        // ADR 0056: a correction bolus folds the meal and says so in its header.
        assertFalse(BolusLayout.carbsOpen(TestCalculationForm(carbsChoice = CarbsChoice.CORRECTION)))
        assertEquals("Solo corrección · sin hidratos",
            BolusLayout.carbsSummary(TestCalculationForm(carbs = "60", carbsChoice = CarbsChoice.CORRECTION)))
    }

    /** ADR 0108: the result screen says what it was calculated from. */
    @Test fun theResultNamesItsCarbohydrates() {
        fun meal(carbs: String) = org.bolusai.meals.MealRecord("m1", 1, org.bolusai.meals.MealKind.DRAFT,
            org.bolusai.meals.MealContent(name = org.bolusai.meals.draftField("Cena"), carbs = org.bolusai.meals.draftField(carbs)), null)
        val chosen = TestCalculationForm(carbsChoice = CarbsChoice.MEAL_SELECTION)
        assertEquals("Hidratos: Cena · 42,5 g", BolusLayout.usedCarbs(chosen, meal("42.5")))
        assertEquals("Hidratos: Cena · sin dato", BolusLayout.usedCarbs(chosen, meal("")))
        assertEquals("Hidratos: Cena · 42,5 g · añadido", BolusLayout.usedCarbs(chosen.copy(mealAddition = true), meal("42.5")))
        // A meal chosen but not used by the calculation is not named.
        assertEquals("Hidratos: A mano · 60 g", BolusLayout.usedCarbs(TestCalculationForm(carbs = "60"), meal("42.5")))
    }

    @Test fun sectionsThatNeedTypingStartOpenAndTheOthersFolded() {
        val dexcom = TestCalculationForm(glucoseChoice = GlucoseChoice.DEXCOM)
        assertFalse(BolusLayout.glucoseOpen(dexcom))
        assertFalse(BolusLayout.exerciseOpen(dexcom))
        assertTrue(BolusLayout.glucoseOpen(TestCalculationForm(glucoseChoice = GlucoseChoice.MANUAL)))
        // ADR 0088: the IOB card opens only when the ledger cannot compute it (the ledger case: FallbackIobTest).
        assertTrue(BolusLayout.iobOpen(FallbackIob.source(0L, null, null)))
        assertTrue(BolusLayout.exerciseOpen(TestCalculationForm(exercisePlanned = true)))
    }

    @Test fun summariesRepeatTheFormAndNameABlankAsBlankNeverZero() {
        assertEquals("A mano · en blanco", BolusLayout.glucoseSummary(TestCalculationForm(glucoseChoice = GlucoseChoice.MANUAL)))
        assertEquals("A mano · en blanco", BolusLayout.iobSummary(FallbackIob.source(0L, null, null), TestCalculationForm()))
        assertEquals("A mano · 0 U", BolusLayout.iobSummary(FallbackIob.source(0L, null, null), TestCalculationForm(iobUnits = "0")))
        assertEquals("Dexcom", BolusLayout.glucoseSummary(TestCalculationForm(glucoseChoice = GlucoseChoice.DEXCOM)))
        assertEquals("Sin ejercicio", BolusLayout.exerciseSummary(TestCalculationForm()))
        assertEquals("Previsto · 30 min · moderada", BolusLayout.exerciseSummary(TestCalculationForm(exercisePlanned = true,
            exerciseMinutes = "30", exerciseIntensity = ExerciseIntensity.MODERATE)))
    }

    @Test fun aSelectedMealIsPreselectedUntilTheUserPicksASource() {
        val model = TestCalculationModel()
        model.preselect(dexcomCurrent = false, mealSelected = null)
        assertEquals(CarbsChoice.MANUAL, model.form.carbsChoice)
        model.preselect(dexcomCurrent = false, mealSelected = true)
        assertEquals(CarbsChoice.MEAL_SELECTION, model.form.carbsChoice)
        model.preselect(dexcomCurrent = false, mealSelected = false)
        assertEquals(CarbsChoice.MANUAL, model.form.carbsChoice)
        // The user's own pick wins over a later selection.
        model.update(model.form.copy(carbsChoice = CarbsChoice.MEAL_SELECTION))
        model.update(model.form.copy(carbsChoice = CarbsChoice.MANUAL, carbs = "40"))
        model.preselect(dexcomCurrent = false, mealSelected = true)
        assertEquals(CarbsChoice.MANUAL, model.form.carbsChoice)
        assertEquals("40", model.form.carbs)
    }

    @Test fun usingAMealInBoloTakesItsCarbohydratesAndRefoldsTheManualSection() {
        val model = TestCalculationModel()
        model.update(model.form.copy(carbs = "40"))
        model.folds[BolusLayout.CARBS] = true
        model.mealPicked()
        assertEquals(CarbsChoice.MEAL_SELECTION, model.form.carbsChoice)
        // Typed amounts are kept, only unused; the section follows its default again.
        assertEquals("40", model.form.carbs)
        assertNull(model.folds[BolusLayout.CARBS])
        assertNull(model.result)
    }

    /** Owner report 2026-12-12: Bolo is left once the dose is noted, unless one of its notes was not stored. */
    @Test fun boloIsLeftOnlyWhenEveryNoteOfTheDoseWasStored() {
        assertTrue(AfterDose.leavesBolus(null, null, null, null, null))
        assertFalse(AfterDose.leavesBolus(null, "injection_sites.invalid_site", null, null, null))
        assertFalse(AfterDose.leavesBolus(null, null, null, null, "dual_plan.rejected"))
    }
}
