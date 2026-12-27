package org.bolusai.next.ui

import org.bolusai.next.R
import android.content.Context
import android.widget.LinearLayout
import androidx.lifecycle.ViewModel
import org.bolusai.backup.BackupCodes
import org.bolusai.backup.BackupInspection
import org.bolusai.backup.BackupRejected
import org.bolusai.backup.BackupSummary
import org.bolusai.backup.RestoreOutcome
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** What Ajustes → Datos shows of the local backup (ADR 0070). */
internal data class LocalBackupView(
    val lastExportEpochMs: Long?,
    val restoredFromEpochMs: Long?,
    val busy: Boolean = false,
    /** A copy chosen to restore, already validated whole, waiting for «Restaurar esta copia». */
    val chosen: BackupSummary? = null,
    /** Stores of this phone that already hold data: restoring is refused while any does. */
    val occupied: List<String> = emptyList(),
    val message: String? = null,
)

/** The operations Ajustes → Datos runs, off the main thread. */
internal interface LocalBackupOperations {
    fun lastExportEpochMs(): Long?
    fun restoredFromEpochMs(): Long?
    fun export(out: OutputStream, nowEpochMs: Long): BackupSummary
    fun inspect(open: () -> InputStream): BackupInspection
    fun occupied(): List<String>
    fun restore(open: () -> InputStream): RestoreOutcome
}

/**
 * State of Ajustes → Datos. One operation at a time; [changed] is called on the thread that finished it, so the
 * activity posts the repaint to its own thread.
 */
internal class LocalBackupModel(private val operations: LocalBackupOperations) : ViewModel() {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private var chosenSource: (() -> InputStream)? = null

    @Volatile
    var view: LocalBackupView = LocalBackupView(null, null)
        private set
    var changed: (() -> Unit)? = null
    /** Called once a restore is in place: the app must restart over the restored files. */
    var restored: (() -> Unit)? = null

    /** True once [load] has been asked for: a phone with no copy yet stays without dates and is not read again. */
    @Volatile
    var loadRequested: Boolean = false
        private set

    fun load() {
        loadRequested = true
        read()
    }

    private fun read() = run(loading = false) {
        view = view.copy(lastExportEpochMs = operations.lastExportEpochMs(), restoredFromEpochMs = operations.restoredFromEpochMs())
    }

    fun export(open: () -> OutputStream, nowEpochMs: Long) = run {
        view = try {
            open().use { operations.export(it, nowEpochMs) }
            view.copy(lastExportEpochMs = operations.lastExportEpochMs(), message = LocalBackupText.EXPORTED)
        } catch (e: BackupRejected) {
            view.copy(message = LocalBackupText.cause(e.code, e.store))
        } catch (_: Exception) {
            view.copy(message = LocalBackupText.cause(BackupCodes.EXPORT_FAILED, null))
        }
    }

    fun choose(open: () -> InputStream) = run {
        chosenSource = null
        view = try {
            when (val inspection = operations.inspect(open)) {
                is BackupInspection.Invalid -> view.copy(chosen = null, message = LocalBackupText.cause(inspection.code, inspection.store))
                is BackupInspection.Valid -> {
                    chosenSource = open
                    view.copy(chosen = inspection.summary, occupied = operations.occupied(), message = null)
                }
            }
        } catch (e: BackupRejected) {
            view.copy(chosen = null, message = LocalBackupText.cause(e.code, e.store))
        } catch (_: Exception) {
            view.copy(chosen = null, message = LocalBackupText.UNREADABLE_FILE)
        }
    }

    fun cancel() {
        chosenSource = null
        view = view.copy(chosen = null, occupied = emptyList(), message = null)
        changed?.invoke()
    }

    fun restore() {
        val open = chosenSource ?: return
        run {
            view = try {
                when (val outcome = operations.restore(open)) {
                    is RestoreOutcome.Rejected -> view.copy(message = LocalBackupText.cause(outcome.code, outcome.stores.firstOrNull()),
                        occupied = if (outcome.code == BackupCodes.NOT_EMPTY) outcome.stores else view.occupied)
                    is RestoreOutcome.Restored -> {
                        chosenSource = null
                        restored?.invoke()
                        view.copy(chosen = null, message = LocalBackupText.RESTORED)
                    }
                }
            } catch (_: Exception) {
                view.copy(message = LocalBackupText.cause(BackupCodes.COMMIT_FAILED, null))
            }
        }
    }

