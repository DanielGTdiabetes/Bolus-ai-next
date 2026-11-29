package org.bolusai.meals

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MealDraftsTest {
    private class MemoryRepository : MealRepository {
        val records = mutableMapOf<String, MealRecord>()
        var fail = false
        override fun read(kind: MealKind): MealRead =
            if (fail) MealRead.Failed(MealFailure.READ_FAILED)
            else MealRead.Loaded(records.values.filter { it.kind == kind })

        override fun save(editor: MealRecord): MealSave {
            if (fail) return MealSave.Failed(MealFailure.SAVE_FAILED)
            val old = records[editor.id]
            val next = editor.copy(revision = editor.revision + 1)
            if (old == next) return MealSave.Saved(old)
            if ((old?.revision ?: 0) != editor.revision) return MealSave.Failed(MealFailure.CONFLICT)
            return MealSave.Saved(next).also {
                records[editor.id] = it.record
            }
        }
    }

    @Test fun missingAndExplicitZeroRemainDifferentAndCalculationIsAlwaysBlocked() {
        val repository = MemoryRepository()
        val meals = MealDrafts(repository, MealIds { "draft-1" })
        val editor = meals.new(MealKind.DRAFT).copy(content = MealContent(
            carbs = draftField("0"), fat = draftField(""), basis = NutritionBasis.TOTAL_GRAMS))

        val saved = assertIs<MealSave.Saved>(meals.save(editor)).record

        assertEquals(DraftField.Entered("0"), saved.content.carbs)
        assertEquals(DraftField.Missing, saved.content.fat)
        assertTrue(saved.content.hasMissingCaptureFields)
        assertFalse(saved.allowsCalculation)
        assertFalse(saved.allowsTreatment)
        assertEquals("meal.draft.not_clinically_validated", saved.clinicalBlockCode)
    }

    @Test fun copyingDishMakesIndependentDraftWithStableSourceRevision() {
        var number = 0
        val meals = MealDrafts(MemoryRepository(), MealIds { "id-${++number}" })
        val dish = MealRecord("dish", 3, MealKind.DISH,
            MealContent(name = draftField("Plato sintético")))

        val draft = meals.copyDish(dish)

        assertEquals(MealKind.DRAFT, draft.kind)
        assertEquals(DishReference("dish", 3), draft.copiedFrom)
        assertEquals(dish.content, draft.content)
        assertNotEquals(dish.id, draft.id)
        assertEquals(0, draft.revision)
    }

    @Test fun failuresAndRevisionConflictsAreNotReportedAsSaved() {
        val repository = MemoryRepository()
        val meals = MealDrafts(repository, MealIds { "draft" })
        val editor = meals.new(MealKind.DRAFT)
        repository.fail = true
        assertEquals(MealFailure.SAVE_FAILED, assertIs<MealSave.Failed>(meals.save(editor)).reason)
        repository.fail = false
        val saved = assertIs<MealSave.Saved>(meals.save(editor)).record
        assertEquals(saved, assertIs<MealSave.Saved>(meals.save(editor)).record)
        assertEquals(MealFailure.CONFLICT, assertIs<MealSave.Failed>(
            meals.save(editor.copy(content = MealContent(name = draftField("otro"))))).reason)
        assertEquals(1, saved.revision)
    }

    @Test fun missingCaptureFieldsAreNamedInFormOrderAndNotesAreOptional() {
        assertEquals(MealCaptureField.entries, MealContent().missingCaptureFields)
        val complete = MealContent(draftField("Plato"), draftField("0"), draftField("1"), draftField("2"),
            draftField("3"), basis = NutritionBasis.TOTAL_GRAMS)
        assertEquals(emptyList(), complete.missingCaptureFields)
        assertFalse(complete.hasMissingCaptureFields)
        assertEquals(listOf(MealCaptureField.FIBER), complete.copy(fiber = draftField(" ")).missingCaptureFields)
        assertEquals(listOf(MealCaptureField.BASIS), complete.copy(basis = NutritionBasis.UNSPECIFIED).missingCaptureFields)
    }

    @Test fun formChangesReturnToTheOpenedRecordAndNeverCarryLegacyProvenance() {
        val meals = MealDrafts(MemoryRepository(), MealIds { "unused" })
        // A revision saved from a restoration before ADR 0034 keeps its legacy provenance only while untouched.
        val legacy = MealRecord("legacy", 4, MealKind.DRAFT, MealContent(carbs = draftField("0")),
            DishReference("dish", 2), restoredFrom = 2)
        val changed = MealContent(name = draftField("cambio"))
        val edited = meals.change(legacy, changed, legacy)
        assertNull(edited.restoredFrom)
        assertEquals(DishReference("dish", 2), edited.copiedFrom)
        assertEquals(legacy, meals.change(edited, legacy.content, legacy))
        // A new form returns to its untouched state, so it is not dirty.
        val fresh = meals.new(MealKind.DISH)
        val typed = meals.change(fresh, changed, fresh)
        assertNotEquals(fresh, typed)
        assertEquals(fresh, meals.change(typed, MealContent(), fresh))
        assertNull(meals.change(fresh, changed, null).restoredFrom)
    }

    @Test fun legacyProvenanceInvariantsStillFailClosed() {
        assertFailsWith<IllegalArgumentException> { MealRecord("a", 1, MealKind.DRAFT, MealContent(), restoredFrom = 1) }
        assertFailsWith<IllegalArgumentException> { MealRecord("a", 2, MealKind.DRAFT, MealContent(), restoredFrom = 0) }
        assertFalse(MealRecord("a", 2, MealKind.DRAFT, MealContent(), restoredFrom = 1).hasValidSavedProvenance)
        assertTrue(MealRecord("a", 3, MealKind.DRAFT, MealContent(), restoredFrom = 1).hasValidSavedProvenance)
    }
}
