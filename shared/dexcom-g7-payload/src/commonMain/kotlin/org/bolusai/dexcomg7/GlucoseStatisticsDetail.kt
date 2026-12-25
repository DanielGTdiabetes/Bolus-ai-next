package org.bolusai.dexcomg7

import kotlin.math.round
import kotlin.math.sqrt

/**
 * Provenance of the figures «Estadísticas» adds to `/stats` (ADR 0119). They come from publications, not from Legacy,
 * and none is a limit the user sets:
 * - International consensus on time in range, Battelino et al., Diabetes Care 2019;42(8):1593-1603,
 *   https://doi.org/10.2337/dci19-0028 (Table 2): level 2 hypoglycaemia below 54 mg/dL, coefficient of variation of
 *   36 % or less, and 14 days with 70 % of the data as the sufficient period.
 * - Glucose management indicator, Bergenstal et al., Diabetes Care 2018;41(11):2275-2280,
 *   https://doi.org/10.2337/dc18-1581: GMI (%) = 3.31 + 0.02392 × mean glucose in mg/dL.
 *
 * Candidate rules: shown to the user, used by no calculation.
 */
public object GlucoseStatsDetailRules {
    public const val RULE_VERSION: String = "glucose_stats.detail.v1"
    public const val VALIDATION: String = "candidate_rule_not_treatment_authority"

    /** Level 2 hypoglycaemia: readings strictly below it. A definition of the consensus, not a limit of the user. */
    public const val LEVEL_2_LOW_BELOW_MGDL: Int = 54

    /** The consensus reference of the coefficient of variation: this or less. */
    public const val VARIATION_REFERENCE_PERCENT: Int = 36

    /** The consensus sufficiency: at least this many days, with at least this share of the period covered. */
    public const val SUFFICIENT_DAYS: Int = 14
    public const val SUFFICIENT_COVERED_PERCENT: Int = 70

    /** The GMI formula in hundred-thousandths, so it is computed on whole numbers: 3.31 and 0.02392. */
    internal const val GMI_BASE_E5: Long = 331_000L
    internal const val GMI_PER_MGDL_E5: Long = 2_392L
}

/** How many readings a figure counts and their share of all the readings, to one decimal with ties to even. */
public data class GlucoseStatsPortion(val count: Int, val percent: Double)

/** Coefficient of variation: sample standard deviation over the mean, in percent. */
public sealed interface GlucoseVariability {
    /** One reading has no dispersion to measure: it is unknown, not 0 %. */
    public data object NeedsTwoReadings : GlucoseVariability

    public data class Computed(val percent: Double) : GlucoseVariability
}

/** Estimated HbA1c (GMI), or how far the period is from the consensus sufficiency. */
public sealed interface GlucoseManagementIndicator {
    public data class Computed(val percent: Double) : GlucoseManagementIndicator

    /** The period is shorter than [GlucoseStatsDetailRules.SUFFICIENT_DAYS]. */
    public data class PeriodTooShort(val windowMs: Long) : GlucoseManagementIndicator

    /** The period is long enough and [coveredPerMille] of it, rounded down, is not. */
    public data class NotEnoughCoverage(val windowMs: Long, val coveredPerMille: Int) : GlucoseManagementIndicator
}

/** The parts of the range bar, from low to high. */
public enum class GlucoseRangePart { VERY_LOW, LOW, IN_RANGE, HIGH, VERY_HIGH }

/**
 * One part of the bar: the readings from [fromMgDl] to [toMgDl], both inclusive; null is an open end. The parts of one
 * [GlucoseRangeBreakdown.Declared] never overlap and hold every reading once.
 */
public data class GlucoseRangeShare(
    val part: GlucoseRangePart,
    val fromMgDl: Int?,
    val toMgDl: Int?,
    val portion: GlucoseStatsPortion,
)

/** How the readings divide around the range the user declared. */
public sealed interface GlucoseRangeBreakdown {
    public data object NotDeclared : GlucoseRangeBreakdown

    public data class Declared(
        val lowMgDl: Int,
        val highMgDl: Int,
        val inRange: GlucoseStatsPortion,
        /** Every reading below [lowMgDl], those of level 2 included. */
        val below: GlucoseStatsPortion,
        /** Every reading above [highMgDl], the very high ones included. */
        val above: GlucoseStatsPortion,
        val parts: List<GlucoseRangeShare>,
    ) : GlucoseRangeBreakdown
}

/**
 * The four blocks of a local day. Presentation constants, not clinical parameters: they only group readings by the
 * clock and say nothing about meals or doses.
 */
public enum class GlucoseDayBlock(public val fromHour: Int, public val toHour: Int) {
    NIGHT(0, 6), MORNING(6, 12), AFTERNOON(12, 18), EVENING(18, 24)
}