    private fun run(loading: Boolean = true, block: () -> Unit) {
        if (loading) {
            view = view.copy(busy = true, message = null)
            changed?.invoke()
        }
        executor.execute {
            try {
                block()
            } finally {
                view = view.copy(busy = false)
                changed?.invoke()
            }
        }
    }

    override fun onCleared() {
        executor.shutdown()
    }
}

/** Spanish texts of the backup; the causes are the real ones, never a generic failure (AGENTS.md §4.1). */
internal object LocalBackupText {
    const val EXPORTED = "Copia guardada."
    const val RESTORED = "Copia restaurada. Next se vuelve a abrir con los datos de la copia."
    const val UNREADABLE_FILE = "No se ha podido leer el archivo elegido."
    const val RELINK_MFP = "Después de restaurar hay que volver a enlazar MyFitnessPal: la copia no guarda la sesión ni " +
        "ninguna contraseña."

    private val stores = mapOf(
        "clinical-profile" to "Ajustes de cálculo",
        "insulin-doses" to "Dosis de insulina",
        "dual-plans" to "Segundas dosis",
        "meal-log" to "Comidas registradas",
        "meal-drafts" to "Mis platos y comidas",
        "basal-doses" to "Basal",
        "basal-reminder" to "Recordatorio de basal",
        "temporary-modes" to "Modo enfermo y alcohol",
        "injection-sites" to "Zonas de inyección",
        "plate" to "Mi plato",
        "saved-products" to "Productos por código de barras",
        "supplies" to "Suministros",
        "glucose-alerts" to "Alertas de glucosa",
        "forecast-seed" to "Histórico importado para la predicción",
        "meal-path-seed" to "Recorrido de las comidas importado",
        "dexcom-observations" to "Lecturas de Dexcom",
        "morning-summary" to "Resumen de la noche",
        "isf-suggestions" to "Sugerencias de ISF",
        "missed-bolus" to "Avisos de comida sin dosis",
        "hypo-rescue" to "Avisos tras un rescate",
        "external-sync" to "Envíos a Dexcom y Nightscout",
        "exercise-log" to "Ejercicio",
        "exercise-low-alert" to "Aviso de baja con ejercicio",
        "phone-zones" to "Cambios de zona horaria",
        "basal-trip" to "Viaje de la basal",
        "isf-check" to "Últimos análisis de ISF",
        "appearance" to "Apariencia",
        "glucose-stats" to "Límites de Estadísticas",
        "meal-review" to "Límites de «Cómo fue»",
        "rapid-insulin" to "Insulina rápida que uso",
        AutoBackupText.STORE_ID to AutoBackupText.TITLE,
    )

    fun store(id: String): String = stores[id] ?: id

