package org.bolusai.next

import org.bolusai.foods.FoodCatalog
import org.bolusai.meals.DraftField
import org.bolusai.meals.MealFood
import org.bolusai.meals.MealFoods
import org.bolusai.meals.MealRead
import org.bolusai.meals.MealRecord
import org.bolusai.meals.MealSave
import org.bolusai.meals.MealSelection
import org.bolusai.meals.NutritionBasis
import org.bolusai.next.application.CarbsChoice
import org.bolusai.next.application.PlateFoods
import org.bolusai.next.application.PlateMeal
import org.bolusai.next.application.PlateMealOutcome
import org.bolusai.next.application.SavePlateMeal
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.TestCalculationForm
import org.bolusai.next.plate.ClosablePlateStore
import org.bolusai.next.ui.PlateModel
import org.bolusai.next.ui.PlateText
import org.bolusai.plate.PlateAmount
import org.bolusai.plate.PlateAppend
import org.bolusai.plate.PlateEntry
import org.bolusai.plate.PlateEvent
import org.bolusai.plate.PlateOrigin
import org.bolusai.plate.PlateRead
import org.bolusai.plate.PlateRules
import org.bolusai.plate.PlateTotals
import org.bolusai.engine.candidate.Input
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** ADR 0121 in the app: from the foods added one by one to the one meal Bolo calculates with. Synthetic inputs only. */
class PlateMealTest {
    private class MemoryStore : ClosablePlateStore {
        val events = mutableListOf<PlateEvent>()
        var failure: String? = null
        override fun read(): PlateRead = PlateRead.Available(events.toList())
        override fun append(events: List<PlateEvent>): PlateAppend =
            (failure ?: PlateRules.defect(this.events, events))?.let(PlateAppend::Rejected)
                ?: PlateAppend.Appended.also { this.events += events }
        override fun close() = Unit
    }

    /** The draft store as the meal repository behaves: a save must name the current revision. */
    private class Drafts {
        val records = LinkedHashMap<String, MealRecord>()
        fun save(record: MealRecord): MealSave {
            check((records[record.id]?.revision ?: 0) == record.revision)
            return MealSave.Saved(record.copy(revision = record.revision + 1).also { records[record.id] = it })
        }
        val importer = SavePlateMeal({ MealRead.Loaded(records.values.toList()) }, ::save)
    }

    private val zone = ZoneId.of("Europe/Madrid")
    private val at = 1_791_793_800_000L
    private var now = at
    private var next = 0
    private val store = MemoryStore()
    private val doses = mutableSetOf<String>()
    private val model = PlateModel(store, { now }, { "f${++next}" }).apply { load { doses } }
    private val drafts = Drafts()

    private fun food(name: String, carbs: String, fiber: String = "", fat: String = "", protein: String = "") =
        (MealFoods.read(name, "", carbs, fat, protein, fiber) as org.bolusai.meals.MealFoodInput.Valid).food

    private fun weighed(name: String, per100: MealFood, grams: String) = PlateEntry(model.newId(), now, PlateOrigin.BARCODE,
        org.bolusai.plate.PlateMath.portion(per100, "100", PlateAmount(grams)), PlateAmount(grams), per100)

    private fun use(): MealRecord {
        val plate = requireNotNull(model.open)
        val record = (drafts.importer.save(plate, zone) as PlateMealOutcome.Ready).record
        assertTrue(model.used(plate.id, record.revision))
        return record
    }

    private fun bolusRequest(record: MealRecord) = TestCalculation.request(at, null,
        MealSelection.Reviewed(record, record), null, TestCalculationForm(carbsChoice = CarbsChoice.MEAL_SELECTION))

