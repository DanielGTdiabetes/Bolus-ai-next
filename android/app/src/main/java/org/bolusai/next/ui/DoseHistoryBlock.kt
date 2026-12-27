package org.bolusai.next.ui

import android.content.Context
import android.widget.LinearLayout
import androidx.lifecycle.ViewModel
import org.bolusai.engine.candidate.Quantity
import org.bolusai.insulin.AppendOutcome
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseHistoryLog
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.RapidInsulin
import org.bolusai.next.R
import org.bolusai.next.doses.ClosableDoseLedger
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * State of the local dose ledger shown in Bolo and Historial (ADR 0028, ADR 0047). It reads on demand and after every append; the ledger is
 * the source of truth, this model only caches the last read and the text being typed.
 */
internal class DoseHistoryModel(
    private val ledger: ClosableDoseLedger,
    val log: DoseHistoryLog,
    /** ADR 0086: told after every read, which follows every append, so the missed-bolus reminder looks again. */
    private val loaded: () -> Unit = {},
) : ViewModel() {
    var state: LedgerRead? = null
        private set
    /** Stable code of the last rejected append, shown until the next action. */
    var rejection: String? = null
        private set
    var typedUnits: String = ""
    /**
     * ADR 0064: the amount typed as given for one calculated dose, keyed by that dose, so a new calculation starts again
     * from what it proposes.
     */
    var given: Pair<String, String>? = null
    /** ADR 0129: the insulin chosen for each dose being noted, keyed as [given]; without one, the usual insulin. */
    private val insulins = mutableMapOf<String, RapidInsulin>()

    fun insulin(key: String, usual: RapidInsulin = RapidInsulin.USUAL): RapidInsulin = insulins[key] ?: usual

    /** Null forgets the choice, so the next dose starts on the usual insulin. */
    fun choose(key: String, insulin: RapidInsulin?) {
        if (insulin == null) insulins.remove(key) else insulins[key] = insulin
    }

    fun load() {
        state = log.read()
        loaded()
    }

    /** Applies the outcome of an append and reads the ledger again. Returns whether the event is stored. */
    fun applied(outcome: AppendOutcome): Boolean {
        rejection = (outcome as? AppendOutcome.Rejected)?.code
        load()
        return outcome !is AppendOutcome.Rejected
    }

    /** A dose that was not even offered to the ledger: an invalid amount or a calculation no longer current. */
    fun reject(code: String) {
        rejection = code
    }

    override fun onCleared() = ledger.close()
}

/** Pure text of the dose ledger, testable without views. */
internal object DoseHistoryText {
    const val TITLE = "Anotar dosis"
    /** Fold of the dose notes in Historial. */
    const val FOLD = "doses:card"
    /** Kept on purpose: a dose noted here is unknown to any other app, whose IOB will not count it (ADR 0078). */
    const val BANNER = "Anotación local para el IOB calculado. Se guarda en este móvil; solo se envía a Dexcom " +
        "o a Nightscout si lo activas en Ajustes."
    const val NOT_STARTED = "Registro sin empezar. Desde que lo empieces, anota aquí todas las dosis de insulina " +
        "rápida: el IOB calculado se bloquea hasta que el registro cubra toda la acción de la insulina del perfil."
    const val START = "Empezar el registro de dosis ahora"
    const val START_QUESTION = "¿Empezar el registro ahora? A partir de este momento declaras que todas tus dosis " +
        "de insulina rápida quedarán anotadas aquí. No se puede deshacer."
    const val UNITS_HINT = "Dosis puesta ahora (U)"
    const val NOTE = "Anotar esta dosis como puesta ahora"
    const val REGISTER_NOT_STARTED = "No se puede registrar: el registro de dosis está sin empezar. Se empieza en Historial."
    const val OPEN_HISTORY = "Abrir Historial"
    const val CONFIRM = "Confirmar"
    const val CANCEL = "Cancelar"
    private val TIME = DateTimeFormatter.ofPattern("dd/MM HH:mm")

    fun time(epochMs: Long, zone: ZoneId): String = TIME.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    fun since(epochMs: Long, zone: ZoneId) = "Registro completo declarado desde ${time(epochMs, zone)}"

    fun failed(code: String) = "Historial no disponible ($code). El IOB calculado queda bloqueado."

    fun rejected(code: String) = "No se ha guardado ($code)"

    fun units(text: String) = text.replace('.', ',')

