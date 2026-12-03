package org.bolusai.next.ui

import android.content.Context
import android.graphics.Typeface
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.LastBolus
import org.bolusai.engine.iob.IobOutcome
import org.bolusai.engine.iob.IobResult
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.LedgerRead
import org.bolusai.next.R
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One cell of the summary of Inicio: the value, or why there is none, and an optional second line. */
internal data class HomeMetric(val value: String, val detail: String? = null)

/**
 * What Inicio shows about insulin (ADR 0036): IOB, COB and last bolus, the causes of whatever is absent and the latest
 * doses. [recentEmpty] is the line shown when [recent] is empty: an unknown ledger is never "no doses".
 */
internal data class HomeSummary(
    val iob: HomeMetric,
    val cob: HomeMetric,
    val lastBolus: HomeMetric,
    val notes: List<String>,
    val recent: List<String>,
    val recentEmpty: String,
)

/**
 * Pure text of the summary of Inicio. Nothing here calculates: the IOB is the result of the single engine and the last
 * bolus is what the test calculation reads from the local dose ledger (ADR 0033). An absent value is "Sin dato" with
 * its real cause, never `0`.
 */
internal object HomeSummaryText {
    const val NO_DATA = "Sin dato"
    const val NO_BOLUS = "Ninguno"
    /** Next has no COB rule and no record of meals with their time (inventory LF-015): the cause, not a policy notice. */
    const val COB_CAUSE = "Next todavía no calcula los hidratos activos"
    const val NO_RECENT = "Sin dosis anotadas"
    /** Doses listed under «Actividad reciente»; a display size, not a clinical window. */
    const val RECENT = 3
    private const val IOB = "IOB"
    private const val COB = "COB"
    private const val LAST_BOLUS = "Último bolo"

    fun compose(atEpochMs: Long, iob: IobResult, lastBolus: Input<LastBolus>, doses: LedgerRead?, zone: ZoneId): HomeSummary {
        val causes = mutableListOf<Pair<String, String>>()
        val iobMetric = when (val outcome = iob.outcome) {
            is IobOutcome.Computed -> HomeMetric("${TestCalculationText.units(outcome.units)} U")
            is IobOutcome.Blocked -> HomeMetric(NO_DATA).also { causes += IOB to cause(outcome.causes.first(), doses) }
        }
        causes += COB to COB_CAUSE
        val state = (doses as? LedgerRead.Available)?.state
        val newest = state?.doses?.maxByOrNull { it.atEpochMs }
        val since = state?.trackingSinceEpochMs
        val lastMetric = when (lastBolus) {
            is Input.Unavailable -> HomeMetric(NO_DATA).also { causes += LAST_BOLUS to cause(lastBolus.cause, doses) }
            is Input.Provided -> when (val last = lastBolus.value) {
                is LastBolus.MinutesAgo -> if (newest == null) {
                    // The engine input and the ledger disagree: nothing is shown as a bolus.
                    HomeMetric(NO_DATA).also { causes += LAST_BOLUS to cause("last_bolus.history.inconsistent", doses) }
                } else HomeMetric("${DoseHistoryText.units(newest.unitsText)} U",
                    if (last.minutes >= MINUTES_PER_DAY) DoseHistoryText.time(newest.atEpochMs, zone) else elapsed(last.minutes))
                is LastBolus.NoneInLast -> HomeMetric(NO_BOLUS, since?.let { "desde ${DoseHistoryText.time(it, zone)}" })
            }
        }
        // One line per cause; values that share it are named together.
        val notes = causes.groupBy({ it.second }, { it.first }).map { (phrase, labels) -> "${labels.joinToString(" y ")}: $phrase" }
        val recent = state?.doses.orEmpty().sortedByDescending { it.atEpochMs }.take(RECENT).map { DoseHistoryText.dose(it, zone) }
        val recentEmpty = when {
            doses is LedgerRead.Available && since != null -> NO_RECENT
            else -> cause(ledgerCause(doses), doses).replaceFirstChar { it.uppercase() }
        }
        return HomeSummary(iobMetric, HomeMetric(NO_DATA), lastMetric, notes, recent, recentEmpty)
    }

