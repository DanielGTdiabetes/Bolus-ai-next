package org.bolusai.next.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.view.isEmpty
import org.bolusai.exercise.ExerciseEvent
import org.bolusai.exercise.ExerciseLogRead
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseLedgerCodes
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealLogCodes
import org.bolusai.meallog.MealLogRead
import org.bolusai.next.R
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal data class HistoryEntry(
    val eventId: String,
    val line: String,
    val voided: Boolean,
    /** Whether it came from a calculation, whose stored record is read when it is opened (ADR 0131). */
    val calculated: Boolean,
    val kind: HistoryKind = HistoryKind.DOSE,
    /** An entry in force can be edited and voided from Historial (ADR 0045); a voided one is only listed. */
    val editable: Boolean = false,
)

internal data class HistoryDay(val header: String, val entries: List<HistoryEntry>)

internal sealed interface HistoryView {
    /** The ledger is unread or unreadable: the history is unknown, not empty. */
    data class Unavailable(val line: String) : HistoryView
    data object NotStarted : HistoryView
    /**
     * [pages] is true for a chosen period, whose results page with «Ver más antiguas»; «Últimos 7 días» lists only the
     * [RecentList.SIZE] newest entries and sends to «Elegir fechas» for the rest (ADR 0081).
     */
    data class Loaded(val since: String, val period: String, val meals: String, val days: List<HistoryDay>,
                      val shown: Int, val total: Int, val pages: Boolean = false,
                      /** ADR 0115: why the exercise is not listed; null when its log was read. */
                      val exercise: String? = null) : HistoryView
}

/**
 * Pure text of Historial (ADR 0036, 0037, 0045): the local dose ledger and meal log by day, newest first. Voided and
 * replaced entries never count in a total; voided ones stay listed and marked, replaced ones are kept in the logs for
 * audit and their correction is listed and marked instead. Totals are exact decimal sums of what was noted; nothing is
 * estimated, and no total claims a period the logs do not cover.
 */
internal object HistoryText {
    /** Entries per page of a search by dates; a display size, not a clinical window (ADR 0081). */
    const val PAGE = RecentList.SIZE
    const val NOT_STARTED = "Registros de dosis y de comidas sin empezar. Se empiezan arriba, en «Anotar dosis» y " +
        "«Anotar comida»; desde entonces, cada dosis y cada comida anotada aparece aquí."
    const val DOSES_NOT_STARTED = "Registro de dosis sin empezar"
    const val MEALS_NOT_STARTED = "Registro de comidas sin empezar"
    const val DAY_NOT_TRACKED = "dosis sin registrar ese día"
    const val EMPTY = "Sin dosis ni comidas anotadas"
    const val MORE = "Ver más antiguas"
    const val FIND_OTHERS = "Para ver otras, elige fechas."
    const val CALCULATION = "Cálculo"
    /** ADR 0131: the record is read when it is opened, and that read may fail. */
    const val CALCULATION_UNREADABLE = "No se puede leer el cálculo guardado"
    private const val DAY_MS = 86_400_000L
    const val VOIDED = "anulada"
    const val CORRECTED = "corregida"
    const val LAST_WEEK = "Últimos 7 días"
    const val CHOOSE_DATES = "Elegir fechas"
    const val FROM = "Desde (dd/mm/aaaa)"
    const val TO = "Hasta (dd/mm/aaaa)"
    const val SEARCH = "Buscar"
    const val CALENDAR = "Calendario"
    const val EDIT = "Editar"
    const val SAVE = "Guardar"
    const val CANCEL = "Cancelar"
    const val VOID = "Anular registro"
    const val TO_DISH = "Guardar en Mis platos"
    const val UNITS = "Insulina (U)"
    const val CARBS = "Hidratos (g)"
    const val FIBER = "Fibra (g)"
    const val FAT = "Grasa (g)"
    const val PROTEIN = "Proteína (g)"
    const val NAME = "Nombre"
    const val WHEN = "Fecha y hora (dd/mm/aaaa hh:mm)"
    const val NOTE = "Nota"
    const val EDIT_HELP = "Guardar deja este registro corregido: el anterior se conserva en el registro y deja de contar."
    private const val WEEK_MS = 7 * 24 * 3_600_000L
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")
    private val DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy")