/**
 * One stretch of the period inside one [block], from [fromEpochMs] (inclusive) to [toEpochMs] (exclusive). The platform
 * builds them with its time zone, so a day with a clock change has a block of five or seven hours.
 */
public data class GlucoseDayBlockSpan(val block: GlucoseDayBlock, val fromEpochMs: Long, val toEpochMs: Long) {
    init {
        require(fromEpochMs < toEpochMs) { "glucose_stats.block_span_reversed" }
    }
}

public sealed interface GlucoseDayBlockStatistics {
    public val block: GlucoseDayBlock

    /** No shown reading in this block of the period: no figure at all. */
    public data class NoReadings(override val block: GlucoseDayBlock) : GlucoseDayBlockStatistics

    public data class Computed(
        override val block: GlucoseDayBlock,
        val readings: Int,
        /** Of the time this block takes of the period, not of the whole period. */
        val coverage: GlucoseStatsCoverage,
        /** Rounded as the mean of the period: to a whole mg/dL, ties to even. */
        val meanMgDl: Double,
        val belowLevel2: GlucoseStatsPortion,
        val range: GlucoseRangeBreakdown,
    ) : GlucoseDayBlockStatistics
}

public sealed interface GlucoseStatsDetail {
    /** No reading, or readings that cannot be read: [ComputeGlucoseStatistics] already says why. */
    public data object NoFigures : GlucoseStatsDetail

    public data class Computed(
        val readings: Int,
        val belowLevel2: GlucoseStatsPortion,
        val variability: GlucoseVariability,
        val managementIndicator: GlucoseManagementIndicator,
        val range: GlucoseRangeBreakdown,
        /** One per [GlucoseDayBlock], in its order. */
        val blocks: List<GlucoseDayBlockStatistics>,
    ) : GlucoseStatsDetail {
        public val ruleVersion: String get() = GlucoseStatsDetailRules.RULE_VERSION
        public val usableForTreatment: Boolean get() = false
    }
}

/**
 * Pure figures of ADR 0119 over the readings [ComputeGlucoseStatistics] counts: those the chart presentation shows,
 * each once. It has no clock and no time zone, fills nothing and advises nothing.
 */
public object ComputeGlucoseStatsDetail {
    /** [spans] cover the period of [chart] from its start to its end, in order and without holes. */
    public fun compute(
        chart: GlucoseChartPresentation,
        thresholds: GlucoseStatsThresholds,
        spans: List<GlucoseDayBlockSpan>,
    ): GlucoseStatsDetail {
        val series = when (chart) {
            is GlucoseChartPresentation.Unavailable -> return GlucoseStatsDetail.NoFigures
            is GlucoseChartPresentation.Series -> chart
        }
        if (series.points.isEmpty()) return GlucoseStatsDetail.NoFigures
        require(spans.isNotEmpty() && spans.first().fromEpochMs == series.fromEpochMs &&
            spans.last().toEpochMs == series.toEpochMs &&
            spans.zipWithNext().all { (before, after) -> before.toEpochMs == after.fromEpochMs }) {
            "glucose_stats.block_spans_do_not_cover_the_period"
        }
        val values = series.points.map { it.valueMgDl }
        val windowMs = series.toEpochMs - series.fromEpochMs
        val coverage = GlucoseStatsCoverage(windowMs, series.gaps.sumOf { it.toEpochMs - it.fromEpochMs }, series.gaps.size)
        return GlucoseStatsDetail.Computed(
            readings = values.size,
            belowLevel2 = belowLevel2(values),
            variability = variability(values),
            managementIndicator = managementIndicator(values, coverage),
            range = breakdown(values, thresholds),
            blocks = blocks(series, thresholds, spans),
        )
    }

    private fun portion(values: List<Int>, counted: (Int) -> Boolean): GlucoseStatsPortion {
        val count = values.count(counted)
        return GlucoseStatsPortion(count,
            ComputeGlucoseStatistics.roundToTenthHalfEven(count.toDouble() / values.size * 100))
    }

    private fun belowLevel2(values: List<Int>) = portion(values) { it < GlucoseStatsDetailRules.LEVEL_2_LOW_BELOW_MGDL }

    /**
     * 100 × s / mean with the sample deviation s (n − 1). The sums are whole numbers, so equal readings give exactly
     * 0 and only the square root is rounded.
     */
    internal fun variability(values: List<Int>): GlucoseVariability {
        if (values.size < 2) return GlucoseVariability.NeedsTwoReadings
        val n = values.size.toLong()
        val sum = values.sumOf { it.toLong() }
        val squares = values.sumOf { it.toLong() * it }
        val spread = n * squares - sum * sum // n² times the population variance
        return GlucoseVariability.Computed(ComputeGlucoseStatistics.roundToTenthHalfEven(
            100 * sqrt(n.toDouble() * spread / (n - 1)) / sum))
    }

