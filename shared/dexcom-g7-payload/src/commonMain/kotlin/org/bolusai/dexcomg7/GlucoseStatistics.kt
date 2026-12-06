package org.bolusai.dexcomg7

import kotlin.math.round

/**
 * Provenance of the glucose statistics (ADR 0060): the formulas, the per-reading counting and the rounding of the
 * `/stats` command of bolus_ai's bot, `backend/app/bot/tools.py::get_nightscout_stats` at [LEGACY_SHA]. Legacy's range
 * literals (70–180 mg/dL in range, below 70, above 250) are not copied: every threshold is declared by the user and an
 * undeclared one leaves its figure without a value. Candidate rule: shown to the user, used by no calculation.
 */
public object GlucoseStatisticsRules {
    public const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    public const val RULE_VERSION: String = "glucose_stats.legacy_bot_stats.v1"
    public const val VALIDATION: String = "candidate_rule_not_treatment_authority"

    /** Codes of a rejected set of thresholds. */
    public const val RANGE_INCOMPLETE: String = "glucose_stats.range_incomplete"
    public const val RANGE_REVERSED: String = "glucose_stats.range_reversed"
    public const val THRESHOLD_NOT_POSITIVE: String = "glucose_stats.threshold_not_positive"
}

/**
 * The periods the statistics can cover. Technical choices, not clinical parameters: 24 h is the default of `/stats` and
 * 168 h the week its tool description names; 14 and 30 days are longer looks at the same local log.
 */
public enum class GlucoseStatsWindow(public val hours: Int) {
    DAY(24), WEEK(168), TWO_WEEKS(336), MONTH(720);

    public val windowMs: Long get() = hours * 3_600_000L
}

/**
 * The thresholds the user declared, in mg/dL. Null is "not declared": there is no default. [rangeLowMgDl] and
 * [rangeHighMgDl] are the range, both inclusive, and go together; [rangeLowMgDl] also counts the readings below it.
 * [veryHighAboveMgDl] counts the readings strictly above it. Build them with [of], which says why a set is rejected.
 */
public class GlucoseStatsThresholds private constructor(
    public val rangeLowMgDl: Int?,
    public val rangeHighMgDl: Int?,
    public val veryHighAboveMgDl: Int?,
) {
    public sealed interface Check {
        public data class Valid(val thresholds: GlucoseStatsThresholds) : Check
        public data class Rejected(val code: String) : Check
    }

    override fun equals(other: Any?): Boolean = other is GlucoseStatsThresholds &&
        other.rangeLowMgDl == rangeLowMgDl && other.rangeHighMgDl == rangeHighMgDl &&
        other.veryHighAboveMgDl == veryHighAboveMgDl

    override fun hashCode(): Int = listOf(rangeLowMgDl, rangeHighMgDl, veryHighAboveMgDl).hashCode()

    override fun toString(): String = "GlucoseStatsThresholds($rangeLowMgDl, $rangeHighMgDl, $veryHighAboveMgDl)"

    public companion object {
        /** Nothing declared: only the figures that need no threshold have a value. */
        public val NONE: GlucoseStatsThresholds = GlucoseStatsThresholds(null, null, null)

        /**
         * Structure only, no "reasonable" bounds (AGENTS.md §5): each value a whole number above zero, the range with
         * both ends or neither, its low end below its high end.
         */
        public fun of(rangeLowMgDl: Int?, rangeHighMgDl: Int?, veryHighAboveMgDl: Int?): Check = when {
            listOfNotNull(rangeLowMgDl, rangeHighMgDl, veryHighAboveMgDl).any { it <= 0 } ->
                Check.Rejected(GlucoseStatisticsRules.THRESHOLD_NOT_POSITIVE)
            (rangeLowMgDl == null) != (rangeHighMgDl == null) -> Check.Rejected(GlucoseStatisticsRules.RANGE_INCOMPLETE)
            rangeLowMgDl != null && rangeHighMgDl != null && rangeLowMgDl >= rangeHighMgDl ->
                Check.Rejected(GlucoseStatisticsRules.RANGE_REVERSED)
            else -> Check.Valid(GlucoseStatsThresholds(rangeLowMgDl, rangeHighMgDl, veryHighAboveMgDl))
        }
    }
}

