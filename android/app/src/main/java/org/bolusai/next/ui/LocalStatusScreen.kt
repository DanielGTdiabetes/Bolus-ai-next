package org.bolusai.next.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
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
            views.text(kit.card(content, null, "status:headline"), report.headline(), "status:headline:text", 16f, true)
            StatusGroup.entries.forEach { group ->
                val items = report.items.filter { it.group == group }
                if (items.isEmpty()) return@forEach
                val card = kit.card(content, group.title, "status:group:${group.code}")
                items.forEachIndexed { index, item ->
                    if (index > 0) views.divider(card)
                    views.text(card, item.title, "status:item:${item.id}:title", 15f, true)
                    LocalStatusText.lines(item).forEachIndexed { line, text ->
                        val ink = when {
                            line > 0 -> R.color.secondary_text
                            item.level == StatusLevel.ERROR -> R.color.error_text
                            else -> R.color.primary_text
                        }
                        views.text(card, text, "status:item:${item.id}:$line", if (line == 0) 14f else 13f, false, ink)
                            .setTextIsSelectable(true)
                    }
                }
            }
        }
        val tools = kit.card(content, LocalStatusText.TOOLS_TITLE, "status:tools")
        views.help(tools, LocalStatusText.TOOLS_HELP, "status:tools:help")
        // Always enabled; a tap while an export or a clearing runs is ignored by the model.
        views.primary(tools, LocalStatusText.EXPORT, "status:export", true) { export() }
        views.secondary(tools, LocalStatusText.CLEAR, "status:clear", true) { clear() }
        model.notice?.let { views.notice(tools, it, "status:notice") }
    }
}
