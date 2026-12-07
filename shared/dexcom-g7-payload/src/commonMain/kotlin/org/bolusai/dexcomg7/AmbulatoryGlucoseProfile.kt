package org.bolusai.dexcomg7

/**
 * Provenance of the ambulatory glucose profile of the clinic report (ADR 0099). The profile is the distribution of the
 * shown readings by hour of the day: for each of the 24 local hours, the 5th, 25th, 50th (median), 75th and 95th
 * percentiles of the readings measured in that hour, on any day of the period. Percentiles are the standard AGP set
 * (Bergenstal et al., Diabetes Technol Ther 2013;15:198-211; Battelino et al., Diabetes Care 2019;42:1593-1603).
 *
 * Percentile method, declared: linear interpolation between the closest ranks of the sorted values, Hyndman & Fan
 * type 7 (the default of R, NumPy and Excel's PERCENTILE.INC): for n sorted values x₀…xₙ₋₁ and a percentile p,
 * h = (n − 1)·p/100 and the value is x⌊h⌋ + (h − ⌊h⌋)·(x⌊h⌋₊₁ − x⌊h⌋). With whole mg/dL readings and whole percentiles the
 * result is an exact number of hundredths of mg/dL, kept as such.
 *
 * Informative only: no calculation, dose, alert or forecast reads it. Candidate rule, `usableForTreatment = false`.
 */
public object AmbulatoryGlucoseProfileRules {
    public const val RULE_VERSION: String = "glucose_stats.agp_hourly_percentiles.v1"
    public const val PERCENTILE_METHOD: String = "hyndman_fan_type_7_linear_between_closest_ranks"
    public const val VALIDATION: String = "candidate_rule_not_treatment_authority"

    /** The percentiles of the profile, the standard AGP set. */
    public val PERCENTILES: List<Int> = listOf(5, 25, 50, 75, 95)

    /** Hours of a day; the profile has one entry for each, in order. */
    public const val HOURS: Int = 24
}

/** A percentile of whole mg/dL readings: an exact number of hundredths of mg/dL. */
public data class GlucosePercentile(val percentile: Int, val hundredthsMgDl: Long) {
    public val mgDl: Double get() = hundredthsMgDl / 100.0

    /** The value to the nearest whole mg/dL, ties to even, computed on the exact hundredths. */
    public val roundedMgDl: Long
        get() {
            val whole = hundredthsMgDl / 100
            val rest = hundredthsMgDl % 100
            return when {
                rest > 50 -> whole + 1
                rest < 50 -> whole
                else -> if (whole % 2 == 0L) whole else whole + 1
            }
        }
}

/** One hour of the day of the profile. */
public sealed interface HourProfile {
    public val hour: Int

    /** No shown reading was measured in this hour on any day of the period: nothing is drawn, nothing is filled. */
    public data class NoReadings(override val hour: Int) : HourProfile

    /** [percentiles] in the order of [AmbulatoryGlucoseProfileRules.PERCENTILES], over [readings] readings. */
    public data class Computed(override val hour: Int, val readings: Int, val percentiles: List<GlucosePercentile>) :
        HourProfile {
        public fun of(percentile: Int): GlucosePercentile = percentiles.single { it.percentile == percentile }
        public val median: GlucosePercentile get() = of(50)
    }
}

public sealed interface AmbulatoryGlucoseProfile {
    /** The readings could not be read: the same causes that leave the chart without readings. */
    public data class Unavailable(val cause: NoReadingCause, val detail: String?) : AmbulatoryGlucoseProfile

    /** No shown reading in the period: no profile at all. */
    public data class NoReadings(val fromEpochMs: Long, val toEpochMs: Long) : AmbulatoryGlucoseProfile

    /** [hours] has exactly 24 entries, hour 0 to 23. */
    public data class Computed(val fromEpochMs: Long, val toEpochMs: Long, val readings: Int, val hours: List<HourProfile>) :
        AmbulatoryGlucoseProfile {
        public val ruleVersion: String get() = AmbulatoryGlucoseProfileRules.RULE_VERSION
        public val usableForTreatment: Boolean get() = false
    }
}