/**
 * How much of the period has readings: [gapMs] is the time inside the reported gaps of the chart presentation
 * (stretches longer than [PresentGlucoseChart.GAP_THRESHOLD_MS] without a shown reading), never filled.
 */
public data class GlucoseStatsCoverage(val windowMs: Long, val gapMs: Long, val gaps: Int) {
    init {
        require(windowMs > 0 && gapMs in 0..windowMs && gaps >= 0 && (gaps == 0) == (gapMs == 0L)) {
            "glucose_stats.coverage_invalid"
        }
    }

    /** True only without any gap. */
    val complete: Boolean get() = gaps == 0

    /**
     * Covered share of the period in tenths of a percent, rounded down so an incomplete period never reads 100 %.
     */
    val coveredPerMille: Int get() = ((windowMs - gapMs) * 1000L / windowMs).toInt()
}

/** A figure that needs a range: the share of readings inside it, or why there is none. */
public sealed interface GlucoseStatsShare {
    public data object NotDeclared : GlucoseStatsShare

    /** [percent] is `count / readings * 100` rounded to one decimal, ties to even, as Legacy's `round(x, 1)`. */
    public data class Share(val lowMgDl: Int, val highMgDl: Int, val count: Int, val percent: Double) : GlucoseStatsShare
}

/** A figure that needs one threshold: how many readings pass it, or why there is none. */
public sealed interface GlucoseStatsCount {
    public data object NotDeclared : GlucoseStatsCount

    public data class Counted(val thresholdMgDl: Int, val count: Int) : GlucoseStatsCount
}

public sealed interface GlucoseStatistics {
    /** The readings could not be read: the same causes that leave the chart without readings. */
    public data class Unavailable(val cause: NoReadingCause, val detail: String?) : GlucoseStatistics

    /** No shown reading in the period: no figure at all (Legacy's `quality: "empty"`). */
    public data class NoReadings(
        val fromEpochMs: Long,
        val toEpochMs: Long,
        val excludedReadings: Int,
    ) : GlucoseStatistics

    public data class Computed(
        val fromEpochMs: Long,
        val toEpochMs: Long,
        /** Readings counted: each shown reading once, as Legacy counts each entry. */
        val readings: Int,
        /** Stored readings of the period left out by the chart presentation: never counted. */
        val excludedReadings: Int,
        val coverage: GlucoseStatsCoverage,
        /** Mean of the readings rounded to a whole mg/dL, ties to even, as Legacy's `round(avg, 0)`. */
        val meanMgDl: Double,
        val minMgDl: Int,
        val maxMgDl: Int,
        val inRange: GlucoseStatsShare,
        val belowRange: GlucoseStatsCount,
        val veryHigh: GlucoseStatsCount,
        /** Exact sum of the counted readings, for figures that need the unrounded mean (ADR 0085, the GMI). */
        val sumMgDl: Long,
        /**
         * Readings above the «hasta» of the declared range, `v > hasta` (ADR 0085, clinic report): the rest of the
         * readings once those in range and those below it are counted, with the same declared range and no new limit.
         */
        val aboveRange: GlucoseStatsCount,
    ) : GlucoseStatistics {
        public val ruleVersion: String get() = GlucoseStatisticsRules.RULE_VERSION
        public val usableForTreatment: Boolean get() = false
    }
}

/**
 * Pure statistics of the readings that the chart presentation shows (ADR 0060). It reads nothing, fills nothing and
 * converts nothing: duplicates, conflicts, values outside the producer interval and readings measured after their own
 * reception are already left out by [PresentGlucoseChart] and are only counted here.
 */
