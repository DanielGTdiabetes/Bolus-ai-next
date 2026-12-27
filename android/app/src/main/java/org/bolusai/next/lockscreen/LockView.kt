package org.bolusai.next.lockscreen

import org.bolusai.dexcomg7.DexcomReadingValidity
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.PresentGlucoseChart
import org.bolusai.dexcomg7.ReadingFreshness
import org.bolusai.engine.alerts.AlertIob
import org.bolusai.engine.alerts.CandidateGlucoseAlertRules
import org.bolusai.next.ui.GlucoseHeading
import org.bolusai.next.ui.TrendArrows
import java.math.BigDecimal
import java.math.RoundingMode

/** A stretch of the segment between two readings, from [from] to [to] (0..1 of it), in one colour; null is grey. */
internal data class HeadingPiece(val from: Double, val to: Double, val heading: GlucoseHeading?)

/**
 * What the lock screen wallpaper shows at [nowMs] (ADR 0132): the reading and the chart of Inicio, with their validity,
 * their gaps and their colours. It calculates nothing, joins only readings that follow each other and never adds one.
 */
internal class LockView(
    private val latest: LatestReadingPresentation,
    chart: GlucoseChartPresentation,
    /** The active insulin the engine computed, null when it is not asked for or is unknown: then nothing is said of it. */
    val insulinUnits: Double?,
    /** Why there is no reading, in the words of Inicio. */
    private val cause: String,
    val nowMs: Long,
) {
    val points: List<GlucoseChartPoint> = (chart as? GlucoseChartPresentation.Series)?.points.orEmpty()
    private val reading = latest as? LatestReadingPresentation.Reading

    /** True only for a reading Inicio would show as current at [nowMs]. */
    val current: Boolean = reading?.freshnessAt(nowMs) == ReadingFreshness.CURRENT

    /** The value of a current reading; an expired one is never the headline. */
    val valueMgDl: Int? = reading?.valueMgDl?.takeIf { current }

    /** Whether the line ends on the reading of the headline, so the dot may push it there. */
    val endsOnReading: Boolean = current && points.lastOrNull()?.let {
        it.measuredAtEpochMs == reading?.measuredAtEpochMs && it.valueMgDl == reading.valueMgDl
    } == true

    /** Always 50 to 200, wider in steps of 50 when a reading leaves it: the line never leaves its strip. */
    val scale: IntRange = run {
        val low = (points.minOfOrNull { it.valueMgDl } ?: SCALE_LOW) / SCALE_STEP * SCALE_STEP
        val high = ((points.maxOfOrNull { it.valueMgDl } ?: SCALE_HIGH) + SCALE_STEP - 1) / SCALE_STEP * SCALE_STEP
        minOf(low, SCALE_LOW)..maxOf(high, SCALE_HIGH)
    }

    /** First and last index of each stretch of [points] without a gap inside. */
    val runs: List<IntRange> = buildList {
        var first = 0
        points.zipWithNext().forEachIndexed { index, (a, b) ->
            if (b.measuredAtEpochMs - a.measuredAtEpochMs > PresentGlucoseChart.GAP_THRESHOLD_MS) {
                add(first..index)
                first = index + 1
            }
        }
        if (points.isNotEmpty()) add(first..points.lastIndex)
    }

    /** The colour of a value, or null, grey, while there is no current reading. */
    fun heading(mgDl: Double): GlucoseHeading? = if (current) GlucoseHeading.of(mgDl) else null

    /** The colours of the line from [a] to [b], cut where it crosses a limit. */
    fun pieces(a: GlucoseChartPoint, b: GlucoseChartPoint): List<HeadingPiece> {
        if (!current) return listOf(HeadingPiece(0.0, 1.0, null))
        val rise = (b.valueMgDl - a.valueMgDl).toDouble()
        val cuts = if (rise == 0.0) emptyList() else
            LIMITS.map { (it - a.valueMgDl) / rise }.filter { it > 0.0 && it < 1.0 }.sorted()
        return (listOf(0.0) + cuts + 1.0).zipWithNext { from, to ->
            HeadingPiece(from, to, GlucoseHeading.of(a.valueMgDl + rise * (from + to) / 2))
        }
    }

    /** The value and its arrow while it is current, the age of the last reading once it is not. */
    fun headline(hideNumber: Boolean, countedMgDl: Int? = null): String = when {
        reading == null -> NO_READING
        !current -> age(nowMs - reading.measuredAtEpochMs)
        else -> listOfNotNull(if (hideNumber) null else (countedMgDl ?: reading.valueMgDl).toString(),
            TrendArrows.of(reading.trendLiteral)?.let(TrendArrows::glyph)).joinToString(" ").ifEmpty { CURRENT_HIDDEN }
    }

    /** The line under the headline. [insulin] is the active insulin on its way to [insulinUnits]. */
    fun detail(hideNumber: Boolean, insulin: Double? = insulinUnits): String = listOfNotNull(
        when {
            reading == null -> cause
            current -> age(nowMs - reading.measuredAtEpochMs)
            hideNumber -> NOT_CURRENT
            else -> "$NOT_CURRENT · última ${reading.valueMgDl}"
        },
        insulin?.takeUnless { hideNumber }?.let(::insulinText),
    ).joinToString(" · ")

    /** How long until what is shown changes by itself: the next minute of its age, or the instant it expires. */
    fun nextChangeMs(): Long {
        if (reading == null) return MINUTE_MS
        val age = nowMs - reading.measuredAtEpochMs
        val minute = MINUTE_MS - Math.floorMod(age, MINUTE_MS)
        return if (current) minOf(minute, DexcomReadingValidity.MAX_AGE_MS + 1 - age) else minute
    }

    companion object {
        const val NO_READING = "Sin glucosa"
        const val NOT_CURRENT = "sin dato actual"
        const val CURRENT_HIDDEN = "Glucosa al día"
        private const val MINUTE_MS = 60_000L

        /** Technical presentation of the scale, as the chart of Inicio. */
        private const val SCALE_STEP = 50
        private const val SCALE_LOW = 50
        private const val SCALE_HIGH = 200

        /** The limits [GlucoseHeading] colours with (ADR 0080), where the line changes its colour. */
        private val LIMITS = listOf(
            CandidateGlucoseAlertRules.PREDICTED_LOW_BELOW_MGDL,
            CandidateGlucoseAlertRules.DROP_PREDICTED_AT_OR_BELOW_MGDL,
            CandidateGlucoseAlertRules.RISE_PREDICTED_AT_OR_ABOVE_MGDL,
            CandidateGlucoseAlertRules.HIGH_AT_OR_ABOVE_MGDL,
        ).map { it.toDouble() }

        fun age(ageMs: Long): String {
            val minutes = maxOf(0L, ageMs) / MINUTE_MS
            return if (minutes < 60) "hace $minutes min" else "hace ${minutes / 60} h ${minutes % 60} min"
        }

        /** The active insulin of [iob]; an unknown one is absent, never 0. */
        fun insulin(iob: AlertIob?): Double? = (iob as? AlertIob.Known)?.units

        /** One decimal, to be read at a glance; a rest too small for it is said so, never as none. */
        fun insulinText(units: Double): String {
            val tenths = BigDecimal(units).setScale(1, RoundingMode.HALF_EVEN)
            return when {
                units > 0.0 && tenths.signum() == 0 -> "menos de 0,1 U activas"
                tenths.signum() == 0 -> "0 U activas"
                else -> "${tenths.toPlainString().replace('.', ',')} U activas"
            }
        }
    }
}
