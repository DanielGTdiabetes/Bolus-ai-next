package org.bolusai.next.ui

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.LastBolus
import org.bolusai.engine.cob.CobOutcome
import org.bolusai.engine.cob.CobResult
import org.bolusai.engine.iob.IobOutcome
import org.bolusai.engine.iob.IobResult
import org.bolusai.injection.InjectionSites
import org.bolusai.injection.InsulinKind
import org.bolusai.injection.SiteLogRead
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.meallog.MealLogRead
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.ZoneId

/** One cell of the summary of Inicio: the value, or why there is none, and an optional second line. */
internal data class HomeMetric(val value: String, val detail: String? = null, val drawing: Drawn? = null) {
    /** ADR 0126: what the drawing over the value shows, from the same figures as the value; null draws nothing. */
    sealed interface Drawn {
        /** The part of what was noted that is still to be absorbed, from 0 to 1. */
        data class Share(val left: Double) : Drawn

        /** The minute of the local day it is now and the minutes since the last bolus. */
        data class Since(val nowMinute: Int, val elapsed: Int) : Drawn
    }
}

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
    /** ADR 0102: the same lines as [recent], split for a row with its icon: the kind, the time and the rest. */
    val recentRows: List<RecentRow> = emptyList(),
    /**
     * Owner report 2026-12-12: where the last bolus went, which Bolo only showed before the dose was noted. Null when
     * that dose has no site noted or the site log cannot say; never a suggestion or the site of another dose.
     */
    val lastSite: String? = null,
)