/**
 * Pure ambulatory glucose profile of the readings the chart presentation shows (ADR 0099). The hour of the day of an
 * instant depends on the zone of the user; this module has no calendar, so the caller passes [hourOfDay], which must
 * answer 0 to 23. Nothing is read, filled, interpolated in time or converted.
 */
public object ComputeAmbulatoryGlucoseProfile {
    public fun compute(chart: GlucoseChartPresentation, hourOfDay: (epochMs: Long) -> Int): AmbulatoryGlucoseProfile {
        val series = when (chart) {
            is GlucoseChartPresentation.Unavailable -> return AmbulatoryGlucoseProfile.Unavailable(chart.cause, chart.detail)
            is GlucoseChartPresentation.Series -> chart
        }
        if (series.points.isEmpty()) return AmbulatoryGlucoseProfile.NoReadings(series.fromEpochMs, series.toEpochMs)
        val byHour = series.points.groupBy { point ->
            hourOfDay(point.measuredAtEpochMs).also {
                require(it in 0 until AmbulatoryGlucoseProfileRules.HOURS) { "glucose_stats.agp.hour_out_of_day" }
            }
        }
        val hours = (0 until AmbulatoryGlucoseProfileRules.HOURS).map { hour ->
            val values = byHour[hour]?.map { it.valueMgDl }?.sorted()
            if (values == null) HourProfile.NoReadings(hour)
            else HourProfile.Computed(hour, values.size,
                AmbulatoryGlucoseProfileRules.PERCENTILES.map { GlucosePercentile(it, percentileHundredths(values, it)) })
        }
        return AmbulatoryGlucoseProfile.Computed(series.fromEpochMs, series.toEpochMs, series.points.size, hours)
    }

    /**
     * Type 7 percentile of ascending whole values, in exact hundredths: h = (n − 1)·p/100, so
     * 100·value = 100·x⌊h⌋ + r·(x⌊h⌋₊₁ − x⌊h⌋) with r = (n − 1)·p mod 100.
     */
    public fun percentileHundredths(sorted: List<Int>, percentile: Int): Long {
        require(sorted.isNotEmpty()) { "glucose_stats.agp.no_values" }
        require(percentile in 0..100) { "glucose_stats.agp.percentile_out_of_range" }
        require(sorted.zipWithNext().all { (a, b) -> a <= b }) { "glucose_stats.agp.values_not_sorted" }
        val scaled = (sorted.size - 1).toLong() * percentile
        val low = (scaled / 100).toInt()
        val remainder = scaled % 100
        val base = sorted[low].toLong() * 100
        return if (remainder == 0L) base else base + remainder * (sorted[low + 1] - sorted[low])
    }
}

/**
 * Glucose management indicator (ADR 0099): the HbA1c a mean sensor glucose corresponds to, GMI (%) =
 * 3.31 + 0.02392 × mean glucose in mg/dL (Bergenstal et al., Diabetes Care 2018;41:2275-2280). It is computed from the
 * exact mean of the counted readings, never from the rounded mean, and rounded to one decimal, ties to even, as the
 * other shares of the statistics. Informative only; no calculation reads it.
 */
public object GlucoseManagementIndicator {
    public const val RULE_VERSION: String = "glucose_stats.gmi_bergenstal_2018.v1"
    public const val VALIDATION: String = "candidate_rule_not_treatment_authority"

    public data class Gmi(val percent: Double, val readings: Int, val exactMeanMgDl: Double) {
        public val ruleVersion: String get() = RULE_VERSION
        public val usableForTreatment: Boolean get() = false
    }

    public fun of(stats: GlucoseStatistics.Computed): Gmi {
        val mean = stats.sumMgDl.toDouble() / stats.readings
        return Gmi(ComputeGlucoseStatistics.roundToTenthHalfEven(3.31 + 0.02392 * mean), stats.readings, mean)
    }
}
