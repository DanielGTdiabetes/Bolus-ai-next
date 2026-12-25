package org.bolusai.next.ui

import android.content.Context
import android.text.InputType
import android.widget.LinearLayout
import org.bolusai.dexcomg7.ComputeGlucoseStatistics
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.GlucoseStatistics
import org.bolusai.dexcomg7.GlucoseStatisticsRules
import org.bolusai.dexcomg7.GlucoseStatsCount
import org.bolusai.dexcomg7.GlucoseStatsShare
import org.bolusai.dexcomg7.GlucoseStatsThresholds
import org.bolusai.dexcomg7.GlucoseStatsWindow
import org.bolusai.dexcomg7.PresentGlucoseChart
import org.bolusai.next.R
import org.bolusai.next.stats.StatsRangeRead
import org.bolusai.next.stats.StatsRangeStore
import org.bolusai.next.stats.StatsRangeValues
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One line of «Estadísticas»: [key] ends its tag; [cause] marks a figure that has no value and says why. */
internal data class StatsLine(val key: String, val text: String, val cause: Boolean = false)

/** What the form of the limits shows and the user types. */
internal data class StatsRangeFields(val low: String, val high: String, val veryHigh: String)

/** What a «Guardar» of the limits amounts to. */
internal sealed interface StatsRangeChange {
    data class Invalid(val code: String) : StatsRangeChange
    data class Values(val values: StatsRangeValues) : StatsRangeChange
}

/**
 * Pure text and form rules of «Estadísticas» (ADR 0060): bolus_ai's `/stats` over the local Dexcom readings. Every
 * figure says what it counts; a figure whose limit is not declared, or whose readings are missing, says so instead of
 * showing a number.
 */
internal object GlucoseStatsText {
    const val HELP = "Cada lectura de Dexcom guardada en este móvil cuenta una vez. " +
        "Los límites los escribes tú; sin ellos no se calcula la cifra que los necesita."
    const val RANGE_TITLE = "Límites"
    const val RANGE_HELP = "Se guardan solo en este móvil y solo sirven para estas cifras. En blanco: sin límite."
    const val LOW = "Rango: desde (mg/dL)"
    const val HIGH = "Rango: hasta (mg/dL)"
    const val VERY_HIGH = "Muy altas: por encima de (mg/dL)"
    const val SAVE = "Guardar"
    const val SAVED = "Límites guardados."
    const val NOT_STORED = "stats.range.not_stored"
    const val NOT_WHOLE_NUMBER = "stats.form.not_whole_number"
    private val MOMENT = DateTimeFormatter.ofPattern("dd/MM HH:mm")

    fun period(window: GlucoseStatsWindow): String = when (window) {
        GlucoseStatsWindow.DAY -> "24 h"
        GlucoseStatsWindow.WEEK -> "7 días"
        GlucoseStatsWindow.TWO_WEEKS -> "14 días"
        GlucoseStatsWindow.MONTH -> "30 días"
    }

    private fun last(window: GlucoseStatsWindow): String = when (window) {
        GlucoseStatsWindow.DAY -> "las últimas 24 h"
        else -> "los últimos ${period(window)}"
    }

    internal fun decimal(tenths: Long): String = "${tenths / 10},${tenths % 10}"

    internal fun readings(count: Int) = if (count == 1) "1 lectura" else "$count lecturas"

    private fun duration(ms: Long): String {
        val minutes = ms / 60_000L
        return when {
            minutes < 60 -> "$minutes min"
            minutes % 60 == 0L -> "${minutes / 60} h"
            else -> "${minutes / 60} h ${minutes % 60} min"
        }
    }

    /** The limits to compute with, or the code of why the stored ones cannot be used. */
    fun thresholds(read: StatsRangeRead?): Pair<GlucoseStatsThresholds, String?> = when (read) {
        null -> GlucoseStatsThresholds.NONE to "stats.range.read_pending"
        is StatsRangeRead.Unreadable -> GlucoseStatsThresholds.NONE to read.code
        is StatsRangeRead.Read -> when (val check = GlucoseStatsThresholds.of(read.values.rangeLowMgDl,
            read.values.rangeHighMgDl, read.values.veryHighAboveMgDl)) {
            is GlucoseStatsThresholds.Check.Valid -> check.thresholds to null
            is GlucoseStatsThresholds.Check.Rejected -> GlucoseStatsThresholds.NONE to check.code
        }
    }

