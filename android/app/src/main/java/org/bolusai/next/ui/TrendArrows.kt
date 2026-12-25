package org.bolusai.next.ui

import androidx.core.graphics.withTranslation
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.SensorTrend
import org.bolusai.engine.candidate.SensorTrends

/**
 * The sensor arrow as the screens show it next to the glucose value (ADR 0090). Presentation only: the direction comes
 * from the single normalisation of the engine ([SensorTrends.fromLiteral]); a literal without direction or outside the
 * table shows no arrow, never a guessed one. The glyphs are those Legacy shows (`glucose_source_service.py`
 * `TREND_ARROWS` at `e48c4ab`); the words are what a screen reader says instead of the glyph.
 */
internal object TrendArrows {
    /** The arrow of a reading's literal trend, or null when it carries no direction. */
    fun of(literal: String): SensorTrend? = (SensorTrends.fromLiteral(literal) as? Input.Provided)?.value

    fun glyph(trend: SensorTrend): String = when (trend) {
        SensorTrend.DOUBLE_UP -> "↑↑"
        SensorTrend.SINGLE_UP -> "↑"
        SensorTrend.FORTY_FIVE_UP -> "↗"
        SensorTrend.FLAT -> "→"
        SensorTrend.FORTY_FIVE_DOWN -> "↘"
        SensorTrend.SINGLE_DOWN -> "↓"
        SensorTrend.DOUBLE_DOWN -> "↓↓"
    }

    fun words(trend: SensorTrend): String = when (trend) {
        SensorTrend.DOUBLE_UP -> "subiendo rápido"
        SensorTrend.SINGLE_UP -> "subiendo"
        SensorTrend.FORTY_FIVE_UP -> "subiendo despacio"
        SensorTrend.FLAT -> "estable"
        SensorTrend.FORTY_FIVE_DOWN -> "bajando despacio"
        SensorTrend.SINGLE_DOWN -> "bajando"
        SensorTrend.DOUBLE_DOWN -> "bajando rápido"
    }

    /** «142 mg/dL ↘» for the eye; [described] says «142 mg/dL, bajando despacio» for a screen reader. */
    fun withValue(valueText: String, trend: SensorTrend?): String = if (trend == null) valueText else "$valueText ${glyph(trend)}"

    fun described(valueText: String, trend: SensorTrend?): String = if (trend == null) valueText else "$valueText, ${words(trend)}"

    /**
     * ADR 0126: the same arrow as [glyph], drawn [size] long around ([cx], [cy]) in the colour of [paint]; a fast one is
     * drawn twice, as its glyph. The words of [described] go with the value next to it.
     */
    fun draw(canvas: android.graphics.Canvas, trend: SensorTrend, cx: Float, cy: Float, size: Float, paint: android.graphics.Paint) {
        val degrees = when (trend) {
            SensorTrend.DOUBLE_UP, SensorTrend.SINGLE_UP -> -90f
            SensorTrend.FORTY_FIVE_UP -> -45f
            SensorTrend.FLAT -> 0f
            SensorTrend.FORTY_FIVE_DOWN -> 45f
            SensorTrend.SINGLE_DOWN, SensorTrend.DOUBLE_DOWN -> 90f
        }
        paint.strokeWidth = size * 0.17f
        val half = size / 2f
        val head = size * 0.34f
        val offsets = if (trend == SensorTrend.DOUBLE_UP || trend == SensorTrend.DOUBLE_DOWN) listOf(-0.42f, 0.42f) else listOf(0f)
        offsets.forEach { side ->
            canvas.withTranslation(cx + side * size, cy) {
                rotate(degrees)
                drawLine(-half, 0f, half, 0f, paint)
                drawLine(half, 0f, half - head, -head, paint)
                drawLine(half, 0f, half - head, head, paint)
            }
        }
    }
}
