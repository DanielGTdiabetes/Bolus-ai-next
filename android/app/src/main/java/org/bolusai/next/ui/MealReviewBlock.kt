package org.bolusai.next.ui

import android.content.Context
import android.text.InputType
import android.widget.LinearLayout
import org.bolusai.engine.mealreview.MealFacts
import org.bolusai.engine.mealreview.MealFinding
import org.bolusai.engine.mealreview.MealReviewLimits
import org.bolusai.engine.mealreview.MealReviewOutcome
import org.bolusai.engine.mealreview.NotJudged
import org.bolusai.engine.mealreview.ReviewCheck
import org.bolusai.engine.mealreview.UncheckedCause
import org.bolusai.next.R
import org.bolusai.next.application.MealReviewInputs
import org.bolusai.next.mealreview.ReviewLimitsRead
import org.bolusai.next.mealreview.ReviewLimitsStore
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The look of a row of «Cómo fue»: its icon and its tone, which always go with the words. */
internal enum class ReviewLook(val icon: Int, val tone: DuoTone) {
    CLEAN(R.drawable.ic_star, DuoTone.GREEN),
    WAITING(R.drawable.ic_clock, DuoTone.BLUE),
    LOW(R.drawable.ic_warning, DuoTone.RED),
    RESCUED(R.drawable.ic_meal, DuoTone.CARBS),
    CORRECTED(R.drawable.ic_syringe, DuoTone.BLUE),
    HIGH(R.drawable.ic_chart, DuoTone.AMBER),
    ROSE(R.drawable.ic_pulse, DuoTone.AMBER),
    HINT(R.drawable.ic_pen, DuoTone.VIOLET),
    PROBLEM(R.drawable.ic_notice, DuoTone.AMBER),
}

/** One row: a few words in [title] and the figures or the cause in [detail]. */
internal data class ReviewRow(val key: String, val look: ReviewLook, val title: String, val detail: String?)

/** One figure under the curve. */
internal data class ReviewStat(val key: String, val value: String, val name: String)

/** «Cómo fue» of one meal: its curve and its figures first, then a row for each thing that stands out. */
internal data class MealReviewView(val rows: List<ReviewRow>, val stats: List<ReviewStat>, val unchecked: String?,
                                   val chart: GlucoseChartData?)

/**
 * Pure text of «Cómo fue» (ADR 0128): what the glucose did after a meal, in few words beside its curve. It never says why
 * or how much insulin was missing; the only hint is the dual bolus one, without units (owner, 2026-12-27).
 */
internal object MealReviewText {
    const val OPEN = "Cómo fue"
    const val CLEAN = "Nada que señalar"
    const val DUAL_HINT = "Quizá mejor un bolo dual"
    const val DUAL_HINT_DETAIL = "Fue simple y volvió a subir tarde. Una sola comida no lo demuestra."
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

    fun view(run: MealReviewInputs.Run, zone: ZoneId, chart: GlucoseChartData?): MealReviewView = when (run) {
        is MealReviewInputs.Run.Unavailable -> MealReviewView(listOf(ReviewRow("unavailable", ReviewLook.PROBLEM,
            "No se puede ver", "${unavailable(run.code)} (${run.code})")), emptyList(), null, chart)
        is MealReviewInputs.Run.Done -> when (val outcome = run.outcome) {
            is MealReviewOutcome.Pending -> MealReviewView(listOf(ReviewRow("pending", ReviewLook.WAITING, "Todavía en marcha",
                "Se verá a las ${time(outcome.untilEpochMs, zone)}")), emptyList(), null, chart)
            is MealReviewOutcome.Reviewed -> MealReviewView(buildList {
                if (outcome.clean) add(ReviewRow("clean", ReviewLook.CLEAN, CLEAN, null))
                outcome.findings.forEach { add(finding(it, run, zone)) }
                if (outcome.dualHint) add(ReviewRow("dual_hint", ReviewLook.HINT, DUAL_HINT, DUAL_HINT_DETAIL))
                if (outcome.notJudged.isNotEmpty()) add(ReviewRow("not_judged", ReviewLook.PROBLEM,
                    "El bolo no se puede juzgar", outcome.notJudged.joinToString(" · ") { notJudged(it) }))
            }, outcome.facts?.let(::stats).orEmpty(),
                outcome.unchecked.takeIf { it.isNotEmpty() }?.let { unchecked(it, outcome.nextMealAtEpochMs, zone) }, chart)
        }
    }