    /** The stable cause of a ledger that cannot vouch for anything, as the test calculation names it. */
    private fun ledgerCause(doses: LedgerRead?): String = when (doses) {
        null -> "iob.history.read_pending"
        is LedgerRead.Failed -> "iob.history.unreadable"
        is LedgerRead.Available -> "iob.history.tracking_not_started"
    }

    fun elapsed(minutes: Int): String =
        if (minutes < 60) "hace $minutes min" else "hace ${minutes / 60} h ${minutes % 60} min"

    /** The cause in plain words. Codes without their own sentence are shown as they are, never hidden. */
    fun cause(code: String, doses: LedgerRead?): String = when {
        doses is LedgerRead.Failed && "history" in code -> "registro de dosis no disponible (${doses.code})"
        code == "profile.read.pending" || code.endsWith("read_pending") -> "leyendo los datos"
        code.endsWith("tracking_not_started") -> "registro de dosis sin empezar; se empieza en Bolo"
        code == "iob.history.insufficient_window" -> "el registro de dosis aún no cubre toda la acción de la insulina"
        code == "profile.missing" -> "faltan los ajustes de cálculo"
        code.startsWith("profile.") || code.startsWith("iob.action.") ->
            "revisa la acción de la insulina en Ajustes → Cálculo ($code)"
        code.endsWith("in_the_future") || code == "iob.history.future_dose" ->
            "hay una dosis con hora posterior a la del móvil ($code)"
        else -> "no se pudo calcular ($code)"
    }

    private const val MINUTES_PER_DAY = 24 * 60
}

internal data class HistoryEntry(val eventId: String, val line: String, val voided: Boolean, val calculation: String?)

internal data class HistoryDay(val header: String, val entries: List<HistoryEntry>)

internal sealed interface HistoryView {
    /** The ledger is unread or unreadable: the history is unknown, not empty. */
    data class Unavailable(val line: String) : HistoryView
    data object NotStarted : HistoryView
    data class Loaded(val since: String, val period: String, val days: List<HistoryDay>, val shown: Int, val total: Int) :
        HistoryView
}

/**
 * Pure text of Historial (ADR 0036): the local dose ledger by day, newest first, read-only. Voided doses stay listed
 * and marked, and never count in a total. Totals are exact decimal sums of what was noted; nothing is estimated.
 */
internal object HistoryText {
    /** Entries per page; a display size, not a clinical window. */
    const val PAGE = 50
    const val NOT_STARTED = "Registro de dosis sin empezar. Se empieza en Bolo y, desde entonces, cada dosis anotada " +
        "aparece aquí."
    const val OPEN_BOLUS = "Abrir Bolo"
    const val EMPTY = "Sin dosis anotadas"
    const val MORE = "Ver más antiguas"
    const val CALCULATION = "Ver u ocultar el cálculo"
    const val VOIDED = "anulada"
    private const val WEEK_MS = 7 * 24 * 3_600_000L
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")
    private val DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy")

    fun unavailable(code: String) = "Historial no disponible ($code)"

    fun page(shown: Int, total: Int) = "Se muestran las $shown anotaciones más recientes de $total."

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

    /**
     * Total of the last seven days, or since the ledger started when it is younger: the ledger knows nothing before its
     * start, so it never claims a longer period than it covers.
     */
    fun period(atEpochMs: Long, sinceEpochMs: Long, doses: List<DoseEvent.Dose>): String {
        val from = atEpochMs - WEEK_MS
        val counted = doses.filter { it.atEpochMs in from..atEpochMs }
        val label = if (sinceEpochMs <= from) "Últimos 7 días" else "Desde el inicio del registro"
        return "$label: ${total(counted)} U en ${counted.size} dosis"
    }

