package org.bolusai.next.mfp

import org.bolusai.meals.DraftField
import org.bolusai.meals.MealContent
import org.bolusai.meals.MealFailure
import org.bolusai.meals.MealFood
import org.bolusai.meals.MealFoods
import org.bolusai.meals.MealKind
import org.bolusai.meals.MealRead
import org.bolusai.meals.MealRecord
import org.bolusai.meals.MealSave
import org.bolusai.meals.NutritionBasis
import org.bolusai.meals.draftField
import org.bolusai.mfp.MfpAmount
import org.bolusai.mfp.MfpFoodRow
import org.bolusai.mfp.MfpImportKind
import org.bolusai.next.application.ImportMfpMeal
import org.bolusai.next.application.MfpDraftImport
import org.bolusai.next.application.MfpImportOutcome
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR 0032, second delivery: a diary meal becomes a draft; unknown stays missing and a re-import writes nothing. */
class ImportMfpMealTest {
    /**
     * In-memory drafts with the same rules as the device store: compare revision, idempotent retry and, since ADR 0034,
     * only the current revision of each draft kept. [saved] counts the revisions written.
     */
    private class Drafts {
        val revisions = mutableListOf<MealRecord>()
        var saved = 0
        var failRead: MealFailure? = null
        var failSave: MealFailure? = null

        fun read(): MealRead = failRead?.let { MealRead.Failed(it) } ?: MealRead.Loaded(revisions.toList())

        fun save(editor: MealRecord): MealSave {
            failSave?.let { return MealSave.Failed(it) }
            val previous = revisions.singleOrNull { it.id == editor.id }
            val next = editor.copy(revision = editor.revision + 1)
            return when {
                previous == next -> MealSave.Saved(previous)
                (previous?.revision ?: 0) != editor.revision -> MealSave.Failed(MealFailure.CONFLICT)
                else -> MealSave.Saved(next.also { revisions.remove(previous); revisions += it; saved++ })
            }
        }

        val import get() = ImportMfpMeal(::read, ::save)
    }

    private val readAt = 1_768_478_400_000 // 2026-01-15T12:00:00Z

    @Test fun newMealBecomesDraftWithItsIdentityTotalsAndProvenance() {
        val drafts = Drafts()
        val meal = MfpTestData.meal(MfpTestData.oats, MfpTestData.milk)

        val outcome = drafts.import.import(meal, readAt) as MfpImportOutcome.Imported

        assertEquals(MfpImportKind.NEW_MEAL, outcome.kind)
        val record = drafts.revisions.single()
        assertEquals(outcome.record, record)
        assertEquals("mfp:2026-01-15:breakfast", record.id)
        assertEquals(1L, record.revision)
        assertEquals(MealKind.DRAFT, record.kind)
        assertEquals(NutritionBasis.TOTAL_GRAMS, record.content.basis)
        assertEquals(draftField("36.6"), record.content.carbs)
        assertEquals(draftField("5.5"), record.content.fat)
        assertEquals(draftField("11.2"), record.content.protein)
        assertEquals(draftField("4"), record.content.fiber)
        val notes = (record.content.notes as DraftField.Entered).text.lines()
        assertTrue(notes[0].startsWith("Origen: MyFitnessPal (mfp:2026-01-15:breakfast)"))
        assertEquals("mfp-revision=${meal.revision.sha256}", notes[1])
        assertEquals("mfp-read-at=2026-01-15T12:00:00Z", notes[2])
        // ADR 0043: the foods are the draft's own editable list, not lines of the notes.
        assertTrue(notes.none { it.startsWith("- ") || it.startsWith("Alimentos") })
        assertEquals(MealFood(draftField("Synthetic oats"), draftField("40 g"), draftField("27"), draftField("2.5"),
            draftField("5"), draftField("4")), record.content.foods!!.first())
        assertEquals(2, record.content.foods!!.size)
        assertEquals(record.content, MealFoods.withFoods(record.content, record.content.foods!!))
        assertFalse(record.allowsCalculation || record.allowsTreatment)
    }

    @Test fun correctingTheFoodsKeepsTheRevisionSoTheSameReadingDoesNotUndoIt() {
        val drafts = Drafts()
        val meal = MfpTestData.meal(MfpTestData.oats, MfpTestData.milk)
        val imported = (drafts.import.import(meal, readAt) as MfpImportOutcome.Imported).record
        val corrected = imported.copy(content = MealFoods.withFoods(imported.content, imported.content.foods!!.drop(1)))
        val saved = drafts.save(corrected) as MealSave.Saved

        val again = drafts.import.import(meal, readAt)

        assertEquals(MfpImportOutcome.AlreadyImported(saved.record), again)
        assertEquals(draftField("9.6"), saved.record.content.carbs)
    }

    @Test fun everyKnownTotalIsAcceptedByTheDraftDecimalReader() {
        val record = (Drafts().import.import(MfpTestData.meal(MfpTestData.oats, MfpTestData.milk), readAt)
            as MfpImportOutcome.Imported).record
        listOf(record.content.carbs, record.content.fat, record.content.protein, record.content.fiber).forEach {
            assertTrue(DecimalInputs.parse((it as DraftField.Entered).text) is DecimalInput.Valid)
        }
    }