    private fun unavailable(code: String): String = when {
        code == MealReviewInputs.DUAL_UNREADABLE -> "No se puede leer el registro del bolo dual"
        code.startsWith("meal_review.limits") -> "Los límites guardados no se pueden leer; escríbelos en Ajustes → Análisis"
        code.startsWith("dose_ledger") -> "No se puede leer el registro de dosis"
        code.startsWith("meal_log") -> "No se puede leer el registro de comidas"
        else -> "No se pueden leer las lecturas de Dexcom"
    }

    private fun finding(finding: MealFinding, run: MealReviewInputs.Run.Done, zone: ZoneId): ReviewRow {
        fun at(epochMs: Long) = time(epochMs, zone)
        return when (finding) {
            is MealFinding.Low -> ReviewRow("low", ReviewLook.LOW, "Bajó a ${finding.reading.mgDl}",
                at(finding.reading.atEpochMs) + if (finding.afterCorrection) " · después de una corrección" else "")
            is MealFinding.Rescued -> ReviewRow("rescued", ReviewLook.RESCUED, "Hizo falta tomar hidratos",
                run.rescues.sortedBy { it.takenAtEpochMs }
                    .joinToString(" · ") { "${it.carbsText.replace('.', ',')} g a las ${at(it.takenAtEpochMs)}" })
            is MealFinding.Corrected -> ReviewRow("corrected", ReviewLook.CORRECTED, "Hizo falta corregir",
                run.corrections.sortedBy { it.takenAtEpochMs }
                    .joinToString(" · ") { "${DoseHistoryText.units(it.unitsText)} U a las ${at(it.takenAtEpochMs)}" })
            is MealFinding.PeakHigh -> ReviewRow("peak_high", ReviewLook.HIGH, "Pasó de ${finding.limitMgDl}",
                "Hasta ${finding.reading.mgDl} a las ${at(finding.reading.atEpochMs)}")
            is MealFinding.EarlyRise -> ReviewRow("early", ReviewLook.ROSE, "Subió pronto",
                "Hasta ${finding.reading.mgDl} a las ${at(finding.reading.atEpochMs)}")
            is MealFinding.EndHigh -> ReviewRow("end", ReviewLook.HIGH, "Acabó alta",
                "${finding.aboveTargetMgDl} por encima del objetivo a las 4 h")
            is MealFinding.LateRise -> ReviewRow("late", ReviewLook.ROSE, "Subió tarde",
                "De ${finding.from.mgDl} a ${finding.to.mgDl} a las ${at(finding.to.atEpochMs)}")
        }
    }

    private fun notJudged(cause: NotJudged): String = when (cause) {
        NotJudged.EXERCISE -> "Ejercicio"
        NotJudged.EXERCISE_UNKNOWN -> "No se puede leer el ejercicio"
        NotJudged.TEMPORARY_MODE -> "Modo enfermo o alcohol"
        NotJudged.READINGS_MISSING -> "Faltan lecturas"
    }

    private fun unchecked(checks: Map<ReviewCheck, UncheckedCause>, nextMeal: Long?, zone: ZoneId): String =
        "Sin comprobar: " + checks.entries.groupBy({ it.value }, { it.key }).map { (cause, of) ->
            listed(of.map {
                when (it) {
                    ReviewCheck.PEAK -> "máxima"
                    ReviewCheck.EARLY -> "subida del principio"
                    ReviewCheck.END -> "final"
                    ReviewCheck.LATE -> "subida tardía"
                }
            }) + when (cause) {
                UncheckedCause.TARGET_UNKNOWN -> " (ese bolo no guarda su objetivo)"
                UncheckedCause.READINGS_MISSING -> " (faltan lecturas)"
                UncheckedCause.AFTER_CORRECTION -> " (lo cambia lo que tomaste o pusiste después)"
                UncheckedCause.OTHER_MEAL -> " (volviste a comer" + nextMeal?.let { " a las ${time(it, zone)}" }.orEmpty() + ")"
                UncheckedCause.STARTED_ABOVE -> " (ya empezaste por encima del límite)"
            }
        }.joinToString("; ")