/** One line of the recent activity of Inicio: `"$time · $detail"` is the line of [HomeSummary.recent]. */
internal data class RecentRow(val kind: Kind, val time: String, val detail: String) {
    enum class Kind { DOSE, MEAL }
}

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
    private const val LAST_SITE = "Punto del último bolo"
    /** How far back the corrections of one dose are followed to find its site; a size of the search, not clinical. */
    private const val MAX_CORRECTIONS = 50

    fun compose(atEpochMs: Long, iob: IobResult, lastBolus: Input<LastBolus>, doses: LedgerRead?, cob: CobResult,
                meals: MealLogRead?, zone: ZoneId, sites: SiteLogRead? = null): HomeSummary {
        val causes = mutableListOf<Pair<String, String>>()
        val iobMetric = when (val outcome = iob.outcome) {
            is IobOutcome.Computed -> HomeMetric("${TestCalculationText.units(outcome.units)} U")
            is IobOutcome.Blocked -> HomeMetric(NO_DATA).also { causes += IOB to cause(outcome.causes.first(), doses) }
        }
        // Whole grams, half to even, as Legacy shows it (`round(total_cob, 0)`); display only.
        val cobMetric = when (val outcome = cob.outcome) {
            is CobOutcome.Computed -> HomeMetric("${BigDecimal(outcome.grams).setScale(0, RoundingMode.HALF_EVEN).toPlainString()} g",
                drawing = carbsLeft(outcome))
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
                    if (last.minutes >= MINUTES_PER_DAY) DoseHistoryText.time(newest.takenAtEpochMs, zone) else elapsed(last.minutes),
                    java.time.Instant.ofEpochMilli(atEpochMs).atZone(zone).let { HomeMetric.Drawn.Since(it.hour * 60 + it.minute, last.minutes) })
                is LastBolus.NoneInLast -> HomeMetric(NO_BOLUS, since?.let { "desde ${DoseHistoryText.time(it, zone)}" })
            }
        }
        // One line per cause; values that share it are named together.
        val notes = causes.groupBy({ it.second }, { it.first }).map { (phrase, labels) ->
            val names = if (labels.size < 2) labels.joinToString() else labels.dropLast(1).joinToString(", ") + " y " + labels.last()
            "$names: $phrase"
        }
        // Written only for the rows shown, however long the logs are (ADR 0131).
        fun row(kind: RecentRow.Kind, epochMs: Long, line: () -> String): Pair<Long, () -> RecentRow> = epochMs to {
            val time = DoseHistoryText.time(epochMs, zone)
            RecentRow(kind, time, line().removePrefix("$time · "))
        }
        val recentRows = (state?.doses.orEmpty().map { row(RecentRow.Kind.DOSE, it.takenAtEpochMs) { DoseHistoryText.dose(it, zone) } } +
            (meals as? MealLogRead.Available)?.state?.meals.orEmpty()
                .map { row(RecentRow.Kind.MEAL, it.takenAtEpochMs) { MealLogText.meal(it, zone) } })
            .sortedByDescending { it.first }.take(RECENT).map { it.second() }
        val recent = recentRows.map { "${it.time} · ${it.detail}" }
        val recentEmpty = when {
            doses is LedgerRead.Available && since != null -> NO_RECENT
            else -> cause(ledgerCause(doses), doses).replaceFirstChar { it.uppercase() }
        }
        val lastSite = if ((lastBolus as? Input.Provided)?.value is LastBolus.MinutesAgo) site(newest, state, sites) else null
        return HomeSummary(iobMetric, cobMetric, lastMetric, notes, recent, recentEmpty, recentRows, lastSite)
    }

    /** What is left of the meals still being absorbed, over what they carried; the engine's own contributions. */
    private fun carbsLeft(cob: CobOutcome.Computed): HomeMetric.Drawn {
        val active = cob.contributions.filter { it.remainingGrams > 0.0 }
        val carried = active.sumOf { it.grams }
        return HomeMetric.Drawn.Share(if (carried > 0.0) active.sumOf { it.remainingGrams } / carried else 0.0)
    }

    /**
     * The site noted with [dose]. A corrected dose (ADR 0045) keeps the site of the note it replaces, since the site is
     * noted once, with the first one.
     */
    private fun site(dose: DoseEvent.Dose?, state: LedgerState?, sites: SiteLogRead?): String? {
        val log = (sites as? SiteLogRead.Available)?.state ?: return null
        val chain = generateSequence(dose) { current ->
            current.replacesEventId?.let { id -> state?.replaced?.firstOrNull { it.eventId == id } }
        }.take(MAX_CORRECTIONS)
        val site = chain.firstNotNullOfOrNull { log.ofDose(it.eventId)?.site } ?: return null
        return "$LAST_SITE: ${InjectionSites.label(InsulinKind.RAPID, site)}"
    }

    /** The stable cause of a ledger that cannot vouch for anything, as the test calculation names it. */
    private fun ledgerCause(doses: LedgerRead?): String = when (doses) {
        null -> "iob.history.read_pending"
        is LedgerRead.Failed -> "iob.history.unreadable"
        is LedgerRead.Available -> "iob.history.tracking_not_started"
    }

    fun elapsed(minutes: Int): String =
        if (minutes < 60) "hace $minutes min" else "hace ${minutes / 60} h ${minutes % 60} min"

    const val OWN_PEAK = "«Pico con NovoRapid» tiene que ser mayor que 0 y menor que la mitad de la DIA; cámbialo en Ajustes → Cálculo"

    /** The cause in plain words. Codes without their own sentence are shown as they are, never hidden. */
    fun cause(code: String, doses: LedgerRead?): String = when {
        doses is LedgerRead.Failed && "history" in code -> "registro de dosis no disponible (${doses.code})"
        code == "profile.read.pending" || code.endsWith("read_pending") -> "leyendo los datos"
        code.endsWith("tracking_not_started") -> "registro de dosis sin empezar; se empieza en Historial"
        code == "profile.missing" -> "faltan los ajustes de cálculo"
        // ADR 0130: only the peak of NovoRapid is wrong, so the text names its field.
        code == "iob.action.own_peak_incompatible" -> OWN_PEAK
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
        code == "cob.history.future_entry" -> "hay una comida con hora posterior a la del móvil ($code)"
        // ADR 0095: the switch of the carb curve in Ajustes cannot be read; no model is guessed.
        code == "profile.carb_curve_enabled.invalid" -> "no se puede leer la curva de absorción de Ajustes ($code)"
        else -> "no se pudo calcular ($code)"
    }

    private const val MINUTES_PER_DAY = 24 * 60
}
