package org.bolusai.next

import org.bolusai.engine.candidate.CandidateCodec
import org.bolusai.engine.candidate.MealAdditionRules
import org.bolusai.engine.candidate.TrendRoundingCodes
import org.bolusai.engine.candidate.TrendRoundingOutcome
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.next.application.CalculationAudit
import org.bolusai.next.application.MealAdditionHint
import org.bolusai.next.application.CarbsChoice
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.TestCalculationForm
import org.bolusai.next.ui.BolusLayout
import org.bolusai.next.ui.TestCalculationText
import org.bolusai.next.ui.TrendRoundingText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR 0107 in the app: the declaration of the form, the request the engine receives, the audit record and the texts of
 * Bolo. The rule itself is tested in the engine (`CandidateMealAdditionTest`). Synthetic inputs only.
 */
class MealAdditionAppTest {
    /** 2026-10-12T08:30:00Z. */
    private val at = 1_791_793_800_000L

    private fun request(form: TestCalculationForm) = TestCalculation.request(at, null, null, null, form)

    @Test
    fun theFormNeverStartsAsAnAdditionAndTheRequestIsTheOneOfBefore() {
        val form = TestCalculationForm()
        assertFalse(form.mealAddition)
        val request = request(form)
        assertFalse(request.mealAddition)
        assertFalse(CandidateCodec.encode(request).contains("meal_addition"))
        assertEquals(request, request(form.copy(mealAddition = false)))
    }

    @Test
    fun theDeclarationReachesTheEngineFromEverySourceOfCarbohydrates() {
        for (choice in listOf(CarbsChoice.MANUAL, CarbsChoice.MEAL_SELECTION)) {
            val request = request(TestCalculationForm(carbsChoice = choice, mealAddition = true))
            assertTrue(choice.name, request.mealAddition)
            assertTrue(CandidateCodec.encode(request).endsWith("meal_addition=declared:rule_set=${MealAdditionRules.ID}\n"))
        }
    }

    @Test
    fun aCorrectionBolusIsNeverAnAddition() {
        val form = TestCalculationForm(carbsChoice = CarbsChoice.CORRECTION, mealAddition = true)
        assertFalse(request(form).mealAddition)
        assertEquals("Solo corrección · sin hidratos", BolusLayout.carbsSummary(form))
        assertFalse(BolusLayout.carbsOpen(form))
    }

    @Test
    fun theHeaderOfTheMealCardSaysItIsAnAdditionAndTheCardStaysOpen() {
        assertEquals("A mano · 20 g · añadido", BolusLayout.carbsSummary(TestCalculationForm(carbs = "20", mealAddition = true)))
        val chosen = TestCalculationForm(carbsChoice = CarbsChoice.MEAL_SELECTION, mealAddition = true)
        assertEquals("De la comida elegida · añadido", BolusLayout.carbsSummary(chosen))
        assertTrue(BolusLayout.carbsOpen(chosen))
        assertFalse(BolusLayout.carbsOpen(chosen.copy(mealAddition = false)))
    }

    @Test
    fun theAuditRecordOfAnAdditionEndsWithItsBlockAndAnyOtherIsTheOneOfBefore() {
        val plain = request(TestCalculationForm(carbs = "20"))
        val plainText = CalculationAudit.record(plain, TestCalculation.calculate(plain), null, null).resultText
        assertTrue(plainText.startsWith("codec=${CalculationAudit.RESULT_CODEC}\n"))
        assertFalse(plainText.contains("meal_addition"))

        val added = request(TestCalculationForm(carbs = "20", mealAddition = true))
        val text = CalculationAudit.record(added, TestCalculation.calculate(added), null, null).resultText
        assertEquals("bolus-ai-next/calculation-audit-result/v8", CalculationAudit.RESULT_CODEC_MEAL_ADDITION)
        assertTrue(text.startsWith("codec=${CalculationAudit.RESULT_CODEC_MEAL_ADDITION}\n"))
        assertTrue(text.contains("warning=${MealAdditionRules.DECLARED}\n"))
        // Without a profile nothing is computed, so nothing was withheld: said as such, never as 0.
        assertTrue(text.endsWith("meal_addition.rule_set=${MealAdditionRules.ID}\nmeal_addition.validation=pending\n" +
            "meal_addition.withheld_correction_u=none\n"))
        assertTrue(text.contains("usable_for_treatment=false\n"))
    }

