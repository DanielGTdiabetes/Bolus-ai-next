package org.bolusai.next.ui

import android.annotation.SuppressLint
import android.content.Context
import android.widget.LinearLayout
import org.bolusai.engine.isfcheck.IsfBucketStat
import org.bolusai.engine.isfcheck.IsfBucketStatus
import org.bolusai.engine.isfcheck.IsfCheckOutcome
import org.bolusai.engine.isfcheck.IsfCheckResult
import org.bolusai.engine.isfcheck.IsfCheckRules
import org.bolusai.engine.isfcheck.IsfEvent
import org.bolusai.engine.isfcheck.IsfSuggestion
import org.bolusai.next.R
import org.bolusai.profile.ProfileTimes
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What bolus_ai keeps of each run and lists under «Últimos análisis» (ADR 0059). No reading and no dose is in it. */
internal data class IsfRun(val atEpochMs: Long, val days: Int, val cleanEvents: Int, val recommendation: String,
                           val diffPercent: Double?) {
    fun encode(): String = listOf(atEpochMs, days, cleanEvents, recommendation, diffPercent ?: "").joinToString("|")

    companion object {
        private val RECOMMENDATIONS = setOf("increase", "decrease", "blocked_recent_hypo", "none")

        fun of(result: IsfCheckResult): IsfRun? = (result.outcome as? IsfCheckOutcome.Computed)?.let {
            IsfRun(result.calculatedAtEpochMs, result.days, it.cleanEvents, it.recommendation, it.diffPercent)
        }

        /** A line that is not a run is dropped, never repaired. */
        fun decode(line: String): IsfRun? {
            val parts = line.split('|')
            if (parts.size != 5 || parts[3] !in RECOMMENDATIONS) return null
            val at = parts[0].toLongOrNull() ?: return null
            val days = parts[1].toIntOrNull() ?: return null
            val events = parts[2].toIntOrNull() ?: return null
            val diff = if (parts[4].isEmpty()) null else parts[4].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
            return IsfRun(at, days, events, parts[3], diff)
        }
    }
}

/**
 * The last runs of «Comprobar ISF», newest first. Only the [KEPT] the screen lists are kept, as bolus_ai only ever
 * reads its last five (ADR 0034: no hidden history).
 */
internal interface IsfRunStore {
    fun read(): List<IsfRun>

    /** Returns false when the run could not be stored; the list then stays as it was. */
    fun add(run: IsfRun): Boolean

    companion object {
        const val KEPT = 5
    }
}

/** Barrier for instrumentation, like the storage guards: a test never reads or writes the runs of the installed app. */
internal object IsfRunGuard {
    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() {
        active = true
    }
}

/** One private preference of this phone; never synchronised or backed up (allowBackup=false). */
internal class StoredIsfRuns(context: Context) : IsfRunStore {
    private val preferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun read(): List<IsfRun> =
        preferences.getString(KEY, null).orEmpty().lines().mapNotNull(IsfRun::decode).take(IsfRunStore.KEPT)

    @SuppressLint("UseKtx") // The KTX form drops the result of commit(); a run that was not stored must say so.
    override fun add(run: IsfRun): Boolean = preferences.edit()
        .putString(KEY, (listOf(run) + read()).take(IsfRunStore.KEPT).joinToString("\n") { it.encode() }).commit()

    internal companion object {
        const val FILE = "isf-check"
        const val KEY = "runs"
    }
}

/** Runs of this process only: tests, and instrumentation without a synthetic store. */
internal class VolatileIsfRuns : IsfRunStore {
    private var runs = emptyList<IsfRun>()

    override fun read(): List<IsfRun> = runs

    override fun add(run: IsfRun): Boolean {
        runs = (listOf(run) + runs).take(IsfRunStore.KEPT)
        return true
    }
}

