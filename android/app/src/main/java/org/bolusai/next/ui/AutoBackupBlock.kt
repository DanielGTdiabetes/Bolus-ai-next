package org.bolusai.next.ui

import org.bolusai.next.R
import android.content.Context
import android.widget.LinearLayout
import org.bolusai.backup.AutoBackupCodes
import org.bolusai.backup.AutoBackupFailure
import org.bolusai.backup.AutoBackupRules
import org.bolusai.backup.AutoBackupState
import org.bolusai.backup.AutoBackupStateRead
import org.bolusai.backup.BackupCodes
import org.bolusai.next.backup.AutoBackupView
import org.bolusai.status.StatusGroup
import org.bolusai.status.StatusItem
import org.bolusai.status.StatusLevel
import java.time.ZoneId

/** Spanish texts of the automatic copy (ADR 0116). Pure. A cause is always the real one, with its date. */
internal object AutoBackupText {
    const val TITLE = "Copia automática"
    const val STATUS_ID = "auto_backup"
    const val STORE_ID = "auto-backup"
    const val FILE_NAME = "bolus-ai-next-copia-automatica.json"
    const val ABOUT = "Una vez al día, Next guarda todos los datos en el archivo que elijas: en el teléfono, en Google Drive o " +
        "en otra app de archivos. Con Google Drive, es Drive quien lo sube cuando hay conexión."
    const val WARNING = "El archivo no va cifrado: quien pueda abrir ese sitio puede leerlo. Un archivo guardado solo en el " +
        "teléfono se pierde con el teléfono."
    const val NONE_YET = "Todavía no hay ninguna copia automática."
    const val OFF_AFTER_RESTORE = "Está apagada desde que se restauraron los datos: vuelve a elegir el archivo."
    const val WORKING = "Guardando la copia…"
    const val CHOOSE = "Elegir archivo y activar"
    const val CHANGE = "Elegir otro archivo"
    const val RETRY = "Reintentar ahora"
    const val TURN_OFF = "Desactivar la copia automática"

    const val NOTICE_TITLE = "Sin copia de seguridad reciente"
    const val CHANNEL_ABOUT = "Aviso cuando la copia automática lleva ${AutoBackupRules.NOTICE_AFTER_DAYS} días sin poder guardarse."
    const val STATUS_NOTICE = "si pasan ${AutoBackupRules.NOTICE_AFTER_DAYS} días sin una copia automática buena, una vez al día"
    const val STATUS_NOTICE_OFF = "La copia automática está apagada."
    const val NEXT_RUN = "con cada lectura de Dexcom, al abrir Next y con su propia alarma"

    private fun date(epochMs: Long, zone: ZoneId) = LocalBackupText.date(epochMs, zone)

    fun last(state: AutoBackupState, zone: ZoneId): String =
        state.lastGood?.let { "Última copia automática: ${date(it.createdAtEpochMs, zone)}" } ?: NONE_YET

    /** «No se guarda desde el …: causa»; the last attempt is said only when it is another one. */
    fun failure(failure: AutoBackupFailure, zone: ZoneId): String {
        val again = if (failure.lastAttemptEpochMs == failure.sinceEpochMs) ""
            else " Último intento: ${date(failure.lastAttemptEpochMs, zone)}."
        return "La copia falla desde el ${date(failure.sinceEpochMs, zone)}. ${cause(failure.code, failure.store)}$again"
    }

    /** A verified copy waiting in the phone; null when the chosen file has the newest one. */
    fun kept(state: AutoBackupState, zone: ZoneId): String? = state.kept?.let {
        "La copia del ${date(it.createdAtEpochMs, zone)} espera dentro de Next hasta que se pueda escribir en el archivo."
    }

    fun notice(state: AutoBackupState, zone: ZoneId): String = listOfNotNull(last(state, zone).let { if (it.endsWith(".")) it else "$it." },
        state.failure?.let { cause(it.code, it.store) }, "Toca para verlo en Ajustes.").joinToString(" ")

    fun cause(code: String, store: String? = null): String = when (code) {
        AutoBackupCodes.PERMISSION_LOST ->
            "Android ya no deja a Next abrir el archivo: se ha borrado, se ha movido o se ha quitado el permiso. Elige otro archivo."
        AutoBackupCodes.PERMISSION_NOT_KEPT ->
            "La app donde está ese archivo no deja a Next guardar en él más de una vez. Elige otro sitio."
        AutoBackupCodes.FILE_MISSING -> "El archivo ya no existe. Elige otro archivo."
        AutoBackupCodes.PROVIDER_MISSING -> "La app donde estaba el archivo ya no está en el teléfono. Elige otro archivo."
        AutoBackupCodes.PROVIDER_UNREACHABLE ->
            "La app donde está el archivo no lo ha podido abrir; puede que no haya conexión."
        AutoBackupCodes.PROVIDER_TOO_SLOW -> "La app donde está el archivo no ha respondido a tiempo; puede que no haya conexión."
        AutoBackupCodes.REPLACE_REFUSED -> "La app donde está el archivo no deja sustituir su contenido. Elige otro sitio."
        AutoBackupCodes.WRITE_CUT -> "La escritura del archivo se cortó a medias."
        AutoBackupCodes.READ_BACK_MISMATCH -> "Al volver a leer el archivo no estaba la copia entera."
        AutoBackupCodes.HOLDS_ANOTHER_COPY ->
            "El archivo elegido ya tiene otra copia de Next y no se ha tocado. Elige un archivo nuevo."
        AutoBackupCodes.PRIVATE_WRITE_FAILED -> "No se ha podido preparar la copia en el teléfono; puede que no quede espacio."
        AutoBackupCodes.NOT_VERIFIED -> "La copia preparada en el teléfono no ha pasado su comprobación y no se ha usado."
        AutoBackupCodes.INTERRUPTED -> "El sistema cerró Next mientras se guardaba la copia."
        AutoBackupCodes.STATE_UNREADABLE -> "No se puede leer qué archivo elegiste, y no se guarda ninguna copia. Vuelve a elegirlo."
        AutoBackupCodes.STATE_NOT_SAVED -> "No se ha podido guardar el cambio en el teléfono; puede que no quede espacio."
        AutoBackupCodes.RESTORE_PENDING -> "Hay una restauración sin terminar. Abre Next de nuevo y repítelo."
        AutoBackupCodes.RESTORE_BUSY -> "Next está guardando la copia automática. Espera a que termine y vuelve a restaurar; " +
            "no se ha tocado nada."
        BackupCodes.EXPORT_FAILED -> store?.let { "No se han podido leer los datos de «${LocalBackupText.store(it)}»." }
            ?: "No se han podido leer los datos de Next."
        BackupCodes.EXPORT_UNSUPPORTED -> LocalBackupText.cause(code, store)
        else -> "No se ha podido completar: $code"
    }

