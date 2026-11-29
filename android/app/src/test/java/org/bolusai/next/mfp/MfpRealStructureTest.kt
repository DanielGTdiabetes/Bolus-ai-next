package org.bolusai.next.mfp

import org.bolusai.mfp.MfpAmount
import org.bolusai.mfp.MfpDate
import org.bolusai.mfp.MfpDiaryReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * ADR 0032, "Página real saneada". The resource is what the extraction script answers for the sanitized fixture of the
 * real diary page (`androidTest/assets/mfp/diary-real-structure-2026-11-29.html`): the structure is the one read on
 * 2026-11-29 from the page Next's own view had loaded, the content is synthetic. The address line is the one
 * MyFitnessPal leaves for today's diary, without `date=`. `MfpWebSessionDeviceTest` runs the script on the page itself
 * in the web view of the phone and expects the same reading.
 */
class MfpRealStructureTest {
    private val day = requireNotNull(MfpDate.parse("2015-11-29"))

    /** The lines as the view hands them back: one JSON string literal. */
    private fun answer(): String {
        val lines = requireNotNull(javaClass.getResourceAsStream("/mfp/diary-real-structure-2026-11-29.extract.txt"))
            .use { it.readBytes().toString(Charsets.UTF_8) }.replace("\r", "").trimEnd('\n')
        return "\"" + lines.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
    }

    @Test fun thePageOfTheRealStructureIsReadWhole() {
        val page = requireNotNull(MfpExtraction.decode(answer(), null))

        assertEquals("https://www.myfitnesspal.com/food/diary", page.finalUrl)
        assertFalse(page.challengeMarker || page.lockedDiaryMarker)
        assertEquals(listOf("2015-11-29"), page.declaredDates)
        assertNull(page.httpStatus)
        // Only the first meal header names the columns; the others carry the meal name alone.
        assertEquals(listOf(
            listOf("Breakfast", "Calories", "Carbs", "Fat", "Protein", "Fiber", "Sugar"),
            listOf("Lunch"), listOf("Dinner"), listOf("Snacks")), page.meals.map { meal -> meal.header.map { it.trim() } })
        assertEquals(listOf(4, 0, 0, 1), page.meals.map { it.foods.size })
        // Six nutrient cells and the empty text of the delete cell.
        assertEquals(listOf("250", "2", "16", "24", "4", "1", ""), page.meals[0].foods[0].cells)
    }

    @Test fun itsMealsGetTheColumnsOfTheFirstHeaderAndTheDayThePageDeclares() {
        val page = requireNotNull(MfpExtraction.decode(answer(), null))

        val diary = MfpTestData.interpreter.interpret(day, page) as MfpDiaryReading.Diary

        assertEquals(listOf("calories", "carbohydrates", "fat", "protein", "fiber", "sugar"), diary.columns)
        // Meals without food are left out; the address has no date, the page's own field attributes it to the day.
        assertEquals(listOf("mfp:2015-11-29:breakfast", "mfp:2015-11-29:snacks"), diary.meals.map { it.id.text })
        val breakfast = diary.meals[0]
        assertEquals(MfpAmount.Known(600_000), breakfast.totals.calories)
        assertEquals(MfpAmount.Known(11_000), breakfast.totals.carbohydrates)
        assertEquals(MfpAmount.Known(44_000), breakfast.totals.fat)
        assertEquals(MfpAmount.Known(42_000), breakfast.totals.protein)
        assertEquals(MfpAmount.Known(12_000), breakfast.totals.fiber)
        // A name may end in a comma after the unit, and may carry a percentage before the quantity.
        assertEquals(listOf("2" to "rebanadas", "30" to "ml", "50" to "grams", "60" to "gr"),
            breakfast.foods.map { it.quantity to it.unit })
        assertEquals("Prueba Marca - Bebida con sintético sin azúcares demos", breakfast.foods[1].shortName)
        assertEquals("Sintético - Preparado proteico 0% mat", breakfast.foods[3].shortName)
        val snacks = diary.meals[1]
        assertEquals(MfpAmount.Known(2_000), snacks.totals.carbohydrates)
        assertEquals(MfpAmount.Known(2_000), snacks.totals.fiber)
    }

    @Test fun anotherDayIsNotTakenForTheOneThePageDeclares() {
        val page = requireNotNull(MfpExtraction.decode(answer(), null))

        val other = MfpTestData.interpreter.interpret(requireNotNull(MfpDate.parse("2015-11-30")), page)

        assertEquals(MfpDiaryReading.Failed(org.bolusai.mfp.MfpFailure.DATE_NOT_CONFIRMED), other)
    }
}