    @Test fun aSaladWeighedIngredientByIngredientReachesBoloAsOneMeal() {
        // Tomato twice: the same food can be added again.
        listOf("Tomate" to "120", "Lechuga" to "80", "Pepino" to "95", "Tomate" to "60").forEach { (name, grams) ->
            assertTrue(model.add(listOf(weighed(name, food(name, "3", "1", "0.2", "1"), grams))))
        }
        val plate = requireNotNull(model.open)
        // 3.6 + 2.4 + 2.9 + 1.8: every portion rounded to tenths, halves up, and then added.
        assertEquals("10.7", PlateTotals.of(plate.entries).carbs.total)
        val record = use()
        val foods = record.content.foods
        assertEquals(listOf("Tomate", "Lechuga", "Pepino", "Tomate"), foods!!.map { (it.name as DraftField.Entered).text })
        assertEquals(NutritionBasis.TOTAL_GRAMS, record.content.basis)
        assertEquals("10.7", (bolusRequest(record).carbs as Input.Provided).value.grams.text)
        assertFalse(TestCalculation.calculate(bolusRequest(record)).usableForTreatment)
    }

    @Test fun aNutrientOneFoodLacksIsUnknownInTheMeal() {
        model.add(listOf(PlateFoods.hand(model.newId(), now, food("Pan", "25", "1", "1", "4"))))
        model.add(listOf(PlateFoods.hand(model.newId(), now, food("Queso", "1", "", "9", "7"))))
        val record = use()
        assertEquals(DraftField.Missing, record.content.fiber)
        assertEquals(DraftField.Entered("26"), record.content.carbs)
        assertEquals("Fibra: sin dato en Queso · al menos 1 g", PlateText.others(PlateTotals.of(model.open!!.entries)).first().second)
    }

    @Test fun aDessertAfterTheDoseIsOnlyTheDessertAndTheAdditionIsNeverPreselected() {
        model.add(listOf(PlateFoods.hand(model.newId(), now, food("Pasta", "70"))))
        val main = use()
        val covering = requireNotNull(model.covering(main.id, manual = false))
        model.dosing("dose-1", model.open!!.id, covering)
        // Written before the dose: until the ledger has it, the food stays.
        assertEquals("70", PlateTotals.of(requireNotNull(model.open).entries).carbs.total)
        doses += "dose-1"
        model.load()
        assertNull(model.open)
        assertTrue(model.outOfStep(main.id))

        now += 20 * 60_000
        model.add(listOf(PlateFoods.hand(model.newId(), now, food("Helado", "24"))))
        val dessert = use()
        assertNotEquals(main.id, dessert.id)
        assertEquals("24", (bolusRequest(dessert).carbs as Input.Provided).value.grams.text)
        assertFalse(TestCalculationForm(carbsChoice = CarbsChoice.MEAL_SELECTION).mealAddition)
        assertFalse(bolusRequest(dessert).mealAddition)
        assertEquals(main, drafts.records[main.id])
    }

    @Test fun aDessertBeforeTheDoseUpdatesTheSameMealAndTheOldOneIsOutOfStep() {
        model.add(listOf(PlateFoods.hand(model.newId(), now, food("Pasta", "70"))))
        val before = use()
        assertFalse(model.outOfStep(before.id))
        model.add(listOf(PlateFoods.hand(model.newId(), now, food("Helado", "24"))))
        assertTrue(model.outOfStep(before.id))
        val after = use()
        assertEquals(before.id, after.id)
        assertEquals(DraftField.Entered("94"), after.content.carbs)
        assertFalse(model.outOfStep(after.id))
    }

    @Test fun aPlateChosenAgainInComidasStaysUntilThatPlateChanges() {
        model.add(listOf(PlateFoods.hand(model.newId(), now, food("Pasta", "70"))))
        val record = use()
        model.reusedPlateId = "f1"
        assertFalse(model.outOfStep(record.id))
        model.add(listOf(PlateFoods.hand(model.newId(), now, food("Helado", "24"))))
        assertTrue(model.outOfStep(record.id))
    }

