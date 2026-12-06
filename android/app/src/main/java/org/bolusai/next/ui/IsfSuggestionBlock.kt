package org.bolusai.next.ui

import android.content.Context
import android.widget.LinearLayout
import org.bolusai.next.R
import org.bolusai.next.suggestions.IsfAcceptOutcome
import org.bolusai.next.suggestions.IsfRangeEdits
import org.bolusai.next.suggestions.IsfSuggestion
import org.bolusai.next.suggestions.IsfSuggestionActions
import org.bolusai.next.suggestions.IsfSuggestionCodes
import org.bolusai.next.suggestions.IsfSuggestionRead
import org.bolusai.next.suggestions.IsfSuggestionResolve
import org.bolusai.next.suggestions.IsfSuggestionSource
import org.bolusai.next.suggestions.IsfSuggestionStatus
import org.bolusai.profile.ProfileTimes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What «Sugerencias de ISF» keeps while the activity lives: the outcome of the last action on each card. */
internal class IsfSuggestionState {
    /** Text of the last «Aceptar» or «Descartar» that did not close its card, by suggestion id. */
    val notices: MutableMap<String, String> = mutableMapOf()

    /** Text of the last action that did close a card, shown above the list. */
    var outcome: String? = null

    /** Why the suggestions of the last run could not be stored, if they could not. */
    var generationFailure: String? = null
    var resolvedOpen: Boolean = false
}

internal data class IsfSuggestionCard(
    val id: String,
    val title: String,
    val lines: List<String>,
    val acceptLabel: String,
    val notice: String?,
)

internal sealed interface IsfSuggestionsView {
    data class Unavailable(val cause: String) : IsfSuggestionsView

    /** [resolved] holds only the [RecentList.SIZE] last decided; [resolvedNote] says so when there are more (ADR 0081). */
    data class Listed(val pending: List<IsfSuggestionCard>, val resolvedTitle: String, val resolved: List<String>,
                      val resolvedNote: String? = null) : IsfSuggestionsView
}

/**
 * Pure text of «Sugerencias de ISF» (ADR 0073), with the wording of bolus_ai's bot and `SuggestionsPage`: Actual →
 * Sugerido, the confidence or the Autosens ratio, «Aceptar (valor)» and «Descartar».
 */
internal object IsfSuggestionText {
    const val TITLE = "Sugerencias de ISF"
    const val HELP = "Cuando «Comprobar ISF» ve un cambio claro en una franja, propone un valor. «Aceptar» lo guarda " +
        "en Ajustes → Cálculo para esa franja; «Descartar» no cambia nada."
    const val NONE = "No hay sugerencias pendientes."
    const val DISCARD = "Descartar"
    const val CHANNEL_NAME = "Sugerencias de ISF"
    const val CHANNEL_ABOUT = "Un cambio de ISF propuesto, con «Aceptar» y «Descartar»."

    private val STAMP = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
    private val DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy")

    private fun number(value: Double): String = IsfCheckText.number(value)

    fun accept(suggestion: IsfSuggestion): String = "Aceptar (${number(suggestion.evidence.newIsf)})"

    /** `Mañana (06:00–12:00)`; a stretch that is not one of Legacy's is a «Franja». */
    fun stretch(suggestion: IsfSuggestion): String {
        val name = when (suggestion.bucketKey.substringBefore('_')) {
            "madrugada" -> "Madrugada"
            "morn" -> "Mañana"
            "afternoon" -> "Tarde"
            "night" -> "Noche"
            else -> "Franja"
        }
        return "$name (${ProfileTimes.format(suggestion.fromMinute)}–${ProfileTimes.format(suggestion.toMinute)})"
    }

    fun change(suggestion: IsfSuggestion): String =
        "Actual: ${number(suggestion.evidence.oldIsf)} → Sugerido: ${number(suggestion.evidence.newIsf)}"

    private fun confidence(code: String?): String = when (code) {
        "high" -> "alta"
        "medium" -> "media"
        "low" -> "baja"
        else -> code ?: "sin dato"
    }

    fun evidence(suggestion: IsfSuggestion): String {
        val e = suggestion.evidence
        return when (e.source) {
            IsfSuggestionSource.ISF_CHECK -> listOfNotNull("Confianza: ${confidence(e.confidence)}",
                e.medianObserved?.let { "ISF observado (mediana): ${number(it)}" },
                e.daysAnalyzed?.let { "$it días analizados" }).joinToString(" · ")
            IsfSuggestionSource.AUTOSENS_ADVISOR -> "Autosens" + (e.autosensRatio?.let {
                " · ratio calculado: ${Math.round(it * 100)} %"
            } ?: "")
        }
    }

