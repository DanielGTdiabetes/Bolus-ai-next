package org.bolusai.next.ui

import org.bolusai.dexcomg7.ComputeGlucoseStatsDetail
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.GlucoseDayBlock
import org.bolusai.dexcomg7.GlucoseDayBlockStatistics
import org.bolusai.dexcomg7.GlucoseManagementIndicator
import org.bolusai.dexcomg7.GlucoseRangeBreakdown
import org.bolusai.dexcomg7.GlucoseRangePart
import org.bolusai.dexcomg7.GlucoseRangeShare
import org.bolusai.dexcomg7.GlucoseStatsCoverage
import org.bolusai.dexcomg7.GlucoseStatsDetail
import org.bolusai.dexcomg7.GlucoseStatsDetailRules
import org.bolusai.dexcomg7.GlucoseStatsPortion
import org.bolusai.dexcomg7.GlucoseStatsWindow
import org.bolusai.dexcomg7.GlucoseVariability
import org.bolusai.next.stats.DayBlockSpans
import org.bolusai.next.stats.StatsRangeRead
import java.time.ZoneId

/** Everything «Estadísticas» shows of one read of the readings and the limits. */
internal data class StatsFigures(
    val lines: List<StatsLine>,
    /** The bar of the period; null without readings or without a declared range. */
    val bar: RangeBarData?,
    /** Why the blocks have no figures of the range; null when they have them. */
    val blocksNote: String?,
    /** The blocks of the day; empty without any reading in the period. */
    val blocks: List<StatsBlockFigures>,
)

/** One block of the day: [title] and how a screen reader says it, its figures and its bar. */
internal data class StatsBlockFigures(
    val key: String,
    val title: String,
    val spokenTitle: String,
    val lines: List<StatsLine>,
    val bar: RangeBarData?,
)

/**
 * Pure text of the figures of ADR 0119: time below 54 mg/dL, variability, estimated HbA1c, the bar of the ranges and
 * the blocks of the day. It adds them to the lines of [GlucoseStatsText], which stay as they are. Only results and the
 * cause of a missing one: no patterns and no advice.
 */
internal object GlucoseStatsDetailText {
    const val BLOCKS_TITLE = "Por horas del día"
    private const val HBA1C = "HbA1c estimada (GMI)"
    private const val VARIABILITY = "Variabilidad (CV)"

    /** Two columns of blocks from this width: the inner screen of a foldable. Technical presentation constant. */
    private const val TWO_COLUMNS_FROM_DP = 600

    fun columns(screenWidthDp: Int, fontScale: Float): Int =
        if (screenWidthDp >= TWO_COLUMNS_FROM_DP && fontScale <= 1.3f) 2 else 1

    /** Every figure of the screen, computed here once per read of the readings and the limits. */
    fun figures(chart: GlucoseChartPresentation?, range: StatsRangeRead?, window: GlucoseStatsWindow, zone: ZoneId): StatsFigures {
        val base = GlucoseStatsText.lines(chart, range, window, zone)
        val (thresholds, problem) = GlucoseStatsText.thresholds(range)
        val detail = (chart as? GlucoseChartPresentation.Series)?.let {
            ComputeGlucoseStatsDetail.compute(it, thresholds, DayBlockSpans.of(it.fromEpochMs, it.toEpochMs, zone))
        }
        return when (detail) {
            null, GlucoseStatsDetail.NoFigures -> StatsFigures(base, null, null, emptyList())
            is GlucoseStatsDetail.Computed -> StatsFigures(
                lines = base.flatMap { line ->
                    when (line.key) {
                        "mean" -> listOf(line, indicator(detail.managementIndicator, window), variability(detail))
                        "below" -> listOfNotNull(line.takeUnless { startsAtLevel2(detail.range) },
                            belowLevel2(detail.belowLevel2, detail.readings))
                        else -> listOf(line)
                    }
                },
                bar = bar(detail.range, "Reparto de las lecturas en mg/dL"),
                blocksNote = when (detail.range) {
                    GlucoseRangeBreakdown.NotDeclared -> "En rango y por debajo del rango: " +
                        (problem?.let(GlucoseStatsText::unusable) ?: "sin rango declarado; escríbelo abajo") + "."
                    is GlucoseRangeBreakdown.Declared -> null
                },
                blocks = detail.blocks.map(::block),
            )
        }
    }

    private fun percent(value: Double) = "${GlucoseStatsText.decimal(Math.round(value * 10))} %"

    private fun indicator(indicator: GlucoseManagementIndicator, window: GlucoseStatsWindow): StatsLine {
        val needed = "${GlucoseStatsDetailRules.SUFFICIENT_COVERED_PERCENT} % de lecturas"
        val days = "${GlucoseStatsDetailRules.SUFFICIENT_DAYS} días"
        return when (indicator) {
            is GlucoseManagementIndicator.Computed -> StatsLine("gmi", "$HBA1C: ${percent(indicator.percent)}")
            // Not a fault of the readings: the chosen period is short, so it is not marked as one.
            is GlucoseManagementIndicator.PeriodTooShort -> StatsLine("gmi",
                "$HBA1C: hacen falta $days con el $needed; este periodo es de ${GlucoseStatsText.period(window)}.")
            is GlucoseManagementIndicator.NotEnoughCoverage -> StatsLine("gmi", "$HBA1C: " +
                (if (window == GlucoseStatsWindow.TWO_WEEKS) "hacen falta $days con el $needed"
                else "hace falta el $needed en los ${GlucoseStatsText.period(window)}") +
                "; hay ${GlucoseStatsText.decimal(indicator.coveredPerMille.toLong())} %.", cause = true)
        }
    }

