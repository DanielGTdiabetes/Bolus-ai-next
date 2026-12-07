package org.bolusai.next.widget

import org.bolusai.dexcomg7.DexcomReadingValidity
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.engine.candidate.SensorTrend
import org.bolusai.next.R
import org.bolusai.next.ui.DexcomReadingBlock
import org.bolusai.next.ui.GlucoseHeading
import org.bolusai.next.ui.UiText
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * What the home-screen widget shows (ADR 0083). It is the «Glucosa actual» card of Inicio, composed by
 * [DexcomReadingBlock] with the same validity and the same colour, plus the instant the widget was drawn.
 *
 * - [value]: the number with its unit, only for a reading that is current at the instant of composition.
 * - [status]: the source of a current reading, or the real cause when there is no current number.
 * - [measured]: «Medida hace N min, a las HH:mm» whenever there is a reading to age, current or expired. The clock
 *   time keeps a widget the system could not redraw honest: it never shows an age without the instant it counts from.
 * - [updated]: when the widget was drawn.
 * - [expiresAtEpochMs]: the first instant at which the shown number stops being current, null when none is shown.
 * - [trend]: the sensor arrow of the shown number (ADR 0090), null without a number or without a direction.
 */
internal data class GlucoseWidgetView(
    val value: UiText?,
    val status: UiText,
    val measured: UiText?,
    val updated: UiText,
    val heading: GlucoseHeading,
    val expiresAtEpochMs: Long?,
    val trend: SensorTrend? = null,
)

/** Pure composition of the widget with an explicit instant and zone. No dose, no calculation, no new rule. */
internal object GlucoseWidgetBlock {
    /**
     * How often the widget is redrawn while it is on the home screen, so «hace N min» advances and a reading stops
     * being shown as current when it expires. Technical presentation constant, not a clinical parameter.
     */
    const val REFRESH_INTERVAL_MS: Long = 60_000L

    private val clock = DateTimeFormatter.ofPattern("HH:mm")

    fun view(presentation: LatestReadingPresentation, zone: ZoneId, nowEpochMs: Long): GlucoseWidgetView {
        val current = DexcomReadingBlock.view(presentation, zone, nowEpochMs).current
        // The first millisecond after the validity: up to MAX_AGE_MS inclusive the reading is current (ADR 0023, C5).
        val expires = if (current.value != null && presentation is LatestReadingPresentation.Reading) {
            presentation.measuredAtEpochMs + DexcomReadingValidity.MAX_AGE_MS + 1L
        } else {
            null
        }
        return GlucoseWidgetView(current.value, current.status, current.detail,
            UiText(R.string.widget_updated, listOf(clock.format(Instant.ofEpochMilli(nowEpochMs).atZone(zone)))),
            current.heading, expires, current.trend)
    }

    /** The next redraw: one interval later, or the instant the shown number expires when that comes first. */
    fun nextRefreshAt(view: GlucoseWidgetView, nowEpochMs: Long): Long =
        minOf(nowEpochMs + REFRESH_INTERVAL_MS, view.expiresAtEpochMs ?: Long.MAX_VALUE)
}
