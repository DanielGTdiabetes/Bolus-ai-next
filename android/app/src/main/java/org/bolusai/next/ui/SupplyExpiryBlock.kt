package org.bolusai.next.ui

import android.app.DatePickerDialog
import android.content.Context
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.bolusai.next.R
import org.bolusai.supplies.ExpiryDeclaration
import org.bolusai.supplies.ExpiryEvents
import org.bolusai.supplies.ExpiryItem
import org.bolusai.supplies.ExpiryKind
import org.bolusai.supplies.ExpiryRules
import org.bolusai.supplies.ExpiryState
import org.bolusai.supplies.InUsePeriod
import org.bolusai.supplies.SupplyCodes
import org.bolusai.supplies.SupplyDays
import org.bolusai.supplies.SupplyEvents
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

/** What the form of Suministros shows and the person types for one item that expires. */
internal data class ExpiryFields(val label: String = "", val opened: String = "", val lasts: String = "",
                                 val expires: String = "", val quantity: String = "", val notice: String = "")

/** What was typed about an item amounts to a declaration or to the reason it cannot be one. */
internal sealed interface ExpiryTyped {
    data class Invalid(val code: String) : ExpiryTyped
    data class Declared(val declaration: ExpiryDeclaration) : ExpiryTyped
}

/**
 * Pure text and form rules of what expires in Suministros (ADR 0118). Blank is unknown: without a date an item is «Sin
 * anotar», and a day that the calendar does not have is rejected, never moved to a near one.
 */
internal object SupplyExpiryText {
    const val OPENED_TITLE = "Insulina abierta"
    const val DATED_TITLE = "Con fecha de caducidad"
    const val LABEL = "Nombre de la pluma"
    const val OPENED = "Abierta el (dd/mm/aaaa)"
    const val LASTS = "Dura (días)"
    const val EXPIRES = "Caduca el (dd/mm/aaaa)"
    const val QUANTITY = "Cantidad"
    const val NOTICE = "Avisar días antes"
    const val HELP = "El aviso llega sobre las ${ExpiryRules.NOTICE_HOUR}:00, una vez al día desde los días que escribas. " +
        "En blanco, solo el mismo día. Si ese día no pudo llegar, llega después una vez."
    const val CALENDAR = "Calendario"
    const val NEW = "Nueva, abierta hoy"
    const val NEW_SAVED = "Anotada como abierta hoy."
    const val NOT_NOTED = "Sin anotar"
    const val NO_DURATION = "Sin duración"
    const val TODAY = "Caduca hoy"
    const val CHANNEL_NAME = "Caducidad de suministros"
    const val CHANNEL_ABOUT = "Aviso cuando caduca la insulina abierta, el glucagón o las tiras de cetonas"
    const val STATUS_TITLE = "Caducidad de suministros"
    const val STATUS_OFF = "Sin fechas anotadas."

    const val OPENED_INVALID = "supplies.form.opened_invalid"
    const val OPENED_LATER = "supplies.form.opened_after_today"
    const val LASTS_INVALID = "supplies.form.lasts_invalid"
    const val EXPIRES_INVALID = "supplies.form.expires_invalid"
    const val AMOUNT_INVALID = "supplies.form.amount_invalid"
    const val NOTICE_INVALID = "supplies.form.notice_days_invalid"

    private val DAY = DateTimeFormatter.ofPattern("dd/MM/uuuu")
    private val SHORT_DAY = DateTimeFormatter.ofPattern("dd/MM")
    /** Strict: 31/02 is not a day, and it is said, instead of becoming the 28th. */
    private val TYPED = DateTimeFormatter.ofPattern("d/M/uuuu").withResolverStyle(ResolverStyle.STRICT)

    fun dayText(day: LocalDate): String = DAY.format(day)
    private fun dayText(day: String): String = dayText(LocalDate.parse(day))

    fun day(typed: String): LocalDate? = try {
        LocalDate.parse(typed.trim(), TYPED).takeIf { SupplyDays.valid(it.toString()) }
    } catch (_: java.time.format.DateTimeParseException) {
        null
    }

    /** The header of an item in its card. */
    fun title(item: ExpiryItem, label: String?): String = when (item) {
        ExpiryItem.RAPID_PEN_1 -> label?.let { "Rápida «$it»" } ?: "Rápida 1"
        ExpiryItem.RAPID_PEN_2 -> label?.let { "Rápida «$it»" } ?: "Rápida 2"
        ExpiryItem.BASAL_PEN -> "Basal"
        ExpiryItem.GLUCAGON -> "Glucagón"
        ExpiryItem.KETONE_STRIPS -> "Tiras de cetonas"
    }

