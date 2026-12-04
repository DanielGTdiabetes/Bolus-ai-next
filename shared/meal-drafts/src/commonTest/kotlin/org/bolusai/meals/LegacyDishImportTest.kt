package org.bolusai.meals

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Synthetic dishes only: no real dish of bolus_ai is part of the repository (ADR 0041). */
class LegacyDishImportTest {
    private val sha = "0123456789abcdef0123456789abcdef01234567"
    private val header = "format=bolus-ai-dishes/1\nlegacy_sha=$sha\nexported_at=2026-12-04T10:00:00Z"

    private fun file(vararg dishes: String) = (listOf(header) + dishes).joinToString("\n\n") + "\n"

    private fun parsed(text: String) = assertIs<LegacyDishFile.Parse.Parsed>(LegacyDishFile.parse(text))
    private fun rejected(text: String) = assertIs<LegacyDishFile.Parse.Rejected>(LegacyDishFile.parse(text))

    private class Memory : MealRepository {
        val records = mutableMapOf<String, MealRecord>()
        var failSaves = false
        override fun read(kind: MealKind) = MealRead.Loaded(records.values.filter { it.kind == kind })
        override fun save(editor: MealRecord): MealSave {
            if (failSaves) return MealSave.Failed(MealFailure.SAVE_FAILED)
            val old = records[editor.id]
            val next = editor.copy(revision = editor.revision + 1)
            if (old == next) return MealSave.Saved(old)
            if ((old?.revision ?: 0) != editor.revision) return MealSave.Failed(MealFailure.CONFLICT)
            records[editor.id] = next
            return MealSave.Saved(next)
        }
    }

    @Test
    fun storedValuesAreKeptAsTextAndZeroStaysZero() {
        val result = parsed(file("legacy_id=a1\nname=  Plato de prueba \ncarbs=19.3\nfat=0\nprotein=20\nfiber=13.8\nnotes="))
        assertEquals(sha, result.legacySha)
        val dish = result.dishes.single()
        assertEquals("bolus_ai:a1", dish.mealId)
        assertEquals(DraftField.Entered("Plato de prueba"), dish.content.name)
        assertEquals(DraftField.Entered("19.3"), dish.content.carbs)
        assertEquals(DraftField.Entered("0"), dish.content.fat)
        assertEquals(DraftField.Entered("20"), dish.content.protein)
        assertEquals(DraftField.Entered("13.8"), dish.content.fiber)
        assertEquals(DraftField.Missing, dish.content.notes)
        assertEquals(NutritionBasis.TOTAL_GRAMS, dish.content.basis)
        assertEquals(MealKind.DISH, dish.record().kind)
        assertEquals(0L, dish.record().revision)
    }

    @Test
    fun anAmountBolusAiDidNotStoreIsMissingNeverZero() {
        val dish = parsed(file("legacy_id=a1\nname=Plato\ncarbs=30\nnotes=x")).dishes.single()
        assertEquals(DraftField.Missing, dish.content.fat)
        assertEquals(DraftField.Missing, dish.content.protein)
        assertEquals(DraftField.Missing, dish.content.fiber)
        assertTrue(dish.content.hasMissingCaptureFields)
    }

    @Test
    fun notesKeepEscapedLineBreaksAndBackslashes() {
        val notes = "línea 1\nruta C:\\x"
        val dish = parsed(file("legacy_id=a1\nname=P\ncarbs=1\nnotes=${LegacyDishFile.escape(notes)}")).dishes.single()
        assertEquals(DraftField.Entered(notes), dish.content.notes)
    }

    @Test
    fun windowsLineEndingsAndBomAreAccepted() {
        val text = "\uFEFF" + file("legacy_id=a1\nname=P\ncarbs=1").replace("\n", "\r\n")
        assertEquals(1, parsed(text).dishes.size)
    }

    @Test
    fun anyInvalidDishRejectsTheWholeFile() {
        assertEquals("dish_import.invalid_number", rejected(file("legacy_id=a\nname=P\ncarbs=1", "legacy_id=b\nname=Q\ncarbs=1,5")).code)
        assertEquals("dish_import.invalid_number", rejected(file("legacy_id=a\nname=P\ncarbs=-1")).code)
        assertEquals("dish_import.invalid_number", rejected(file("legacy_id=a\nname=P\ncarbs=1e-05")).code)
        assertEquals("dish_import.missing_name", rejected(file("legacy_id=a\nname= \ncarbs=1")).code)
        assertEquals("dish_import.missing_id", rejected(file("name=P\ncarbs=1")).code)
        assertEquals("dish_import.repeated_dish", rejected(file("legacy_id=a\nname=P", "legacy_id=a\nname=Q")).code)
        assertEquals("dish_import.unknown_key", rejected(file("legacy_id=a\nname=P\nsugar=1")).code)
        assertEquals("dish_import.repeated_key", rejected(file("legacy_id=a\nname=P\nname=Q")).code)
        assertEquals("dish_import.malformed_line", rejected(file("legacy_id=a\nname=P\ncarbs")).code)
        assertEquals("dish_import.bad_escape", rejected(file("legacy_id=a\nname=P\\t")).code)
    }

    @Test
    fun headerIsRequired() {
        assertEquals("dish_import.empty", rejected("\n\n").code)
        assertEquals("dish_import.unknown_format", rejected("format=other\nlegacy_sha=$sha\n\nlegacy_id=a\nname=P").code)
        assertEquals("dish_import.missing_legacy_sha", rejected("format=bolus-ai-dishes/1\n\nlegacy_id=a\nname=P").code)
        assertEquals("dish_import.no_dishes", rejected(header).code)
    }

    @Test
    fun importAddsEachDishOnceAndNeverOverwrites() {
        val memory = Memory()
        val import = ImportLegacyDishes(memory::save) { memory.read(MealKind.DISH) }
        val dishes = parsed(file("legacy_id=a\nname=P\ncarbs=10", "legacy_id=b\nname=Q\ncarbs=20"))

        assertEquals(DishImportReport(2, 0, emptyList()), import.run(dishes))
        assertEquals(setOf("bolus_ai:a", "bolus_ai:b"), memory.records.keys)

        // The user edits one dish in Next; importing again leaves both as they are.
        val edited = memory.records.getValue("bolus_ai:a")
        memory.save(edited.copy(content = edited.content.copy(carbs = DraftField.Entered("12"))))
        assertEquals(DishImportReport(0, 2, emptyList()), import.run(dishes))
        assertEquals(DraftField.Entered("12"), memory.records.getValue("bolus_ai:a").content.carbs)
        assertEquals(2L, memory.records.getValue("bolus_ai:a").revision)
    }

    @Test
    fun aConflictWithoutAPriorReadCountsAsPresentAndAFailureIsReported() {
        val memory = Memory()
        val dishes = parsed(file("legacy_id=a\nname=P\ncarbs=10"))
        ImportLegacyDishes(memory::save) { MealRead.Loaded(emptyList()) }.run(dishes)
        val edited = memory.records.getValue("bolus_ai:a")
        memory.save(edited.copy(content = edited.content.copy(carbs = DraftField.Entered("11"))))
        assertEquals(DishImportReport(0, 1, emptyList()),
            ImportLegacyDishes(memory::save) { MealRead.Failed(MealFailure.READ_FAILED) }.run(dishes))

        val failing = Memory().apply { failSaves = true }
        assertEquals(DishImportReport(0, 0, listOf(MealFailure.SAVE_FAILED)),
            ImportLegacyDishes(failing::save) { failing.read(MealKind.DISH) }.run(dishes))
    }
}
