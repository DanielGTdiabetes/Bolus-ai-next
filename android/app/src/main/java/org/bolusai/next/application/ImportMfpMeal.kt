package org.bolusai.next.application

import org.bolusai.meals.DraftField
import org.bolusai.meals.MealContent
import org.bolusai.meals.MealFood
import org.bolusai.meals.MealFoods
import org.bolusai.meals.MealKind
import org.bolusai.meals.MealRead
import org.bolusai.meals.MealRecord
import org.bolusai.meals.MealSave
import org.bolusai.meals.NutritionBasis
import org.bolusai.meals.draftField
import org.bolusai.mfp.MfpAmount
import org.bolusai.mfp.MfpFood
import org.bolusai.mfp.MfpImportKind
import org.bolusai.mfp.MfpMeal
import org.bolusai.mfp.MfpNutrient
import java.time.Instant

/**
 * ADR 0032, second delivery: a MyFitnessPal meal becomes a reviewable meal draft. Nothing here calculates, selects a
 * meal for Bolo or sends anything: the user reviews, edits or discards the draft like any other.
 *
 * The draft identity is the MyFitnessPal identity (`mfp:<date>:<meal>`), so importing the same meal again always
 * reaches the same draft and a retry after an interrupted import cannot create a second one. The revision already
 * imported is the `mfp-revision=` line of the draft as it is saved now: since ADR 0034 only the current revision of a
 * meal is stored, so the line survives the user's own edits while the notes keep it. The meal store stays the only
 * source of truth.
 */
internal object MfpDraftImport {
    /** Line of the notes that states which MyFitnessPal revision a draft revision was imported from. */
    const val REVISION_MARKER = "mfp-revision="
    const val READ_AT_MARKER = "mfp-read-at="

    /** Display name of a MyFitnessPal food whose name is empty; a label, not a value. */
    const val UNNAMED_FOOD = "Alimento sin nombre"

    fun draftId(meal: MfpMeal): String = meal.id.text

    /**
     * Grams as a plain decimal without trailing zeros, the form the draft fields hold. An unknown nutrient is a missing
     * field, never `0` (AGENTS.md section 3).
     */
    fun field(amount: MfpAmount): DraftField = when (amount) {
        is MfpAmount.Unknown -> DraftField.Missing
        is MfpAmount.Known -> draftField(decimal(amount))
    }

    fun decimal(amount: MfpAmount.Known): String {
        val fraction = (amount.thousandths % 1000).toString().padStart(3, '0').trimEnd('0')
        val integer = (amount.thousandths / 1000).toString()
        return if (fraction.isEmpty()) integer else "$integer.$fraction"
    }

    /**
     * ADR 0043: the foods are the meal's own list, editable in its form, and the four totals are their sum, as
     * MyFitnessPal's. Calories are not part of a meal draft.
     */
    fun content(meal: MfpMeal, readAtEpochMs: Long): MealContent = MealFoods.withFoods(
        MealContent(
            name = draftField("MyFitnessPal · ${meal.name} · ${meal.id.text.removePrefix("mfp:").substringBefore(':')}"),
            notes = draftField(notes(meal, readAtEpochMs)),
            basis = NutritionBasis.TOTAL_GRAMS,
        ),
        meal.foods.map(::food),
    )

    fun food(food: MfpFood): MealFood = MealFood(
        name = draftField(oneLine(food.shortName).ifBlank { oneLine(food.name) }.ifBlank { UNNAMED_FOOD }),
        quantity = draftField(listOfNotNull(food.quantity, food.unit).joinToString(" ")),
        carbs = field(food.nutrients.carbohydrates),
        fat = field(food.nutrients.fat),
        protein = field(food.nutrients.protein),
        fiber = field(food.nutrients.fiber),
    )

    private fun oneLine(text: String) = text.replace('\n', ' ').replace('\r', ' ').trim()

    /**
     * Origin, identity, revision, reading instant and what MyFitnessPal leaves unknown and why. The foods are not
     * repeated here: they are the draft's own list (ADR 0043), so an edit never leaves a stale copy in the notes.
     */
    fun notes(meal: MfpMeal, readAtEpochMs: Long): String = buildList {
        add("Origen: MyFitnessPal (${meal.id.text}). Datos declarados por un tercero; revisar antes de usar.")
        add(REVISION_MARKER + meal.revision.sha256)
        add(READ_AT_MARKER + Instant.ofEpochMilli(readAtEpochMs).toString())
        MfpNutrient.entries.forEach { nutrient ->
            (meal.totals[nutrient] as? MfpAmount.Unknown)?.let { add("Sin dato: ${nutrient.column} (${it.reason.code})") }
        }
    }.joinToString("\n")

    /** The MyFitnessPal revision the saved draft states; `null` when its notes do not state a valid one. */
    fun storedRevision(record: MealRecord): String? =
        (record.content.notes as? DraftField.Entered)?.text?.lineSequence()
            ?.firstOrNull { it.startsWith(REVISION_MARKER) }?.removePrefix(REVISION_MARKER)
            ?.takeIf { sha -> sha.length == 64 && sha.all { it in '0'..'9' || it in 'a'..'f' } }
}

internal sealed interface MfpImportOutcome {
    /** A draft revision was saved. [kind] is never [MfpImportKind.IDENTICAL]. */
    data class Imported(val record: MealRecord, val kind: MfpImportKind) : MfpImportOutcome

    /** The same MyFitnessPal revision was already imported: nothing was written and the user's edits stay. */
    data class AlreadyImported(val record: MealRecord) : MfpImportOutcome

    /** Nothing was written. [code] is the stable code of the meal store. */
    data class Failed(val code: String) : MfpImportOutcome
}

/**
 * Imports one meal of a stable reading into its draft. Ports are functions so tests need no storage: [drafts] reads the
 * saved drafts (the current revision of each) and [save] is the usual compare-revision save.
 */
internal class ImportMfpMeal(
    private val drafts: () -> MealRead,
    private val save: (MealRecord) -> MealSave,
) {
    fun import(meal: MfpMeal, readAtEpochMs: Long): MfpImportOutcome {
        val id = MfpDraftImport.draftId(meal)
        val content = MfpDraftImport.content(meal, readAtEpochMs)
        val current = when (val read = drafts()) {
            is MealRead.Failed -> return MfpImportOutcome.Failed(read.reason.code)
            is MealRead.Loaded -> read.records.singleOrNull { it.id == id }
        }
        val (editor, kind) = when {
            current == null -> MealRecord(id, 0, MealKind.DRAFT, content) to MfpImportKind.NEW_MEAL
            MfpDraftImport.storedRevision(current) == meal.revision.sha256 ->
                return MfpImportOutcome.AlreadyImported(current)
            else -> current.copy(content = content, restoredFrom = null) to MfpImportKind.NEW_REVISION
        }
        return when (val saved = save(editor)) {
            is MealSave.Saved -> MfpImportOutcome.Imported(saved.record, kind)
            is MealSave.Failed -> MfpImportOutcome.Failed(saved.reason.code)
        }
    }
}
