package org.bolusai.next.mealphoto

import org.bolusai.mealphoto.EstimateProvenance
import org.bolusai.mealphoto.EstimateProvider
import org.bolusai.mealphoto.EstimatedFood
import org.bolusai.mealphoto.Grams
import org.bolusai.mealphoto.MealPhotoEstimate
import org.bolusai.mealphoto.ReferenceConfidence
import org.bolusai.mealphoto.ReferenceKind
import org.bolusai.mealphoto.SizeReference
import org.bolusai.meals.DraftField
import org.bolusai.meals.MealFailure
import org.bolusai.meals.MealKind
import org.bolusai.meals.MealRead
import org.bolusai.meals.MealRecord
import org.bolusai.meals.MealSave
import org.bolusai.meals.NutritionBasis
import org.bolusai.meals.draftField
import org.bolusai.next.application.ImportPhotoEstimate
import org.bolusai.next.application.PhotoDraftImport
import org.bolusai.next.application.PhotoImportOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** ADR 0062: an accepted estimate becomes one reviewable draft with its provenance; unknown stays missing, never 0. */
class ImportPhotoEstimateTest {
    private class Drafts {
        val records = mutableListOf<MealRecord>()
        var failRead: MealFailure? = null
        var failSave: MealFailure? = null

        fun read(): MealRead = failRead?.let { MealRead.Failed(it) } ?: MealRead.Loaded(records.toList())

        fun save(editor: MealRecord): MealSave {
            failSave?.let { return MealSave.Failed(it) }
            return MealSave.Saved(editor.copy(revision = editor.revision + 1).also { records += it })
        }

        val import get() = ImportPhotoEstimate(::read, ::save)
    }

    private val at = 1_796_472_000_000 // 2026-12-05T12:00:00Z

    private fun estimate(reference: SizeReference) = MealPhotoEstimate(
        listOf(
            EstimatedFood("Arroz blanco", "1 taza", Grams.Known("45"), Grams.Known("0.6"), Grams.Unknown, Grams.Known("4")),
            EstimatedFood("Pollo", "", Grams.Known("0"), Grams.Unknown, Grams.Known("6.5"), Grams.Unknown),
        ),
        reference,
        EstimateProvenance(EstimateProvider.ANTHROPIC, "claude-opus-5-5", null, "meal-photo-prompt-v1"),
    )

    private val pen = SizeReference(ReferenceKind.INSULIN_PEN, ReferenceConfidence.MEDIUM, true)

    @Test fun anEstimateBecomesADraftWithFoodsTotalsAndProvenance() {
        val drafts = Drafts()
        val outcome = drafts.import.import("e1", estimate(pen), at, ZoneOffset.UTC)

        val record = (outcome as PhotoImportOutcome.Imported).record
        assertEquals("photo:e1", record.id)
        assertEquals(MealKind.DRAFT, record.kind)
        val content = record.content
        assertEquals(draftField("Foto · Anthropic · 2026-12-05 12:00"), content.name)
        assertEquals(NutritionBasis.TOTAL_GRAMS, content.basis)
        assertEquals(draftField("45"), content.carbs)
        assertEquals("an unknown nutrient of any food leaves the total unknown", DraftField.Missing, content.fat)
        assertEquals(DraftField.Missing, content.foods!![0].fat)
        assertEquals(draftField("0.6"), content.foods!![0].fiber)
        val notes = (content.notes as DraftField.Entered).text
        listOf("Anthropic (claude-opus-5-5)", "Referencia de tamaño: pluma de insulina (confianza media, pluma entera a la vista)",
            PhotoDraftImport.PROVIDER_MARKER + "anthropic", PhotoDraftImport.MODEL_MARKER + "claude-opus-5-5",
            PhotoDraftImport.PROMPT_MARKER + "meal-photo-prompt-v1", PhotoDraftImport.REFERENCE_MARKER + "insulin_pen",
            PhotoDraftImport.ESTIMATED_AT_MARKER + "2026-12-05T12:00:00Z")
            .forEach { assertTrue(it, notes.contains(it)) }
    }

    @Test fun withoutAReferenceTheNotesSaySoAndAnUnsaidReferenceIsUnknown() {
        val none = Drafts().import.import("e2", estimate(SizeReference(ReferenceKind.NONE, null, null)), at, ZoneOffset.UTC)
        val unknown = Drafts().import.import("e3", estimate(SizeReference.Unknown), at, ZoneOffset.UTC)
        fun notes(outcome: PhotoImportOutcome) =
            ((outcome as PhotoImportOutcome.Imported).record.content.notes as DraftField.Entered).text
        assertTrue(notes(none).contains("Referencia de tamaño: ninguna"))
        assertTrue(notes(none).contains(PhotoDraftImport.REFERENCE_MARKER + "none"))
        assertTrue(notes(unknown).contains("Referencia de tamaño: el modelo no lo indica"))
        assertTrue(notes(unknown).contains(PhotoDraftImport.REFERENCE_MARKER + "unknown"))
    }

    @Test fun theNoteSentWithThePhotoIsKeptOnOneLineInTheNotes() {
        fun notes(note: String?) = ((Drafts().import.import("e4", estimate(pen), at, ZoneOffset.UTC, note)
            as PhotoImportOutcome.Imported).record.content.notes as DraftField.Entered).text
        assertTrue(notes("Lentejas con chorizo,\nsin pan").contains(PhotoDraftImport.NOTE_PREFIX + "Lentejas con chorizo, sin pan"))
        assertTrue(!notes(null).contains(PhotoDraftImport.NOTE_PREFIX))
        assertTrue(!notes("  ").contains(PhotoDraftImport.NOTE_PREFIX))
    }

    @Test fun theSameAnswerTwiceReachesTheSameDraftAndWritesOnce() {
        val drafts = Drafts()
        drafts.import.import("e1", estimate(pen), at, ZoneOffset.UTC)
        val again = drafts.import.import("e1", estimate(pen), at, ZoneOffset.UTC)
        assertTrue(again is PhotoImportOutcome.AlreadyImported)
        assertEquals(1, drafts.records.size)
    }

    @Test fun useInBolusTakesTheSavedDraftAndNothingWhenTheImportFailed() {
        val drafts = Drafts()
        val first = drafts.import.import("e1", estimate(pen), at, ZoneOffset.UTC)
        val saved = (first as PhotoImportOutcome.Imported).record
        assertTrue(saved.revision > 0)
        assertEquals(saved, first.forBolus())
        // The same answer again: the draft as it is saved now, never a second one.
        assertEquals(drafts.records.single(), drafts.import.import("e1", estimate(pen), at, ZoneOffset.UTC).forBolus())
        // A failed import selects nothing, so Bolo keeps the meal it had.
        val failing = Drafts().apply { failSave = MealFailure.SAVE_FAILED }
        assertEquals(null, failing.import.import("e1", estimate(pen), at, ZoneOffset.UTC).forBolus())
    }

    @Test fun storageFailuresWriteNothingAndKeepTheirCode() {
        val drafts = Drafts().apply { failRead = MealFailure.CORRUPT_STORAGE }
        assertEquals(PhotoImportOutcome.Failed("meal.storage.corrupt"), drafts.import.import("e1", estimate(pen), at, ZoneOffset.UTC))
        val saving = Drafts().apply { failSave = MealFailure.SAVE_FAILED }
        assertEquals(PhotoImportOutcome.Failed("meal.storage.save_failed"), saving.import.import("e1", estimate(pen), at, ZoneOffset.UTC))
        assertTrue(drafts.records.isEmpty() && saving.records.isEmpty())
    }
}
