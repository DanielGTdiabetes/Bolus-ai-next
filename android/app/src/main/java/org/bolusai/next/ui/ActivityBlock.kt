package org.bolusai.next.ui

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.LastBolus
import org.bolusai.engine.cob.CobOutcome
import org.bolusai.engine.cob.CobResult
import org.bolusai.engine.iob.IobOutcome
import org.bolusai.engine.iob.IobResult
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealLogRead
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.ZoneId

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
    const val NO_RECENT = "Sin dosis anotadas"
    /** Doses listed under «Actividad reciente»; a display size, not a clinical window. */
    const val RECENT = 3
    private const val IOB = "IOB"
    private const val COB = "COB"
    private const val LAST_BOLUS = "Último bolo"

    fun compose(atEpochMs: Long, iob: IobResult, lastBolus: Input<LastBolus>, doses: LedgerRead?, cob: CobResult,
                meals: MealLogRead?, zone: ZoneId): HomeSummary {
        val causes = mutableListOf<Pair<String, String>>()
        val iobMetric = when (val outcome = iob.outcome) {
            is IobOutcome.Computed -> HomeMetric("${TestCalculationText.units(outcome.units)} U")
            is IobOutcome.Blocked -> HomeMetric(NO_DATA).also { causes += IOB to cause(outcome.causes.first(), doses) }
        }
        // Whole grams, half to even, as Legacy shows it (`round(total_cob, 0)`); display only.
        val cobMetric = when (val outcome = cob.outcome) {
            is CobOutcome.Computed -> HomeMetric("${BigDecimal(outcome.grams).setScale(0, RoundingMode.HALF_EVEN).toPlainString()} g")
            is CobOutcome.Blocked -> HomeMetric(NO_DATA).also { causes += COB to cobCause(outcome.causes.first(), meals) }
        }
        val state = (doses as? LedgerRead.Available)?.state
        val newest = state?.doses?.maxByOrNull { it.takenAtEpochMs }
        val since = state?.trackingSinceEpochMs
        val lastMetric = when (lastBolus) {
            is Input.Unavailable -> HomeMetric(NO_DATA).also { causes += LAST_BOLUS to cause(lastBolus.cause, doses) }
            is Input.Provided -> when (val last = lastBolus.value) {
                is LastBolus.MinutesAgo -> if (newest == null) {
                    // The engine input and the ledger disagree: nothing is shown as a bolus.
                    HomeMetric(NO_DATA).also { causes += LAST_BOLUS to cause("last_bolus.history.inconsistent", doses) }
                } else HomeMetric("${DoseHistoryText.units(newest.unitsText)} U",
                    if (last.minutes >= MINUTES_PER_DAY) DoseHistoryText.time(newest.takenAtEpochMs, zone) else elapsed(last.minutes))
                is LastBolus.NoneInLast -> HomeMetric(NO_BOLUS, since?.let { "desde ${DoseHistoryText.time(it, zone)}" })
            }
        }
        // One line per cause; values that share it are named together.
        val notes = causes.groupBy({ it.second }, { it.first }).map { (phrase, labels) ->
            val names = if (labels.size < 2) labels.joinToString() else labels.dropLast(1).joinToString(", ") + " y " + labels.last()
            "$names: $phrase"
        }
        val recent = (state?.doses.orEmpty().map { it.takenAtEpochMs to DoseHistoryText.dose(it, zone) } +
            (meals as? MealLogRead.Available)?.state?.meals.orEmpty().map { it.takenAtEpochMs to MealLogText.meal(it, zone) })
            .sortedByDescending { it.first }.take(RECENT).map { it.second }
        val recentEmpty = when {
            doses is LedgerRead.Available && since != null -> NO_RECENT
            else -> cause(ledgerCause(doses), doses).replaceFirstChar { it.uppercase() }
        }
        return HomeSummary(iobMetric, cobMetric, lastMetric, notes, recent, recentEmpty)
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
        code.endsWith("tracking_not_started") -> "registro de dosis sin empezar; se empieza en Historial"
        code == "iob.history.insufficient_window" -> "el registro de dosis aún no cubre toda la acción de la insulina"
        code == "profile.missing" -> "faltan los ajustes de cálculo"
        code.startsWith("profile.") || code.startsWith("iob.action.") ->
            "revisa la acción de la insulina en Ajustes → Cálculo ($code)"
        code.endsWith("in_the_future") || code == "iob.history.future_dose" ->
            "hay una dosis con hora posterior a la del móvil ($code)"
        else -> "no se pudo calcular ($code)"
    }

    /** The cause of a missing COB in plain words (ADR 0037). */
    fun cobCause(code: String, meals: MealLogRead?): String = when {
        meals is MealLogRead.Failed -> "registro de comidas no disponible (${meals.code})"
        code.endsWith("read_pending") -> "leyendo los datos"
        code.endsWith("tracking_not_started") -> "registro de comidas sin empezar; se empieza en Historial"
        code == "cob.history.insufficient_window" -> "el registro de comidas aún no cubre las últimas 4 horas"
        code == "cob.history.future_entry" -> "hay una comida con hora posterior a la del móvil ($code)"
        else -> "no se pudo calcular ($code)"
    }

    private const val MINUTES_PER_DAY = 24 * 60
}