/** What Ajustes → Análisis holds while the activity lives: the span chosen, the last result and what is unfolded. */
internal class IsfCheckState {
    var days: Int = 14
    var result: IsfCheckResult? = null
    var eventsOpen: Boolean = false

    /** False when the last run could not be added to «Últimos análisis». */
    var runStored: Boolean = true
}

/** [change] is the engine's difference between the observed and the configured ISF, as a fraction; null without both. */
internal data class IsfBucketCard(val key: String, val title: String, val status: String, val lines: List<String>,
                                  val change: Double? = null, val state: IsfBucketStatus = IsfBucketStatus.INSUFFICIENT_DATA)

internal sealed interface IsfCheckView {
    /** Not run yet, or closed. */
    data object Idle : IsfCheckView

    /** It could not be computed: every real cause, in words. */
    data class Unavailable(val causes: List<String>) : IsfCheckView

    data class Done(
        val title: String,
        val hypoNotice: String?,
        val summary: String,
        val buckets: List<IsfBucketCard>,
        val eventsTitle: String,
        val events: List<String>,
        val discarded: List<String>,
    ) : IsfCheckView
}

/**
 * Pure text of «Comprobar ISF» (ADR 0059), with the wording of bolus_ai's `IsfAnalyzer`. Nothing here changes the
 * settings: a stretch with a pending suggestion points to «Sugerencias de ISF» (ADR 0073), where it can be accepted.
 */
internal object IsfCheckText {
    const val TITLE = "Comprobar ISF"
    const val HELP = "Compara tu sensibilidad (ISF) con lo que bajó la glucosa tras las correcciones «limpias»: sin " +
        "comida ni otra insulina cerca y con lecturas completas."
    const val SPAN = "Analizar últimos:"
    const val RUN = "Ejecutar análisis"
    const val CLOSE = "Cerrar"
    const val RUNS_TITLE = "Últimos análisis"
    const val RUN_NOT_STORED = "Este análisis no se ha podido añadir a «Últimos análisis»."
    const val NO_EVENTS = "No hay correcciones limpias."

    private val STAMP = DateTimeFormatter.ofPattern("dd/MM HH:mm")
    private val DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy")

    fun span(days: Int): String = "$days días"

    fun number(value: Double): String = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString().replace('.', ',')

    private fun signedPercent(percent: Double): String = (if (percent > 0) "+" else "") + number(percent) + " %"

    private fun count(n: Int, one: String, many: String): String = "$n ${if (n == 1) one else many}"

    private fun stretchName(key: String): String = when (key.substringBefore('_')) {
        "madrugada" -> "Madrugada"
        "morn" -> "Mañana"
        "afternoon" -> "Tarde"
        "night" -> "Noche"
        else -> key
    }

    fun stretch(key: String, fromMinute: Int, toMinute: Int): String =
        "${stretchName(key)} (${ProfileTimes.format(fromMinute)}–${ProfileTimes.format(toMinute)})"

    fun status(status: IsfBucketStatus): String = when (status) {
        IsfBucketStatus.OK -> "Correcto"
        IsfBucketStatus.STRONG_DROP -> "Excesivo (baja mucho)"
        IsfBucketStatus.WEAK_DROP -> "Insuficiente (se queda corto)"
        IsfBucketStatus.BLOCKED_RECENT_HYPO -> "Limitado por hipo reciente"
        IsfBucketStatus.INSUFFICIENT_DATA -> "Faltan datos"
        IsfBucketStatus.ISF_NOT_CONFIGURED -> "Sin ISF configurado"
    }

    private fun confidence(code: String): String = when (code) {
        "high" -> "alta"
        "medium" -> "media"
        else -> "baja"
    }