    internal fun unusable(code: String) = "los límites guardados no se pueden usar ($code); vuelve a escribirlos abajo"

    /** The lines of the statistics of [window], from the readings [chart] presents and the stored limits [range]. */
    fun lines(chart: GlucoseChartPresentation?, range: StatsRangeRead?, window: GlucoseStatsWindow, zone: ZoneId): List<StatsLine> {
        if (chart == null) return listOf(StatsLine("pending", "Leyendo las lecturas de Dexcom…"))
        val (thresholds, rangeProblem) = thresholds(range)
        val unusable = rangeProblem?.let(::unusable)
        return when (val stats = ComputeGlucoseStatistics.compute(chart, thresholds)) {
            is GlucoseStatistics.Unavailable -> listOf(StatsLine("unavailable",
                "No se pueden leer las lecturas de Dexcom (" + listOfNotNull(stats.cause.code, stats.detail).joinToString(" · ") +
                    "): no hay estadísticas.", cause = true))
            is GlucoseStatistics.NoReadings -> listOfNotNull(
                StatsLine("empty", "Sin lecturas de Dexcom en ${last(window)}: no hay estadísticas.", cause = true),
                excluded(stats.excludedReadings),
            )
            is GlucoseStatistics.Computed -> listOfNotNull(
                StatsLine("readings", "${readings(stats.readings)} de Dexcom entre el " +
                    "${moment(stats.fromEpochMs, zone)} y el ${moment(stats.toEpochMs, zone)}"),
                coverage(stats),
                StatsLine("mean", "Media: ${stats.meanMgDl.toLong()} mg/dL"),
                when (val share = stats.inRange) {
                    GlucoseStatsShare.NotDeclared -> StatsLine("in_range", "Tiempo en rango: " +
                        (unusable ?: "sin rango declarado; escríbelo abajo") + ".", cause = true)
                    is GlucoseStatsShare.Share -> StatsLine("in_range",
                        "Tiempo en rango (${share.lowMgDl}–${share.highMgDl} mg/dL): " +
                            "${decimal(Math.round(share.percent * 10))} % (${share.count} de ${readings(stats.readings)})" +
                            if (stats.coverage.complete) "" else ", sobre las lecturas que hay, no sobre todo el periodo")
                },
                when (val below = stats.belowRange) {
                    GlucoseStatsCount.NotDeclared -> StatsLine("below", "Por debajo del rango: " +
                        (unusable ?: "sin rango declarado") + ".", cause = true)
                    is GlucoseStatsCount.Counted ->
                        StatsLine("below", "Por debajo de ${below.thresholdMgDl} mg/dL: ${readings(below.count)}")
                },
                when (val high = stats.veryHigh) {
                    GlucoseStatsCount.NotDeclared -> StatsLine("very_high", "Muy altas: " +
                        (unusable ?: "sin límite declarado") + ".", cause = true)
                    is GlucoseStatsCount.Counted ->
                        StatsLine("very_high", "Por encima de ${high.thresholdMgDl} mg/dL: ${readings(high.count)}")
                },
                StatsLine("extremes", "Mínima: ${stats.minMgDl} mg/dL · Máxima: ${stats.maxMgDl} mg/dL"),
                excluded(stats.excludedReadings),
            )
        }
    }

    private fun moment(epochMs: Long, zone: ZoneId): String = MOMENT.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    private fun coverage(stats: GlucoseStatistics.Computed): StatsLine = if (stats.coverage.complete) {
        StatsLine("coverage", "Cobertura completa: ningún hueco de más de " +
            "${PresentGlucoseChart.GAP_THRESHOLD_MS / 60_000L} min sin lectura")
    } else {
        val gaps = stats.coverage.gaps
        StatsLine("coverage", "Cobertura: ${decimal(stats.coverage.coveredPerMille.toLong())} % del periodo · " +
            "${if (gaps == 1) "1 hueco" else "$gaps huecos"} sin lecturas (${duration(stats.coverage.gapMs)} en total)",
            cause = true)
    }

