package org.bolusai.next.ui

import android.content.Context
import android.text.InputType
import android.widget.LinearLayout
import androidx.lifecycle.ViewModel
import org.bolusai.next.R
import org.bolusai.next.supplies.ClosableSupplyStore
import org.bolusai.supplies.ExpiryItem
import org.bolusai.supplies.SupplyAppendOutcome
import org.bolusai.supplies.SupplyCodes
import org.bolusai.supplies.SupplyEntry
import org.bolusai.supplies.SupplyEvents
import org.bolusai.supplies.SupplyItem
import org.bolusai.supplies.SupplyLog
import org.bolusai.supplies.SupplyRead
import org.bolusai.supplies.SupplyState
import java.time.LocalDate

/** What the form of Suministros shows and the user types for one item. */
internal data class SupplyFields(val quantity: String, val threshold: String)

/** What a «Guardar» of Suministros amounts to. */
internal sealed interface SupplyChange {
    data class Invalid(val code: String) : SupplyChange
    data class Entries(val entries: List<SupplyEntry>) : SupplyChange
}

/**
 * Pure text and rules of Suministros (ADR 0052). Counts are whole numbers; blank means not stated. Nothing is invented:
 * an item never counted is «sin contar» and without a threshold nothing is said about it.
 */
internal object SupplyText {
    const val TITLE_HELP = "Cada dosis anotada desde Bolo o Basal descuenta una aguja. Se guarda solo en este móvil."
    const val QUANTITY = "Quedan"
    const val THRESHOLD = "Avisar cuando queden menos de"
    const val SAVE = "Guardar"
    const val SAVED = "Suministros guardados."
    const val NOT_COUNTED = "Sin contar"
    const val NO_THRESHOLD = "Sin aviso"
    const val NOTICE_TITLE = "Suministros"
    const val CHANNEL_NAME = "Suministros bajos"
    const val CHANNEL_ABOUT = "Aviso cuando quedan menos agujas o sensores de los que has indicado"
    const val NOTICES_OFF = "Las notificaciones de Next están desactivadas: el aviso solo se ve en esta pantalla."
    const val ALLOW_NOTICES = "Permitir notificaciones"
    const val QUANTITY_INVALID = "supplies.form.quantity_invalid"
    const val QUANTITY_REQUIRED = "supplies.form.quantity_required"
    const val THRESHOLD_INVALID = "supplies.form.threshold_invalid"

    fun name(item: SupplyItem) = when (item) {
        SupplyItem.NEEDLES -> "Agujas"
        SupplyItem.SENSORS -> "Sensores"
    }

    private fun lower(item: SupplyItem) = name(item).lowercase()

    /** Legacy's bot text, «Quedan pocas agujas: N», without its fixed thresholds. */
    fun notice(item: SupplyItem, quantity: Int) =
        "Quedan ${if (item == SupplyItem.SENSORS) "pocos" else "pocas"} ${lower(item)}: $quantity"

    fun unavailable(code: String) = "Suministros no disponibles ($code)"

    fun status(state: SupplyState, item: SupplyItem): String {
        val stock = state.stock(item)
        val quantity = stock.quantity?.toString() ?: NOT_COUNTED
        val warning = stock.threshold?.let { "aviso con menos de $it" } ?: NO_THRESHOLD.lowercase()
        return "${name(item)}: $quantity · $warning" + if (stock.low) " · Stock bajo" else ""
    }

    fun fields(state: SupplyState): Map<SupplyItem, SupplyFields> = SupplyItem.entries.associateWith { item ->
        val stock = state.stock(item)
        SupplyFields(stock.quantity?.toString().orEmpty(), stock.threshold?.toString().orEmpty())
    }

    private fun number(text: String): Int? = text.trim().takeIf { it.isNotEmpty() && it.length <= 5 && it.all(Char::isDigit) }
        ?.toInt()?.takeIf { it <= SupplyEvents.MAX_QUANTITY }

