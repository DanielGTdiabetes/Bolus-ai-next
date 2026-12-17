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
import org.bolusai.meals.MealRecord
import org.bolusai.meals.MealSelection
import org.bolusai.meals.NutritionBasis
import org.bolusai.meals.draftField
import org.bolusai.next.application.PendingImportedMeals
import org.bolusai.next.ui.PendingMealsText
import org.junit.Assert.assertEquals
import org.junit.Test

/** ADR 0108: the MyFitnessPal meals of today Bolo offers while they have something to dose. Synthetic data. */
class PendingImportedMealsTest {
    private val today = "2026-12-16"

    private fun meal(id: String = "mfp:$today:cena", carbs: String = "60", revision: Long = 1, fiber: String = "4",
                     name: String = "MyFitnessPal · Cena · $today") = MealRecord(id, revision, MealKind.DRAFT,
        MealContent(name = draftField(name), carbs = draftField(carbs), fat = DraftField.Entered("10"),
            protein = DraftField.Entered("20"), fiber = draftField(fiber), basis = NutritionBasis.TOTAL_GRAMS), null)

    private fun ledger(vararg doses: DoseEvent.Dose) = LedgerRead.Available(LedgerState(1L, doses.toList(), emptyList()))

    private fun dose(text: String? = null, fiber: Long = 4): DoseEvent.Dose {
        fun g(value: Long) = NutrientGrams.Known(value * 10)
        val all = MealNutrients(g(60), g(10), g(20), g(fiber))
        return DoseEvent.Dose("d1", 10, "test/synthetic", "6", DoseOrigin.USER_NOTE, null, calculatedUnitsText = "6",
            meal = MealLink("mfp:$today:cena", 1, text ?: CoverageRecordCodec.encode(
                CoverageRecord(all, MealNutrients.NONE, all, 6.0, 0.0, 0.5))))
    }

    private fun buttons(drafts: List<MealRecord>, doses: LedgerRead?, selection: MealSelection? = MealSelection.Missing) =
        PendingImportedMeals.of(drafts, today, selection, doses).map(PendingMealsText::button)

    @Test fun aMealWithoutADoseIsOfferedAndOneAlreadyDosedIsNot() {
        assertEquals(listOf("Usar Cena · 60 g de hidratos"), buttons(listOf(meal()), ledger()))
        assertEquals(emptyList<String>(), buttons(listOf(meal()), ledger(dose())))
    }

    @Test fun aMealThatGrewAfterItsDoseIsOfferedWithWhatIsNew() {
        assertEquals(listOf("Usar Cena · 12,5 g de hidratos nuevos"),
            buttons(listOf(meal(carbs = "72.5", revision = 2)), ledger(dose())))
    }

    @Test fun otherDaysOtherDraftsAndAnEmptyMealAreNotOffered() {
        val empty = MealRecord("mfp:$today:agua", 1, MealKind.DRAFT, MealContent(carbs = draftField("0"), fat = draftField("0"),
            protein = draftField("0"), basis = NutritionBasis.TOTAL_GRAMS), null)
        assertEquals(emptyList<String>(),
            buttons(listOf(meal(id = "mfp:2026-12-15:cena"), meal(id = "local-1"), empty), ledger()))
    }

    @Test fun theMealAlreadyChosenIsNotRepeatedUnlessItChangedSince() {
        val old = meal(); val new = meal(carbs = "70", revision = 2)
        assertEquals(emptyList<String>(), buttons(listOf(old), ledger(), MealSelection.Reviewed(old, old)))
        assertEquals(listOf("Usar Cena · 70 g de hidratos"), buttons(listOf(new), ledger(), MealSelection.Reviewed(old, new)))
    }

    @Test fun whatIsNotKnownIsSaidAndNeverHidesTheMeal() {
        assertEquals(listOf("Usar Cena · hidratos sin dato"), buttons(listOf(meal(carbs = "")), ledger()))
        val unknown = listOf("Usar Cena · no se sabe qué parte está ya cubierta")
        assertEquals(unknown, buttons(listOf(meal()), null))
        assertEquals(unknown, buttons(listOf(meal()), LedgerRead.Failed("x.y")))
        assertEquals(unknown, buttons(listOf(meal()), ledger(dose(text = "broken"))))
        // Fibre without data does not bring a dosed meal back.
        assertEquals(emptyList<String>(), buttons(listOf(meal(fiber = "")), ledger(dose(fiber = 0))))
    }

    @Test fun aNameWrittenByTheUserIsShownAsItIs() {
        assertEquals(listOf("Usar Pasta en casa · 60 g de hidratos"), buttons(listOf(meal(name = "Pasta en casa")), ledger()))
    }
}
