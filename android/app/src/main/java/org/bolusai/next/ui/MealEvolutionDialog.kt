package org.bolusai.next.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.engine.forecast.MealRates
import org.bolusai.engine.forecast.RateTrace
import org.bolusai.insulin.DualPlanRead
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealEvent.Meal
import org.bolusai.meallog.MealLogRead
import org.bolusai.meals.MealRecord
import org.bolusai.next.R
import org.bolusai.next.application.MINUTE_MS
import org.bolusai.next.application.DishHistory
import org.bolusai.next.application.DishReport
import org.bolusai.next.application.MealActivity
import org.bolusai.next.application.MealIndex
import org.bolusai.next.application.MealWindow
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.middle
import org.bolusai.profile.ProfileGateState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

internal class MealEvolutionDialog(
    private val host: Activity,
    private val now: Long,
    private val meals: MealLogRead?,
    private val ledger: LedgerRead?,
    private val plans: DualPlanRead?,
    private val profile: ProfileGateState?,
    private val records: List<MealRecord>,
    private val read: (Long, Long) -> GlucoseChartPresentation,
) {
    private val kit = ProfileViews(host)
    private val prefs = host.getSharedPreferences("meal_groups_v1", Context.MODE_PRIVATE)
    private val entries = (meals as? MealLogRead.Available)?.state?.meals.orEmpty()
        .filter { it.takenAtEpochMs <= now }.sortedByDescending { it.takenAtEpochMs }
    private val doses = (ledger as? LedgerRead.Available)?.state?.doses.orEmpty()
    private fun index() = MealIndex(entries, doses, records, entries.mapNotNull { m ->
        prefs.getString(m.eventId, null)?.let { m.eventId to it }
    }.toMap())
    private val zone = ZoneId.systemDefault()
    private fun stamp(at: Long, format: String = "HH:mm") =
        DateTimeFormatter.ofPattern(format).format(Instant.ofEpochMilli(at).atZone(zone))
    private fun title(m: Meal) = "${stamp(m.takenAtEpochMs, "dd/MM/yy HH:mm")} · ${m.name ?: "Comida"} · ${m.carbsText} g"
    private val box = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(kit.dp(14), kit.dp(8), kit.dp(14), kit.dp(12))
        setBackgroundColor(host.getColor(R.color.status_background))
    }
    private var span = 240
    private var explore = false
    private val history by lazy { DishHistory(entries, ledger, plans) }
    private lateinit var dialog: AlertDialog
    private var worker: Thread? = null
    private var libraryOpen = false
    private val pageSize = 20

    fun suggestion(parent: LinearLayout, record: MealRecord) {
        val matches = index().previous(record)
        if (matches.isEmpty()) return
        kit.secondary(parent, "Ver curvas anteriores · ${matches.size} coincidencias", "meal:previous", true) {
            open(matches.first(), matches)
        }
    }

    private fun start() {
        val scroll = ScrollView(host).apply { addView(box) }
        dialog = AlertDialog.Builder(host).setView(scroll).setPositiveButton("Cerrar", null).show()
        dialog.window?.setLayout(-1, -2)
        dialog.setOnDismissListener { worker?.interrupt() }
    }

    private fun clear() {
        box.removeAllViews()
        (box.parent as? ScrollView)?.scrollTo(0, 0)
    }

    private fun <T> load(work: () -> T, render: (T) -> Unit) {
        worker?.interrupt()
        clear()
        kit.text(box, "Revisando el historial de este móvil…")
        worker = Thread {
            val current = Thread.currentThread()
            val result = try { Result.success(work()) } catch (e: RuntimeException) { Result.failure(e) }
            host.runOnUiThread {
                if (host.isDestroyed || host.isFinishing || !dialog.isShowing || worker !== current) return@runOnUiThread
                clear()
                result.fold(render) { kit.notice(box, "No se pudo leer el historial · ${it.javaClass.simpleName}") }
            }
        }.also { it.start() }
    }

    /** At most one week plus the last meal's tail. No extra database, no stored training copies. */
    private inner class Windows {
        private var series: GlucoseChartPresentation.Series? = null
        fun get(m: Meal, length: Int = 360): MealWindow {
            if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
            val from = m.takenAtEpochMs - 30 * MINUTE_MS
            val end = minOf(now, m.takenAtEpochMs + 360 * MINUTE_MS)
            val cached = series?.takeIf { it.fromEpochMs <= from && it.toEpochMs >= end }
            val until = minOf(now, end + 7 * 24 * 60 * MINUTE_MS)
            val chart = cached ?: read(until, until - from).also { series = it as? GlucoseChartPresentation.Series }
            return MealWindow(m, length, now, chart)
        }
    }

    private data class Summary(val first: Meal, val count: Int, val useful: Int, val tested: Int)
    private fun dish(m: Meal) = prefs.getString(m.eventId, null) ?: m.name ?: "Grupo personal"

    fun library() {
        start()
        libraryOpen = true
        catalogue()
    }

    private fun catalogue() {
        val index = index()
        load({
            val windows = Windows()
            val groups = index.groups()
            val repeated = groups.filter { it.size > 1 }.sortedByDescending { it.size }
            val summaries = repeated.map { group ->
                val report = history.replay(group, null) { windows.get(it) }
                Summary(group.first(), report.total, report.used, report.curve.firstOrNull { it.minute == 60 }?.tested ?: 0)
            }
            Triple(summaries, entries.size - groups.sumOf { it.size }, groups.count { it.size == 1 })
        }) { (rows, unknown, once) ->
            kit.title(box, "Aprendizaje de comidas", size = 20f)
            kit.row(box, "Comidas revisadas", entries.size.toString())
            kit.row(box, "Platos repetidos", rows.size.toString())
            kit.row(box, "Con algún tramo útil", "${rows.sumOf { it.useful }} de ${rows.sumOf { it.count }}")
            kit.help(box, "$once platos con una sola ocasión · $unknown comidas sin identificar. Puedes agruparlas desde Ver evolución.")
            kit.help(box, "Se recalcula al abrir con todo el historial disponible. Sin copias adicionales de las lecturas.")
            fun page(offset: Int) {
                rows.drop(offset).take(pageSize).forEach { row ->
                    button("${dish(row.first)} · ${row.useful}/${row.count} útiles · ${row.tested} pruebas a 1 h") {
                        show(row.first)
                    }
                }
                if (offset + pageSize < rows.size) {
                    val more = button("Más platos") { box.removeViewAt(box.childCount - 1); page(offset + pageSize) }
                    more.tag = "learning:more"
                }
            }
            page(0)
        }
    }

    fun open(m: Meal, group: List<Meal>? = null) {
        start()
        show(m, group)
    }

    private fun button(label: String, action: () -> Unit) =
        kit.secondary(box, label, "evolution:${box.childCount}", true, action)

    private fun show(m: Meal, group: List<Meal>? = null) {
        val index = index()
        val matches = index.matches(m)
        load({
            val reader = Windows()
            val report = history.replay(matches, m) { reader.get(it) }
            val windows = (group ?: listOf(m)).take(pageSize).map { reader.get(it, span) }
            report to windows
        }) { (report, windows) -> renderMeal(m, group, index, matches, windows, report) }
    }

    private fun renderMeal(m: Meal, group: List<Meal>?, index: MealIndex, matches: List<Meal>,
                           windows: List<MealWindow>, report: DishReport) {
        val w = windows.first()
        if (libraryOpen) button("Volver a mis platos repetidos") { catalogue() }
        val chart = w.chart
        kit.title(box, if (group == null) "Evolución de la comida" else "Comparar · ${windows.size} ocasiones", size = 20f)
        kit.text(box, title(m), bold = true).setTextColor(BLUE)
        if (windows.size == 2) kit.text(box, title(windows.last().meal)).setTextColor(PURPLE)
        kit.help(box, "Desde −30 min hasta +${span / 60} h · 0 = hora anotada de la comida")
        (chart as? GlucoseChartPresentation.Unavailable)?.let { kit.notice(box, "Sin curva Dexcom · ${it.cause.code}") }
        if (w.points.isEmpty()) kit.help(box, "Sin lecturas en esta ventana.")
        if (group == null) single(w, report) else {
            if (group.size > windows.size) kit.help(box, "Gráfica limitada a ${windows.size} de ${group.size} ocasiones. El aprendizaje usa todas.")
            compare(windows)
        }
        if (group == null || (group.size == matches.size && group.toSet() == matches.toSet())) learning(report)
        button(if (span == 240) "Ampliar a 6 horas" else "Volver a 4 horas") {
            span = if (span == 240) 360 else 240
            show(m, group)
        }
        if (group != null) {
            kit.title(box, "Abrir una ocasión")
            windows.forEach { other -> button(title(other.meal)) { show(other.meal) } }
            if (group.size > windows.size) button("Buscar otra fecha") { chooseDate(group) }
            return
        }
        kit.divider(box)
        kit.title(box, "Comidas habituales")
        val label = prefs.getString(m.eventId, null)
        kit.help(box, label?.let { "Grupo personal · $it" } ?: "Coincidencias por nombre o por alimentos y cantidades. Revisa las raciones.")
        if (matches.size > 1) button("Superponer las ${matches.size} curvas") {
            show(m, listOf(m) + matches.filterNot { it == m })
        }
        button("Asignar grupo personal") { editGroup(m, label) }
        val similar = index.sameNutrients(m).filterNot { it in matches }
        if (similar.isNotEmpty()) button("Mismos nutrientes · ${similar.size} posibles coincidencias") { choose(m, similar) }
        if (entries.size > 1) button("Comparar con otra fecha") { choose(m, entries.filterNot { it == m }) }
    }

    private fun editGroup(m: Meal, current: String?) {
        val field = EditText(host).apply { hint = "Nombre del grupo"; setSingleLine(); setText(current) }
        val dialog = AlertDialog.Builder(host).setTitle("Agrupar comidas")
            .setMessage("Escribe el mismo nombre en las comidas que quieras reunir. Vacío quita el grupo. Solo en este móvil.")
            .setView(field).setNegativeButton("Cancelar", null).setPositiveButton("Guardar", null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = field.text.toString().trim().ifBlank { null }
            // The form must keep the editor open on write failure. KTX edit returns Unit.
            val editor = prefs.edit()
            if (value == null) editor.remove(m.eventId) else editor.putString(m.eventId, value)
            val saved = editor.commit()
            if (saved) {
                dialog.dismiss()
                show(m)
            } else field.error = "No se pudo guardar el grupo"
        }
    }

    private fun choose(m: Meal, others: List<Meal>) {
        AlertDialog.Builder(host).setTitle("Comparar con")
            .setItems(others.map(::title).toTypedArray()) { _, i -> show(m, listOf(m, others[i])) }.show()
    }

    private fun inspect(w: MealWindow, minute: Int): String {
        val at = w.start + minute * MINUTE_MS
        val p = w.at(minute) ?: return "${stamp(at)} · sin lectura próxima"
        return "${stamp(at)} · ${p.valueMgDl} mg/dL (lectura ${stamp(p.measuredAtEpochMs, "HH:mm:ss")})"
    }

    private fun summary(w: MealWindow) {
        if (!w.complete) kit.help(box, if (w.end > now) "Ventana en curso · datos parciales" else "Cobertura incompleta · hay huecos")
        val peak = w.maximum
        if (peak != null) kit.row(box, "Máximo observado", "${peak.valueMgDl} mg/dL · ${stamp(peak.measuredAtEpochMs)}")
        for (min in listOf(0, 120, 240, 360).filter { it <= span && w.start + it * MINUTE_MS <= now }) {
            kit.text(box, (if (min == 0) "Inicio" else "+${min / 60} h") + " · " + inspect(w, min), size = 13f)
        }
        val linked = doses.singleOrNull { it.eventId == w.meal.doseEventId && it.takenAtEpochMs <= now }
        if (linked != null) kit.text(box, "Bolo vinculado · ${linked.unitsText} U a las ${stamp(linked.takenAtEpochMs)} " +
            "(${((linked.takenAtEpochMs - w.start) / 60000.0).roundToInt()} min respecto a la comida)")
        else kit.help(box, "Sin dosis vinculada disponible.")
    }

    private fun chooseDate(group: List<Meal>) {
        AlertDialog.Builder(host).setTitle("Abrir una ocasión")
            .setItems(group.map(::title).toTypedArray()) { _, i -> show(group[i]) }.show()
    }

    private fun learning(report: DishReport) {
        kit.divider(box)
        kit.title(box, "Respuesta aprendida")
        kit.text(box, "${report.used} de ${report.total} ocasiones con datos útiles")
        if (report.mixedPortions) kit.notice(box, "Las cantidades o nutrientes difieren entre ocasiones.")
        if (report.stops.isNotEmpty()) kit.help(box, "Tramos cortados o excluidos · " +
            report.stops.entries.joinToString(" · ") { "${it.key} (${it.value})" })
        kit.help(box, "Cambio mediano desde el inicio en mg/dL. Se incluyen distintas dosis, tendencias y actividad. " +
            "Se corta al aparecer otra comida, una dosis ajena o un hueco. Los tramos posteriores pueden tener menos casos.")
        if (report.curve.none { it.median != null }) {
            kit.help(box, "Se necesitan al menos dos ocasiones con datos en el mismo tramo para mostrar una mediana.")
            return
        }
        fun fmt(value: Double) = String.format(java.util.Locale.getDefault(), "%.1f", value)
        val rows = report.curve.filter { it.minute in listOf(30, 60, 120, 180, 240, 300, 360) && it.median != null }
        for (row in rows) {
            val delta = checkNotNull(row.median)
            kit.row(box, "+${row.minute} min · ${row.cases} casos", "${if (delta > 0) "+" else ""}${fmt(delta)} mg/dL")
        }
        kit.title(box, "¿Qué error tuvo?")
        kit.help(box, "En cada fecha se usaron solo ocasiones anteriores. Error absoluto medio en mg/dL frente a dejar " +
            "la glucosa inicial sin cambios. Menos es mejor. Es una reconstrucción con los registros actuales.")
        if (rows.none { it.tested > 0 }) kit.help(box, "Falta otra repetición para comprobar el error.")
        rows.filter { it.tested > 0 }.forEach { row ->
            kit.row(box, "+${row.minute} min · ${row.tested} pruebas",
                "${fmt(checkNotNull(row.meanAbsoluteError))} frente a ${fmt(checkNotNull(row.unchangedError))}")
        }
    }

    private fun single(w: MealWindow, report: DishReport) {
        val request = MealActivity.cobRequest(now, meals, profile)
        val model = if (explore) request.copy(model = org.bolusai.engine.cob.CobModel.CARB_CURVES) else request
        val absorption = MealRates.absorption(model, w.meal.eventId, span)
        val insulin = MealRates.insulin(TestCalculation.iobRequest(now, profile, ledger), w.start, span)
        val events = mutableListOf<Triple<Long, Int, String>>()
        val dual = (plans as? DualPlanRead.Available)?.state?.plans.orEmpty()
        doses.filter { it.takenAtEpochMs in w.range }.forEach { dose ->
            val kind = when {
                dual.any { it.closed?.secondDoseEventId == dose.eventId } -> "Segunda dosis"
                dual.any { it.opened.firstDoseEventId == dose.eventId } -> "Primera dosis dual"
                else -> "Rápida"
            }
            val request = dose.calculation?.requestText?.lineSequence().orEmpty()
            val exercise = request.firstOrNull { it.matches(Regex("exercise=[0-9]+:[a-z_]+")) }
                ?.substringAfter('=')?.substringBefore(':')
            val detail = when {
                kind == "Rápida" && request.any { it == "carbs=0:manual_entry" } -> "Rápida sin hidratos"
                else -> kind
            }
            events.add(Triple(dose.takenAtEpochMs, GREEN, "$detail · ${dose.unitsText} U"))
            if (exercise != null) events.add(Triple(dose.takenAtEpochMs, PURPLE,
                "Ejercicio previsto al calcular · $exercise min"))
        }
        entries.filter { it != w.meal && it.takenAtEpochMs in w.range }.forEach {
            events.add(Triple(it.takenAtEpochMs, ORANGE, "Otra comida · ${it.carbsText} g"))
        }
        val a = absorption.peak
        val i = insulin.peak
        if (a != null && i != null) {
            val gap = when {
                a == i -> "Ambos picos estimados coinciden en el mismo minuto."
                else -> "Pico de insulina ${kotlin.math.abs(i - a)} min ${if (i < a) "antes" else "después"} del de absorción."
            }
            kit.notice(box, "Desfase estimado · $gap\nDexcom mide la glucosa. No confirma el tiempo entre estos picos.")
        }
        kit.text(box, "● Glucosa Dexcom", size = 14f).setTextColor(BLUE)
        val baseline = w.at(0)?.valueMgDl
        val learned = mutableMapOf<Int, Double>()
        if (baseline != null) {
            for (p in report.prior) {
                val change = p.median ?: continue
                if (p.minute <= span) learned[p.minute] = baseline + change
            }
        }
        if (learned.isNotEmpty()) {
            learned[0] = checkNotNull(baseline).toDouble()
            kit.text(box, "● Referencia de ocasiones anteriores desde la glucosa inicial · no medida", size = 14f)
                .setTextColor(PURPLE)
        } else kit.help(box, if (baseline == null) "Falta la lectura inicial para alinear las curvas."
            else "Sin dos ocasiones anteriores comparables para la línea morada.")
        val touch = kit.help(box, "Toca la gráfica para consultar una hora")
        box.addView(MealPlot(host, listOf(w), listOf(absorption, insulin), events.map {
            (it.first - w.start) / 60000f to it.second
        }, learned) { minute ->
            val slot = minute - Math.floorMod(minute, 5)
            val reference = learned[slot]?.let { "Referencia a +$slot min · ${it.roundToInt()} mg/dL" }
            touch.text = listOfNotNull(inspect(w, minute), reference).joinToString("\n")
        }, -1, kit.dp(296))
        kit.help(box, "Estimaciones con los ajustes actuales. Cada curva se escala a su propio máximo visible. Se incluye toda la rápida anotada y solo los hidratos de esta comida.")
        fun trace(name: String, rate: RateTrace, color: Int) {
            val info = rate.peak?.let { "máx. ${stamp(w.start + it * MINUTE_MS)} · $it min" } ?: when (rate.cause) {
                null -> "sin máximo único interior"
                "trace.linear" -> "modelo lineal sin pico"
                "trace.no_activity" -> "sin actividad estimable en el tramo"
                "trace.no_carbs" -> "sin hidratos registrados"
                org.bolusai.engine.cob.CobWarnings.CURVE_MACROS_UNKNOWN_LINEAR -> "faltan nutrientes · modelo lineal"
                else -> "sin curva · ${rate.cause}"
            }
            kit.text(box, "● $name · $info", size = 14f, bold = true).setTextColor(color)
        }
        trace(if (explore) "Absorción simulada por composición" else "Absorción", absorption, ORANGE)
        trace("Insulina", insulin, GREEN)
        // A missing or ambiguous peak has its own reason next to the legend.
        if (explore || absorption.cause == "trace.linear") {
            button(if (explore) "Volver al modelo de Ajustes" else "Explorar absorción por composición sin cambiar Ajustes") {
                explore = !explore
                show(w.meal)
            }
        }
        summary(w)
        if (events.isNotEmpty()) kit.title(box, "En este intervalo")
        events.sortedBy { it.first }.forEach { (at, color, line) ->
            kit.text(box, "▏${stamp(at)}  $line", size = 14f).setTextColor(color)
        }
    }

    private fun compare(windows: List<MealWindow>) {
        val touch = kit.help(box, "Toca para ver la lectura de la primera fecha")
        box.addView(MealPlot(host, windows, emptyList(), emptyList()) { touch.text = inspect(windows.first(), it) },
            -1, kit.dp(188))
        val full = windows.filter { it.complete }
        kit.help(box, "Verde y banda · mediana y rango en tramos de 5 min con al menos dos ocasiones completas. " +
            "${full.size} de ${windows.size} ventanas completas.")
        full.mapNotNull { it.maximum?.valueMgDl }.middle()?.let {
            kit.row(box, "Máximo mediano", "$it mg/dL")
        }
        for (min in listOf(0, 120, 240, 360).filter { it <= span }) {
            val readings = full.mapNotNull { it.at(min)?.valueMgDl }
            val label = if (min == 0) "Inicio" else "+${min / 60} h"
            readings.middle()?.let { kit.row(box, "$label · mediana (n=${readings.size})", "$it mg/dL") }
        }
        val rises = full.mapNotNull { it.rise }
        rises.middle()?.let { kit.row(box, "Cambio hasta el máximo (n=${rises.size})", "$it mg/dL") }
        full.mapNotNull { w -> w.maximum?.let { w.minute(it).roundToInt() } }.middle()?.let {
            kit.row(box, "Tiempo mediano hasta el máximo", "$it min")
        }
        if (windows.size <= 2) windows.forEach { w ->
            kit.title(box, title(w.meal))
            summary(w)
        }
    }
}