    private fun listed(names: List<String>) =
        if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString(", ") + " y " + names.last()

    /** A figure without its reading is a dash, never a number. */
    private fun stats(facts: MealFacts): List<ReviewStat> = listOf(
        ReviewStat("start", facts.start?.mgDl?.toString() ?: "—", "inicio"),
        ReviewStat("peak", facts.peak.mgDl.toString(), "máxima"),
        ReviewStat("lowest", facts.lowest.mgDl.toString(), "mínima"),
        ReviewStat("end", facts.end?.mgDl?.toString() ?: "—", "a las 4 h"),
    )

    private fun time(epochMs: Long, zone: ZoneId): String = CLOCK.format(Instant.ofEpochMilli(epochMs).atZone(zone))
}

/** The curve, the figures and the rows of one review, inside the card of its meal. */
internal class MealReviewViews(private val context: Context) {
    private val kit = FormKit(context)
    private val pieces = Pieces(context)

    fun show(parent: LinearLayout, id: String, view: MealReviewView) {
        view.chart?.plot?.let { plot ->
            pieces.drawing(parent, GlucoseChartCanvas(context).apply {
                show(plot)
                tag = "history:review:$id:chart"
                contentDescription = "Curva de glucosa de después de comer"
            }, 200)
        }
        if (view.stats.isNotEmpty()) {
            val cells = pieces.cells(parent)
            view.stats.forEach { pieces.stat(cells, it.value, it.name, valueTag = "history:review:$id:${it.key}") }
        }
        view.rows.forEach {
            pieces.row(parent, it.look.icon, it.look.tone, it.title, it.detail, tileDp = 40,
                titleTag = "history:review:$id:${it.key}", detailTag = "history:review:$id:${it.key}:detail")
        }
        view.unchecked?.let {
            kit.views.text(parent, it, "history:review:$id:unchecked", 12f, ink = R.color.secondary_text)
        }
    }
}

internal data class ReviewLimitsFields(val low: String, val end: String, val early: String, val late: String,
                                       val peak: String)

/** Pure rules of the form of the limits: five whole numbers above zero, proposed with the ones in use. */
internal object ReviewLimitsText {
    const val TITLE = "Límites de «Cómo fue»"
    const val HELP = "Deciden qué señala «Cómo fue» en cada comida de Historial. No cambian el cálculo del bolo."
    const val LOW = "Bajó: por debajo de (mg/dL)"
    const val PEAK = "Pasó de: por encima de esto en las 3 primeras horas (mg/dL)"
    const val END = "Acabó alta: más de esto sobre el objetivo a las 4 horas (mg/dL)"
    const val EARLY = "Subió pronto: desde esta subida en los primeros 90 min (mg/dL)"
    const val LATE = "Subió tarde: desde esta subida entre las 3 y las 4 horas (mg/dL)"
    const val SAVE = "Guardar"
    const val SAVED = "Límites guardados."
    const val INVALID = "meal_review.form.not_whole_number"
    const val NOT_STORED = "meal_review.limits_not_stored"

    /** Limits that cannot be read open blank: nothing is proposed in their place. */
    fun fields(read: ReviewLimitsRead): ReviewLimitsFields = when (read) {
        is ReviewLimitsRead.Unreadable -> ReviewLimitsFields("", "", "", "", "")
        is ReviewLimitsRead.Read -> read.limits.let {
            ReviewLimitsFields(it.lowBelowMgDl.toString(), it.endAboveTargetMgDl.toString(), it.earlyRiseMgDl.toString(),
                it.lateRiseMgDl.toString(), it.peakAboveMgDl.toString())
        }
    }

