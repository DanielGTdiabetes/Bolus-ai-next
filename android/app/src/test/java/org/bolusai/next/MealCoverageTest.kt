package org.bolusai.next

import org.bolusai.engine.coverage.CoverageRecord
import org.bolusai.engine.coverage.CoverageRecordCodec
import org.bolusai.engine.coverage.MealNutrients
import org.bolusai.engine.coverage.NutrientGrams
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.insulin.MealLink
import org.bolusai.meals.DraftField
import org.bolusai.meals.MealContent
import org.bolusai.meals.MealKind
import org.bolusai.meals.MealRead
import org.bolusai.meals.MealRecord
import org.bolusai.meals.MealSelection
import org.bolusai.meals.NutritionBasis
import org.bolusai.next.application.MealCoverage
import org.bolusai.next.application.MealCoverageNotice
import org.bolusai.next.application.MealCoverageState
import org.bolusai.next.ui.DoseHistoryText
import org.bolusai.next.ui.DoseRegisterText
import org.bolusai.next.ui.DualText
import org.bolusai.next.ui.GivenDose
import org.bolusai.next.ui.MealCoverageText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR 0064: coverage of an imported meal derived from the ledger, its texts and the amount given. Synthetic data. */
class MealCoverageTest {
    private val id = "mfp:2026-12-05:cena"

    private fun meal(revision: Long, carbs: String, fat: String = "10", protein: String = "20", fiber: String? = "4",
                     mealId: String = id) = MealRecord(mealId, revision, MealKind.DRAFT, MealContent(
        carbs = DraftField.Entered(carbs), fat = DraftField.Entered(fat), protein = DraftField.Entered(protein),
        fiber = fiber?.let { DraftField.Entered(it) } ?: DraftField.Missing, basis = NutritionBasis.TOTAL_GRAMS), null)

    private fun grams(carbs: Long, fat: Long = 0, protein: Long = 0, fiber: Long = 0) = MealNutrients(
        NutrientGrams.Known(carbs * 10), NutrientGrams.Known(fat * 10), NutrientGrams.Known(protein * 10),
        NutrientGrams.Known(fiber * 10))

    /** A dose of [units] for a calculation that recommended [recommended] U, all of it for the meal, with a 0.5 U step. */
    private fun dose(eventId: String, at: Long, units: String, delta: MealNutrients, revision: Long = 1,
                     replaces: String? = null, text: String? = null, recommended: Double = 6.0) = DoseEvent.Dose(eventId, at, "test/synthetic",
        units, DoseOrigin.USER_NOTE, null, replacesEventId = replaces, calculatedUnitsText = "6",
        meal = MealLink(id, revision, text ?: CoverageRecordCodec.encode(
            CoverageRecord(delta, MealNutrients.NONE, delta, recommended, 0.0, 0.5))))

    private fun read(doses: List<DoseEvent.Dose>, replaced: List<DoseEvent.Dose> = emptyList()) =
        LedgerRead.Available(LedgerState(1L, doses, emptyList(), replaced))

    private fun known(state: MealCoverageState) = state as MealCoverageState.Known

    @Test fun aMealThatGoesUpIsDosedForTheDifferenceAndOneThatGoesDownForNothing() {
        val first = dose("d1", 10, "6", grams(60, 10, 20, 4))
        val up = known(MealCoverage.of(meal(2, "90"), read(listOf(first))))
        assertEquals(grams(60, 10, 20, 4), up.incremental.covered)
        assertEquals(grams(30), up.incremental.delta)
        assertEquals(1, up.doses)

        val down = known(MealCoverage.of(meal(2, "40"), read(listOf(first))))
        assertEquals(grams(0), down.incremental.delta)
        assertEquals(grams(20), down.incremental.reductions)
        val lines = MealCoverageText.lines(down)
        assertEquals("Total: 40 g HC · 10 g grasa · 20 g proteína · 4 g fibra", lines[0])
        assertEquals("Ya cubiertos: 60 g HC · 10 g grasa · 20 g proteína · 4 g fibra", lines[1])
        assertEquals("Nuevos: 0 g HC · 0 g grasa · 0 g proteína · 0 g fibra", lines[2])
        assertTrue(lines[3].contains("no se calcula insulina negativa"))
        assertEquals(MealCoverageText.NOTHING_NEW, lines[4])

        // Unchanged: nothing new and no warning of a reduction.
        val same = known(MealCoverage.of(meal(1, "60"), read(listOf(first))))
        assertEquals(grams(0), same.incremental.delta)
        assertEquals(listOf(MealCoverageText.NOTHING_NEW), MealCoverageText.lines(same).drop(3))
    }

