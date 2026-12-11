package org.bolusai.next.application

import org.bolusai.mealphoto.EstimatedFood
import org.bolusai.mealphoto.Grams
import org.bolusai.mealphoto.MealPhotoEstimate
import org.bolusai.mealphoto.ReferenceKind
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
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * ADR 0062: an estimate from a photo of the plate becomes a meal draft the user reviews in Comidas, like a meal read
 * from MyFitnessPal. Nothing here calculates or sends anything, and nothing here selects the meal for Bolo: «Usar en
 * el bolo» of Escanear selects the saved draft afterwards ([PhotoImportOutcome.forBolus], ADR 0062 §6, 2026-12-11).
 * The notes say where the values come from (provider, model, prompt version) and which size reference the model says it used; a nutrient the
 * model did not give stays a missing field, never `0` (AGENTS.md section 3).
 *
 * The draft identity is `photo:<estimate id>`, an identity made once for each accepted answer, so pressing
 * «Pasar a borrador» twice for the same answer reaches the same draft and never makes a second one.
 */
internal object PhotoDraftImport {
    const val ID_PREFIX = "photo:"
    const val PROVIDER_MARKER = "photo-provider="
    const val MODEL_MARKER = "photo-model="
    const val PROMPT_MARKER = "photo-prompt="
    const val REFERENCE_MARKER = "photo-reference="
    const val ESTIMATED_AT_MARKER = "photo-estimated-at="
    private val DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    fun draftId(estimateId: String): String = ID_PREFIX + estimateId

    fun field(grams: Grams): DraftField = when (grams) {
        is Grams.Known -> draftField(grams.text)
        Grams.Unknown -> DraftField.Missing
    }

    fun food(food: EstimatedFood): MealFood = MealFood(
        name = draftField(oneLine(food.name)),
        quantity = draftField(oneLine(food.quantity)),
        carbs = field(food.carbs),
        fat = field(food.fat),
        protein = field(food.protein),
        fiber = field(food.fiber),
    )

    fun content(estimate: MealPhotoEstimate, estimatedAtEpochMs: Long, zone: ZoneId, note: String? = null): MealContent = MealFoods.withFoods(
        MealContent(
            name = draftField("Foto · ${PhotoNames.provider(estimate.provenance.provider)} · " +
                DAY.format(Instant.ofEpochMilli(estimatedAtEpochMs).atZone(zone))),
            notes = draftField(notes(estimate, estimatedAtEpochMs, note)),
            basis = NutritionBasis.TOTAL_GRAMS,
        ),
        estimate.foods.map(::food),
    )

    /** ADR 0094: the note sent with the photo, on one line, so the draft keeps what the model was told. */
    const val NOTE_PREFIX = "Comentario enviado con la foto: "

    fun notes(estimate: MealPhotoEstimate, estimatedAtEpochMs: Long, note: String? = null): String = buildList {
        val provenance = estimate.provenance
        add("Origen: estimación de una foto del plato por ${PhotoNames.provider(provenance.provider)} " +
            "(${oneLine(provenance.model)}). Estimación de un modelo, no medida; revisar antes de usar.")
        note?.let(::oneLine)?.takeIf { it.isNotEmpty() }?.let { add(NOTE_PREFIX + it) }
        add("Referencia de tamaño: ${PhotoNames.reference(estimate)}")
        add(PROVIDER_MARKER + provenance.provider.code)
        add(MODEL_MARKER + oneLine(provenance.model))
        add(PROMPT_MARKER + provenance.promptVersion)
        add(REFERENCE_MARKER + (estimate.reference.kind.code ?: "unknown"))
        add(ESTIMATED_AT_MARKER + Instant.ofEpochMilli(estimatedAtEpochMs).toString())
    }.joinToString("\n")

    private fun oneLine(text: String) = text.replace('\n', ' ').replace('\r', ' ').trim()
}

/** Names shown for the provider and the size reference; shared by the screen and the draft notes. */
internal object PhotoNames {
    fun provider(provider: org.bolusai.mealphoto.EstimateProvider): String = when (provider) {
        org.bolusai.mealphoto.EstimateProvider.ANTHROPIC -> "Anthropic"
        org.bolusai.mealphoto.EstimateProvider.OPENAI -> "OpenAI"
        org.bolusai.mealphoto.EstimateProvider.OPENAI_COMPATIBLE -> "Compatible con OpenAI"
    }

    /** What the model says it used to judge sizes; «no lo indica» when it did not say. */
    fun reference(estimate: MealPhotoEstimate): String {
        val reference = estimate.reference
        val kind = when (reference.kind) {
            ReferenceKind.INSULIN_PEN -> "pluma de insulina"
            ReferenceKind.PLATE -> "plato"
            ReferenceKind.SCALE -> "báscula o peso indicado"
            ReferenceKind.NONE -> "ninguna"
            ReferenceKind.UNKNOWN -> return "el modelo no lo indica"
        }
        val details = listOfNotNull(
            reference.confidence?.let { "confianza " + when (it) {
                org.bolusai.mealphoto.ReferenceConfidence.LOW -> "baja"
                org.bolusai.mealphoto.ReferenceConfidence.MEDIUM -> "media"
                org.bolusai.mealphoto.ReferenceConfidence.HIGH -> "alta"
            } },
            reference.penFullyVisible?.let { if (it) "pluma entera a la vista" else "pluma no entera a la vista" }
                ?.takeIf { reference.kind == ReferenceKind.INSULIN_PEN },
        )
        return if (details.isEmpty()) kind else "$kind (${details.joinToString(", ")})"
    }
}

internal sealed interface PhotoImportOutcome {
    data class Imported(val record: MealRecord) : PhotoImportOutcome

    /** This answer was already passed to a draft: nothing was written and the user's edits stay. */
    data class AlreadyImported(val record: MealRecord) : PhotoImportOutcome

    /** Nothing was written. [code] is the stable code of the meal store. */
    data class Failed(val code: String) : PhotoImportOutcome

    /**
     * The saved draft «Usar en el bolo» selects for Bolo, or null when nothing was saved: a failed import never
     * selects anything and the meal Bolo had stays. A draft passed before is used as it is saved now, with the
     * user's edits.
     */
    fun forBolus(): MealRecord? = when (this) {
        is Imported -> record
        is AlreadyImported -> record
        is Failed -> null
    }
}

/** Writes one estimate into its own draft. Ports are functions, as in [ImportMfpMeal]; it writes drafts only. */
internal class ImportPhotoEstimate(
    private val drafts: () -> MealRead,
    private val save: (MealRecord) -> MealSave,
) {
    fun import(
        estimateId: String,
        estimate: MealPhotoEstimate,
        estimatedAtEpochMs: Long,
        zone: ZoneId,
        note: String? = null,
    ): PhotoImportOutcome {
        val id = PhotoDraftImport.draftId(estimateId)
        when (val read = drafts()) {
            is MealRead.Failed -> return PhotoImportOutcome.Failed(read.reason.code)
            is MealRead.Loaded -> read.records.singleOrNull { it.id == id }?.let { return PhotoImportOutcome.AlreadyImported(it) }
        }
        val record = MealRecord(id, 0, MealKind.DRAFT, PhotoDraftImport.content(estimate, estimatedAtEpochMs, zone, note))
        return when (val saved = save(record)) {
            is MealSave.Saved -> PhotoImportOutcome.Imported(saved.record)
            is MealSave.Failed -> PhotoImportOutcome.Failed(saved.reason.code)
        }
    }
}