    /** The item outside its card, where «Rápida» alone would not say what it is. */
    fun name(item: ExpiryItem, label: String?): String = when (item.kind) {
        ExpiryKind.OPENED -> "Insulina " + title(item, label).replaceFirstChar(Char::lowercase)
        ExpiryKind.DATED -> title(item, label)
    }

    fun offer(period: InUsePeriod): String = when (period) {
        InUsePeriod.NOVORAPID_PENFILL -> "NovoRapid Penfill"
        InUsePeriod.TOUJEO -> "Toujeo"
    } + ": ${period.days} días, por debajo de 30 °C"

    /** The days left, or the day it expired; the year only when it is another one. */
    fun status(state: ExpiryState, item: ExpiryItem, today: LocalDate): String {
        val declared = state.of(item)
        val left = state.daysLeft(item, today.toString())
            ?: return if (declared.openedDay != null) NO_DURATION else NOT_NOTED
        return when {
            left > 1 -> "Quedan $left días"
            left == 1L -> "Queda 1 día"
            left == 0L -> TODAY
            else -> "Caducó el ${shortDay(checkNotNull(declared.dueDay), today)}"
        }
    }

    /** The status inside the open item: an insulin in use says its day too, which no field shows. */
    fun detail(state: ExpiryState, item: ExpiryItem, today: LocalDate): String {
        val status = status(state, item, today)
        val due = state.of(item).dueDay
        val later = due != null && LocalDate.parse(due) > today
        return if (item.kind == ExpiryKind.OPENED && later) "$status · caduca el ${shortDay(checkNotNull(due), today)}" else status
    }

    private fun shortDay(day: String, today: LocalDate): String = LocalDate.parse(day).let {
        if (it.year == today.year) SHORT_DAY.format(it) else DAY.format(it)
    }

    /** Whether the item expires today or has already expired: shown in the colour of the errors. */
    fun due(state: ExpiryState, item: ExpiryItem, today: LocalDate): Boolean =
        state.daysLeft(item, today.toString())?.let { it <= 0 } ?: false

    /** The notice given on [today]: the item and its dates, nothing else. A late one says it expired, as the screen. */
    fun notice(item: ExpiryItem, declared: ExpiryDeclaration, today: LocalDate): String = name(item, declared.label) +
        declared.openedDay?.let { ", abierta el ${dayText(it)}" }.orEmpty() +
        declared.dueDay?.let {
            if (LocalDate.parse(it) < today) ", caducó el ${shortDay(it, today)}" else ", caduca el ${dayText(it)}"
        }.orEmpty()

    /** «Estado»: the items whose day is known, without the name the person gave them. */
    fun watched(state: ExpiryState): String? = ExpiryItem.entries.filter { state.of(it).dueDay != null }
        .takeIf { it.isNotEmpty() }?.joinToString(", ") { name(it, null).replaceFirstChar(Char::lowercase) }

    fun fields(state: ExpiryState): Map<ExpiryItem, ExpiryFields> = ExpiryItem.entries.associateWith { fields(state.of(it)) }

    fun fields(declared: ExpiryDeclaration) = ExpiryFields(declared.label.orEmpty(),
        declared.openedDay?.let(::dayText).orEmpty(), declared.lastsDays?.toString().orEmpty(),
        declared.expiresDay?.let(::dayText).orEmpty(), declared.quantity?.toString().orEmpty(),
        declared.noticeDays?.toString().orEmpty())

    private fun whole(typed: String, range: IntRange): Int? = typed.trim()
        .takeIf { it.length in 1..5 && it.all { c -> c in '0'..'9' } }?.toInt()?.takeIf { it in range }