    /**
     * Reads the form. A quantity is a whole number from 0; blank keeps an item «sin contar», but an item already
     * counted needs its count. A threshold is a whole number from 1; blank means no warning.
     */
    fun read(fields: Map<SupplyItem, SupplyFields>, state: SupplyState): SupplyChange {
        val entries = SupplyItem.entries.map { item ->
            val typed = fields[item] ?: SupplyFields("", "")
            val quantity = if (typed.quantity.isBlank()) {
                if (state.stock(item).quantity != null) return SupplyChange.Invalid(QUANTITY_REQUIRED)
                null
            } else number(typed.quantity) ?: return SupplyChange.Invalid(QUANTITY_INVALID)
            val threshold = if (typed.threshold.isBlank()) null
            else number(typed.threshold)?.takeIf { it >= 1 } ?: return SupplyChange.Invalid(THRESHOLD_INVALID)
            SupplyEntry(item, quantity, threshold)
        }
        return SupplyChange.Entries(entries)
    }

    fun rejected(code: String): String = when (code) {
        QUANTITY_INVALID, SupplyCodes.INVALID_QUANTITY -> "Escribe cuántas quedan con un número entero"
        QUANTITY_REQUIRED -> "Escribe cuántas quedan; no se puede dejar en blanco una vez contadas"
        THRESHOLD_INVALID, SupplyCodes.INVALID_THRESHOLD -> "El aviso es un número entero mayor que cero, o en blanco"
        else -> "No se ha guardado"
    } + " ($code)."

    /** When a dose could not take its needle away: the dose is stored, the stock says why it did not change. */
    fun useFailed(code: String) = "La dosis está guardada, pero no se ha descontado la aguja ($code)."
}

/** How the last «Nueva, abierta hoy» ended: [code] is null when it was stored. */
internal data class StartedPen(val item: ExpiryItem, val code: String?)

/** What Suministros keeps while the activity lives: the stock, the typed form and the last message. */
internal class SupplyModel(private val store: ClosableSupplyStore, val log: SupplyLog) : ViewModel() {
    var state: SupplyRead? = null
        private set
    /** The typed form; null until the screen opens it from the stock. */
    var fields: Map<SupplyItem, SupplyFields>? = null
    var rejection: String? = null
    var saved = false

    /** ADR 0118: what is typed about the items that expire, the rows left open and the item [rejection] is about. */
    var expiryFields: Map<ExpiryItem, ExpiryFields>? = null
    var openItems: Set<ExpiryItem> = emptySet()
    var rejectedItem: ExpiryItem? = null
        private set
    var started: StartedPen? = null
        private set

    fun load() {
        state = log.read()
    }

    private fun refuse(code: String, item: ExpiryItem? = null) {
        rejection = code
        rejectedItem = item
        // The field to correct is in sight.
        if (item != null) openItems += item
    }

    /** «Guardar»: every count, threshold and date that changed, all together or none. [today] is the local day. */
    fun save(today: LocalDate, ids: () -> String) {
        val current = (state as? SupplyRead.Available)?.state ?: return
        saved = false
        started = null
        rejectedItem = null
        val entries = when (val change = SupplyText.read(fields.orEmpty(), current)) {
            is SupplyChange.Invalid -> return refuse(change.code)
            is SupplyChange.Entries -> change.entries
        }
        val declared = expiryFields.orEmpty().mapValues { (item, typed) ->
            when (val read = SupplyExpiryText.read(item, typed, current.expiry.of(item), today)) {
                is ExpiryTyped.Invalid -> return refuse(read.code, item)
                is ExpiryTyped.Declared -> read.declaration
            }
        }
        saved = applied(log.save(current, entries, declared, ids))
        if (saved) {
            fields = null
            expiryFields = null
        }
    }

    /**
     * «Nueva, abierta hoy»: stores [item] as its fields show it, opened [today]. The rest of the form stays as typed.
     */
    fun startNew(item: ExpiryItem, today: LocalDate, ids: () -> String) {
        val current = (state as? SupplyRead.Available)?.state ?: return
        saved = false
        // The message of an earlier «Guardar» does not stay on screen beside this one.
        rejection = null
        rejectedItem = null
        val typed = (expiryFields?.get(item) ?: SupplyExpiryText.fields(current.expiry.of(item)))
            .copy(opened = SupplyExpiryText.dayText(today))
        val code = when (val read = SupplyExpiryText.read(item, typed, current.expiry.of(item), today)) {
            is ExpiryTyped.Invalid -> read.code
            is ExpiryTyped.Declared ->
                (log.save(current, emptyList(), mapOf(item to read.declaration), ids) as? SupplyAppendOutcome.Rejected)?.code
        }
        started = StartedPen(item, code)
        if (code != null) return
        load()
        expiryFields = expiryFields?.let { it + (item to typed) }
    }