    private fun excluded(count: Int): StatsLine? = if (count <= 0) null else StatsLine("excluded",
        "${if (count == 1) "1 lectura guardada no se cuenta" else "$count lecturas guardadas no se cuentan"}: " +
            "repetidas o en conflicto en el mismo instante, fuera del intervalo del sensor o medidas después de recibirse.")

    fun fields(read: StatsRangeRead?): StatsRangeFields {
        val values = (read as? StatsRangeRead.Read)?.values ?: StatsRangeValues.NONE
        return StatsRangeFields(values.rangeLowMgDl?.toString().orEmpty(), values.rangeHighMgDl?.toString().orEmpty(),
            values.veryHighAboveMgDl?.toString().orEmpty())
    }

    /** Whole numbers only; blank is "not declared". The structure is the common rule's. */
    fun read(fields: StatsRangeFields): StatsRangeChange {
        fun number(text: String): Result<Int?> {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return Result.success(null)
            return trimmed.takeIf { it.length <= 4 && it.all(Char::isDigit) }?.let { Result.success(it.toInt()) }
                ?: Result.failure(IllegalArgumentException(NOT_WHOLE_NUMBER))
        }
        val low = number(fields.low).getOrElse { return StatsRangeChange.Invalid(NOT_WHOLE_NUMBER) }
        val high = number(fields.high).getOrElse { return StatsRangeChange.Invalid(NOT_WHOLE_NUMBER) }
        val veryHigh = number(fields.veryHigh).getOrElse { return StatsRangeChange.Invalid(NOT_WHOLE_NUMBER) }
        return when (val check = GlucoseStatsThresholds.of(low, high, veryHigh)) {
            is GlucoseStatsThresholds.Check.Rejected -> StatsRangeChange.Invalid(check.code)
            is GlucoseStatsThresholds.Check.Valid -> StatsRangeChange.Values(StatsRangeValues(low, high, veryHigh))
        }
    }

    fun rejected(code: String): String = when (code) {
        NOT_WHOLE_NUMBER -> "Escribe cada límite en mg/dL con un número entero, o déjalo en blanco"
        GlucoseStatisticsRules.THRESHOLD_NOT_POSITIVE -> "Cada límite es un número entero mayor que cero"
        GlucoseStatisticsRules.RANGE_INCOMPLETE -> "El rango necesita «desde» y «hasta», o ninguno de los dos"
        GlucoseStatisticsRules.RANGE_REVERSED -> "«Desde» tiene que ser menor que «hasta»"
        NOT_STORED -> "No se han podido guardar"
        else -> "No se han guardado"
    } + " ($code)."
}

/** What «Estadísticas» keeps while the activity lives: the period, the readings read for it, the limits and the form. */
internal class GlucoseStatsModel(val store: StatsRangeStore) {
    var window = GlucoseStatsWindow.DAY
    var chart: GlucoseChartPresentation? = null
        private set
    var range: StatsRangeRead? = null
        private set
    /** The typed form; null until the screen opens it from the stored limits. */
    var fields: StatsRangeFields? = null
    var rejection: String? = null
    var saved = false
    /** Whether the form of the limits is open; null until the person folds or opens it. */
    var formOpen: Boolean? = null

    /** The figures of one read, with what they were computed from. */
    private class Shown(val chart: GlucoseChartPresentation?, val range: StatsRangeRead?, val window: GlucoseStatsWindow,
                        val zone: ZoneId, val figures: StatsFigures)
    private var shown: Shown? = null

    /** What the screen shows. Computed once per read of the readings or the limits, not on each repaint (ADR 0119). */
    fun figures(zone: ZoneId): StatsFigures = shown
        ?.takeIf { it.chart === chart && it.range == range && it.window == window && it.zone == zone }?.figures
        ?: GlucoseStatsDetailText.figures(chart, range, window, zone).also { shown = Shown(chart, range, window, zone, it) }

    /** Reads the readings of [window] ending at [nowEpochMs] and the stored limits. */
    fun load(nowEpochMs: Long, readings: (Long, Long) -> GlucoseChartPresentation) {
        chart = readings(nowEpochMs, window.windowMs)
        range = store.read()
    }