    fun cause(code: String): String = when {
        code == "profile.read.pending" -> "Los ajustes de cálculo todavía se están leyendo."
        code == "profile.missing" -> "Faltan los ajustes de cálculo (Ajustes → Cálculo)."
        code == "profile.unreadable" -> "No se pueden leer los ajustes de cálculo."
        code == "profile.unconfirmed" -> "Los ajustes de cálculo no están guardados para su uso (Ajustes → Cálculo)."
        code.startsWith("profile.time_zone.") -> "Falta la zona horaria en Ajustes → Cálculo."
        code == "profile.glucose_unit.not_configured" -> "Falta la unidad de glucosa en Ajustes → Cálculo."
        code == "isf_check.glucose_unit.not_mg_dl" ->
            "Los ajustes están en mmol/L y las lecturas en mg/dL: la comprobación no convierte unidades."
        code.startsWith("profile.insulin_") || code.startsWith("iob.action.") ->
            "Falta o no es válida la acción de la insulina en Ajustes → Cálculo (duración, curva o pico)."
        code == "isf_check.doses.tracking_not_started" -> "El registro de dosis no está empezado (Historial)."
        code == "isf_check.meals.tracking_not_started" -> "El registro de comidas no está empezado (Historial)."
        code.startsWith("isf_check.doses.") -> "No se puede leer el registro de dosis."
        code.startsWith("isf_check.meals.") -> "No se puede leer el registro de comidas."
        code.startsWith("glucose.") -> "No se puede leer el registro de Dexcom (${code.substringAfterLast('.')})."
        else -> "No se puede comprobar ($code)."
    }

    private fun flag(code: String): String = when (code) {
        "cgm_gap" -> "hueco de lecturas"
        "unreliable_cgm" -> "cambios bruscos del sensor"
        "hypo_in_window" -> "hipo durante la corrección"
        "compression" -> "posible compresión"
        else -> code
    }

    private fun reason(code: String): String = when (code) {
        "insulin_still_active" -> "de las últimas ${IsfCheckRules.SETTLE_HOURS} horas"
        "dose_too_small" -> "sin insulina o de menos de ${number(IsfCheckRules.MIN_DOSE_U)} U"
        "meal_bolus" -> "con comida"
        "context_interference" -> "con nota de ejercicio, enfermedad, alcohol, estrés o hipo"
        "overlapping_food_or_insulin" -> "con comida u otra insulina cerca"
        "high_iob_at_start" -> "con insulina activa al ponerla"
        "missing_cgm_endpoints" -> "sin lectura al principio o al final"
        "start_bg_not_correction_range" -> "con glucosa inicial por debajo de ${IsfCheckRules.MIN_START_MG_DL} mg/dL"
        "implausible_response" -> "con respuesta no creíble"
        else -> flag(code)
    }

    /** [suggested]: a pending suggestion covers exactly this stretch, so «Sugerencias de ISF» offers its button. */
    fun bucket(stat: IsfBucketStat, suggested: Boolean = false): IsfBucketCard {
        val lines = mutableListOf(count(stat.eventsCount, "corrección limpia", "correcciones limpias"))
        val median = stat.medianIsf
        val current = stat.currentIsf
        if (median != null && current != null) {
            lines += "ISF configurado: ${number(current)} → ISF observado (mediana): ${number(median)}" +
                if (stat.changeRatio != 0.0) " (${signedPercent(Math.round(stat.changeRatio * 100).toDouble())})" else ""
        } else if (median != null) lines += "ISF observado (mediana): ${number(median)}"
        stat.observedRange?.let { (low, high) ->
            lines += "Rango central observado: ${number(low)}–${number(high)} mg/dL/U · confianza ${confidence(stat.confidence)}"
        }
        when (stat.status) {
            IsfBucketStatus.STRONG_DROP, IsfBucketStatus.WEAK_DROP -> {
                lines += if (stat.suggestion == IsfSuggestion.INCREASE) {
                    "El ISF observado es mucho mayor: el actual corrige demasiado fuerte."
                } else "El ISF observado es mucho menor: el actual se queda corto."
                stat.suggestedIsf?.let {
                    lines += if (suggested) "Valor sugerido: ${number(it)}. Puedes aceptarlo en «${IsfSuggestionText.TITLE}»."
                    else "Valor orientativo: ${number(it)}. Solo cambia si lo escribes en Ajustes → Cálculo."
                }
            }
            IsfBucketStatus.OK -> lines += "Configuración correcta."
            IsfBucketStatus.BLOCKED_RECENT_HYPO -> lines += "El ISF observado es menor, pero con una hipo reciente no se sugiere bajarlo."
            IsfBucketStatus.INSUFFICIENT_DATA -> lines += "Hacen falta ${IsfCheckRules.MIN_EVENTS} correcciones limpias."
            IsfBucketStatus.ISF_NOT_CONFIGURED -> lines += "No hay ISF en este tramo (Ajustes → Cálculo): no se compara."
        }
        return IsfBucketCard(stat.key, stretch(stat.key, stat.fromMinute, stat.toMinute), status(stat.status), lines,
            if (median != null && current != null) stat.changeRatio else null, stat.status)
    }

