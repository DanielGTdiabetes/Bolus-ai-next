package org.bolusai.engine.forecast

import kotlin.math.abs

/** ADR 0112. Observed changes in mg/dL relative to the reading at the meal. */
public data class LearnedChange(
    public val minute: Int,
    public val cases: Int,
    public val median: Double?,
    public val tested: Int,
    public val meanAbsoluteError: Double?,
    public val unchangedError: Double?,
) {
    public val usableForTreatment: Boolean get() = false
}

/**
 * One streaming accumulator per dish. Only distinct integer changes and counters
 * survive ingestion. The input is a prefix of actual readings at 5-minute steps.
 * The caller truncates before the next meal, so training windows cannot overlap.
 */
public class MealLearning {
    private class Bin {
        val frequencies = mutableMapOf<Int, Int>()
        var count = 0
        var tested = 0
        var absolute = 0.0
        var unchanged = 0.0

        fun median(): Double? {
            // Same descriptive minimum as ADR 0111. Not a clinical confidence threshold.
            if (count < 2) return null
            var seen = 0
            var lower: Int? = null
            for (value in frequencies.keys.sorted()) {
                seen += frequencies.getValue(value)
                if (seen > (count - 1) / 2 && lower == null) lower = value
                if (seen > count / 2) return (checkNotNull(lower).toDouble() + value) / 2
            }
            error("meal_learning.invalid_counts")
        }

        fun add(change: Int) {
            median()?.let { prior ->
                tested++
                absolute += abs(change - prior)
                unchanged += abs(change.toDouble())
            }
            frequencies[change] = (frequencies[change] ?: 0) + 1
            count++
        }
    }

    private val bins = List(72) { Bin() }
    private var end: Long? = null

    public fun observe(atEpochMs: Long, initialMgDl: Int, readingsMgDl: List<Int>) {
        require(readingsMgDl.size in 1..bins.size && initialMgDl > 0 && readingsMgDl.all { it > 0 })
        require(atEpochMs > 0 && atEpochMs <= Long.MAX_VALUE - 360 * 60000L)
        require(end?.let { atEpochMs > it } != false) { "meal_learning.overlap" }
        readingsMgDl.forEachIndexed { index, value -> bins[index].add(value - initialMgDl) }
        end = atEpochMs + readingsMgDl.size * 5 * 60000L
    }

    public fun report(): List<LearnedChange> = bins.mapIndexedNotNull { index, bin ->
        if (bin.count == 0) null else LearnedChange((index + 1) * 5, bin.count, bin.median(), bin.tested,
            if (bin.tested > 0) bin.absolute / bin.tested else null,
            if (bin.tested > 0) bin.unchanged / bin.tested else null)
    }
}