    fun applied(outcome: SupplyAppendOutcome): Boolean {
        rejection = (outcome as? SupplyAppendOutcome.Rejected)?.code
        load()
        return outcome !is SupplyAppendOutcome.Rejected
    }

    fun reset() {
        fields = null
        rejection = null
        saved = false
        expiryFields = null
        openItems = emptySet()
        rejectedItem = null
        started = null
    }

    override fun onCleared() = store.close()
}

/**
 * «Suministros» as a form (ADR 0034): quantity and threshold of each item, what expires (ADR 0118) and one «Guardar».
 * Views only.
 */
internal class SuppliesScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: SupplyModel,
    private val noticesAllowed: Boolean,
    private val today: LocalDate,
    private val refresh: () -> Unit,
    private val startNew: (ExpiryItem) -> Unit,
    private val save: () -> Unit,
    private val allowNotices: () -> Unit,
) {
    private val kit = FormKit(context)

    fun render() {
        val state = (model.state as? SupplyRead.Available)?.state
        if (state == null) {
            kit.views.text(content, SupplyText.unavailable((model.state as? SupplyRead.Failed)?.code ?: "supplies.read_pending"),
                "supplies:state", 15f, false, R.color.error_text)
            return
        }
        val fields = model.fields ?: SupplyText.fields(state).also { model.fields = it }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "supplies:form"
            content.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        kit.views.help(box, SupplyText.TITLE_HELP, "supplies:help")
        SupplyItem.entries.forEach { item -> card(box, item, state, fields.getValue(item)) }
        SupplyExpiryForm(context, content, model, state.expiry, today, refresh, startNew).render()
        model.rejection?.let { code ->
            val item = model.rejectedItem?.let { "${SupplyExpiryText.name(it, state.expiry.of(it).label)}: " }.orEmpty()
            kit.views.text(content, item + SupplyExpiryText.rejected(code), "supplies:rejected", 14f, false, R.color.error_text)
        }
        if (model.saved) kit.views.text(content, SupplyText.SAVED, "supplies:saved", 14f)
        kit.views.primary(content, SupplyText.SAVE, "supplies:save", true, save)
        if (!noticesAllowed) {
            kit.views.help(content, SupplyText.NOTICES_OFF, "supplies:notices_off")
            kit.views.secondary(content, SupplyText.ALLOW_NOTICES, "supplies:allow_notices", true, allowNotices)
        }
    }

    /** ADR 0126: one card per item: its count between − and +, drawn as what is counted, and its notice. */
    private fun card(box: LinearLayout, item: SupplyItem, state: SupplyState, typed: SupplyFields) {
        val key = item.key
        val low = state.stock(item).low
        val card = if (low) Pieces(context).tinted(box, R.color.status_background, R.color.notice_border) else kit.card(box, null)
        kit.views.title(card, SupplyText.name(item), "supplies:$key:title", 18f)
        kit.views.text(card, SupplyText.status(state, item), "supplies:$key:status", 14f, false,
            if (low) R.color.error_text else R.color.secondary_text)
        fun update(change: (SupplyFields) -> SupplyFields) {
            model.fields = model.fields?.let { it + (item to change(it.getValue(item))) }
        }
        val picture = StockPicture(context, item)
        AmountStepper.field(context, card, kit, SupplyText.QUANTITY, "supplies:$key:quantity", typed.quantity, "1", "", zero = true) { v ->
            update { it.copy(quantity = v) }
            picture.show(v.trim().toIntOrNull(), low)
        }.apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            textSize = 30f
        }
        picture.show(typed.quantity.trim().toIntOrNull(), low)
        card.addView(picture, LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(4); bottomMargin = kit.dp(10) })
        kit.field(card, SupplyText.THRESHOLD, "supplies:$key:threshold", typed.threshold) { v ->
            update { it.copy(threshold = v) }
        }.inputType = InputType.TYPE_CLASS_NUMBER
    }
}
