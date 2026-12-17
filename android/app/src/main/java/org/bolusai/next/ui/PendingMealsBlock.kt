package org.bolusai.next.ui

import android.content.Context
import android.widget.LinearLayout
import org.bolusai.engine.coverage.NutrientGrams
import org.bolusai.meals.MealRecord
import org.bolusai.meals.editText
import org.bolusai.next.application.PendingImportedMeals

/** Texts of the MyFitnessPal meals waiting in Bolo (ADR 0108). Pure. */
internal object PendingMealsText {
    const val TITLE = "MyFitnessPal: sin bolo todavía"

    /** «Cena» of the draft name «MyFitnessPal · Cena · 2026-12-16»; a name the user wrote is shown as it is. */
    fun name(record: MealRecord): String {
        val day = record.id.split(':').getOrElse(1) { "" }
        return record.content.name.editText().removePrefix("MyFitnessPal · ").removeSuffix(" · $day").ifBlank { "Comida" }
    }

    fun button(pending: PendingImportedMeals.Pending): String {
        val carbs = when (val grams = pending.newCarbs) {
            is NutrientGrams.Known -> {
                val amount = (if (grams.tenths % 10 == 0L) "${grams.tenths / 10}" else grams.text).replace('.', ',')
                "$amount g de hidratos" + if (pending.partlyCovered) " nuevos" else ""
            }
            is NutrientGrams.Unknown -> "hidratos sin dato"
            null -> "no se sabe qué parte está ya cubierta"
        }
        return "Usar ${name(pending.record)} · $carbs"
    }
}

/** One button per waiting meal, above the chosen meal of Bolo; draws nothing without any. */
internal class PendingMealsBlock(private val context: Context, private val content: LinearLayout) {
    fun render(meals: List<PendingImportedMeals.Pending>, enabled: Boolean, use: (MealRecord) -> Unit) {
        if (meals.isEmpty()) return
        val kit = FormKit(context)
        val card = kit.views.card(content, "pending_meals:card")
        kit.views.title(card, PendingMealsText.TITLE)
        meals.forEach { pending ->
            kit.views.secondary(card, PendingMealsText.button(pending), "pending_meals:use:${pending.record.id}", enabled) {
                use(pending.record)
            }
        }
    }
}