    /**
     * Reads what was typed about [item]. A new opening day cannot be later than [today]; the stored one is kept as it
     * is, because a trip west can leave it one day ahead.
     */
    fun read(item: ExpiryItem, typed: ExpiryFields, stored: ExpiryDeclaration, today: LocalDate): ExpiryTyped {
        val notice = if (typed.notice.isBlank()) null
            else whole(typed.notice, 0..ExpiryEvents.MAX_DAYS) ?: return ExpiryTyped.Invalid(NOTICE_INVALID)
        val declaration = when (item.kind) {
            ExpiryKind.OPENED -> {
                val opened = if (typed.opened.isBlank()) null else day(typed.opened) ?: return ExpiryTyped.Invalid(OPENED_INVALID)
                if (opened != null && opened > today && opened.toString() != stored.openedDay) return ExpiryTyped.Invalid(OPENED_LATER)
                val lasts = if (typed.lasts.isBlank()) null
                    else whole(typed.lasts, 1..ExpiryEvents.MAX_DAYS) ?: return ExpiryTyped.Invalid(LASTS_INVALID)
                ExpiryDeclaration(label = typed.label.trim().ifEmpty { null }.takeIf { item.named },
                    openedDay = opened?.toString(), lastsDays = lasts, noticeDays = notice)
            }
            ExpiryKind.DATED -> {
                val expires = if (typed.expires.isBlank()) null else day(typed.expires) ?: return ExpiryTyped.Invalid(EXPIRES_INVALID)
                val quantity = if (typed.quantity.isBlank()) null
                    else whole(typed.quantity, 0..SupplyEvents.MAX_QUANTITY) ?: return ExpiryTyped.Invalid(AMOUNT_INVALID)
                ExpiryDeclaration(expiresDay = expires?.toString(), quantity = quantity, noticeDays = notice)
            }
        }
        return ExpiryEvents.defect(item, declaration)?.let { ExpiryTyped.Invalid(it) } ?: ExpiryTyped.Declared(declaration)
    }

    /** Why it was not stored, in words; null when [code] is not of these fields. */
    private fun reason(code: String): String? = when (code) {
        OPENED_INVALID -> "Escribe el día en que se abrió como dd/mm/aaaa"
        OPENED_LATER -> "El día en que se abrió no puede ser posterior a hoy"
        LASTS_INVALID, SupplyCodes.INVALID_DURATION -> "Escribe cuántos días dura con un número entero mayor que cero"
        EXPIRES_INVALID, SupplyCodes.INVALID_DAY -> "Escribe la fecha de caducidad como dd/mm/aaaa"
        AMOUNT_INVALID -> "Escribe la cantidad con un número entero, o en blanco"
        NOTICE_INVALID, SupplyCodes.INVALID_NOTICE_DAYS -> "Los días antes son un número entero, o en blanco"
        SupplyCodes.INVALID_LABEL -> "El nombre tiene como mucho ${ExpiryEvents.MAX_LABEL} caracteres en una línea"
        else -> null
    }

    fun rejected(code: String): String = reason(code)?.let { "$it ($code)." } ?: SupplyText.rejected(code)
}

/**
 * The cards of what expires inside the form of Suministros: one folding row per item with its days left on the right.
 * Views only; the one «Guardar» of the screen stores what is typed and «Nueva, abierta hoy» stores its own item.
 */