    fun unavailable(code: String) = "Historial no disponible ($code)"

    fun page(shown: Int, total: Int) = "Se muestran las $shown anotaciones más recientes de $total."

    /** Why an action of Historial did nothing, in plain words, with its stable code. */
    fun rejected(code: String): String = when (code) {
        HistoryEditing.UNITS_INVALID -> "Escribe la insulina, mayor que cero"
        HistoryEditing.CARBS_INVALID -> "Escribe los hidratos; 0 también es un dato"
        HistoryEditing.QUANTITY_INVALID -> "Fibra, grasa y proteína: un número o en blanco si no se sabe"
        HistoryEditing.TIME_INVALID -> "Escribe la fecha y hora como dd/mm/aaaa hh:mm"
        HistoryEditing.TIME_AMBIGUOUS -> "Esa hora no existe o se repite por el cambio de hora; elige otra"
        HistoryEditing.NAME_INVALID -> "El nombre es demasiado largo o tiene caracteres no válidos"
        HistoryEditing.NOTE_INVALID -> "La nota es demasiado larga o tiene saltos de línea"
        HistoryEditing.DATES_INVALID -> "Escribe las dos fechas como dd/mm/aaaa"
        HistoryEditing.DATES_REVERSED -> "La fecha «Desde» es posterior a «Hasta»"
        DoseLedgerCodes.OCCURRED_AFTER_NOTE, MealLogCodes.OCCURRED_AFTER_NOTE -> "La hora no puede ser posterior a ahora"
        DoseLedgerCodes.OCCURRED_BEFORE_TRACKING, MealLogCodes.OCCURRED_BEFORE_TRACKING ->
            "La hora es anterior al inicio del registro"
        else -> ExerciseText.cause(code) ?: "No se ha guardado"
    } + " ($code)."

    /** Exact sum of canonical decimal texts, with the Spanish comma. */
    fun total(doses: List<DoseEvent.Dose>): String =
        doses.fold(BigDecimal.ZERO) { sum, dose -> sum + BigDecimal(dose.unitsText) }.let {
            if (it.signum() == 0) "0" else it.stripTrailingZeros().toPlainString().replace('.', ',')
        }

    private fun day(date: LocalDate, today: LocalDate): String = when (date) {
        today -> "Hoy"
        today.minusDays(1) -> "Ayer"
        else -> DATE.format(date)
    }

    /** Exact sum of canonical decimal texts, or null when any of them is unknown: a partial sum is never shown. */
    private fun sum(values: List<String?>): String? {
        if (values.any { it == null }) return null
        return values.fold(BigDecimal.ZERO) { sum, text -> sum + BigDecimal(text) }.let {
            if (it.signum() == 0) "0" else it.stripTrailingZeros().toPlainString().replace('.', ',')
        }
    }

    fun carbs(meals: List<MealEvent.Meal>): String = checkNotNull(sum(meals.map { it.carbsText }))

    /** The instants a period covers, both included, and how it is named. */
    private class Range(val fromMs: Long, val toMs: Long, val dates: HistoryPeriod.Dates?) {
        fun covers(epochMs: Long) = epochMs in fromMs..toMs

        val name: String? get() = dates?.let {
            if (it.from == it.to) "El ${DATE.format(it.from)}" else "Del ${DATE.format(it.from)} al ${DATE.format(it.to)}"
        }
    }

    private fun range(period: HistoryPeriod, atEpochMs: Long, zone: ZoneId): Range = when (period) {
        HistoryPeriod.LastWeek -> Range(atEpochMs - WEEK_MS, atEpochMs, null)
        is HistoryPeriod.Dates -> Range(period.from.atStartOfDay(zone).toInstant().toEpochMilli(),
            period.to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1, period)
    }

