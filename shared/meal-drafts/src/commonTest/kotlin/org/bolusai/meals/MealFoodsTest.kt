package org.bolusai.meals

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/** ADR 0043: the foods of a meal, their totals, the food form and the storage text. Synthetic values only. */
class MealFoodsTest {
    private fun food(name: String, carbs: String = "", fat: String = "", protein: String = "", fiber: String = "",
                     quantity: String = "") =
        MealFood(draftField(name), draftField(quantity), draftField(carbs), draftField(fat), draftField(protein),
            draftField(fiber))

    @Test fun totalsAreTheExactSumOfTheFoods() {
        val content = MealFoods.withFoods(MealContent(name = draftField("Comida")), listOf(
            food("a", "27", "2.5", "5", "4"), food("b", "9.6", "3", "6.2", "0"), food("c", "0.125", "0", "0", "0")))
        assertEquals(draftField("36.725"), content.carbs)
        assertEquals(draftField("5.5"), content.fat)
        assertEquals(draftField("11.2"), content.protein)
        assertEquals(draftField("4"), content.fiber)
        assertEquals(draftField("Comida"), content.name)
    }

    @Test fun aFoodWithoutAnAmountLeavesThatTotalUnknownNeverAPartialSum() {
        val content = MealFoods.withFoods(MealContent(), listOf(food("a", "20", "1", "2", "3"), food("b", "10")))
        assertEquals(draftField("30"), content.carbs)
        assertEquals(DraftField.Missing, content.fat)
        assertEquals(DraftField.Missing, content.protein)
        assertEquals(DraftField.Missing, content.fiber)
    }

    @Test fun aMealWithoutFoodsHasNoTotalsNotZero() {
        val content = MealFoods.withFoods(MealContent(carbs = draftField("50")), emptyList())
        assertEquals(emptyList(), content.foods)
        assertEquals(DraftField.Missing, content.carbs)
    }

    @Test fun aRealZeroIsAKnownZero() {
        assertEquals(draftField("0"), MealFoods.total(listOf(draftField("0"), draftField("0"))))
    }

    @Test fun unreadableStoredTextIsNeverSummed() {
        assertEquals(DraftField.Missing, MealFoods.total(listOf(draftField("10"), draftField("1,5"))))
        assertEquals(DraftField.Missing, MealFoods.total(listOf(draftField("-2"))))
    }

    @Test fun theFormKeepsCanonicalAmountsAndBlankIsUnknown() {
        val input = assertIs<MealFoodInput.Valid>(MealFoods.read(" Pan ", "1 rebanada", "12,50", "", "0", "1.5"))
        assertEquals(food("Pan", "12.5", "", "0", "1.5", "1 rebanada"), input.food)
    }

    @Test fun theFormNamesEveryFieldToCorrect() {
        val input = assertIs<MealFoodInput.Invalid>(MealFoods.read(" ", "", "1.000", "x", "-1", "2"))
        assertEquals(listOf(MealFoodProblem.NAME_MISSING, MealFoodProblem.CARBS_INVALID, MealFoodProblem.FAT_INVALID,
            MealFoodProblem.PROTEIN_INVALID), input.problems)
    }

    @Test fun anImportedAmountLeftUntouchedIsKeptButTheSameTextTypedIsAmbiguous() {
        val imported = food("Arroz", "12.125", "1.5", quantity = "100 g")
        val kept = assertIs<MealFoodInput.Valid>(MealFoods.read("Arroz", "150 g", "12.125", "1.5", "", "", imported))
        assertEquals(imported.copy(quantity = draftField("150 g")), kept.food)
        val typed = assertIs<MealFoodInput.Invalid>(MealFoods.read("Arroz", "", "12.125", "", "", ""))
        assertEquals(listOf(MealFoodProblem.CARBS_INVALID), typed.problems)
        val changed = assertIs<MealFoodInput.Invalid>(MealFoods.read("Arroz", "", "13.125", "", "", "", imported))
        assertEquals(listOf(MealFoodProblem.CARBS_INVALID), changed.problems)
    }

    @Test fun storageTextRoundTripsEveryCharacter() {
        val foods = listOf(food("Tab\there\\ and\nline\rx", "12.5", quantity = "1 \\t"), food("b"))
        val text = MealFoods.encode(foods)
        assertEquals(MealFoods.FORMAT, text.lines().first())
        assertEquals(3, text.lines().size)
        assertEquals(foods, MealFoods.decode(text))
        assertEquals(emptyList(), MealFoods.decode(MealFoods.encode(emptyList())))
    }

    @Test fun storageTextFromAnotherFormatOrMalformedIsRejected() {
        assertFailsWith<IllegalArgumentException> { MealFoods.decode("meal-foods-v2\na\t\t\t\t\t") }
        assertFailsWith<IllegalArgumentException> { MealFoods.decode("${MealFoods.FORMAT}\na\t1") }
        assertFailsWith<IllegalArgumentException> { MealFoods.decode("${MealFoods.FORMAT}\n\t\t\t\t\t") }
        assertFailsWith<IllegalArgumentException> { MealFoods.decode("${MealFoods.FORMAT}\na\\x\t\t\t\t\t") }
    }

    @Test fun aMealOfTotalsHasNoFoods() {
        assertEquals(null, MealContent(carbs = draftField("40")).foods)
    }
}