    /** Stores the typed limits; true when they were stored. */
    fun save(): Boolean {
        val change = GlucoseStatsText.read(fields ?: return false)
        saved = false
        when (change) {
            is StatsRangeChange.Invalid -> rejection = change.code
            is StatsRangeChange.Values -> if (store.save(change.values)) {
                rejection = null
                saved = true
                fields = null
            } else rejection = GlucoseStatsText.NOT_STORED
        }
        range = store.read()
        return saved
    }

    fun reset() {
        window = GlucoseStatsWindow.DAY
        chart = null
        range = null
        shown = null
        fields = null
        formOpen = null
        rejection = null
        saved = false
    }
}

/** «Estadísticas» (ADR 0060): the period, the figures and the form of the limits with one «Guardar». Views only. */
internal class GlucoseStatsScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: GlucoseStatsModel,
    private val zone: ZoneId,
    private val choose: (GlucoseStatsWindow) -> Unit,
    private val save: () -> Unit,
) {
    private val kit = FormKit(context)

    private companion object { val PERCENT = Regex("[0-9]+(?:,[0-9]+)? %") }

    fun render() {
        kit.choices(content, GlucoseStatsWindow.entries.map { window ->
            FormKit.Option(GlucoseStatsText.period(window), "stats:window:${window.name}", window == model.window) {
                choose(window)
            }
        })
        val figures = model.figures(zone)
        val detail = GlucoseStatsDetailViews(context, kit)
        // ADR 0126: the share of each range first; the figures and the reasons of a missing one under it.
        figures.bar?.let { bar ->
            val share = figures.lines.firstOrNull { it.key == "in_range" && !it.cause }?.let { PERCENT.find(it.text)?.value }
            detail.bar(kit.card(content, null, "stats:ranges"), bar, share)
        }
        val box = kit.card(content, null, "stats:figures")
        figures.lines.forEach { line ->
            kit.views.text(box, line.text, "stats:${line.key}", if (line.key == "mean") 17f else 15f, line.key == "mean",
                if (line.cause) R.color.error_text else R.color.primary_text).also { if (!line.cause) kit.views.named(it) }
        }
        kit.views.help(box, GlucoseStatsText.HELP, "stats:help")
        detail.blocks(content, figures)
        form()
    }

    private fun form() {
        val fields = model.fields ?: GlucoseStatsText.fields(model.range).also { model.fields = it }
        val missing = GlucoseStatsText.fields(model.range).let { it.low.isBlank() || it.high.isBlank() }
        val box = kit.fold(content, GlucoseStatsText.RANGE_TITLE, listOfNotNull(
            "${fields.low} a ${fields.high} mg/dL".takeIf { !missing },
            fields.veryHigh.takeIf { it.isNotBlank() }?.let { "muy altas, más de $it" }).joinToString(", ").ifEmpty { null },
            "stats:form", model.formOpen ?: (missing || model.rejection != null || model.saved)) { model.formOpen = it }
        kit.foldIcon(content, "stats:form", R.drawable.ic_sliders, DuoTone.VIOLET)
        kit.views.help(box, GlucoseStatsText.RANGE_HELP, "stats:form:help")
        model.rejection?.let {
            kit.views.text(box, GlucoseStatsText.rejected(it), "stats:form:rejected", 14f, false, R.color.error_text)
        }
        if (model.saved) kit.views.text(box, GlucoseStatsText.SAVED, "stats:form:saved", 14f)
        fun update(change: (StatsRangeFields) -> StatsRangeFields) {
            model.fields = model.fields?.let(change)
            model.saved = false
        }
        kit.field(box, GlucoseStatsText.LOW, "stats:form:low", fields.low) { v -> update { it.copy(low = v) } }
            .inputType = InputType.TYPE_CLASS_NUMBER
        kit.field(box, GlucoseStatsText.HIGH, "stats:form:high", fields.high) { v -> update { it.copy(high = v) } }
            .inputType = InputType.TYPE_CLASS_NUMBER
        kit.field(box, GlucoseStatsText.VERY_HIGH, "stats:form:very_high", fields.veryHigh) { v ->
            update { it.copy(veryHigh = v) }
        }.inputType = InputType.TYPE_CLASS_NUMBER
        kit.views.primary(box, GlucoseStatsText.SAVE, "stats:form:save", true, save)
    }
}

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