    fun origin(origin: DoseOrigin) = when (origin) {
        DoseOrigin.TEST_CALCULATION -> "calculada"
        DoseOrigin.USER_NOTE -> "anotada a mano"
    }

    fun dose(dose: DoseEvent.Dose, zone: ZoneId) =
        "${time(dose.takenAtEpochMs, zone)} · ${units(dose.unitsText)} U · " +
            InsulinChoice.apart(dose.insulinUsed)?.let { "$it · " }.orEmpty() + origin(dose.origin)

    fun noteQuestion(unitsText: String, insulin: RapidInsulin = RapidInsulin.USUAL) =
        "¿Anotar ${units(unitsText)} U de ${InsulinChoice.name(insulin)} como puestas ahora?"

    fun voidQuestion(dose: DoseEvent.Dose, zone: ZoneId) = "¿Anular la dosis ${dose(dose, zone)}? Dejará de contar en el IOB."

    fun registerTotal(unitsText: String) = "Registrar ${units(unitsText)} U como bolo puesto ahora"

    /** ADR 0064: the amount field of a calculated dose, prefilled with what the calculation proposes. */
    const val GIVEN_HINT = "Cantidad puesta (U)"

    fun calculated(unitsText: String) = "Calculadas: ${units(unitsText)} U"

    /** A given amount that is not the calculated one says both; Historial shows it on the dose. */
    fun givenApart(dose: DoseEvent.Dose): String? = dose.calculatedUnitsText?.takeIf { it != dose.unitsText }
        ?.let { "calculadas ${units(it)} U" }

    fun givenCause(code: String) = when (code) {
        GivenDose.MISSING -> "Escribe la cantidad puesta"
        GivenDose.INVALID -> "La cantidad puesta no es un número válido"
        GivenDose.ZERO -> "Una cantidad de 0 U no se anota: si no te has puesto insulina, no registres la dosis"
        else -> rejected(code)
    }

    /**
     * The canonical text of a computed total, or null when it is zero or not representable with three decimals, the
     * representation bound of the ledger. The engine rounds in binary (`round(value / step) * step`), so 0.3 U arrives
     * as 0.30000000000000004: only that binary noise, below [REPRESENTATION_NOISE], is removed. A total with real
     * digits beyond the third decimal is never rounded here; it cannot be noted from the button.
     */
    fun totalUnits(total: Double): String? {
        if (!total.isFinite() || total <= 0.0) return null
        val exact = BigDecimal(total)
        val decimal = exact.setScale(3, RoundingMode.HALF_EVEN)
        if (exact.subtract(decimal).abs() > REPRESENTATION_NOISE) return null
        val text = decimal.stripTrailingZeros().toPlainString()
        return text.takeIf { Quantity.isCanonical(it) && it != "0" }
    }

    /** Far below the third decimal and far above the binary error of a double in the representable range. */
    private val REPRESENTATION_NOISE = BigDecimal("0.000000001")
}

/**
 * What Bolo shows of the dose ledger: only what registering the calculated total needs (owner request 2026-12-04,
 * ADR 0047). The list, the hand notes and starting the ledger are in Historial. Builds views only; the activity
 * confirms and appends.
 */