    fun card(suggestion: IsfSuggestion, zone: ZoneId, notice: String?): IsfSuggestionCard = IsfSuggestionCard(
        suggestion.id, stretch(suggestion),
        listOf(suggestion.reason, change(suggestion), evidence(suggestion),
            "Creada el ${STAMP.format(Instant.ofEpochMilli(suggestion.createdAtEpochMs).atZone(zone))}"),
        accept(suggestion), notice)

    fun resolved(suggestion: IsfSuggestion, zone: ZoneId): String {
        fun day(at: Long) = DAY.format(Instant.ofEpochMilli(at).atZone(zone))
        val decided = suggestion.resolvedAtEpochMs?.let(::day).orEmpty()
        val how = when (suggestion.status) {
            IsfSuggestionStatus.ACCEPTED ->
                "aceptada el $decided (ajustes, versión ${suggestion.appliedProfileVersion})"
            IsfSuggestionStatus.REJECTED -> "descartada el $decided"
            IsfSuggestionStatus.PENDING -> "pendiente"
        }
        return "${day(suggestion.createdAtEpochMs)} · ${stretch(suggestion)} · " +
            "${number(suggestion.evidence.oldIsf)} → ${number(suggestion.evidence.newIsf)} · $how"
    }

    fun unavailable(code: String): String = when (code) {
        IsfSuggestionCodes.UNSUPPORTED_SCHEMA -> "No se pueden leer las sugerencias de ISF: el archivo es de otra versión."
        IsfSuggestionCodes.CORRUPT_ROW -> "No se pueden leer las sugerencias de ISF: hay una anotación dañada."
        else -> "No se pueden leer las sugerencias de ISF ($code)."
    }

    fun generationFailure(code: String): String = "Las sugerencias de este análisis no se han podido guardar ($code)."

    fun resolvedNote(shown: Int, total: Int) = "Se muestran las $shown resueltas más recientes de $total."

    fun view(read: IsfSuggestionRead, zone: ZoneId, state: IsfSuggestionState): IsfSuggestionsView = when (read) {
        is IsfSuggestionRead.Failed -> IsfSuggestionsView.Unavailable(unavailable(read.code))
        is IsfSuggestionRead.Available -> IsfSuggestionsView.Listed(
            read.pending.map { card(it, zone, state.notices[it.id]) },
            "Resueltas (${read.resolved.size})",
            read.resolved.sortedByDescending { it.resolvedAtEpochMs }.take(RecentList.SIZE).map { resolved(it, zone) },
            if (read.resolved.size > RecentList.SIZE) resolvedNote(RecentList.SIZE, read.resolved.size) else null)
    }

    /** Why nothing was written, in words. */
    fun cause(code: String, suggestion: IsfSuggestion?, current: List<String>): String = when {
        code == IsfRangeEdits.VALUE_CHANGED -> "El ISF de esa franja ya no es " +
            "${suggestion?.let { number(it.evidence.oldIsf) } ?: "el de la sugerencia"}" +
            (if (current.isNotEmpty()) " (ahora ${current.joinToString(", ") { it.ifEmpty { "sin valor" }.replace('.', ',') }})"
            else "") + ": no se ha cambiado nada."
        code == IsfRangeEdits.UNIT_NOT_MG_DL ->
            "Los ajustes están en mmol/L y la sugerencia en mg/dL: no se ha cambiado nada."
        code == IsfRangeEdits.NOT_REPRESENTABLE -> "El valor sugerido no se puede escribir en los ajustes."
        code.startsWith(IsfRangeEdits.EDIT_REFUSED) -> "Los ajustes no admiten ese cambio (${code.substringAfterLast('.')})."
        code.startsWith("profile.save.") -> "No se han podido guardar los ajustes (${code.removePrefix("profile.save.")})."
        code == IsfSuggestionActions.NOT_FOUND -> "Esa sugerencia ya no existe."
        code.startsWith("isf_suggestions.") -> unavailable(code)
        else -> IsfCheckText.cause(code)
    }

    fun outcome(outcome: IsfAcceptOutcome): String = when (outcome) {
        is IsfAcceptOutcome.Accepted -> "Ajustes actualizados: el ISF de ${stretch(outcome.suggestion)} ahora es " +
            "${number(outcome.suggestion.evidence.newIsf)}." + (outcome.useFailure?.let {
                " Guardado, pero no se ha podido dejar en uso (${useCause(it)}): pulsa «Guardar» en Ajustes → Cálculo."
            } ?: "")
        is IsfAcceptOutcome.Refused -> cause(outcome.cause, outcome.suggestion, outcome.current)
        is IsfAcceptOutcome.AlreadyDecided -> decided(outcome.suggestion)
        is IsfAcceptOutcome.SavedButNotMarked -> "Ajustes guardados (versión ${outcome.version}), pero la sugerencia no " +
            "se ha podido marcar como aceptada (${outcome.code})."
    }