    /**
     * How the total of a period is named. The last seven days, or since the log started when it is younger (ADR 0036);
     * a chosen period names its dates and says when the log started inside it, or that it started after it.
     */
    private fun label(range: Range, since: Long, started: String, zone: ZoneId): String? = when (val name = range.name) {
        null -> if (since <= range.fromMs) LAST_WEEK else started
        else -> when {
            since > range.toMs -> null
            since > range.fromMs -> "$name, desde el inicio del registro (${DoseHistoryText.time(since, zone)})"
            else -> name
        }
    }

    private fun doseTotal(range: Range, since: Long, doses: List<DoseEvent.Dose>, zone: ZoneId): String {
        val label = label(range, since, "Desde el inicio del registro", zone)
            ?: return "${range.name}: el registro de dosis empezó después (${DoseHistoryText.time(since, zone)})"
        val counted = doses.filter { range.covers(it.takenAtEpochMs) }
        return "$label: ${total(counted)} U en ${counted.size} dosis"
    }

    /**
     * Carbohydrates, fibre, fat and protein of the same period as the insulin total, from the meal log. A nutrient
     * that some meal did not state has no total.
     */
    private fun mealTotal(range: Range, meals: MealLogRead?, zone: ZoneId): String = when (meals) {
        null -> "Comidas no disponibles (meal_log.read_pending)"
        is MealLogRead.Failed -> "Comidas no disponibles (${meals.code})"
        is MealLogRead.Available -> run {
            val since = meals.state.trackingSinceEpochMs ?: return@run MEALS_NOT_STARTED
            val label = label(range, since, "Desde el inicio del registro de comidas", zone)
                ?: return@run "${range.name}: el registro de comidas empezó después (${DoseHistoryText.time(since, zone)})"
            val counted = meals.state.meals.filter { range.covers(it.takenAtEpochMs) }
            fun nutrient(name: String, read: (MealEvent.Meal) -> String?) =
                sum(counted.map(read))?.let { "$name $it g" } ?: "$name sin dato en alguna comida"
            "$label: ${carbs(counted)} g HC en ${counted.size} ${if (counted.size == 1) "comida" else "comidas"}" +
                if (counted.isEmpty()) "" else " · " + listOf(nutrient("fibra") { it.fiberText },
                    nutrient("grasa") { it.fatText }, nutrient("proteína") { it.proteinText }).joinToString(" · ")
        }
    }

    /** [text] is composed only for the entries of the page: a long log lists few of them. */
    private class Item(val eventId: String, val atEpochMs: Long, val voided: Boolean, val calculated: Boolean,
                       val kind: HistoryKind, val text: () -> String)

    private fun marks(replaces: String?, note: String?, voided: Boolean) =
        listOfNotNull(replaces?.let { CORRECTED }, note?.let { "«$it»" }, if (voided) VOIDED else null)
            .joinToString("") { " · $it" }