    /** The element of «Estado»: what the phone knows, never «bien» for a copy that is not there. */
    fun status(read: AutoBackupStateRead, nowEpochMs: Long, zone: ZoneId): StatusItem {
        fun item(level: StatusLevel, cause: String, code: String? = null, lines: List<String> = emptyList()) =
            StatusItem(STATUS_ID, StatusGroup.SOURCES, TITLE, level, cause, code, lines)
        val state = when (read) {
            is AutoBackupStateRead.Failed -> return item(StatusLevel.ERROR, cause(read.code), read.code)
            is AutoBackupStateRead.Loaded -> read.state
        }
        val last = last(state, zone)
        if (state.restoreMarked) return item(StatusLevel.WARNING, cause(AutoBackupCodes.RESTORE_PENDING), AutoBackupCodes.RESTORE_PENDING)
        if (state.offAfterRestore) return item(StatusLevel.WARNING, OFF_AFTER_RESTORE, AutoBackupCodes.OFF_AFTER_RESTORE)
        if (!state.active) return item(StatusLevel.OFF, "Apagada.", lines = listOf(last))
        val lines = listOfNotNull(last, kept(state, zone), state.destination?.name?.let { "Archivo: $it" })
        val overdue = AutoBackupRules.withoutCopySince(state, nowEpochMs)
            ?.let { nowEpochMs - it >= AutoBackupRules.NOTICE_AFTER_MS } == true
        val failure = state.failure
        return when {
            failure != null -> item(if (overdue) StatusLevel.ERROR else StatusLevel.WARNING, failure(failure, zone), failure.code, lines)
            state.lastGood == null -> item(StatusLevel.ABSENT, NONE_YET, AutoBackupCodes.NONE_YET, lines.drop(1))
            overdue -> item(StatusLevel.WARNING, "$last. Next no ha tenido ocasión de hacer otra.", AutoBackupCodes.OVERDUE, lines.drop(1))
            else -> item(StatusLevel.OK, "$last.", lines = lines.drop(1))
        }
    }
}

/** «Copia automática» of Ajustes → Datos: the chosen file, the date of the last good copy and, if it fails, why. */
internal class AutoBackupCard(
    private val context: Context,
    private val content: LinearLayout,
    private val view: AutoBackupView,
    private val zone: ZoneId,
    private val choose: () -> Unit,
    private val retry: () -> Unit,
    private val turnOff: () -> Unit,
) {
    fun render() {
        val form = FormKit(context)
        val kit = form.views
        val box = kit.card(content, "auto_backup")
        Pieces(context).row(box, R.drawable.ic_cloud, DuoTone.TEAL, AutoBackupText.TITLE, null, 48)
        kit.help(box, AutoBackupText.ABOUT, "auto_backup:about")
        kit.help(box, AutoBackupText.WARNING, "auto_backup:warning")
        val state = (view.read as? AutoBackupStateRead.Loaded)?.state
        (view.read as? AutoBackupStateRead.Failed)?.let { kit.notice(box, AutoBackupText.cause(it.code), "auto_backup:unreadable") }
        if (state != null) {
            if (state.active) state.destination?.name?.let { kit.row(box, "Archivo", it, "auto_backup:file") }
            if (state.offAfterRestore) kit.notice(box, AutoBackupText.OFF_AFTER_RESTORE, "auto_backup:off_after_restore")
            if (state.active || state.lastGood != null) kit.text(box, AutoBackupText.last(state, zone), "auto_backup:last")
            if (state.active) {
                state.failure?.let { kit.notice(box, AutoBackupText.failure(it, zone), "auto_backup:failure") }
                AutoBackupText.kept(state, zone)?.let { kit.help(box, it, "auto_backup:kept") }
            }
        }
        if (state?.active == true) {
            if (state.failure != null) kit.primary(box, AutoBackupText.RETRY, "auto_backup:retry", !view.working) { retry() }
            kit.secondary(box, AutoBackupText.CHANGE, "auto_backup:choose", !view.working) { choose() }
            kit.danger(box, AutoBackupText.TURN_OFF, "auto_backup:off", !view.working) { turnOff() }
        } else {
            kit.primary(box, AutoBackupText.CHOOSE, "auto_backup:choose", !view.working) { choose() }
        }
        if (view.working) kit.text(box, AutoBackupText.WORKING, "auto_backup:working")
        view.refused?.let { kit.notice(box, AutoBackupText.cause(it), "auto_backup:refused") }
    }
}