    private fun useCause(code: String): String = when (code) {
        "profile.incomplete" -> "faltan datos en los ajustes"
        else -> code
    }

    fun discarded(result: IsfSuggestionResolve): String = when (result) {
        is IsfSuggestionResolve.Resolved -> "Sugerencia descartada."
        is IsfSuggestionResolve.NotPending -> decided(result.suggestion)
        IsfSuggestionResolve.NotFound -> "Esa sugerencia ya no existe."
        is IsfSuggestionResolve.Failed -> unavailable(result.code)
    }

    private fun decided(suggestion: IsfSuggestion): String = when (suggestion.status) {
        IsfSuggestionStatus.ACCEPTED -> "Esta sugerencia ya estaba aceptada."
        IsfSuggestionStatus.REJECTED -> "Esta sugerencia ya estaba descartada."
        IsfSuggestionStatus.PENDING -> "Esta sugerencia sigue pendiente."
    }

    /** The local notice: Legacy's bot message for the source, without the Telegram formatting. */
    data class Notice(val title: String, val body: String, val accept: String)

    fun notice(suggestion: IsfSuggestion): Notice {
        val e = suggestion.evidence
        return when (e.source) {
            IsfSuggestionSource.ISF_CHECK -> Notice("Sugerencia ISF: ${stretch(suggestion)}",
                "${suggestion.reason}\n${change(suggestion)}\nConfianza: ${confidence(e.confidence)}", accept(suggestion))
            IsfSuggestionSource.AUTOSENS_ADVISOR -> Notice("Autosens detectado",
                (e.autosensRatio?.let { ratio ->
                    "He detectado un cambio de ${if (ratio < 1) "sensibilidad" else "resistencia"} " +
                        "(${((ratio - 1.0) * 100).toInt()} %).\n"
                } ?: "") + "Franja: ${stretch(suggestion)}\n${change(suggestion)}\n¿Quieres actualizar tus ajustes?",
                accept(suggestion))
        }
    }
}

/**
 * Ajustes → Análisis, below «Comprobar ISF» (ADR 0073): the pending suggestions with «Aceptar (valor)» and
 * «Descartar», and the decided ones folded. Accepting writes the calculation settings only through the use case.
 */
internal class IsfSuggestionScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val state: IsfSuggestionState,
    private val view: IsfSuggestionsView,
    private val accept: (String) -> Unit,
    private val discard: (String) -> Unit,
) {
    fun render() {
        val kit = FormKit(context)
        val box = kit.card(content, IsfSuggestionText.TITLE, "isf_suggestions")
        kit.views.help(box, IsfSuggestionText.HELP)
        state.generationFailure?.let { kit.views.text(box, it, "isf_suggestions:generation", ink = R.color.error_text) }
        state.outcome?.let { kit.views.text(box, it, "isf_suggestions:outcome", bold = true) }
        when (view) {
            is IsfSuggestionsView.Unavailable -> kit.views.text(box, view.cause, "isf_suggestions:cause", ink = R.color.error_text)
            is IsfSuggestionsView.Listed -> listed(kit, box, view)
        }
    }

    private fun listed(kit: FormKit, box: LinearLayout, view: IsfSuggestionsView.Listed) {
        if (view.pending.isEmpty()) kit.views.text(box, IsfSuggestionText.NONE, "isf_suggestions:none", 14f)
        view.pending.forEach { card ->
            val tag = "isf_suggestions:pending:${card.id}"
            val body = kit.card(content, card.title, tag)
            card.lines.forEachIndexed { index, line -> kit.views.text(body, line, "$tag:line:$index", 14f) }
            card.notice?.let { kit.views.text(body, it, "$tag:notice", ink = R.color.error_text) }
            kit.views.primary(body, card.acceptLabel, "$tag:accept", true) { accept(card.id) }
            kit.views.secondary(body, IsfSuggestionText.DISCARD, "$tag:discard", true) { discard(card.id) }
        }
        if (view.resolved.isNotEmpty()) {
            val folded = kit.fold(content, view.resolvedTitle, null, "isf_suggestions:resolved", state.resolvedOpen) {
                state.resolvedOpen = it
            }
            view.resolved.forEachIndexed { index, line -> kit.views.text(folded, line, "isf_suggestions:resolved:$index", 13f) }
            view.resolvedNote?.let { kit.views.text(folded, it, "isf_suggestions:resolved:note", 13f, ink = R.color.secondary_text) }
        }
    }
}