    @Test
    fun theResultSaysTheWithheldCorrectionOnceWithItsFigure() {
        val none = TestCalculation.calculate(request(TestCalculationForm(carbs = "20", mealAddition = true)))
        assertNull(TestCalculationText.mealAdditionLine(none))
        assertEquals("Corrección no sumada por ser un añadido a una comida: 1,25 U",
            TestCalculationText.mealAdditionLine(none.copy(mealAdditionWithheldCorrectionUnits = 1.25)))
        val shown = TestCalculationText.shownWarnings(listOf(MealAdditionRules.DECLARED, MealAdditionRules.CORRECTION_WITHHELD))
        assertEquals(listOf(MealAdditionRules.DECLARED), shown)
        assertEquals("Añadido a una comida que ya tiene su dosis (${MealAdditionRules.DECLARED})",
            TestCalculationText.warning(MealAdditionRules.DECLARED))
    }

    private val minute = 60_000L
    private fun ledger(vararg dosesAt: Long): LedgerRead = LedgerRead.Available(LedgerState(at - 24 * 60 * minute,
        dosesAt.mapIndexed { i, t -> DoseEvent.Dose("d$i", t, "test", "2", DoseOrigin.USER_NOTE, null) }, emptyList()))

    @Test
    fun aDoseNotedInTheLastNinetyMinutesSuggestsTheAdditionAndNothingElseDoes() {
        val form = TestCalculationForm()
        assertEquals(90 * minute, MealAdditionHint.WINDOW_MS)
        assertEquals(at - 5 * minute, MealAdditionHint.doseAt(at, ledger(at - 200 * minute, at - 5 * minute), form))
        assertEquals(at - 90 * minute, MealAdditionHint.doseAt(at, ledger(at - 90 * minute), form))
        assertEquals(at, MealAdditionHint.doseAt(at, ledger(at), form))
        // Older than the window, later than now, no dose, a ledger unread or unreadable: nothing is suggested.
        assertNull(MealAdditionHint.doseAt(at, ledger(at - 90 * minute - 1), form))
        assertNull(MealAdditionHint.doseAt(at, ledger(at + minute), form))
        assertNull(MealAdditionHint.doseAt(at, ledger(), form))
        assertNull(MealAdditionHint.doseAt(at, null, form))
        assertNull(MealAdditionHint.doseAt(at, LedgerRead.Failed("iob.history.unreadable"), form))
        // Already declared, or a correction bolus: nothing to suggest.
        assertNull(MealAdditionHint.doseAt(at, ledger(at - minute), form.copy(mealAddition = true)))
        assertNull(MealAdditionHint.doseAt(at, ledger(at - minute), form.copy(carbsChoice = CarbsChoice.CORRECTION)))
    }

    @Test
    fun theSuggestionNeverDeclaresTheAdditionByItself() {
        val request = TestCalculation.request(at, null, null, null, TestCalculationForm(carbs = "20"), ledger(at - minute))
        assertFalse(request.mealAddition)
        assertFalse(CandidateCodec.encode(request).contains("meal_addition"))
        assertEquals("Hay una dosis anotada a las 14:05. Si esto es lo que comes de más en esa comida, toca aquí para " +
            "marcarlo como añadido", BolusLayout.additionHint(14 * 60 + 5))
    }

    @Test
    fun theDetailsOfTheRoundingByTheArrowSayWhyItWasTheOrdinaryOne() {
        val none = TestCalculation.calculate(request(TestCalculationForm(carbs = "20", mealAddition = true)))
        val outcome = TrendRoundingOutcome(TrendRoundingCodes.MEAL_ADDITION, null, null, 0.5, 5.2, 5.0, null, 5.0)
        val lines = TrendRoundingText.detailLines(none.copy(trendRounding = outcome))
        assertEquals("Redondeo según la flecha: añadido a una comida, redondeo normal.", lines.first())
    }
}