    @Test fun whatWasCorrectedInComidasIsNotReplacedWithoutAsking() {
        model.add(listOf(PlateFoods.hand(model.newId(), now, food("Pasta", "70"))))
        val record = use()
        val edited = (drafts.save(record.copy(content = MealFoods.withFoods(record.content, listOf(food("Pasta", "65"))))) as MealSave.Saved).record
        // The same plate: the correction stays.
        assertEquals(PlateMealOutcome.Ready(edited), drafts.importer.save(model.open!!, zone))
        model.add(listOf(PlateFoods.hand(model.newId(), now, food("Helado", "24"))))
        assertEquals(PlateMealOutcome.ChangedInMeals, drafts.importer.save(model.open!!, zone))
        val replaced = (drafts.importer.save(model.open!!, zone, replaceChanged = true) as PlateMealOutcome.Ready).record
        assertEquals(DraftField.Entered("94"), replaced.content.carbs)
    }

    @Test fun aDoseClosesOnlyWhatItWasCalculatedWith() {
        model.add(listOf(PlateFoods.hand(model.newId(), now, food("Pasta", "70"))))
        assertNull("Not in Bolo yet", model.covering(PlateRules.draftId(model.open!!.id), manual = false))
        val record = use()
        val covering = model.covering(record.id, manual = false)
        assertEquals(listOf("f1"), covering)
        assertNull(model.covering("photo:other", manual = false))
        assertNull(model.covering(null, manual = true))
        model.handed = PlateModel.Handed("f1", model.open!!.entries, "70")
        assertEquals(listOf("f1"), model.covering(null, manual = true))
    }

    @Test fun aClosingThatCannotBeWrittenIsSaidAndDoesNotStopTheDose() {
        model.add(listOf(PlateFoods.hand(model.newId(), now, food("Pasta", "70"))))
        store.failure = "plate.storage.write_failed"
        model.dosing("dose-1", "f1", listOf("f1"))
        assertEquals("plate.storage.write_failed", model.notClosed)
        assertTrue(PlateText.notClosed(model.notClosed!!).startsWith("La dosis está anotada"))
    }

    @Test fun correctingTheGramsWorksThemOutFromTheSourceAndNeverFromARoundedPortion() {
        val beer = requireNotNull(FoodCatalog.find("Cerveza sin alcohol"))
        model.add(listOf(requireNotNull(PlateFoods.catalog(model.newId(), now, beer, "330"))))
        fun correct(grams: String): String {
            model.edit(model.open!!.entries.single())
            model.editText = grams
            assertTrue(model.saveEdit())
            return PlateTotals.of(model.open!!.entries).carbs.total!!
        }
        assertEquals("13.2", PlateTotals.of(model.open!!.entries).carbs.total)
        assertEquals("0.1", correct("3"))
        assertEquals("13.2", correct("330"))
        model.edit(model.open!!.entries.single())
        listOf("", "0", "-3", "abc").forEach { model.editText = it; assertFalse(it, model.saveEdit()); assertTrue(model.editInvalid) }
    }

    @Test fun onlyAPlateOfTheCatalogFillsTheManualCarbohydrates() {
        val beer = requireNotNull(FoodCatalog.find("Cerveza sin alcohol"))
        model.add(listOf(requireNotNull(PlateFoods.catalog(model.newId(), now, beer, "330"))))
        assertTrue(PlateMeal.fillsManual(model.open!!))
        model.add(listOf(PlateFoods.hand(model.newId(), now, food("Pan", "25"))))
        assertFalse(PlateMeal.fillsManual(model.open!!))
    }

    @Test fun aFoodByHandNeedsItsNameAndCarbohydrates() {
        model.hand = PlateModel.HandForm().apply { name = "Pan" }
        assertFalse(model.addHand())
        assertEquals(PlateText.HAND_CARBS_MISSING, model.handError)
        model.hand!!.carbs = "-2"
        assertFalse(model.addHand())
        assertEquals(PlateText.HAND_INVALID, model.handError)
        model.hand!!.carbs = "25,5"
        assertTrue(model.addHand())
        assertNull(model.hand)
        assertEquals("25.5", PlateTotals.of(model.open!!.entries).carbs.total)
    }
}