    fun view(read: LedgerRead?, meals: MealLogRead?, zone: ZoneId, atEpochMs: Long, limit: Int,
             period: HistoryPeriod = HistoryPeriod.LastWeek, exercise: ExerciseLogRead? = null): HistoryView = when (read) {
        null -> HistoryView.Unavailable(unavailable("dose_ledger.read_pending"))
        is LedgerRead.Failed -> HistoryView.Unavailable(unavailable(read.code))
        is LedgerRead.Available -> run {
            val mealState = (meals as? MealLogRead.Available)?.state
            val exerciseState = (exercise as? ExerciseLogRead.Available)?.state
            val exercised = exerciseState?.let { it.sessions.isNotEmpty() || it.voided.isNotEmpty() } == true
            val since = read.state.trackingSinceEpochMs
            if (since == null && mealState?.trackingSinceEpochMs == null && meals is MealLogRead.Available && !exercised) {
                return@run HistoryView.NotStarted
            }
            fun date(epochMs: Long) = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
            val today = date(atEpochMs)
            val range = range(period, atEpochMs, zone)
            fun dose(it: DoseEvent.Dose, voided: Boolean) = Item(it.eventId, it.takenAtEpochMs, voided, it.calculation != null,
                HistoryKind.DOSE) {
                "${DoseHistoryText.units(it.unitsText)} U · " +
                    InsulinChoice.apart(it.insulinUsed)?.let { name -> "$name · " }.orEmpty() + DoseHistoryText.origin(it.origin) +
                    DoseHistoryText.givenApart(it).orEmpty().let { apart -> if (apart.isEmpty()) "" else " · $apart" } +
                    marks(it.replacesEventId, it.note, voided)
            }
            fun meal(it: MealEvent.Meal, voided: Boolean) = Item(it.eventId, it.takenAtEpochMs, voided, false, HistoryKind.MEAL) {
                "${MealLogText.kind(it)} · ${MealLogText.content(it)}" + marks(it.replacesEventId, it.note, voided)
            }
            fun exercise(it: ExerciseEvent.Session, voided: Boolean) = Item(it.eventId, it.startedAtEpochMs, voided, false,
                HistoryKind.EXERCISE) {
                "Ejercicio · ${ExerciseText.content(it)}" + marks(it.replacesEventId, it.note, voided)
            }
            val items = read.state.doses.map { dose(it, false) } + read.state.voided.map { dose(it, true) } +
                mealState?.meals.orEmpty().map { meal(it, false) } + mealState?.voided.orEmpty().map { meal(it, true) } +
                exerciseState?.sessions.orEmpty().map { exercise(it, false) } +
                exerciseState?.voided.orEmpty().map { exercise(it, true) }
            // ADR 0081: the last seven days add up a week but list only the newest entries, never an endless page;
            // a chosen period is the search: it lists only itself, page by page.
            val all = items.filter { period == HistoryPeriod.LastWeek || range.covers(it.atEpochMs) }
                .sortedByDescending { it.atEpochMs }
            val pages = period is HistoryPeriod.Dates
            val shown = minOf(if (pages) limit else minOf(limit, RecentList.SIZE), all.size)
            // Day totals count every active dose and meal of the day, also those beyond the page.
            val page = all.take(shown)
            // Only the days of the page are added up: from the day before its oldest entry, whatever the zone.
            val oldest = page.minOfOrNull { it.atEpochMs }?.minus(2 * DAY_MS) ?: Long.MAX_VALUE
            val activeDoses = read.state.doses.filter { it.takenAtEpochMs >= oldest }.groupBy { date(it.takenAtEpochMs) }
            val activeMeals = mealState?.meals.orEmpty().filter { it.takenAtEpochMs >= oldest }.groupBy { date(it.takenAtEpochMs) }
            // A day the dose log did not cover has no dose total: never "0 dosis", which would claim none were taken.
            fun doses(date: LocalDate): String {
                val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
                val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                if (since == null || since >= end) return DAY_NOT_TRACKED
                val counted = activeDoses[date].orEmpty()
                val partial = if (since > start) " desde las ${CLOCK.format(Instant.ofEpochMilli(since).atZone(zone))}" else ""
                return "${counted.size} dosis · ${total(counted)} U$partial"
            }
            val days = page.groupBy { date(it.atEpochMs) }.map { (date, entries) ->
                val eaten = activeMeals[date]
                HistoryDay("${day(date, today)} · ${doses(date)}" +
                    (eaten?.let { " · ${carbs(it)} g HC" } ?: ""), entries.map { item ->
                    HistoryEntry(item.eventId, "${CLOCK.format(Instant.ofEpochMilli(item.atEpochMs).atZone(zone))} · ${item.text()}",
                        item.voided, item.calculated, item.kind, !item.voided)
                })
            }
            HistoryView.Loaded(since?.let { DoseHistoryText.since(it, zone) } ?: DOSES_NOT_STARTED,
                since?.let { doseTotal(range, it, read.state.doses, zone) } ?: DOSES_NOT_STARTED,
                mealTotal(range, meals, zone), days, shown, all.size, pages,
                (exercise as? ExerciseLogRead.Failed)?.let { ExerciseText.unavailable(it.code) })
        }
    }
}