    @Test fun aMealThatChangesTwiceAddsEachDoseInTheOrderItWasNoted() {
        val first = dose("d1", 10, "6", grams(60, 10, 20, 4))
        val second = dose("d2", 20, "3", grams(30), revision = 2, recommended = 3.0)
        val state = known(MealCoverage.of(meal(3, "100"), read(listOf(first, second))))
        assertEquals(grams(90, 10, 20, 4), state.incremental.covered)
        assertEquals(grams(10), state.incremental.delta)
        assertEquals(2, state.doses)
    }

    @Test fun aVoidedDoseStopsCoveringAndACorrectedOneCoversWithItsUnitsInItsPlace() {
        val first = dose("d1", 10, "6", grams(60, 10, 20, 4))
        val second = dose("d2", 20, "3", grams(30), revision = 2, recommended = 3.0)
        // Voided: the ledger no longer has it in force, so its grams are new again.
        assertEquals(grams(30), known(MealCoverage.of(meal(2, "90"), read(listOf(second)))).incremental.covered)
        // Corrected to 3 U of 6: half of the 60 g, and the correction keeps the place of the first dose.
        val corrected = dose("d1c", 30, "3", grams(60, 10, 20, 4), replaces = "d1")
        val state = known(MealCoverage.of(meal(2, "90"), read(listOf(second, corrected), replaced = listOf(first))))
        assertEquals(grams(60, 5, 10, 2), state.incremental.covered)
        assertEquals(grams(30, 5, 10, 2), state.incremental.delta)
    }

    @Test fun aCoverageThatCannotBeKnownSaysWhyAndIsNeverZero() {
        val record = meal(1, "60")
        assertEquals(MealCoverage.READ_PENDING, (MealCoverage.of(record, null) as MealCoverageState.Unknown).cause)
        assertEquals(MealCoverage.UNREADABLE,
            (MealCoverage.of(record, LedgerRead.Failed("x.y")) as MealCoverageState.Unknown).cause)
        val broken = dose("d1", 10, "6", grams(60), text = "meal-coverage-v1;broken")
        assertEquals(MealCoverage.RECORD_UNREADABLE,
            (MealCoverage.of(record, read(listOf(broken))) as MealCoverageState.Unknown).cause)
        val ahead = dose("d1", 10, "6", grams(60), revision = 2)
        assertEquals(MealCoverage.LINK_AHEAD, (MealCoverage.of(record, read(listOf(ahead))) as MealCoverageState.Unknown).cause)
        assertEquals(listOf(MealCoverageText.cause(MealCoverage.LINK_AHEAD)),
            MealCoverageText.lines(MealCoverage.of(record, read(listOf(ahead)))))
        // A missing amount stays unknown with its cause, also in what is new.
        val noFiber = known(MealCoverage.of(meal(1, "60", fiber = null), read(emptyList())))
        assertEquals(NutrientGrams.Unknown("meal.fiber.missing"), noFiber.incremental.delta.fiber)
        assertEquals("? g fibra", MealCoverageText.amounts(noFiber.incremental.delta).substringAfterLast(" · "))
    }