    fun view(read: LedgerRead?, zone: ZoneId, atEpochMs: Long, limit: Int): HistoryView = when (read) {
        null -> HistoryView.Unavailable(unavailable("dose_ledger.read_pending"))
        is LedgerRead.Failed -> HistoryView.Unavailable(unavailable(read.code))
        is LedgerRead.Available -> run {
            val since = read.state.trackingSinceEpochMs ?: return@run HistoryView.NotStarted
            fun date(dose: DoseEvent.Dose) = Instant.ofEpochMilli(dose.atEpochMs).atZone(zone).toLocalDate()
            val today = Instant.ofEpochMilli(atEpochMs).atZone(zone).toLocalDate()
            val voided = read.state.voided.map { it.eventId }.toSet()
            val all = (read.state.doses + read.state.voided).sortedByDescending { it.atEpochMs }
            // Day totals count every active dose of the day, also those beyond the page.
            val active = read.state.doses.groupBy(::date)
            val days = all.take(limit).groupBy(::date).map { (date, entries) ->
                val counted = active[date].orEmpty()
                HistoryDay("${day(date, today)} · ${counted.size} dosis · ${total(counted)} U", entries.map { dose ->
                    val isVoided = dose.eventId in voided
                    HistoryEntry(dose.eventId, "${CLOCK.format(Instant.ofEpochMilli(dose.atEpochMs).atZone(zone))} · " +
                        "${DoseHistoryText.units(dose.unitsText)} U · ${DoseHistoryText.origin(dose.origin)}" +
                        if (isVoided) " · $VOIDED" else "", isVoided, dose.calculation?.resultText)
                })
            }
            HistoryView.Loaded(DoseHistoryText.since(since, zone), period(atEpochMs, since, read.state.doses), days,
                minOf(limit, all.size), all.size)
        }
    }
}

/** Views of Historial. Read-only: it builds views from a composed [HistoryView] and never touches the ledger. */
internal class HistoryScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val view: HistoryView,
    /** Doses whose stored calculation is unfolded; kept by the activity while the screen stays open. */
    private val open: MutableSet<String>,
    private val more: () -> Unit,
    private val openBolus: () -> Unit,
) {
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun label(text: String, tag: String, size: Float = 15f, bold: Boolean = false,
                      ink: Int = R.color.primary_text) = TextView(context).apply {
        this.text = text
        this.tag = tag
        textSize = size
        setTextColor(context.getColor(ink))
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setTextIsSelectable(true)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
        content.addView(this)
    }

    private fun button(text: String, tag: String, run: () -> Unit) = Button(context).apply {
        this.text = text
        this.tag = tag
        isAllCaps = false
        setOnClickListener { run() }
        content.addView(this, LinearLayout.LayoutParams(-1, -2))
    }

    fun render() {
        when (view) {
            is HistoryView.Unavailable -> label(view.line, "history:state", ink = R.color.error_text)
            HistoryView.NotStarted -> {
                label(HistoryText.NOT_STARTED, "history:state")
                button(HistoryText.OPEN_BOLUS, "history:open_bolus", openBolus)
            }
            is HistoryView.Loaded -> {
                label(view.since, "history:since", 13f, ink = R.color.secondary_text)
                label(view.period, "history:period", bold = true)
                if (view.total == 0) label(HistoryText.EMPTY, "history:empty", 13f, ink = R.color.secondary_text)
                view.days.forEachIndexed { index, day ->
                    label(day.header, "history:day:$index", 17f, bold = true)
                    day.entries.forEach { entry ->
                        label(entry.line, "history:entry:${entry.eventId}",
                            ink = if (entry.voided) R.color.secondary_text else R.color.primary_text)
                        val calculation = entry.calculation ?: return@forEach
                        // The stored record of the calculation as it was written (ADR 0028): folded technical detail.
                        val detail = label(calculation, "history:calc:${entry.eventId}", 12f, ink = R.color.secondary_text)
                        detail.isVisible = entry.eventId in open
                        button(HistoryText.CALCULATION, "history:calc_toggle:${entry.eventId}") {
                            detail.isVisible = !detail.isVisible
                            if (detail.isVisible) open += entry.eventId else open -= entry.eventId
                        }
                    }
                }
                if (view.shown < view.total) {
                    label(HistoryText.page(view.shown, view.total), "history:page", 13f, ink = R.color.secondary_text)
                    button(HistoryText.MORE, "history:more", more)
                }
            }
        }
    }
}