    @Test fun unknownNutrientIsMissingNeverZero() {
        val noFiber = MfpTestData.header.dropLast(1)
        val unreadable = MfpFoodRow("Synthetic bread, 1 slice", listOf("80", "n/a", "1", "3"))
        val record = (Drafts().import.import(MfpTestData.meal(unreadable, header = noFiber), readAt)
            as MfpImportOutcome.Imported).record

        assertEquals(DraftField.Missing, record.content.carbs)
        assertEquals(DraftField.Missing, record.content.fiber)
        assertEquals(draftField("1"), record.content.fat)
        assertTrue(record.content.hasMissingCaptureFields)
        val notes = (record.content.notes as DraftField.Entered).text
        assertTrue("Sin dato: carbohydrates (mfp.value.food_unknown)" in notes)
        assertTrue("Sin dato: fiber (mfp.value.column_absent)" in notes)
        assertEquals(DraftField.Missing, record.content.foods!!.single().carbs)
    }

    @Test fun aRealZeroIsKeptAsZero() {
        val zero = MfpFoodRow("Synthetic water, 1 glass", listOf("0", "0", "0", "0", "0"))
        val record = (Drafts().import.import(MfpTestData.meal(zero), readAt) as MfpImportOutcome.Imported).record
        assertEquals(draftField("0"), record.content.carbs)
    }

    @Test fun sameRevisionAgainWritesNothingEvenAtAnotherInstant() {
        val drafts = Drafts()
        val meal = MfpTestData.meal(MfpTestData.oats)
        drafts.import.import(meal, readAt)

        val again = drafts.import.import(meal, readAt + 60_000)

        assertEquals(MfpImportOutcome.AlreadyImported(drafts.revisions.single()), again)
        assertEquals(1, drafts.saved)
    }

    @Test fun editedMealBecomesTheNextRevisionOfTheSameDraft() {
        val drafts = Drafts()
        val first = MfpTestData.meal(MfpTestData.oats)
        val second = MfpTestData.meal(MfpTestData.oats, MfpTestData.milk)
        val imported = (drafts.import.import(first, readAt) as MfpImportOutcome.Imported).record
        assertEquals(draftField("27"), imported.content.carbs)

        val outcome = drafts.import.import(second, readAt + 1) as MfpImportOutcome.Imported

        assertEquals(MfpImportKind.NEW_REVISION, outcome.kind)
        assertEquals(listOf(2L), drafts.revisions.map { it.revision })
        assertEquals(listOf("mfp:2026-01-15:breakfast"), drafts.revisions.map { it.id })
        assertEquals(draftField("36.6"), drafts.revisions.single().content.carbs)
    }

    @Test fun theUsersOwnEditOfTheDraftIsNotOverwrittenByTheSameRevision() {
        val drafts = Drafts()
        val meal = MfpTestData.meal(MfpTestData.oats)
        val imported = (drafts.import.import(meal, readAt) as MfpImportOutcome.Imported).record
        drafts.save(imported.copy(content = imported.content.copy(carbs = draftField("30"))))

        val again = drafts.import.import(meal, readAt + 1)

        assertTrue(again is MfpImportOutcome.AlreadyImported)
        assertEquals(draftField("30"), drafts.revisions.single().content.carbs)
        assertEquals(2, drafts.saved)
    }

    @Test fun aMealThatGoesBackToAnEarlierContentIsImportedAgain() {
        val drafts = Drafts()
        val a = MfpTestData.meal(MfpTestData.oats)
        val b = MfpTestData.meal(MfpTestData.oats, MfpTestData.milk)
        drafts.import.import(a, readAt)
        drafts.import.import(b, readAt + 1)

        val back = drafts.import.import(a, readAt + 2) as MfpImportOutcome.Imported

        assertEquals(3L, back.record.revision)
        assertEquals(draftField("27"), back.record.content.carbs)
    }

    @Test fun aDraftWithoutMarkerIsNeverTreatedAsAlreadyImported() {
        val drafts = Drafts()
        drafts.revisions += MealRecord("mfp:2026-01-15:breakfast", 1, MealKind.DRAFT,
            MealContent(notes = draftField("mfp-revision=not-a-hash")))

        val outcome = drafts.import.import(MfpTestData.meal(MfpTestData.oats), readAt) as MfpImportOutcome.Imported

        assertEquals(MfpImportKind.NEW_REVISION, outcome.kind)
        assertEquals(2L, outcome.record.revision)
    }

    @Test fun storageFailuresAreReportedAndNothingIsWritten() {
        val meal = MfpTestData.meal(MfpTestData.oats)
        val unreadable = Drafts().apply { failRead = MealFailure.READ_FAILED }
        assertEquals(MfpImportOutcome.Failed("meal.storage.read_failed"), unreadable.import.import(meal, readAt))
        val unwritable = Drafts().apply { failSave = MealFailure.SAVE_FAILED }
        assertEquals(MfpImportOutcome.Failed("meal.storage.save_failed"), unwritable.import.import(meal, readAt))
        assertTrue(unreadable.revisions.isEmpty() && unwritable.revisions.isEmpty())
        assertEquals(0, unreadable.saved + unwritable.saved)
    }

    @Test fun decimalsDropTrailingZerosOnly() {
        assertEquals("12", MfpDraftImport.decimal(MfpAmount.Known(12_000)))
        assertEquals("12.5", MfpDraftImport.decimal(MfpAmount.Known(12_500)))
        assertEquals("0.005", MfpDraftImport.decimal(MfpAmount.Known(5)))
        assertEquals("100", MfpDraftImport.decimal(MfpAmount.Known(100_000)))
    }
}
