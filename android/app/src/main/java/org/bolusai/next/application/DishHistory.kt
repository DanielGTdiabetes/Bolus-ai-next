package org.bolusai.next.application

import org.bolusai.engine.forecast.LearnedChange
import org.bolusai.engine.forecast.MealLearning
import org.bolusai.insulin.DualPlanRead
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealEvent.Meal

internal data class DishReport(
    val total: Int,
    val used: Int,
    val stops: Map<String, Int>,
    val curve: List<LearnedChange>,
    val prior: List<LearnedChange>,
    val mixedPortions: Boolean,
)

/** Chronological replay. A competing event cuts only the affected tail, never the earlier observations. */
internal class DishHistory(entries: List<Meal>, ledger: LedgerRead?, plans: DualPlanRead?) {
    private val byTime = entries.sortedBy { it.takenAtEpochMs }
    private val next = byTime.zipWithNext().associate { it.first.eventId to it.second.takenAtEpochMs }
    private val ambiguous = byTime.groupingBy { it.takenAtEpochMs }.eachCount().filterValues { it > 1 }.keys
    private val state = (ledger as? LedgerRead.Available)?.state
    private val doses = state?.doses.orEmpty().sortedBy { it.takenAtEpochMs }
    private val seconds = (plans as? DualPlanRead.Available)?.state?.plans.orEmpty()
        .associate { it.opened.firstDoseEventId to it.closed?.secondDoseEventId }

    fun replay(group: List<Meal>, focus: Meal?, window: (Meal) -> MealWindow): DishReport {
        val learner = MealLearning()
        val stops = mutableMapOf<String, Int>()
        var prior = emptyList<LearnedChange>()
        var used = 0
        fun stop(reason: String) { stops[reason] = (stops[reason] ?: 0) + 1 }
        for (m in group.sortedBy { it.takenAtEpochMs }) {
            if (m == focus) prior = learner.report()
            val start = m.takenAtEpochMs
            if (start in ambiguous) { stop("Hora ambigua"); continue }
            if (state?.trackingSinceEpochMs?.let { it <= start } != true) {
                stop("Sin registro de dosis en esa fecha")
                continue
            }
            val w = window(m)
            val base = w.at(0)
            if (base == null) { stop("Sin glucosa inicial"); continue }
            val found = doses.binarySearchBy(start) { it.takenAtEpochMs }
            var from = if (found < 0) -found - 1 else found
            while (from > 0 && doses[from - 1].takenAtEpochMs == start) from--
            val extra = doses.asSequence().drop(from).takeWhile { it.takenAtEpochMs <= w.end }
                .firstOrNull { it.eventId != m.doseEventId && it.eventId != seconds[m.doseEventId] }
            val nextMeal = next[m.eventId]
            val values = ArrayList<Int>(72)
            var previous = base.measuredAtEpochMs
            val bins = w.observed.filter { it.measuredAtEpochMs > start }
                .groupBy { ((it.measuredAtEpochMs - start - 1) / (5 * MINUTE_MS)).toInt() }
            for (slot in 0 until 72) {
                val at = start + (slot + 1) * 5 * MINUTE_MS
                if (at > w.now) { stop("Todavía en curso"); break }
                if (nextMeal != null && at >= nextMeal) { stop("Otra comida"); break }
                if (extra != null && at >= extra.takenAtEpochMs) { stop("Otra dosis"); break }
                val points = bins[slot].orEmpty()
                if (points.isEmpty() || points.any { p ->
                        val gap = p.measuredAtEpochMs - previous
                        previous = p.measuredAtEpochMs
                        gap > MealWindow.GAP
                    }) { stop("Hueco de glucosa"); break }
                values.add(points.last().valueMgDl)
            }
            if (values.isNotEmpty()) {
                learner.observe(start, base.valueMgDl, values)
                used++
            }
        }
        return DishReport(group.size, used, stops, learner.report(), prior,
            group.map { listOf(it.carbsText, it.fiberText, it.fatText, it.proteinText) }.distinct().size > 1)
    }
}