    fun summary(read: ReviewLimitsRead): String = when (read) {
        is ReviewLimitsRead.Unreadable -> "No se pueden leer; vuelve a escribirlos"
        is ReviewLimitsRead.Read -> read.limits.let {
            "Bajó de ${it.lowBelowMgDl}, pasó de ${it.peakAboveMgDl}, acabó +${it.endAboveTargetMgDl}, subió +${it.earlyRiseMgDl} y +${it.lateRiseMgDl}"
        }
    }

    /** Null when a field is not a whole number above zero. */
    fun read(fields: ReviewLimitsFields): MealReviewLimits? {
        val values = listOf(fields.low, fields.end, fields.early, fields.late, fields.peak).map { text ->
            text.trim().takeIf { it.length in 1..4 && it.all { c -> c in '0'..'9' } }?.toInt() ?: return null
        }
        if (!MealReviewLimits.valid(*values.toIntArray())) return null
        return MealReviewLimits(values[0], values[1], values[2], values[3], values[4])
    }

    fun rejected(code: String): String = when (code) {
        INVALID -> "Escribe los cinco límites con un número entero mayor que cero"
        else -> "No se han podido guardar"
    } + " ($code)."
}

/** What the form keeps while the activity lives. */
internal class ReviewLimitsModel(val store: ReviewLimitsStore) {
    var fields: ReviewLimitsFields? = null
    var rejection: String? = null
    var saved = false
    var open = false

    fun save(): Boolean {
        val limits = ReviewLimitsText.read(fields ?: return false)
        saved = limits != null && store.save(limits)
        rejection = when {
            limits == null -> ReviewLimitsText.INVALID
            !saved -> ReviewLimitsText.NOT_STORED
            else -> null
        }
        if (saved) fields = null
        return saved
    }

    fun reset() {
        fields = null
        rejection = null
        saved = false
        open = false
    }
}

/** The form of the limits in Ajustes → Análisis, with one «Guardar» (ADR 0034). */
internal class ReviewLimitsScreen(context: Context, private val content: LinearLayout, private val model: ReviewLimitsModel,
                                  private val save: () -> Unit) {
    private val kit = FormKit(context)

    fun render() {
        val stored = model.store.read()
        val fields = model.fields ?: ReviewLimitsText.fields(stored).also { model.fields = it }
        val box = kit.fold(content, ReviewLimitsText.TITLE, ReviewLimitsText.summary(stored), "review_limits:form",
            model.open || stored is ReviewLimitsRead.Unreadable) { model.open = it }
        kit.foldIcon(content, "review_limits:form", R.drawable.ic_sliders, DuoTone.VIOLET)
        kit.views.help(box, ReviewLimitsText.HELP, "review_limits:help")
        model.rejection?.let {
            kit.views.text(box, ReviewLimitsText.rejected(it), "review_limits:rejected", 14f, false, R.color.error_text)
        }
        if (model.saved) kit.views.text(box, ReviewLimitsText.SAVED, "review_limits:saved", 14f)
        fun field(hint: String, tag: String, value: String, change: (ReviewLimitsFields, String) -> ReviewLimitsFields) {
            kit.field(box, hint, "review_limits:$tag", value) { typed ->
                model.fields = model.fields?.let { change(it, typed) }
                model.saved = false
            }.inputType = InputType.TYPE_CLASS_NUMBER
        }
        field(ReviewLimitsText.LOW, "low", fields.low) { f, v -> f.copy(low = v) }
        field(ReviewLimitsText.PEAK, "peak", fields.peak) { f, v -> f.copy(peak = v) }
        field(ReviewLimitsText.END, "end", fields.end) { f, v -> f.copy(end = v) }
        field(ReviewLimitsText.EARLY, "early", fields.early) { f, v -> f.copy(early = v) }
        field(ReviewLimitsText.LATE, "late", fields.late) { f, v -> f.copy(late = v) }
        kit.views.primary(box, ReviewLimitsText.SAVE, "review_limits:save", true, save)
    }
}