    @Test fun onlyACurrentImportedSelectionInTotalGramsHasACoverage() {
        val local = meal(1, "60", mealId = "meal-1")
        assertEquals(MealCoverageState.NotApplicable, MealCoverage.of(local, null))
        assertEquals(MealCoverageState.NotApplicable,
            MealCoverage.state(MealSelection.Reviewed(meal(1, "60"), meal(2, "70")), read(emptyList())))
        val fresh = MealCoverage.state(MealSelection.Reviewed(meal(1, "60"), meal(1, "60")), read(emptyList()))
        assertEquals(0, known(fresh).doses)
        // No dose yet: nothing to show in Bolo or in the notice.
        assertEquals(emptyList<String>(), MealCoverageText.lines(fresh))
        assertNull(MealCoverageText.notice(fresh))
        assertEquals("45", MealCoverage.canonical(NutrientGrams.Known(450)))
        assertEquals("45.3", MealCoverage.canonical(NutrientGrams.Known(453)))
    }

    @Test fun theNoticeOfAMealReadAgainSaysWhatIsCoveredAndWhatIsNew() {
        val drafts = MealRead.Loaded(listOf(meal(2, "90"), meal(1, "30", mealId = "mfp:2026-12-05:desayuno")))
        val doses = read(listOf(dose("d1", 10, "6", grams(60, 10, 20, 4))))
        assertEquals(mapOf(id to "Ya cubiertos 60 g HC · nuevos 30 g HC"),
            MealCoverageNotice.lines(drafts, doses, listOf(id, "mfp:2026-12-05:desayuno", "mfp:missing")))
        assertEquals(mapOf(id to MealCoverageText.cause(MealCoverage.UNREADABLE)),
            MealCoverageNotice.lines(drafts, LedgerRead.Failed("x.y"), listOf(id)))
        assertEquals(emptyMap<String, String>(), MealCoverageNotice.lines(MealRead.Loaded(emptyList()), doses, listOf(id)))
    }

    @Test fun theAmountGivenIsAValidNonNegativeNumberAndNeverZero() {
        assertEquals(GivenDose.Parsed.Valid("4.5"), GivenDose.parse("4,5"))
        assertEquals(GivenDose.Parsed.Valid("12"), GivenDose.parse(" 12 "))
        assertEquals(GivenDose.Parsed.Invalid(GivenDose.MISSING), GivenDose.parse(""))
        assertEquals(GivenDose.Parsed.Invalid(GivenDose.INVALID), GivenDose.parse("-1"))
        assertEquals(GivenDose.Parsed.Invalid(GivenDose.INVALID), GivenDose.parse("cuatro"))
        assertEquals(GivenDose.Parsed.Invalid(GivenDose.ZERO), GivenDose.parse("0"))
        assertEquals(GivenDose.Parsed.Invalid(GivenDose.ZERO), GivenDose.parse("0,0"))
        // No maximum of its own: a large amount is a valid number (ADR 0064, open question on the profile maximum).
        assertEquals(GivenDose.Parsed.Valid("40"), GivenDose.parse("40"))
        assertEquals("4.5", GivenDose.shown("4,5"))
        assertEquals("abc", GivenDose.shown(" abc "))
        assertEquals("Registrar 4,5 U como bolo puesto ahora", DoseHistoryText.registerTotal(GivenDose.shown("4,5")))
        assertTrue(DoseRegisterText.cause(GivenDose.ZERO).contains("0 U no se anota"))
        assertTrue(DoseRegisterText.cause(MealCoverage.CHANGED).contains("Vuelve a calcular"))
        assertEquals("No se ha guardado (dose_ledger.x)", DoseRegisterText.cause("dose_ledger.x"))
        assertEquals("Poner 2,5 U ahora", DualText.give("2.5"))
        assertTrue(DualText.rejection(GivenDose.MISSING).startsWith("Escribe"))
    }

    @Test fun historialSaysTheCalculatedUnitsOnlyWhenTheGivenOnesDiffer() {
        val given = dose("d1", 10, "5", grams(60))
        assertEquals("calculadas 6 U", DoseHistoryText.givenApart(given))
        assertNull(DoseHistoryText.givenApart(given.copy(unitsText = "6")))
        assertNull(DoseHistoryText.givenApart(given.copy(calculatedUnitsText = null)))
    }
}
