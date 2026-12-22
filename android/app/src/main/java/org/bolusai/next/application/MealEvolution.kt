package org.bolusai.next.application

import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.PresentGlucoseChart
import org.bolusai.insulin.DoseEvent
import org.bolusai.meallog.MealEvent
import org.bolusai.meals.DraftField
import org.bolusai.meals.MealRecord

internal const val MINUTE_MS = 60000L

internal class MealIndex(
    val entries: List<MealEvent.Meal>,
    val doses: List<DoseEvent.Dose>,
    records: List<MealRecord>,
    private val labels: Map<String, String>,
) {
    private val byDose = doses.associateBy { it.eventId }
    private val drafts = records.associateBy { it.id to it.revision }
    private fun String.normal() = trim().lowercase().replace(Regex("\\s+"), " ")
    private fun DraftField.text() = (this as? DraftField.Entered)?.text?.normal()?.ifBlank { null }

    private fun key(record: MealRecord?, name: String?): List<String>? {
        val foods = record?.takeIf { it.id.startsWith("mfp:") }?.content?.foods
        if (!foods.isNullOrEmpty()) {
            val parts = foods.map {
                val food = it.name.text() ?: return null
                val amount = it.quantity.text() ?: return null
                "${food.length}:$food$amount"
            }
            return listOf("foods") + parts.sorted()
        }
        val title = name?.normal()?.ifBlank { null } ?: return null
        if (title.startsWith("myfitnesspal") || title in setOf("comida", "cena", "desayuno", "merienda")) return null
        return listOf("name", title)
    }

    private fun key(entry: MealEvent.Meal): List<String>? {
        labels[entry.eventId]?.let { return listOf("group", it.normal()) }
        val link = byDose[entry.doseEventId]?.meal
        val draft = link?.let { drafts[it.mealId to it.mealRevision] }
        return key(draft, entry.name)
    }

    fun groups(): List<List<MealEvent.Meal>> = entries.groupBy(::key).filterKeys { it != null }.values.toList()

    fun matches(entry: MealEvent.Meal): List<MealEvent.Meal> {
        val id = key(entry) ?: return listOf(entry)
        return entries.filter { key(it) == id }
    }

    fun previous(record: MealRecord): List<MealEvent.Meal> {
        val name = record.content.name.text()
        val id = key(record, name)
        return entries.filter {
            val label = labels[it.eventId]
            if (label != null) label.normal() == name else id != null && id == key(it)
        }
    }

    fun sameNutrients(entry: MealEvent.Meal): List<MealEvent.Meal> {
        fun macros(m: MealEvent.Meal) = listOf(m.carbsText, m.fiberText, m.fatText, m.proteinText)
        val amounts = macros(entry)
        return if (null in amounts) emptyList() else entries.filter { it != entry && macros(it) == amounts }
    }
}

internal data class MealWindow(val meal: MealEvent.Meal, val minutes: Int, val now: Long,
                              val chart: GlucoseChartPresentation) {
    companion object { const val GAP = PresentGlucoseChart.GAP_THRESHOLD_MS }
    val start = meal.takenAtEpochMs
    val end = start + minutes * MINUTE_MS
    val range = (start - 30 * MINUTE_MS)..minOf(now, end)
    val points = (chart as? GlucoseChartPresentation.Series)?.points.orEmpty().let { all ->
        val found = all.binarySearchBy(range.first) { it.measuredAtEpochMs }
        val from = if (found < 0) -found - 1 else found
        all.subList(from, all.size).takeWhile { it.measuredAtEpochMs <= range.last }
    }
    val observed = points.filter { it.measuredAtEpochMs >= start }
    val maximum = observed.maxByOrNull { it.valueMgDl }
    val complete = now >= end && (listOf(start) + observed.map { it.measuredAtEpochMs } + end)
        .zipWithNext().all { (a, b) -> b - a <= PresentGlucoseChart.GAP_THRESHOLD_MS }
    fun minute(p: GlucoseChartPoint) = (p.measuredAtEpochMs - start) / MINUTE_MS.toDouble()
    fun at(minute: Int): GlucoseChartPoint? {
        val target = start + minute * MINUTE_MS
        if (target > now) return null
        return points.lastOrNull { it.measuredAtEpochMs <= target &&
            target - it.measuredAtEpochMs <= PresentGlucoseChart.GAP_THRESHOLD_MS }
    }
    val rise = at(0)?.let { base -> maximum?.valueMgDl?.minus(base.valueMgDl) }
}

internal data class MealBand(val minute: Int, val low: Int, val median: Double, val high: Int, val count: Int)

internal fun List<Int>.middle(): Double? {
    if (isEmpty()) return null
    val sorted = sorted()
    return (sorted[(size - 1) / 2] + sorted[size / 2]) / 2.0
}

/** One real observation per meal per five-minute bin. Never bridge missing bins. */
internal fun mealBands(windows: List<MealWindow>): List<MealBand> {
    val bins = windows.filter { it.complete }.map { w ->
        w.observed.associateBy { w.minute(it).toInt() / 5 }
    }
    return bins.flatMap { it.keys }.distinct().sorted().map { bin ->
        val values = bins.mapNotNull { it[bin]?.valueMgDl }
        MealBand(bin * 5, values.min(), checkNotNull(values.middle()), values.max(), values.size)
    }
}
