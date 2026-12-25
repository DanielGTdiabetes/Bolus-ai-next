package org.bolusai.plate

import org.bolusai.meals.DraftField
import org.bolusai.meals.MealFood
import org.bolusai.meals.draftField
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR 0121: the plate is what its events and the dose ledger say. */
class PlateTest {
    private fun food(name: String, carbs: String, fiber: String = "", fat: String = "", protein: String = "") =
        MealFood(draftField(name), carbs = draftField(carbs), fat = draftField(fat), protein = draftField(protein), fiber = draftField(fiber))

    private fun entry(id: String, food: MealFood, at: Long = 1) =
        PlateEntry(id, at, PlateOrigin.HAND, food, PlateAmount("100"))

    private fun added(id: String, carbs: String = "10", at: Long = 1) = PlateEvent.Added(entry(id, food(id, carbs), at))

    @Test fun theSameFoodCanBeAddedAgainAndThereIsNoLimit() {
        val events = (1..40).map { PlateEvent.Added(entry("e$it", food("Tomate", "2.5"))) }
        assertNull(PlateRules.defect(events))
        val open = checkNotNull(PlateRules.state(events, emptySet()).open)
        assertEquals(40, open.entries.size)
        assertEquals("100", PlateTotals.of(open.entries).carbs.total)
        assertEquals(PlateCodes.ALREADY_ADDED, PlateRules.defect(events, listOf(added("e1"))))
    }

    @Test fun aMissingNutrientMakesItsTotalUnknownAndNamesTheFood() {
        val totals = PlateTotals.of(listOf(entry("a", food("Arroz", "40", "1", "", "3")), entry("b", food("Pollo", "0", "", "4.5", "20"))))
        assertEquals(NutrientTotal("40", "40", emptyList()), totals.carbs)
        assertEquals(NutrientTotal(null, "1", listOf("Pollo")), totals.fiber)
        assertEquals(NutrientTotal(null, "4.5", listOf("Arroz")), totals.fat)
        assertEquals("23", totals.protein.total)
        assertEquals(NutrientTotal(null, null, listOf("Pan")), PlateTotals.of(listOf(entry("c", food("Pan", "")))).carbs)
    }

    /** The safety rule of ADR 0121: food with its dose noted is never offered for another dose. */
    @Test fun aDessertAfterTheDoseIsAPlateWithOnlyTheDessert() {
        val meal = listOf(added("rice", "60"), added("salad", "5"), PlateEvent.Used(2, "rice", 1),
            PlateEvent.Dosing(3, "rice", "dose-1", listOf("rice", "salad")))
        assertNull(PlateRules.state(meal, setOf("dose-1")).open)
        val state = PlateRules.state(meal + added("cake", "30"), setOf("dose-1"))
        val open = checkNotNull(state.open)
        assertEquals("cake", open.id)
        assertEquals("30", PlateTotals.of(open.entries).carbs.total)
        assertNull(open.usedRevision)
        assertEquals(mapOf("rice" to 3L), state.closed)
    }

    @Test fun aDessertBeforeTheDoseIsTheSamePlateAndItsDraftIsNoLongerCurrent() {
        val events = listOf(added("rice", "60"), PlateEvent.Used(2, "rice", 1))
        assertTrue(checkNotNull(PlateRules.state(events, emptySet()).open).draftCurrent)
        listOf(added("cake", "30"), PlateEvent.Corrected(3, "rice", food("rice", "30"), PlateAmount("50"))).forEach {
            val open = checkNotNull(PlateRules.state(events + it, emptySet()).open)
            assertEquals("rice", open.id)
            assertEquals(false, open.draftCurrent)
            assertEquals(1L, open.usedRevision)
        }
    }

    @Test fun aDoseThatWasNotStoredClosesNothingAndAnUnreadLedgerOffersNothingAgain() {
        val events = listOf(added("rice"), PlateEvent.Dosing(3, "rice", "dose-1", listOf("rice")))
        assertEquals("rice", PlateRules.state(events, emptySet()).open?.id)
        val unread = PlateRules.state(events, null)
        assertNull(unread.open)
        assertTrue(unread.unverified)
        assertEquals("rice", PlateRules.state(events.take(1), null).open?.id)
    }

    @Test fun onlyTheFoodOfTheDoseIsClosed() {
        val events = listOf(added("rice"), added("cake"), PlateEvent.Dosing(3, "rice", "d", listOf("rice")))
        assertEquals("cake", PlateRules.state(events, setOf("d")).open?.id)
    }

    @Test fun removingAndEmptyingLeaveNothingBehind() {
        assertNull(PlateRules.state(listOf(added("a"), PlateEvent.Removed(2, "a")), emptySet()).open)
        val events = listOf(added("a"), added("b"), PlateEvent.Emptied(2, "a"))
        assertNull(PlateRules.state(events, emptySet()).open)
        assertEquals("c", PlateRules.state(events + added("c"), emptySet()).open?.id)
        assertEquals(PlateCodes.ENTRY_UNKNOWN, PlateRules.defect(events, listOf(PlateEvent.Removed(3, "z"))))
    }

    @Test fun aPortionIsRoundedToTenthsHalvesUpAndUnknownStaysUnknown() {
        val portion = PlateMath.portion(food("Pan", "50.5", fat = "1"), "100", PlateAmount("45"))
        assertEquals(draftField("22.7"), portion.carbs) // 22.725
        assertEquals(draftField("0.5"), portion.fat) // 0.45
        assertEquals(DraftField.Missing, portion.fiber)
        assertEquals(draftField("45 g"), portion.quantity)
        assertEquals(draftField("20"), PlateMath.scale(draftField("30"), "100", "150"))
        listOf("0", "-1", "01", "1.0", "").forEach { assertFailsWith<IllegalArgumentException>(it) { PlateAmount(it) } }
    }

    @Test fun aDraftNamesItsPlate() {
        assertEquals("rice", PlateRules.plateOf(PlateRules.draftId("rice")))
        assertNull(PlateRules.plateOf("photo:1"))
        assertNull(PlateRules.plateOf(null))
    }
}