internal class DoseRegisterScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: DoseHistoryModel,
    /** Canonical units of the current test total, when there is one the user may confirm as administered. */
    private val totalUnits: String?,
    /** What else is stored when the total is registered (ADR 0037: the meal of the calculation), or null. */
    private val totalNote: String?,
    /** Receives the amount typed as given (ADR 0064), raw; the activity validates it and confirms. */
    private val registerTotal: (String) -> Unit,
    private val openHistory: () -> Unit,
    /**
     * ADR 0050: the injection site of the dose. ADR 0108: drawn right under the button that notes it, so the body map
     * never pushes the button out of the screen that shows the total.
     */
    private val afterRegister: ((LinearLayout) -> Unit)? = null,
    /** Identity of the calculated dose: the typed amount belongs to it and starts again with a new one. */
    private val amountKey: String? = null,
    /** ADR 0126: canonical units that − and + take and add, the rounding step of the settings; null leaves them out. */
    private val step: String? = null,
) {
    private val kit = FormKit(context)

    private fun label(text: String, tag: String, size: Float = 15f, ink: Int = R.color.primary_text) =
        kit.views.text(content, text, tag, size, false, ink).apply { setTextIsSelectable(true) }

    fun render() {
        fun rejection() = model.rejection?.let { label(DoseRegisterText.cause(it), "doses:rejected", ink = R.color.error_text) }
        val read = model.state
        // ADR 0077: with the button on screen the cause of a note that was not stored sits by it.
        val byButton = totalUnits != null && (read as? LedgerRead.Available)?.state?.trackingSinceEpochMs != null
        if (!byButton) rejection()
        // Nothing to register: Bolo says nothing more about the ledger.
        val units = totalUnits ?: return
        when (read) {
            null -> label(DoseHistoryText.failed("iob.history.read_pending"), "doses:state", ink = R.color.error_text)
            is LedgerRead.Failed -> label(DoseHistoryText.failed(read.code), "doses:state", ink = R.color.error_text)
            is LedgerRead.Available -> if (read.state.trackingSinceEpochMs == null) {
                // The real cause, with the way to start it; the total itself stays on screen.
                label(DoseHistoryText.REGISTER_NOT_STARTED, "doses:state")
                kit.views.secondary(content, DoseHistoryText.OPEN_HISTORY, "doses:open_history", true, openHistory)
            } else {
                rejection()
                // ADR 0064: what was really given, prefilled with what the calculation proposes.
                val key = amountKey ?: units
                val typed = model.given?.takeIf { it.first == key }?.second ?: units
                InsulinChoice.show(context, content, kit, DoseHistoryText.calculated(units), "doses:calculated_units",
                    "doses:insulin", model.insulin(key)) { model.choose(key, it) }
                lateinit var button: android.widget.Button
                AmountStepper.field(context, content, kit, DoseHistoryText.GIVEN_HINT, "doses:given_units", typed, step) { text ->
                    model.given = key to text
                    button.text = DoseHistoryText.registerTotal(GivenDose.shown(text))
                }
                button = kit.views.primary(content, DoseHistoryText.registerTotal(GivenDose.shown(typed)),
                    "doses:register_total", true) {
                    registerTotal(model.given?.takeIf { it.first == key }?.second ?: units)
                }
                totalNote?.let { label(it, "doses:register_total_note", 13f, R.color.secondary_text) }
                afterRegister?.invoke(content)
            }
        }
    }
}

/**
 * The dose ledger in Historial (ADR 0047): start it, or note a dose given now. The doses themselves are listed, edited
 * and voided by Historial. Builds views only; the activity confirms and appends.
 */
internal class DoseNotesScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: DoseHistoryModel,
    private val start: () -> Unit,
    private val note: (String) -> Unit,
    private val folds: MutableMap<String, Boolean>,
) {
    private val kit = FormKit(context)

    fun render() {
        val read = model.state
        val started = (read as? LedgerRead.Available)?.state?.trackingSinceEpochMs != null
        // A ledger to start opens by itself; noting a dose by hand waits folded.
        val box = kit.fold(content, DoseHistoryText.TITLE, null, DoseHistoryText.FOLD, folds[DoseHistoryText.FOLD] ?: !started) {
            folds[DoseHistoryText.FOLD] = it
        }
        fun label(text: String, tag: String, ink: Int = R.color.primary_text) =
            kit.views.text(box, text, tag, 15f, false, ink).apply { setTextIsSelectable(true) }
        kit.views.help(box, DoseHistoryText.BANNER, "doses:banner")
        model.rejection?.let { label(DoseHistoryText.rejected(it), "doses:rejected", R.color.error_text) }
        when (read) {
            null -> label(DoseHistoryText.failed("iob.history.read_pending"), "doses:state", R.color.error_text)
            is LedgerRead.Failed -> label(DoseHistoryText.failed(read.code), "doses:state", R.color.error_text)
            is LedgerRead.Available -> if (!started) {
                label(DoseHistoryText.NOT_STARTED, "doses:state")
                kit.views.secondary(box, DoseHistoryText.START, "doses:start", true, start)
            } else {
                kit.field(box, DoseHistoryText.UNITS_HINT, "doses:units", model.typedUnits) { model.typedUnits = it }
                InsulinChoice.show(context, box, kit, InsulinChoice.LABEL, null, "doses:note_insulin",
                    model.insulin(DoseHistoryText.FOLD)) { model.choose(DoseHistoryText.FOLD, it) }
                kit.foldIcon(content, DoseHistoryText.FOLD, R.drawable.ic_pen, DuoTone.BLUE)
                kit.views.secondary(box, DoseHistoryText.NOTE, "doses:note", true) { note(model.typedUnits) }
            }
        }
    }
}