    fun event(event: IsfEvent, zone: ZoneId): String {
        val line = "${STAMP.format(Instant.ofEpochMilli(event.atEpochMs).atZone(zone))} · ${stretchName(event.bucketKey)} · " +
            "${number(event.units)} U → Δ${event.bgDeltaMgDl} mg/dL · ISF obs. ${number(event.isfObserved)} · " +
            "inicio ${event.bgStartMgDl} → fin ${event.bgEndMgDl} · IOB al inicio ${number(event.iobAtStartU)} U"
        return if (event.qualityOk) line
        else "$line · no cuenta por la calidad del sensor: ${event.flags.joinToString(", ", transform = ::flag)}"
    }

    /** [suggestedKeys]: the stretches that have a pending suggestion (see [bucket]). */
    fun view(result: IsfCheckResult?, zone: ZoneId, suggestedKeys: Set<String> = emptySet()): IsfCheckView =
        when (val outcome = result?.outcome) {
        null -> IsfCheckView.Idle
        is IsfCheckOutcome.Blocked -> IsfCheckView.Unavailable(outcome.causes.map(::cause).distinct())
        is IsfCheckOutcome.Computed -> IsfCheckView.Done(
            title = "Resultados (${span(result.days)})",
            hypoNotice = if (outcome.blockedRecentHypo) {
                "Ha habido una hipo en las últimas ${IsfCheckRules.RECENT_HYPO_HOURS} horas: no se sugiere bajar el ISF."
            } else null,
            summary = "Se han usado ${count(outcome.cleanEvents, "corrección limpia", "correcciones limpias")} y " +
                "descartado ${outcome.discardedCount} anotaciones. Es una comprobación: no cambia tus ajustes.",
            buckets = outcome.buckets.map { bucket(it, it.key in suggestedKeys) },
            eventsTitle = "Correcciones (${outcome.events.size})",
            events = outcome.events.map { event(it, zone) },
            discarded = outcome.discardedReasons.map { (code, n) -> "$n ${reason(code)}" },
        )
    }

    fun run(run: IsfRun, zone: ZoneId): String {
        val advice = when (run.recommendation) {
            "increase" -> "subir el ISF"
            "decrease" -> "bajar el ISF"
            "blocked_recent_hypo" -> "limitado por hipo reciente"
            else -> "sin cambios"
        }
        return "${DAY.format(Instant.ofEpochMilli(run.atEpochMs).atZone(zone))} · ${span(run.days)} · " +
            "${count(run.cleanEvents, "limpia", "limpias")} · $advice" + (run.diffPercent?.let { " (${signedPercent(it)})" } ?: "")
    }
}

/**
 * Ajustes → Análisis (ADR 0059): the span, «Ejecutar análisis» and, once run, the result by stretch of the day, the
 * corrections behind it and the last runs. It reads and shows; it never writes a setting.
 */