    private fun managementIndicator(values: List<Int>, coverage: GlucoseStatsCoverage): GlucoseManagementIndicator = when {
        coverage.windowMs < GlucoseStatsDetailRules.SUFFICIENT_DAYS * DAY_MS ->
            GlucoseManagementIndicator.PeriodTooShort(coverage.windowMs)
        // Rounded down, so 700 is reached only with 70 % or more.
        coverage.coveredPerMille < GlucoseStatsDetailRules.SUFFICIENT_COVERED_PERCENT * 10 ->
            GlucoseManagementIndicator.NotEnoughCoverage(coverage.windowMs, coverage.coveredPerMille)
        else -> GlucoseManagementIndicator.Computed(gmiPercent(values.sumOf { it.toLong() }, values.size))
    }

    /** 3.31 + 0.02392 × (sum / count), from the unrounded mean, to one decimal on whole numbers with ties to even. */
    internal fun gmiPercent(sumMgDl: Long, count: Int): Double {
        val numerator = GlucoseStatsDetailRules.GMI_BASE_E5 * count + GlucoseStatsDetailRules.GMI_PER_MGDL_E5 * sumMgDl
        val denominator = 10_000L * count // hundred-thousandths to tenths
        var tenths = numerator / denominator
        val twice = 2 * (numerator % denominator)
        if (twice > denominator || (twice == denominator && tenths % 2 == 1L)) tenths += 1
        return tenths / 10.0
    }

    /**
     * The level 2 part is apart only when the declared range starts above it; otherwise everything below the range is
     * one part, so no reading is in two. The very high part needs its limit declared, and not inside the range.
     */
    internal fun breakdown(values: List<Int>, thresholds: GlucoseStatsThresholds): GlucoseRangeBreakdown {
        val low = thresholds.rangeLowMgDl ?: return GlucoseRangeBreakdown.NotDeclared
        val high = thresholds.rangeHighMgDl ?: return GlucoseRangeBreakdown.NotDeclared
        val level2 = GlucoseStatsDetailRules.LEVEL_2_LOW_BELOW_MGDL
        fun part(part: GlucoseRangePart, from: Int?, to: Int?) = GlucoseRangeShare(part, from, to,
            portion(values) { (from == null || it >= from) && (to == null || it <= to) })
        val parts = buildList {
            add(part(GlucoseRangePart.VERY_LOW, null, minOf(level2, low) - 1))
            if (low > level2) add(part(GlucoseRangePart.LOW, level2, low - 1))
            add(part(GlucoseRangePart.IN_RANGE, low, high))
            val veryHigh = thresholds.veryHighAboveMgDl?.takeIf { it >= high }
            if (veryHigh == null || veryHigh > high) add(part(GlucoseRangePart.HIGH, high + 1, veryHigh))
            if (veryHigh != null) add(part(GlucoseRangePart.VERY_HIGH, veryHigh + 1, null))
        }
        return GlucoseRangeBreakdown.Declared(low, high, portion(values) { it in low..high },
            portion(values) { it < low }, portion(values) { it > high }, parts)
    }

    private fun blocks(series: GlucoseChartPresentation.Series, thresholds: GlucoseStatsThresholds,
                       spans: List<GlucoseDayBlockSpan>): List<GlucoseDayBlockStatistics> {
        val values = GlucoseDayBlock.entries.associateWith { mutableListOf<Int>() }
        // Points and spans are in time order. The presentation reads whole seconds, so a reading may be a fraction of a
        // second before the period; it is in the first span, as one at the last instant is in the last.
        var at = 0
        series.points.forEach { point ->
            while (at < spans.lastIndex && point.measuredAtEpochMs >= spans[at].toEpochMs) at++
            values.getValue(spans[at].block) += point.valueMgDl
        }
        return GlucoseDayBlock.entries.map { block ->
            val own = values.getValue(block)
            if (own.isEmpty()) GlucoseDayBlockStatistics.NoReadings(block) else GlucoseDayBlockStatistics.Computed(
                block = block,
                readings = own.size,
                coverage = coverage(spans.filter { it.block == block }, series.gaps),
                meanMgDl = round(own.sumOf { it.toLong() }.toDouble() / own.size),
                belowLevel2 = belowLevel2(own),
                range = breakdown(own, thresholds),
            )
        }
    }

    /** The time of [spans] and how much of it is inside [gaps]; both in time order and without overlaps. */
    private fun coverage(spans: List<GlucoseDayBlockSpan>, gaps: List<GlucoseChartGap>): GlucoseStatsCoverage {
        val holes = spans.flatMap { span ->
            gaps.map { minOf(it.toEpochMs, span.toEpochMs) - maxOf(it.fromEpochMs, span.fromEpochMs) }.filter { it > 0 }
        }
        return GlucoseStatsCoverage(spans.sumOf { it.toEpochMs - it.fromEpochMs }, holes.sum(), holes.size)
    }

    private const val DAY_MS = 86_400_000L
}
