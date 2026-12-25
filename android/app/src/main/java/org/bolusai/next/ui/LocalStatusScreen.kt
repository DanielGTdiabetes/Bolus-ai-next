package org.bolusai.next.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import androidx.lifecycle.ViewModel
import org.bolusai.next.R
import org.bolusai.status.DiagnosticExport
import org.bolusai.status.DiagnosticLogRead
import org.bolusai.status.LocalClockText
import org.bolusai.status.LocalStatusReport
import org.bolusai.status.StatusGroup
import org.bolusai.status.StatusItem
import org.bolusai.status.StatusLevel
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Pure text of «Estado» (ADR 0065): real states and causes only, no policy notice. */
internal object LocalStatusText {
    const val READING = "Comprobando el estado de este móvil…"
    const val EXPORT = "Exportar diagnóstico"
    const val CLEAR = "Borrar registro técnico"
    const val TOOLS_TITLE = "Diagnóstico"
    const val TOOLS_HELP = "La exportación es un archivo JSON con el estado de esta pantalla y el registro técnico: " +
        "estados, códigos, contadores y horas. No lleva glucosa, dosis, comidas, cookies, sesiones ni claves. Se guarda " +
        "donde elijas y no se envía a ningún sitio."
    const val CLEAR_QUESTION = "¿Borrar el registro técnico? Se borran solo las anotaciones de ejecución de avisos y " +
        "lecturas; no se tocan dosis, comidas, basal, lecturas de Dexcom ni cálculos. No se puede deshacer."
    const val CLEAR_CONFIRM = "Borrar"
    const val CANCEL = "Cancelar"
    const val EXPORTED = "Diagnóstico exportado."
    const val CLEARED = "Registro técnico borrado."
    const val EXPORT_NOT_READY = "status.export.not_ready"

    fun level(level: StatusLevel) = when (level) {
        StatusLevel.OK -> "Correcto"
        StatusLevel.OFF -> "Desactivado"
        StatusLevel.ABSENT -> "Sin datos"
        StatusLevel.WARNING -> "Revisar"
        StatusLevel.ERROR -> "Error"
    }

    /** The lines of one element: state and cause, its code when it has one, then its instants. */
    fun lines(item: StatusItem): List<String> = listOf("${level(item.level)} · ${item.summary}") +
        listOfNotNull(item.code?.let { "Código: $it" }) + item.lines

    fun exportFailed(code: String) = "No se ha podido exportar ($code)."
    fun clearFailed(code: String) = "No se ha podido borrar el registro técnico ($code)."

    /** `bolus-next-diagnostico-20261205-1042.json`, from the local date text `yyyyMMdd-HHmm`. */
    fun fileName(stamp: String) = "bolus-next-diagnostico-$stamp.json"
}

/**
 * State of «Estado» (ADR 0065). Reads run off the main thread on every entry; the screen never writes to a store
 * except «Borrar registro técnico», which empties the technical log after the user confirms.
 */
internal class LocalStatusModel(
    private val read: () -> LocalStatusReport,
    private val log: () -> DiagnosticLogRead,
    private val clearLog: () -> String?,
    private val clock: LocalClockText,
) : ViewModel() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val disposed = AtomicBoolean(false)
    private var token = 0

    var report: LocalStatusReport? = null
        private set
    var notice: String? = null
        private set
    var busy = false
        private set
    var changed: (() -> Unit)? = null

    fun load() {
        if (disposed.get()) return
        val current = ++token
        worker.execute {
            val next = read()
            post { if (current == token) { report = next; changed?.invoke() } }
        }
    }

    /** Composes the export from a fresh read and hands it to [write], which answers null or a stable code. */
    fun export(write: (String) -> String?) = run {
        val composed = DiagnosticExport.compose(read().also { post { report = it } }, log(), clock)
        write(composed)?.let(LocalStatusText::exportFailed) ?: LocalStatusText.EXPORTED
    }

    fun clear() = run { clearLog()?.let(LocalStatusText::clearFailed) ?: LocalStatusText.CLEARED }

    private fun run(action: () -> String) {
        if (busy || disposed.get()) return
        busy = true
        notice = null
        changed?.invoke()
        worker.execute {
            val outcome = try { action() } catch (e: RuntimeException) { "Error: ${e::class.java.simpleName}" }
            post { busy = false; notice = outcome; load() }
        }
    }

    private fun post(block: () -> Unit) = main.post { if (!disposed.get()) block() }

    override fun onCleared() {
        changed = null
        if (disposed.compareAndSet(false, true)) worker.shutdown()
    }
}

