package org.bolusai.next.application

import org.bolusai.engine.coverage.NutrientGrams
import org.bolusai.insulin.LedgerRead
import org.bolusai.meals.MealRecord
import org.bolusai.meals.MealSelection

/**
 * ADR 0108: the meals imported from MyFitnessPal today that still have something to dose, offered in Bolo so that a
 * meal never depends on its notice being seen. Derived every time from the saved drafts and the dose ledger: nothing
 * is stored, selected or calculated here.
 */
internal object PendingImportedMeals {
    /** [newCarbs] is what the meal adds over the doses already linked to it; [partlyCovered] says there are some. */
    data class Pending(val record: MealRecord, val newCarbs: NutrientGrams?, val partlyCovered: Boolean)

    /**
     * The meals of the diary day [today] (`AAAA-MM-DD`) in [drafts], without the one Bolo already has chosen in its
     * current version. A meal whose coverage is not known stays in the list: it is never taken as covered.
     */
    fun of(drafts: List<MealRecord>, today: String, selection: MealSelection?, doses: LedgerRead?): List<Pending> {
        val chosen = (selection as? MealSelection.Reviewed)?.takeIf { !it.obsolete }?.snapshot?.id
        return drafts.filter { it.id.startsWith("${MealCoverage.IMPORTED_PREFIX}$today:") && it.id != chosen }
            .mapNotNull { record ->
                when (val state = MealCoverage.of(record, doses)) {
                    is MealCoverageState.Known -> {
                        val delta = state.incremental.delta
                        val partly = state.doses > 0
                        val amounts = listOf(delta.carbs, delta.fat, delta.protein)
                        val something = amounts.any { grams ->
                            when (grams) {
                                is NutrientGrams.Known -> grams.tenths > 0
                                // Once a dose covers part of it, an amount nobody stated is not something new.
                                is NutrientGrams.Unknown -> !partly
                            }
                        }
                        if (something) Pending(record, delta.carbs, partly) else null
                    }
                    is MealCoverageState.Unknown -> Pending(record, null, false)
                    MealCoverageState.NotApplicable -> null
                }
            }
    }
}
