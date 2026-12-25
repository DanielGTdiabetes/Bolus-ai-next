package org.bolusai.next.application

import org.bolusai.foods.Food
import org.bolusai.foods.FoodCatalog
import org.bolusai.foods.FoodPlate
import org.bolusai.foods.FoodPortions
import org.bolusai.mealphoto.MealPhotoEstimate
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
import org.bolusai.plate.OpenPlate
import org.bolusai.plate.PlateAmount
import org.bolusai.plate.PlateEntry
import org.bolusai.plate.PlateMath
import org.bolusai.plate.PlateOrigin
import org.bolusai.plate.PlateRules
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * ADR 0121: the foods each screen adds to «Mi plato», with what is known of them. A nutrient the source does not give
 * stays missing, never `0`.
 */
internal object PlateFoods {
    /** «62,50» is `62.5`; null when it is not a positive amount with at most three decimals. */
    fun amount(text: String): String? {
        val typed = FoodPortions.grams(text) as? org.bolusai.foods.GramsInput.Valid ?: return null
        return BigDecimal(typed.text).stripTrailingZeros().toPlainString().takeIf(PlateMath::positive)
    }

    /** A portion of the catalog, with the carbohydrates bolus_ai's cart gives it (ADR 0044); it knows nothing else. */
    fun catalog(id: String, atEpochMs: Long, food: Food, grams: String): PlateEntry? {
        val amount = amount(grams) ?: return null
        return PlateEntry(id, atEpochMs, PlateOrigin.CATALOG, portion(food, amount) ?: return null, PlateAmount(amount),
            detail = "Origen: base de alimentos (${FoodCatalog.SOURCE}).")
    }

    private fun portion(food: Food, grams: String): MealFood? {
        val item = FoodPlate().add(food, grams)?.items?.single() ?: return null
        return MealFood(draftField(item.foodName), draftField("$grams g"), carbs = draftField(FoodPortions.tenthsText(item.carbsTenths)))
    }

    /**
     * One entry per food the model saw, so each can be removed. The weight of the scale is that of the only food; with
     * several, their quantities are the model's share of it.
     */
    fun photo(estimateId: String, atEpochMs: Long, estimate: MealPhotoEstimate, weightGrams: Int?, note: String?): List<PlateEntry> {
        val label = "Foto · ${PhotoNames.provider(estimate.provenance.provider)}"
        val detail = PhotoDraftImport.notes(estimate, atEpochMs, note)
        val weight = weightGrams?.takeIf { it > 0 && estimate.foods.size == 1 }?.let { PlateAmount("$it") }
        return estimate.foods.mapIndexed { index, food ->
            PlateEntry("${PhotoDraftImport.draftId(estimateId)}:$index", atEpochMs, PlateOrigin.PHOTO, PhotoDraftImport.food(food),
                weight, label = label, detail = detail)
        }
    }

    /** [per100] is what the label says per 100 of the unit of [amount] (ADR 0117). */
    fun product(id: String, atEpochMs: Long, per100: MealFood, amount: PlateAmount, code: String?, fromDatabase: Boolean): PlateEntry =
        PlateEntry(id, atEpochMs, PlateOrigin.BARCODE, PlateMath.portion(per100, "100", amount), amount, per100,
            label = (per100.name as DraftField.Entered).text,
            detail = (code?.let { "Código de barras $it. " } ?: "") + "Valores por 100 ${amount.unit} " +
                if (fromDatabase) "de Open Food Facts (ODbL), a comprobar con la etiqueta." else "escritos de la etiqueta.")

    fun hand(id: String, atEpochMs: Long, food: MealFood): PlateEntry = PlateEntry(id, atEpochMs, PlateOrigin.HAND, food)

    /**
     * [entry] with [typed] as its amount: its label or the catalog say what that much holds; without them, the values
     * it was added with in proportion. Null when the entry has no amount or [typed] is not one.
     */
    fun corrected(plate: OpenPlate, entry: PlateEntry, typed: String): Pair<MealFood, PlateAmount>? {
        val first = plate.added[entry.id] ?: return null
        val base = first.amount ?: return null
        val amount = PlateAmount(amount(typed) ?: return null, base.unit)
        val per100 = first.per100
        val food = when {
            per100 != null -> PlateMath.portion(per100.copy(name = first.food.name), "100", amount)
            entry.origin == PlateOrigin.CATALOG -> FoodCatalog.find(entry.name)?.let { portion(it, amount.text) }
            else -> null
        } ?: PlateMath.portion(first.food, base.text, amount)
        return food to amount
    }
}

/** ADR 0121: the plate as one meal with its foods (ADR 0043). It calculates, notes and sends nothing. */
internal object PlateMeal {
    private val DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    /** A plate of the catalog alone goes to Bolo's manual carbohydrates, as it always did (ADR 0044). */
    fun fillsManual(plate: OpenPlate): Boolean = plate.entries.all { it.origin == PlateOrigin.CATALOG }

    fun content(plate: OpenPlate, zone: ZoneId): MealContent {
        val label = plate.entries.map { it.label }.distinct().singleOrNull() ?: "Mi plato"
        return MealFoods.withFoods(MealContent(
            name = DraftField.Entered("$label · ${DAY.format(Instant.ofEpochMilli(plate.startedAtEpochMs).atZone(zone))}"),
            notes = draftField(plate.entries.mapNotNull { it.detail }.distinct().joinToString("\n\n")),
            basis = NutritionBasis.TOTAL_GRAMS), plate.entries.map { it.food })
    }
}

/** «Pasar a borrador» of a product (ADR 0117): a draft of its own, off the plate. It returns the failure, or null. */
internal object ProductDraft {
    fun save(entry: PlateEntry, zone: ZoneId, save: (MealRecord) -> MealSave): String? {
        val content = PlateMeal.content(OpenPlate(entry.id, listOf(entry)), zone)
        return (save(MealRecord(entry.id, 0, MealKind.DRAFT, content)) as? MealSave.Failed)?.reason?.code
    }
}

internal sealed interface PlateMealOutcome {
    data class Ready(val record: MealRecord) : PlateMealOutcome

    /** The meal of this plate was changed in Comidas and the plate has changed too: only the person says which one stays. */
    data object ChangedInMeals : PlateMealOutcome
    data class Failed(val code: String) : PlateMealOutcome
}

/** Saves the plate in its own draft, one for each plate. Ports are functions, as in [ImportPhotoEstimate]. */
internal class SavePlateMeal(private val drafts: () -> MealRead, private val save: (MealRecord) -> MealSave) {
    fun save(plate: OpenPlate, zone: ZoneId, replaceChanged: Boolean = false): PlateMealOutcome {
        val id = PlateRules.draftId(plate.id)
        val stored = when (val read = drafts()) {
            is MealRead.Failed -> return PlateMealOutcome.Failed(read.reason.code)
            is MealRead.Loaded -> read.records.singleOrNull { it.id == id }
        }
        val content = PlateMeal.content(plate, zone)
        if (stored != null) {
            // What the person corrected in Comidas is kept while the plate is the same.
            if (stored.content == content || plate.draftCurrent) return PlateMealOutcome.Ready(stored)
            if (stored.revision != plate.usedRevision && !replaceChanged) return PlateMealOutcome.ChangedInMeals
        }
        return when (val saved = save(stored?.copy(content = content, restoredFrom = null) ?: MealRecord(id, 0, MealKind.DRAFT, content))) {
            is MealSave.Saved -> PlateMealOutcome.Ready(saved.record)
            is MealSave.Failed -> PlateMealOutcome.Failed(saved.reason.code)
        }
    }
}