/**
 * Views of Historial. It builds views from a composed [HistoryView] and the [model]; the activity stores, confirms
 * and repaints. Typing only updates the model, so a field keeps its focus and caret.
 */
internal class HistoryScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val view: HistoryView,
    private val model: HistoryModel,
    private val zone: ZoneId,
    private val more: () -> Unit,
    private val lastWeek: () -> Unit,
    private val chooseDates: () -> Unit,
    private val search: () -> Unit,
    private val edit: (HistoryEntry) -> Unit,
    private val save: () -> Unit,
    private val cancel: () -> Unit,
    private val void: () -> Unit,
    private val toDish: () -> Unit,
    /** Repaints after a picker filled a field. */
    private val refresh: () -> Unit,
    /** ADR 0092: where an entry went (Dexcom, Nightscout), drawn under it; nothing without external writes. */
    private val sync: ((HistoryEntry, LinearLayout) -> Unit)? = null,
    /** ADR 0126: the readings of today with what was noted on them; null draws nothing. */
    private val today: GlucoseChartData? = null,
    /** ADR 0128: «Cómo fue» of a meal with its bolus, composed when it is opened; null for an entry without one. */
    private val review: ((HistoryEntry) -> (() -> MealReviewView)?)? = null,
    /** ADR 0131: the stored record of the calculation of a dose, read when it is opened. */
    private val calculation: (String) -> String? = { null },
) {
    private val kit = FormKit(context)

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun label(text: String, tag: String, size: Float = 15f, bold: Boolean = false,
                      ink: Int = R.color.primary_text, parent: LinearLayout = content) = TextView(context).apply {
        this.text = text
        this.tag = tag
        textSize = size
        setTextColor(context.getColor(ink))
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setTextIsSelectable(true)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
        parent.addView(this)
    }

    private fun button(text: String, tag: String, run: () -> Unit) = Button(context).apply {
        this.text = text
        this.tag = tag
        isAllCaps = false
        setOnClickListener { run() }
        content.addView(this, LinearLayout.LayoutParams(-1, -2))
        Surfaces.button(this) // ADR 0103
    }

    private fun EditText.asText(kind: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) = apply {
        inputType = kind
    }

    fun render() {
        when (view) {
            is HistoryView.Unavailable -> label(view.line, "history:state", ink = R.color.error_text)
            HistoryView.NotStarted -> label(HistoryText.NOT_STARTED, "history:state")
            is HistoryView.Loaded -> loaded(view)
        }
    }

    private fun loaded(view: HistoryView.Loaded) {
        periodChooser()
        model.rejection?.takeIf { model.edit == null }?.let {
            label(HistoryText.rejected(it), "history:rejected", ink = R.color.error_text)
        }
        // ADR 0103: the totals of the period in one card, the start of the log underneath in small print.
        val totals = kit.views.card(content, "history:totals")
        label(view.period, "history:period", 16f, bold = true, parent = totals)
        label(view.meals, "history:meals", 14f, parent = totals)
        view.exercise?.let { label(it, "history:exercise", 14f, ink = R.color.error_text, parent = totals) }
        label(view.since, "history:since", 12f, ink = R.color.secondary_text, parent = totals)
        if (view.total == 0) label(HistoryText.EMPTY, "history:empty", 13f, ink = R.color.secondary_text)
        if (view.days.isNotEmpty()) curve()
        content.startRight()
        view.days.forEachIndexed { index, day ->
            label(day.header, "history:day:$index", 15f, bold = true).apply {
                (layoutParams as LinearLayout.LayoutParams).apply { topMargin = dp(10); bottomMargin = dp(8) }
            }
            // ADR 0126: the entries of a day in one card, with a line between them.
            val card = kit.group(content, "history:day_card:$index")
            day.entries.forEachIndexed { place, entry ->
                if (place > 0) kit.views.divider(card)
                entry(entry, card)
            }
        }
        if (view.shown < view.total) {
            label(HistoryText.page(view.shown, view.total), "history:page", 13f, ink = R.color.secondary_text)
            // ADR 0081: only a search by dates pages; the last seven days send to it for the rest.
            if (view.pages) button(HistoryText.MORE, "history:more", more)
            else label(HistoryText.FIND_OTHERS, "history:find", 13f, ink = R.color.secondary_text)
        }
    }

    /** The curve of today over its entries, from edge to edge; the finger reads each reading, as on Inicio. */
    private fun curve() {
        val plot = today?.plot ?: return
        val lines = today.lines.map { context.getString(it.id, *it.args.toTypedArray()) }
        content.addView(GlucoseChartCanvas(context).apply {
            show(plot)
            tag = "history:curve"
            contentDescription = lines.joinToString(". ")
        }, LinearLayout.LayoutParams(-1, dp(210)).apply {
            topMargin = dp(6)
            marginStart = -content.paddingLeft
            marginEnd = -content.paddingRight
        })
        lines.firstOrNull()?.let { label(it, "history:curve:line", 13f, ink = R.color.secondary_text) }
    }

    /**
     * ADR 0103: one row per entry: its icon (pen or cutlery), the line as noted, where it was sent, and the actions as
     * small links in one row. The form of the entry being edited follows its card.
     */
    private fun entry(entry: HistoryEntry, day: LinearLayout) {
        val (icon, tone) = when (entry.kind) {
            HistoryKind.DOSE -> R.drawable.ic_pen to DuoTone.BLUE
            HistoryKind.MEAL -> R.drawable.ic_meal to DuoTone.CARBS
            HistoryKind.EXERCISE -> R.drawable.ic_exercise to DuoTone.GREEN
        }
        val card = EntryCards.card(context, day, "history:card:${entry.eventId}", icon, tone, entry.line,
            "history:entry:${entry.eventId}", entry.voided)
        sync?.invoke(entry, card)
        fun record() = calculation(entry.eventId) ?: HistoryText.CALCULATION_UNREADABLE
        val detail = if (!entry.calculated) null else {
            // The stored record of the calculation as it was written (ADR 0028): folded technical detail.
            label(if (entry.eventId in model.open) record() else "", "history:calc:${entry.eventId}", 12f, ink = R.color.secondary_text, parent = card).apply {
                isVisible = entry.eventId in model.open
            }
        }
        val editing = model.edit?.takeIf { it.targetId == entry.eventId }
        val compose = review?.invoke(entry)
        val reviewed = compose?.let { LinearLayout(context) }?.apply {
            orientation = LinearLayout.VERTICAL
            tag = "history:review:${entry.eventId}"
            card.addView(this, LinearLayout.LayoutParams(-1, -2))
            isVisible = entry.eventId in model.reviews
        }
        fun fill() {
            if (reviewed != null && compose != null && reviewed.isEmpty()) {
                MealReviewViews(context).show(reviewed, entry.eventId, compose())
            }
        }
        if (entry.eventId in model.reviews) fill()
        if (detail != null || reviewed != null || (entry.editable && editing == null)) {
            val actions = EntryCards.actions(context, card)
            if (entry.editable && editing == null) {
                kit.views.inline(actions, HistoryText.EDIT, "history:edit:${entry.eventId}", true) { edit(entry) }
            }
            detail?.let {
                kit.views.inline(actions, HistoryText.CALCULATION, "history:calc_toggle:${entry.eventId}", true) {
                    if (!it.isVisible) it.text = record()
                    it.isVisible = !it.isVisible
                    if (it.isVisible) model.open += entry.eventId else model.open -= entry.eventId
                }
            }
            reviewed?.let {
                kit.views.inline(actions, MealReviewText.OPEN, "history:review_toggle:${entry.eventId}", true) {
                    fill()
                    it.isVisible = !it.isVisible
                    if (it.isVisible) model.reviews += entry.eventId else model.reviews -= entry.eventId
                }
            }
        }
        editing?.let { form(it, card) }
    }

    /** «Últimos 7 días» or two dates, as in bolus_ai. */
    private fun periodChooser() {
        val week = model.period == HistoryPeriod.LastWeek && !model.choosingDates
        kit.choices(content, listOf(FormKit.Option(HistoryText.LAST_WEEK, "history:period:week", week, run = lastWeek),
            FormKit.Option(HistoryText.CHOOSE_DATES, "history:period:dates", !week, run = chooseDates)))
        if (!model.choosingDates) return
        val dates = kit.columns(content)
        val from = kit.cell(dates)
        val to = kit.cell(dates)
        kit.field(from, HistoryText.FROM, "history:from", model.fromText) { model.fromText = it }
            .asText(InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE)
        kit.views.inline(from, HistoryText.CALENDAR, "history:from:pick", true) { pickDay(model.fromText) { model.fromText = it } }
        kit.field(to, HistoryText.TO, "history:to", model.toText) { model.toText = it }
            .asText(InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE)
        kit.views.inline(to, HistoryText.CALENDAR, "history:to:pick", true) { pickDay(model.toText) { model.toText = it } }
        kit.views.primary(content, HistoryText.SEARCH, "history:search", true, search)
    }

    /** The form of the entry being edited (ADR 0045): tap, change, one «Guardar», as every form of Next. */
    private fun form(edit: HistoryEdit, parent: LinearLayout) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "history:form"
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        kit.views.help(box, HistoryText.EDIT_HELP, "history:form:help")
        model.rejection?.let { label(HistoryText.rejected(it), "history:form:rejected", ink = R.color.error_text, parent = box) }
        fun update(change: (HistoryEdit) -> HistoryEdit) { model.edit = model.edit?.let(change) }
        when (edit.kind) {
            HistoryKind.DOSE -> {
                kit.field(box, HistoryText.UNITS, "history:form:units", edit.units) { v -> update { it.copy(units = v) } }
                edit.insulin?.let { insulin ->
                    InsulinChoice.show(context, box, kit, InsulinChoice.LABEL, null, "history:form:insulin", insulin) { chosen ->
                        update { it.copy(insulin = chosen) }
                    }
                }
            }
            HistoryKind.MEAL -> {
                val first = kit.columns(box)
                kit.field(kit.cell(first), HistoryText.CARBS, "history:form:carbs", edit.carbs) { v -> update { it.copy(carbs = v) } }
                kit.field(kit.cell(first), HistoryText.FIBER, "history:form:fiber", edit.fiber) { v -> update { it.copy(fiber = v) } }
                val second = kit.columns(box)
                kit.field(kit.cell(second), HistoryText.FAT, "history:form:fat", edit.fat) { v -> update { it.copy(fat = v) } }
                kit.field(kit.cell(second), HistoryText.PROTEIN, "history:form:protein", edit.protein) { v ->
                    update { it.copy(protein = v) }
                }
                kit.field(box, HistoryText.NAME, "history:form:name", edit.name) { v -> update { it.copy(name = v) } }.asText()
            }
            HistoryKind.EXERCISE -> {
                kit.field(box, if (edit.running) ExerciseText.MINUTES_RUNNING else ExerciseText.MINUTES,
                    "history:form:minutes", edit.minutes) { v -> update { it.copy(minutes = v) } }
                    .asText(InputType.TYPE_CLASS_NUMBER)
                ExerciseScreen.intensities(kit, box, "history:form:intensity", edit.intensity) { chosen ->
                    update { it.copy(intensity = chosen) }
                    refresh()
                }
            }
        }
        kit.field(box, HistoryText.WHEN, "history:form:when", edit.whenText) { v -> update { it.copy(whenText = v) } }
            .asText(InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_NORMAL)
        kit.views.inline(box, HistoryText.CALENDAR, "history:form:when:pick", true) { pickWhen() }
        kit.field(box, HistoryText.NOTE, "history:form:note", edit.note) { v -> update { it.copy(note = v) } }.asText()
        kit.views.primary(box, HistoryText.SAVE, "history:form:save", true, save)
        if (edit.kind == HistoryKind.MEAL) kit.views.secondary(box, HistoryText.TO_DISH, "history:form:dish", true, toDish)
        kit.views.secondary(box, HistoryText.CANCEL, "history:form:cancel", true, cancel)
        kit.views.danger(box, HistoryText.VOID, "history:form:void", true, void)
    }

    private val day = DateTimeFormatter.ofPattern("dd/MM/uuuu")

    /** The system date picker, opened on the typed day when it can be read, else on today. */
    private fun pickDay(typed: String, set: (String) -> Unit) {
        val start = runCatching { LocalDate.parse(typed.trim(), day) }.getOrNull() ?: LocalDate.now(zone)
        DatePickerDialog(context, { _, year, month, dayOfMonth ->
            set(HistoryEditing.dayText(LocalDate.of(year, month + 1, dayOfMonth)))
            refresh()
        }, start.year, start.monthValue - 1, start.dayOfMonth).show()
    }

    /** Date and then time pickers for the edited entry; the result is the same text the field accepts. */
    private fun pickWhen() {
        val current = model.edit ?: return
        val pattern = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm")
        val start = runCatching { LocalDateTime.parse(current.whenText.trim(), pattern) }.getOrNull() ?: LocalDateTime.now(zone)
        DatePickerDialog(context, { _, year, month, dayOfMonth ->
            TimePickerDialog(context, { _, hour, minute ->
                val chosen = LocalDateTime.of(year, month + 1, dayOfMonth, hour, minute)
                model.edit = model.edit?.copy(whenText = pattern.format(chosen))
                refresh()
            }, start.hour, start.minute, true).show()
        }, start.year, start.monthValue - 1, start.dayOfMonth).show()
    }
}

