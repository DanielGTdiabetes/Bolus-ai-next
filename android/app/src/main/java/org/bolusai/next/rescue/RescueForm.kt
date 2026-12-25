package org.bolusai.next.rescue

import org.bolusai.engine.candidate.SensorTrend
import org.bolusai.hyporescue.HypoRescueRules
import org.bolusai.meallog.MealLogCodes
import org.bolusai.next.ui.HistoryEditing
import org.bolusai.next.ui.MealLogText
import org.bolusai.next.ui.TrendArrows
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The form «He tomado hidratos» as typed (ADR 0113). [openedAtEpochMs] is the instant it was opened, which the hour shows
 * until the person changes it. [eventId] is the idempotency key, chosen when the form opens and kept across retries and
 * a rotated screen, so two presses of «Guardar» note one rescue.
 */
internal data class RescueForm(
    val eventId: String,
    val openedAtEpochMs: Long,
    val carbs: String,
    val whenText: String,
) {
    companion object {
        /** A new form: the 15 g of the rule of 15 (ADR 0087), to be changed freely, and the hour of now. */
        fun opened(eventId: String, nowEpochMs: Long, zone: ZoneId) = RescueForm(eventId, nowEpochMs,
            HypoRescueRules.PROPOSED_CARBS_GRAMS.toString(), HistoryEditing.whenText(nowEpochMs, zone))
    }
}

/** What a «Guardar» of the form amounts to. */
internal sealed interface RescueChange {
    data class Invalid(val code: String) : RescueChange
    data class Valid(val carbsText: String, val takenAtEpochMs: Long) : RescueChange
}

/** Pure rules of the form: nothing is filled in; a blank or zero amount and an hour that cannot be read are rejected. */
internal object RescueEditing {
    const val CARBS_INVALID = "hypo_rescue.form.carbs_missing_or_invalid"

    fun read(form: RescueForm, zone: ZoneId): RescueChange {
        val carbs = (DecimalInputs.parse(form.carbs) as? DecimalInput.Valid)?.value?.text?.takeIf { it != "0" }
            ?: return RescueChange.Invalid(CARBS_INVALID)
        val (at, code) = HistoryEditing.instant(form.whenText, zone, form.openedAtEpochMs)
        if (at == null) return RescueChange.Invalid(checkNotNull(code))
        return RescueChange.Valid(carbs, at)
    }
}

/** The latest glucose in plain texts: its value and arrow only while it is current, else the cause, always with its age. */
internal data class RescueGlucose(val value: String?, val trend: SensorTrend?, val status: String, val measured: String?)

/** Pure text of the rescue, testable without Android. Spanish, neutral, never a dose. */
internal object RescueText {
    /** The button and the title of the form. */
    const val TITLE = "He tomado hidratos"
    const val CARBS = "Hidratos (g)"
    const val WHEN = "Cuándo"
    const val CALENDAR = "Elegir fecha y hora"
    const val SAVE = "Guardar"
    const val CANCEL = "Cancelar"
    const val CLOSE = "Cerrar"
    const val SAVED = "Anotado"

    /** How an entry of the meal log that is a rescue is named in Historial and Inicio. */
    const val NAME = "Rescate"

    const val NOTICE_TITLE = "Vuelve a mirar la glucosa"
    val CHANNEL_ABOUT = "Aviso ${HypoRescueRules.RECHECK_MINUTES} minutos después de anotar hidratos por una glucosa baja."
    val STATUS = "${HypoRescueRules.RECHECK_MINUTES} min después de anotar hidratos por una glucosa baja"
    const val NEXT_RUN = "al anotar una comida, con cada lectura de Dexcom y al abrir Next"

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")
    private val DAY = DateTimeFormatter.ofPattern("d/M")

    /** «a las 14:05»; another day than [nowEpochMs] says its date. */
    private fun at(epochMs: Long, nowEpochMs: Long, zone: ZoneId): String {
        val then = Instant.ofEpochMilli(epochMs).atZone(zone)
        val today = Instant.ofEpochMilli(nowEpochMs).atZone(zone).toLocalDate()
        return if (then.toLocalDate() == today) "a las ${CLOCK.format(then)}"
            else "el ${DAY.format(then)} a las ${CLOCK.format(then)}"
    }

    fun glucose(glucose: RescueGlucose): String =
        (glucose.value?.let { "Ahora ${TrendArrows.withValue(it, glucose.trend)}" } ?: glucose.status) +
            glucose.measured?.let { ". $it" }.orEmpty() + "."

    /** «Tomaste 15 g de hidratos a las 14:05. Ahora 82 mg/dL ↗. Medida hace 2 min, a las 14:18.» */
    fun notice(carbsText: String, takenAtEpochMs: Long, nowEpochMs: Long, zone: ZoneId, glucose: RescueGlucose): String =
        "Tomaste ${MealLogText.grams(carbsText)} g de hidratos ${at(takenAtEpochMs, nowEpochMs, zone)}. ${glucose(glucose)}"

    /** What was stored and when it will be time to look again, or why there will be no notice. */
    fun savedLines(rescue: RescueChange.Valid, nowEpochMs: Long, zone: ZoneId, noticesAllowed: Boolean): List<String> {
        val due = HypoRescueRules.recheckAt(rescue.takenAtEpochMs)
        return listOf("${MealLogText.grams(rescue.carbsText)} g de hidratos ${at(rescue.takenAtEpochMs, nowEpochMs, zone)}",
            when {
                due <= nowEpochMs -> "Ya han pasado ${HypoRescueRules.RECHECK_MINUTES} minutos: mira la glucosa ahora."
                noticesAllowed -> "Te avisaré ${at(due, nowEpochMs, zone)} para que vuelvas a mirar la glucosa."
                else -> "Vuelve a mirar la glucosa ${at(due, nowEpochMs, zone)}. No puedo avisarte: las notificaciones de " +
                    "Next están desactivadas en Android."
            })
    }

    /** Why «Guardar» stored nothing, in plain words, with its stable code. */
    fun rejected(code: String): String = when (code) {
        RescueEditing.CARBS_INVALID -> "Escribe los hidratos, mayores que cero"
        HistoryEditing.TIME_INVALID -> "Escribe la fecha y hora como dd/mm/aaaa hh:mm"
        HistoryEditing.TIME_AMBIGUOUS -> "Esa hora no existe o se repite por el cambio de hora; elige otra"
        MealLogCodes.OCCURRED_AFTER_NOTE -> "La hora no puede ser posterior a ahora"
        MealLogCodes.OCCURRED_BEFORE_TRACKING -> "La hora es anterior al inicio del registro de comidas"
        MealLogCodes.TRACKING_NOT_STARTED -> "No se ha guardado: el registro de comidas está sin empezar. Empiézalo en " +
            "Historial, en «${MealLogText.TITLE}»"
        else -> "No se ha guardado"
    } + " ($code)."
}