    private val formatter = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.forLanguageTag("es-ES"))

    fun date(epochMs: Long, zone: ZoneId): String = formatter.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    fun lastExport(epochMs: Long?, zone: ZoneId): String =
        if (epochMs == null) "Todavía no se ha hecho ninguna copia en este teléfono." else "Última copia: ${date(epochMs, zone)}"

    fun cause(code: String, store: String?): String {
        val at = store?.let { " (${store(it)})" }.orEmpty()
        return when (code) {
            BackupCodes.TRUNCATED -> "El archivo está incompleto: la copia se cortó o se copió a medias."
            BackupCodes.MALFORMED, BackupCodes.TRAILING_DATA -> "El archivo está dañado: no tiene la forma de una copia."
            BackupCodes.NOT_A_BACKUP -> "El archivo no es una copia de Bolus AI Next."
            BackupCodes.FUTURE_FORMAT -> "La copia es de una versión de Next más nueva que esta. Actualiza Next para restaurarla."
            BackupCodes.FUTURE_SCHEMA -> "Una parte de la copia$at es de una versión de Next más nueva que esta. Actualiza Next para restaurarla."
            BackupCodes.UNKNOWN_STORE -> "La copia contiene datos$at que esta versión de Next no conoce. Actualiza Next para restaurarla."
            BackupCodes.HASH_MISMATCH, BackupCodes.COUNT_MISMATCH, BackupCodes.DUPLICATE_STORE, BackupCodes.INVALID_STRUCTURE ->
                "La copia está alterada o dañada$at: su contenido no coincide con su comprobación."
            BackupCodes.EXPORT_UNSUPPORTED -> "No se ha hecho la copia: hay datos$at que esta versión no sabe copiar."
            BackupCodes.EXPORT_FAILED -> "No se ha podido escribir la copia en el archivo elegido."
            BackupCodes.NOT_EMPTY -> "Este teléfono ya tiene datos$at. Solo se restaura en una instalación sin datos; no se ha tocado nada."
            BackupCodes.STORE_UNREADABLE -> "No se ha podido leer lo que hay en este teléfono$at; no se ha tocado nada."
            BackupCodes.STAGING_FAILED -> "Los datos de la copia$at no se han podido abrir con esta versión; no se ha tocado nada."
            BackupCodes.CHANGED_DURING_RESTORE -> "El archivo ha cambiado mientras se restauraba; no se ha tocado nada."
            BackupCodes.WRITTEN_DURING_RESTORE -> "Next ha guardado datos$at mientras se restauraba; no se ha tocado nada."
            BackupCodes.COMMIT_FAILED -> "No se han podido colocar los datos de la copia$at; todo sigue como antes."
            org.bolusai.backup.AutoBackupCodes.RESTORE_BUSY, org.bolusai.backup.AutoBackupCodes.STATE_NOT_SAVED -> AutoBackupText.cause(code)
            else -> "No se ha podido completar: $code"
        }
    }
}

/**
 * Ajustes → Datos (ADR 0070): the date of the last copy, «Hacer copia», «Restaurar copia» and, for a copy chosen, its
 * summary (date, version, rows of each store) before anything is written.
 */
internal class LocalBackupScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val view: LocalBackupView,
    private val zone: ZoneId,
    private val export: () -> Unit,
    private val choose: () -> Unit,
    private val restore: () -> Unit,
    private val cancel: () -> Unit,
) {
    fun render() {
        val kit = FormKit(context)
        val box = kit.views.card(content, "backup")
        Pieces(context).row(box, R.drawable.ic_box, DuoTone.AMBER, "Copia de seguridad", LocalBackupText.lastExport(view.lastExportEpochMs, zone),
            56, detailTag = "backup:last")
        kit.views.help(box, "Guarda todos los datos de Next en un archivo que eliges tú, sin subir nada a Internet. " +
            "Restaurar solo funciona en una instalación de Next sin datos.")
        view.restoredFromEpochMs?.let {
            kit.views.text(box, "Datos restaurados de la copia del ${LocalBackupText.date(it, zone)}.", "backup:restored")
            kit.views.help(box, LocalBackupText.RELINK_MFP)
        }
        view.message?.let { kit.views.notice(box, it, "backup:message") }
        val chosen = view.chosen
        if (chosen == null) {
            kit.views.primary(box, "Hacer copia", "backup:export", !view.busy) { export() }
            kit.views.secondary(box, "Restaurar copia", "backup:choose", !view.busy) { choose() }
            return
        }
        kit.views.text(box, "Copia elegida", "backup:summary", bold = true)
        kit.views.row(box, "Fecha", LocalBackupText.date(chosen.header.createdAtEpochMs, zone), "backup:summary:date")
        kit.views.row(box, "Versión de Next", chosen.header.appVersion, "backup:summary:version")
        chosen.stores.forEach { store ->
            kit.views.row(box, LocalBackupText.store(store.id), "${store.rows} registros", "backup:summary:${store.id}")
        }
        if (chosen.stores.isEmpty()) kit.views.help(box, "La copia no contiene datos.")
        if (view.occupied.isNotEmpty()) {
            kit.views.notice(box, "No se puede restaurar: este teléfono ya tiene datos en " +
                view.occupied.joinToString(", ") { LocalBackupText.store(it) } + ".", "backup:occupied")
        } else {
            kit.views.help(box, LocalBackupText.RELINK_MFP)
            kit.views.primary(box, "Restaurar esta copia", "backup:restore", !view.busy) { restore() }
        }
        kit.views.secondary(box, "Cancelar", "backup:cancel", !view.busy) { cancel() }
    }
}