    /** The reference is of the consensus for a sufficient period, the one that also gives the estimated HbA1c. */
    private fun variability(detail: GlucoseStatsDetail.Computed): StatsLine = when (val variability = detail.variability) {
        GlucoseVariability.NeedsTwoReadings -> StatsLine("variability", "$VARIABILITY: hace falta más de una lectura.", cause = true)
        is GlucoseVariability.Computed -> StatsLine("variability", "$VARIABILITY: ${percent(variability.percent)}" +
            if (detail.managementIndicator is GlucoseManagementIndicator.Computed) {
                " (referencia: ${GlucoseStatsDetailRules.VARIATION_REFERENCE_PERCENT} % o menos)"
            } else "")
    }

    /** [readings] is the total the share is of, said once for the period and with its own line in a block. */
    private fun below(key: String, thresholdMgDl: Int, portion: GlucoseStatsPortion, readings: Int? = null) = StatsLine(key,
        "Por debajo de $thresholdMgDl mg/dL: ${percent(portion.percent)} (" +
            (readings?.let { "${portion.count} de ${GlucoseStatsText.readings(it)}" } ?: GlucoseStatsText.readings(portion.count)) + ")")

    private fun belowLevel2(portion: GlucoseStatsPortion, readings: Int? = null) =
        below("below_54", GlucoseStatsDetailRules.LEVEL_2_LOW_BELOW_MGDL, portion, readings)

    /** The person's own limit is 54 too: the figure of level 2 says it, with its share, and it is not said twice. */
    private fun startsAtLevel2(range: GlucoseRangeBreakdown) =
        (range as? GlucoseRangeBreakdown.Declared)?.lowMgDl == GlucoseStatsDetailRules.LEVEL_2_LOW_BELOW_MGDL

    private fun block(statistics: GlucoseDayBlockStatistics): StatsBlockFigures {
        val block = statistics.block
        val title = "${block.fromHour}–${block.toHour} h"
        val spoken = "De ${block.fromHour} a ${block.toHour} horas"
        return when (statistics) {
            is GlucoseDayBlockStatistics.NoReadings -> StatsBlockFigures(block.name, title, spoken,
                listOf(StatsLine("empty", "Sin lecturas de Dexcom.", cause = true)), null)
            is GlucoseDayBlockStatistics.Computed -> {
                val range = statistics.range as? GlucoseRangeBreakdown.Declared
                StatsBlockFigures(block.name, title, spoken, listOfNotNull(
                    StatsLine("mean", "Media: ${statistics.meanMgDl.toLong()} mg/dL"),
                    range?.let {
                        StatsLine("in_range", "En rango: ${percent(it.inRange.percent)} · Por encima: ${percent(it.above.percent)}")
                    },
                    range?.takeUnless(::startsAtLevel2)?.let { below("below", it.lowMgDl, it.below) },
                    belowLevel2(statistics.belowLevel2),
                    StatsLine("readings", "${GlucoseStatsText.readings(statistics.readings)} · ${coverage(statistics.coverage)}"),
                ), bar(statistics.range, "$spoken, reparto de las lecturas en mg/dL"))
            }
        }
    }

    private fun coverage(coverage: GlucoseStatsCoverage) = if (coverage.complete) "cobertura completa"
        else "cobertura: ${GlucoseStatsText.decimal(coverage.coveredPerMille.toLong())} %"

    private fun bar(range: GlucoseRangeBreakdown, about: String): RangeBarData? = when (range) {
        GlucoseRangeBreakdown.NotDeclared -> null
        is GlucoseRangeBreakdown.Declared -> RangeBarData(
            range.parts.map { RangeBarPart(look(it.part), it.portion.count, "${label(it)}: ${percent(it.portion.percent)}") },
            "$about: " + range.parts.joinToString("; ") { "${spoken(it)}, ${percent(it.portion.percent)}" } + ".")
    }

    private fun look(part: GlucoseRangePart): RangeLook = when (part) {
        GlucoseRangePart.VERY_LOW -> RangeLook.VERY_LOW
        GlucoseRangePart.LOW -> RangeLook.LOW
        GlucoseRangePart.IN_RANGE -> RangeLook.IN_RANGE
        GlucoseRangePart.HIGH -> RangeLook.HIGH
        GlucoseRangePart.VERY_HIGH -> RangeLook.VERY_HIGH
    }

    private fun label(share: GlucoseRangeShare) = ends(share, "–", "Menos de ", "Más de ", "")

    private fun spoken(share: GlucoseRangeShare) = ends(share, " a ", "menos de ", "más de ", "de ")

    /** «Menos de 54», «54–69» or «Más de 250»: the open ends are said with the limit itself. */
    private fun ends(share: GlucoseRangeShare, to: String, under: String, over: String, from: String): String {
        val low = share.fromMgDl
        val high = share.toMgDl
        return when {
            low == null -> "$under${requireNotNull(high) + 1}"
            high == null -> "$over${low - 1}"
            low == high -> "$low"
            else -> "$from$low$to$high"
        }
    }
}