public object ComputeGlucoseStatistics {
    public fun compute(chart: GlucoseChartPresentation, thresholds: GlucoseStatsThresholds): GlucoseStatistics {
        val series = when (chart) {
            is GlucoseChartPresentation.Unavailable -> return GlucoseStatistics.Unavailable(chart.cause, chart.detail)
            is GlucoseChartPresentation.Series -> chart
        }
        val values = series.points.map { it.valueMgDl }
        if (values.isEmpty()) {
            return GlucoseStatistics.NoReadings(series.fromEpochMs, series.toEpochMs, series.excludedReadings)
        }
        val n = values.size
        val windowMs = series.toEpochMs - series.fromEpochMs
        val coverage = GlucoseStatsCoverage(windowMs, series.gaps.sumOf { it.toEpochMs - it.fromEpochMs }, series.gaps.size)
        val low = thresholds.rangeLowMgDl
        val high = thresholds.rangeHighMgDl
        val inRange = if (low != null && high != null) {
            val count = values.count { it in low..high }
            GlucoseStatsShare.Share(low, high, count, percent(count, n))
        } else GlucoseStatsShare.NotDeclared
        val below = low?.let { threshold -> GlucoseStatsCount.Counted(threshold, values.count { it < threshold }) }
            ?: GlucoseStatsCount.NotDeclared
        val above = high?.let { threshold -> GlucoseStatsCount.Counted(threshold, values.count { it > threshold }) }
            ?: GlucoseStatsCount.NotDeclared
        val veryHigh = thresholds.veryHighAboveMgDl?.let { threshold ->
            GlucoseStatsCount.Counted(threshold, values.count { it > threshold })
        } ?: GlucoseStatsCount.NotDeclared
        return GlucoseStatistics.Computed(
            fromEpochMs = series.fromEpochMs,
            toEpochMs = series.toEpochMs,
            readings = n,
            excludedReadings = series.excludedReadings,
            coverage = coverage,
            meanMgDl = round(values.sumOf { it.toLong() }.toDouble() / n),
            minMgDl = values.min(),
            maxMgDl = values.max(),
            inRange = inRange,
            belowRange = below,
            veryHigh = veryHigh,
            sumMgDl = values.sumOf { it.toLong() },
            aboveRange = above,
        )
    }

    /**
     * The share of [count] in [readings] as a percentage with one decimal, the rule of the time in range (Legacy's
     * `round(count / n * 100, 1)`); the clinic report uses it for every share of readings (ADR 0085).
     */
    public fun percent(count: Int, readings: Int): Double {
        require(readings > 0 && count in 0..readings) { "glucose_stats.share_out_of_domain" }
        return roundToTenthHalfEven(count.toDouble() / readings * 100)
    }

    /**
     * Python's `round(value, 1)` for a value from 0: the exact binary value to the nearest tenth, ties to even. A
     * product `value * 10` could round onto a false tie, so the comparison is made on the mantissa.
     */
    internal fun roundToTenthHalfEven(value: Double): Double {
        // Shares are 0..100; the bound keeps the mantissa arithmetic below inside a Long.
        require(value in 0.0..1.0e3) { "glucose_stats.value_out_of_domain" }
        if (value == 0.0) return 0.0
        val bits = value.toRawBits()
        val exponent = ((bits shr 52) and 0x7FF).toInt()
        val fraction = bits and ((1L shl 52) - 1)
        val mantissa = if (exponent == 0) fraction else fraction or (1L shl 52)
        val shift = -(if (exponent == 0) -1074 else exponent - 1075) // above 0: every value up to 1000 has a fraction part
        val tens = mantissa * 10 // below 2^57
        if (shift >= 58) return 0.0 // tens * 2^-shift < 0.5
        var tenths = tens shr shift
        val remainder = tens - (tenths shl shift)
        val half = 1L shl (shift - 1)
        if (remainder > half || (remainder == half && tenths % 2 == 1L)) tenths += 1
        return tenths / 10.0
    }
}
