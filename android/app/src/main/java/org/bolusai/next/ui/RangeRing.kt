package org.bolusai.next.ui

import org.bolusai.dexcomg7.ComputeGlucoseStatistics
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.GlucoseStatistics
import org.bolusai.dexcomg7.GlucoseStatsShare
import org.bolusai.next.stats.StatsRangeRead

/**
 * What the ring of Inicio says (ADR 0106, owner decision of 2026-12-12: «Tiempo en rango 24 h»): the share of the
 * Dexcom readings of the last 24 h inside the range declared in «Estadísticas», or why there is none.
 */
internal sealed interface RangeRing {
    /** [share] from 0 to 1, to draw; [caption] the same figure in words, on two short lines under the ring. */
    data class Shown(val share: Double, val caption: String) : RangeRing

    /** No figure: [cause] says why in plain words. Never drawn as an empty or a full ring. */
    data class Missing(val cause: String) : RangeRing
}

/**
 * Pure text of the ring of Inicio. Nothing is computed here: the figure is the «Tiempo en rango» of «Estadísticas»
 * for 24 h (ADR 0060), from the same readings and the same declared limits. There is no default range.
 */
internal object RangeRingText {
    private const val LABEL = "Tiempo en rango 24 h"

    /** Null while the readings of the day are being read: nothing is shown, neither a figure nor a cause. */
    fun of(day: GlucoseChartPresentation?, range: StatsRangeRead?): RangeRing? {
        if (day == null) return null
        val (thresholds, problem) = GlucoseStatsText.thresholds(range)
        if (problem != null) return RangeRing.Missing("$LABEL: los límites de Estadísticas no se pueden usar ($problem)")
        return when (val stats = ComputeGlucoseStatistics.compute(day, thresholds)) {
            is GlucoseStatistics.Unavailable -> RangeRing.Missing("$LABEL: no se pueden leer las lecturas de Dexcom (" +
                listOfNotNull(stats.cause.code, stats.detail).joinToString(" · ") + ")")
            is GlucoseStatistics.NoReadings -> RangeRing.Missing("$LABEL: sin lecturas de Dexcom")
            is GlucoseStatistics.Computed -> when (val share = stats.inRange) {
                GlucoseStatsShare.NotDeclared -> RangeRing.Missing("$LABEL: escribe tu rango en Estadísticas")
                is GlucoseStatsShare.Share -> RangeRing.Shown(share.percent / 100.0,
                    "${Math.round(share.percent)} % en rango\n" +
                        // A day with holes is said: the figure is over the readings there are, not over 24 h.
                        if (stats.coverage.complete) "24 h" else "24 h con huecos")
            }
        }
    }
}