/** Draws «Estado»: one card per section, one entry per element, then the export and the clearing of the log. */
internal class LocalStatusScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: LocalStatusModel,
    private val export: () -> Unit,
    private val clear: () -> Unit,
) {
    fun render() {
        val kit = FormKit(context)
        val views = kit.views
        val report = model.report
        if (report == null) {
            views.help(kit.card(content, null, "status:reading"), LocalStatusText.READING, "status:reading:text")
        } else {
            headline(views, report)
            StatusGroup.entries.forEach { group ->
                val items = report.items.filter { it.group == group }
                if (items.isEmpty()) return@forEach
                val card = kit.card(content, group.title, "status:group:${group.code}")
                items.forEachIndexed { index, item ->
                    if (index > 0) views.divider(card)
                    item(views, card, item)
                }
            }
        }
        val tools = kit.card(content, LocalStatusText.TOOLS_TITLE, "status:tools")
        views.help(tools, LocalStatusText.TOOLS_HELP, "status:tools:help")
        // Always enabled; a tap while an export or a clearing runs is ignored by the model.
        views.primary(tools, LocalStatusText.EXPORT, "status:export", true) { export() }
        views.danger(tools, LocalStatusText.CLEAR, "status:clear", true) { clear() }
        model.notice?.let { views.notice(tools, it, "status:notice") }
    }
    /** ADR 0126: every element of this phone as one ring by state, next to the same summary in words. */
    private fun headline(views: ProfileViews, report: LocalStatusReport) {
        val row = views.horizontal(views.card(content, "status:headline"))
        val counts = StatusLevel.entries.associateWith { level -> report.items.count { it.level == level } }
        val quiet = counts.getValue(StatusLevel.OFF) + counts.getValue(StatusLevel.ABSENT)
        row.addView(PartsRing(context, 9f).show(listOf(Part(counts.getValue(StatusLevel.OK).toDouble(), R.color.ok_text),
            Part(counts.getValue(StatusLevel.WARNING).toDouble(), R.color.carbs_fill),
            Part(counts.getValue(StatusLevel.ERROR).toDouble(), R.color.error_text), Part(quiet.toDouble(), R.color.switch_off)),
            counts.getValue(StatusLevel.OK).toString()),
            LinearLayout.LayoutParams(views.dp(84), views.dp(84)).apply { marginEnd = views.dp(16) })
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            row.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        views.title(words, context.resources.getQuantityString(R.plurals.status_right, counts.getValue(StatusLevel.OK),
            counts.getValue(StatusLevel.OK)), "status:headline:right")
        views.text(words, report.headline(), "status:headline:text", 15f, ink = when {
            counts.getValue(StatusLevel.ERROR) > 0 -> R.color.error_text
            counts.getValue(StatusLevel.WARNING) > 0 -> R.color.non_authoritative_text
            else -> R.color.ok_text
        })
    }

    /** One element: its state and cause always; its code and instants at once when it needs a look, else on a touch. */
    private fun item(views: ProfileViews, card: LinearLayout, item: StatusItem) {
        val (icon, tone) = mark(item)
        val pieces = Pieces(context)
        val row = pieces.row(card, icon, tone, item.title, null, 40, titleTag = "status:item:${item.id}:title")
        val words = Pieces.words(row)
        val lines = LocalStatusText.lines(item)
        val attention = item.level == StatusLevel.ERROR || item.level == StatusLevel.WARNING
        fun line(parent: LinearLayout, index: Int) = views.text(parent, lines[index], "status:item:${item.id}:$index",
            if (index == 0) 14f else 13f, false, when {
                index > 0 -> R.color.secondary_text
                item.level == StatusLevel.ERROR -> R.color.error_text
                item.level == StatusLevel.WARNING -> R.color.non_authoritative_text
                item.level == StatusLevel.OK -> R.color.ok_text
                else -> R.color.secondary_text
            })
        line(words, 0).setTextIsSelectable(attention)
        if (lines.size == 1) return
        val more = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (attention) View.VISIBLE else View.GONE
            words.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        (1 until lines.size).forEach { line(more, it).setTextIsSelectable(true) }
        if (attention) return
        (words.getChildAt(0) as? android.widget.TextView)?.setTextIsSelectable(false)
        pieces.chevron(row)
        row.tag = "status:item:${item.id}:more"
        row.background = Surfaces.ripple(context, null, radius = 12f)
        row.isFocusable = true
        row.setOnClickListener {
            val open = more.visibility != View.VISIBLE
            more.visibility = if (open) View.VISIBLE else View.GONE
            row.getChildAt(row.childCount - 1).rotation = if (open) 90f else 0f
        }
    }

    private fun mark(item: StatusItem): Pair<Int, DuoTone> {
        val icon = when (item.group) {
            StatusGroup.STORES -> R.drawable.ic_box
            StatusGroup.SOURCES -> R.drawable.ic_pulse
            StatusGroup.NOTICES -> R.drawable.ic_bell
            StatusGroup.APP -> R.drawable.ic_shield
        }
        return icon to when (item.level) {
            StatusLevel.OK -> DuoTone.GREEN
            StatusLevel.WARNING -> DuoTone.AMBER
            StatusLevel.ERROR -> DuoTone.RED
            StatusLevel.OFF, StatusLevel.ABSENT -> DuoTone.BLUE
        }
    }
}