internal class SupplyExpiryForm(
    private val context: Context,
    private val content: LinearLayout,
    private val model: SupplyModel,
    private val state: ExpiryState,
    private val today: LocalDate,
    private val refresh: () -> Unit,
    private val startNew: (ExpiryItem) -> Unit,
) {
    private val kit = FormKit(context)

    fun render() {
        if (model.expiryFields == null) model.expiryFields = SupplyExpiryText.fields(state)
        card(SupplyExpiryText.OPENED_TITLE, "supplies:expiry:opened", ExpiryKind.OPENED)
        card(SupplyExpiryText.DATED_TITLE, "supplies:expiry:dated", ExpiryKind.DATED)
        kit.views.help(content, SupplyExpiryText.HELP, "supplies:expiry:help")
    }

    private fun card(title: String, tag: String, kind: ExpiryKind) {
        val card = kit.card(content, title, tag)
        ExpiryItem.entries.filter { it.kind == kind }.forEach { row(card, it) }
    }

    private fun row(card: LinearLayout, item: ExpiryItem) {
        val tag = "supplies:${item.key}"
        val typed = model.expiryFields.orEmpty()[item] ?: ExpiryFields()
        val due = SupplyExpiryText.due(state, item, today)
        val body = kit.foldRow(card, SupplyExpiryText.title(item, state.of(item).label),
            SupplyExpiryText.status(state, item, today), tag, item in model.openItems) { open ->
            if (open) model.openItems += item else model.openItems -= item
        }
        val (icon, tone) = when (item) {
            ExpiryItem.RAPID_PEN_1, ExpiryItem.RAPID_PEN_2 -> R.drawable.ic_pen to DuoTone.BLUE
            ExpiryItem.BASAL_PEN -> R.drawable.ic_pen to DuoTone.GREEN
            ExpiryItem.GLUCAGON -> R.drawable.ic_box to DuoTone.RED
            ExpiryItem.KETONE_STRIPS -> R.drawable.ic_thermo to DuoTone.VIOLET
        }
        kit.foldIcon(card, tag, icon, tone)
        // ADR 0126: what is left of the days an opened insulin lasts; the days themselves are in the header.
        val declared = state.of(item)
        val left = state.daysLeft(item, today.toString())
        val lasts = declared.lastsDays
        if (item.kind == ExpiryKind.OPENED && left != null && lasts != null && lasts > 0) {
            val holder = body.parent as LinearLayout
            holder.addView(LevelBar(context).show(left.toDouble() / lasts, if (due) R.color.glucose_out
                else if (declared.noticeDays?.let { left <= it } == true) R.color.glucose_near else R.color.glucose_in),
                holder.indexOfChild(body), LinearLayout.LayoutParams(-1, kit.dp(8)).apply {
                    marginStart = kit.dp(58)
                    bottomMargin = kit.dp(8)
                })
        }
        if (due) card.findViewWithTag<TextView>("$tag:summary")?.setTextColor(context.getColor(R.color.error_text))
        kit.views.text(body, SupplyExpiryText.detail(state, item, today), "$tag:status", 14f, false,
            if (due) R.color.error_text else R.color.secondary_text)
        if (item.kind == ExpiryKind.OPENED) opened(body, item, tag, typed) else dated(body, item, tag, typed)
    }

    private fun update(item: ExpiryItem, change: (ExpiryFields) -> ExpiryFields) {
        model.expiryFields = model.expiryFields?.let { it + (item to change(it[item] ?: ExpiryFields())) }
    }

    private fun opened(body: LinearLayout, item: ExpiryItem, tag: String, typed: ExpiryFields) {
        if (item.named) {
            kit.field(body, SupplyExpiryText.LABEL, "$tag:label", typed.label) { v -> update(item) { it.copy(label = v) } }.apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                filters = arrayOf(InputFilter.LengthFilter(ExpiryEvents.MAX_LABEL))
            }
        }
        date(body, SupplyExpiryText.OPENED, "$tag:opened", typed.opened) { v -> update(item) { it.copy(opened = v) } }
        val lasts = number(body, SupplyExpiryText.LASTS, "$tag:lasts", typed.lasts) { v -> update(item) { it.copy(lasts = v) } }
        InUsePeriod.offered(item)?.let { period ->
            // It fills the field and nothing more: «Guardar» stores it, as if it had been typed.
            kit.views.inline(body, SupplyExpiryText.offer(period), "$tag:lasts:offer", true) { lasts.setText("${period.days}") }
        }
        number(body, SupplyExpiryText.NOTICE, "$tag:notice", typed.notice) { v -> update(item) { it.copy(notice = v) } }
        model.started?.takeIf { it.item == item }?.let { result ->
            if (result.code == null) kit.views.text(body, SupplyExpiryText.NEW_SAVED, "$tag:new:saved", 14f)
            else kit.views.text(body, SupplyExpiryText.rejected(result.code), "$tag:new:rejected", 14f, false, R.color.error_text)
        }
        kit.views.secondary(body, SupplyExpiryText.NEW, "$tag:new", true) { startNew(item) }
    }

    private fun dated(body: LinearLayout, item: ExpiryItem, tag: String, typed: ExpiryFields) {
        date(body, SupplyExpiryText.EXPIRES, "$tag:expires", typed.expires) { v -> update(item) { it.copy(expires = v) } }
        number(body, SupplyExpiryText.QUANTITY, "$tag:quantity", typed.quantity) { v -> update(item) { it.copy(quantity = v) } }
        number(body, SupplyExpiryText.NOTICE, "$tag:notice", typed.notice) { v -> update(item) { it.copy(notice = v) } }
    }

    private fun number(body: LinearLayout, hint: String, tag: String, value: String, changed: (String) -> Unit): EditText =
        kit.field(body, hint, tag, value, changed).apply { inputType = InputType.TYPE_CLASS_NUMBER }

    private fun date(body: LinearLayout, hint: String, tag: String, value: String, changed: (String) -> Unit) {
        val field = kit.field(body, hint, tag, value, changed).apply {
            inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE
        }
        kit.views.inline(body, SupplyExpiryText.CALENDAR, "$tag:pick", true) {
            val start = SupplyExpiryText.day(field.text.toString()) ?: today
            DatePickerDialog(context, { _, year, month, dayOfMonth ->
                changed(SupplyExpiryText.dayText(LocalDate.of(year, month + 1, dayOfMonth)))
                refresh()
            }, start.year, start.monthValue - 1, start.dayOfMonth).show()
        }
    }
}