/**
 * ADR 0103 and ADR 0126: the row of one noted entry, shared by Historial and the history of Basal: an icon tile in the colour of
 * what was noted, the line as noted (dimmed when voided) and, below, whatever the screen adds. Presentation only.
 */
internal object EntryCards {
    private fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density).toInt()

    fun card(context: Context, parent: LinearLayout, tag: String, icon: Int, tone: DuoTone, line: String, lineTag: String,
             voided: Boolean): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            this.tag = tag
            setPadding(0, dp(context, 8), 0, dp(context, 8))
            parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            this.tag = ROW
            card.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        row.addView(DuoIcon.tile(context, icon, tone, 48).apply { alpha = if (voided) 0.5f else 1f },
            LinearLayout.LayoutParams(dp(context, 48), dp(context, 48)).apply { marginEnd = dp(context, 14) })
        row.addView(TextView(context).apply {
            text = amountInBold(line)
            this.tag = lineTag
            textSize = 15f
            setTextColor(context.getColor(if (voided) R.color.secondary_text else R.color.primary_text))
            setTextIsSelectable(true)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        return card
    }

    /** The noted amount («4,5 U», «45 g HC», «30 min») stands out in the line; the text is the same. */
    private fun amountInBold(line: String): CharSequence {
        val amount = AMOUNT.find(line)?.groups?.get(1) ?: return line
        return android.text.SpannableString(line).apply {
            setSpan(android.text.style.StyleSpan(Typeface.BOLD), amount.range.first, amount.range.last + 1, 0)
        }
    }

    private val AMOUNT = Regex("(?:^| · )([0-9]+(?:,[0-9]+)? (?:U|g HC|min))(?= |$)")
    private const val ROW = "entry:row"

    /** The small links of an entry («Editar», «Cálculo»), at the end of its row; under it with large fonts. */
    fun actions(context: Context, card: LinearLayout): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = android.view.Gravity.CENTER
        val large = context.resources.configuration.fontScale > 1.3f
        (if (large) card else card.findViewWithTag(ROW)).addView(this, LinearLayout.LayoutParams(-2, -2).apply {
            marginStart = dp(context, 10)
        })
    }
}