internal class IsfCheckScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val state: IsfCheckState,
    private val view: IsfCheckView,
    private val runs: List<String>,
    private val choose: (Int) -> Unit,
    private val run: () -> Unit,
    private val close: () -> Unit,
    private val toggledEvents: (Boolean) -> Unit,
) {
    fun render() {
        val kit = FormKit(context)
        val box = kit.card(content, IsfCheckText.TITLE, "isf_check")
        kit.views.help(box, IsfCheckText.HELP)
        kit.views.text(box, IsfCheckText.SPAN, size = 14f, ink = R.color.secondary_text)
        kit.choices(box, IsfCheckRules.WINDOW_DAYS.map { days ->
            FormKit.Option(IsfCheckText.span(days), "isf_check:days:$days", days == state.days) { choose(days) }
        })
        kit.views.primary(box, IsfCheckText.RUN, "isf_check:run", true, run)
        when (view) {
            IsfCheckView.Idle -> Unit
            is IsfCheckView.Unavailable -> view.causes.forEachIndexed { index, cause ->
                kit.views.text(box, cause, "isf_check:cause:$index", ink = R.color.error_text)
            }
            is IsfCheckView.Done -> done(kit, view)
        }
        if (runs.isNotEmpty() || !state.runStored) {
            val history = kit.card(content, IsfCheckText.RUNS_TITLE, "isf_check:runs")
            if (!state.runStored) kit.views.text(history, IsfCheckText.RUN_NOT_STORED, "isf_check:run_not_stored", ink = R.color.error_text)
            runs.forEachIndexed { index, line -> kit.views.text(history, line, "isf_check:run:$index", 14f) }
        }
    }

    private fun done(kit: FormKit, view: IsfCheckView.Done) {
        val summary = kit.card(content, view.title, "isf_check:result")
        view.hypoNotice?.let { kit.views.text(summary, it, "isf_check:hypo", ink = R.color.error_text) }
        kit.views.text(summary, view.summary, "isf_check:summary")
        kit.views.secondary(summary, IsfCheckText.CLOSE, "isf_check:close", true, close)
        val card = kit.views.card(content)
        view.buckets.forEachIndexed { index, bucket ->
            if (index > 0) kit.views.divider(card)
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                tag = "isf_check:bucket:${bucket.key}"
                card.addView(this, LinearLayout.LayoutParams(-1, -2))
            }
            kit.views.title(box, bucket.title, size = 16f)
            val ink = when (bucket.state) {
                IsfBucketStatus.OK -> R.color.ok_text
                IsfBucketStatus.INSUFFICIENT_DATA, IsfBucketStatus.ISF_NOT_CONFIGURED -> R.color.secondary_text
                else -> R.color.non_authoritative_text
            }
            kit.views.text(box, bucket.status, "isf_check:bucket:${bucket.key}:status", 14f, bold = true, ink = ink)
            // ADR 0126: where the observed value falls, with the band in which the rule sees no change.
            bucket.change?.let { box.addView(ChangeTrack(context).show(it, IsfCheckRules.CHANGE_RATIO, ink),
                LinearLayout.LayoutParams(-1, kit.dp(24)).apply { topMargin = kit.dp(4); bottomMargin = kit.dp(4) }) }
            bucket.lines.forEach { kit.views.text(box, it, size = 14f, ink = R.color.secondary_text) }
        }
        val body = kit.fold(content, view.eventsTitle, null, "isf_check:events", state.eventsOpen, toggledEvents)
        if (view.events.isEmpty()) kit.views.help(body, IsfCheckText.NO_EVENTS)
        view.events.forEachIndexed { index, line -> kit.views.text(body, line, "isf_check:event:$index", 13f) }
        if (view.discarded.isNotEmpty()) {
            kit.views.help(body, "Descartadas: " + view.discarded.joinToString("; ") + ".", "isf_check:discarded")
        }
    }
}
