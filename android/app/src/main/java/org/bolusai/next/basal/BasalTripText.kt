package org.bolusai.next.basal

import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalTripCodes
import org.bolusai.basal.BasalTripLeg
import org.bolusai.basal.BasalTripPlan
import org.bolusai.basal.BasalTripRules
import org.bolusai.basal.BasalTripUnchanged
import org.bolusai.basal.TripDirection
import org.bolusai.basal.TripDose
import org.bolusai.basal.TripDoseKind
import org.bolusai.next.ui.DoseHistoryText
import org.bolusai.next.ui.ReminderText
import org.bolusai.next.zone.AndroidZoneOffsets
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Dates and hours of a trip (ADR 0124): always with the zone whose clock they are read on. */
internal object BasalTripTimes {
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")
    private val DAY = DateTimeFormatter.ofPattern("dd/MM")
    private val WEEK = listOf("lun", "mar", "mié", "jue", "vie", "sáb", "dom")

    fun local(atEpochMs: Long, zoneId: String): ZonedDateTime = Instant.ofEpochMilli(atEpochMs).atZone(ZoneId.of(zoneId))

    fun date(day: LocalDate) = "${WEEK[day.dayOfWeek.value - 1]} ${DAY.format(day)}"

    fun clock(atEpochMs: Long, zoneId: String): String = CLOCK.format(local(atEpochMs, zoneId))

    /** «vie 26/12 22:00», for a text that is read later. */
    fun dated(atEpochMs: Long, zoneId: String) = "${date(local(atEpochMs, zoneId).toLocalDate())} ${clock(atEpochMs, zoneId)}"

    /** «hoy 22:00» for the days next to now, else the date. */
    fun near(atEpochMs: Long, zoneId: String, nowEpochMs: Long): String {
        val day = local(atEpochMs, zoneId).toLocalDate()
        val today = local(nowEpochMs, zoneId).toLocalDate()
        val said = when (day) {
            today -> "hoy"
            today.plusDays(1) -> "mañana"
            today.minusDays(1) -> "ayer"
            else -> date(day)
        }
        return "$said ${clock(atEpochMs, zoneId)}"
    }

    /** The same instant on the other clock: «16:00 en Nueva York», with its date when it is another one. */
    fun other(dose: TripDose, city: (String) -> String): String {
        val there = local(dose.atEpochMs, dose.otherZoneId)
        val sameDay = there.toLocalDate() == local(dose.atEpochMs, dose.zoneId).toLocalDate()
        return clock(dose.atEpochMs, dose.otherZoneId) + (if (sameDay) "" else " del ${date(there.toLocalDate())}") +
            " en ${city(dose.otherZoneId)}"
    }
}

/** What the notices say of a trip. The basal reminder keeps its hours: only its text changes, so it never contradicts it. */
internal object BasalTripNoticeText {
    /** Added to the notice of another time zone while a trip is saved. */
    const val ZONE_NOTICE = "Tienes un viaje guardado: la basal está en Basal → Voy a viajar."

    private const val ASK = "¿Te has puesto la basal de hoy?"

    private fun dose(due: TripDose, city: (String) -> String) = "${DoseHistoryText.units(due.unitsText)} U, " +
        "${BasalTripTimes.dated(due.atEpochMs, due.zoneId)}, hora de ${city(due.zoneId)} (${BasalTripTimes.other(due, city)})"

    fun reminder(trip: BasalTripNow, nowEpochMs: Long, basal: BasalLogRead, city: (String) -> String): String {
        val state = (basal as? BasalLogRead.Available)?.state
        val usual = ReminderText.notice(state?.latest?.unitsText)
        return when (trip) {
            BasalTripNow.None -> usual
            // The last dose noted may be half a dose: without the plan no amount is named.
            is BasalTripNow.Unknown -> if (trip.saved) "$ASK Tu viaje guardado no se puede calcular (${trip.code}): míralo en Basal."
            else "$ASK No se puede saber si tienes un viaje guardado (${trip.code}): míralo en Basal."
            is BasalTripNow.Active -> {
                val offsets = AndroidZoneOffsets::secondsAt
                if (!BasalTripRules.started(trip.plan, nowEpochMs, offsets)) return usual
                // Without the log a dose already taken could be one too many: no amount is named.
                if (state == null) return "$ASK No se puede leer lo que has anotado: mira el plan de tu viaje en Basal."
                if (BasalTripRules.differing(trip.plan, nowEpochMs, state.doses) != null) {
                    return "$ASK Lo que has anotado no es lo que decía el plan de tu viaje: míralo en Basal."
                }
                val (due, next) = BasalTripRules.around(trip.plan, nowEpochMs, offsets)
                // Shortly before a changed dose the whole one of the day before is not named: it is not the one of today.
                val latest = due?.takeUnless { it.kind == TripDoseKind.USUAL && next != null && next.kind != TripDoseKind.USUAL }
                listOfNotNull(ASK, latest?.let { "Según tu viaje: ${dose(it, city)}." },
                    next?.let { "${if (latest == null) "Según tu viaje" else "Después"}: ${dose(it, city)}." }, "Es un cálculo.").joinToString(" ")
            }
        }
    }
}

/** One dose of the plan as the card lists it. [noted] is what the log has next to it; [differs] when it is not the same. */
internal data class BasalTripRow(val line: String, val other: String, val noted: String?, val differs: Boolean)

/** One way: its heading and its doses, or why nothing changes. */
internal data class BasalTripWay(val heading: String, val rows: List<BasalTripRow>, val unchanged: List<String>)

internal data class BasalTripView(val route: String, val ways: List<BasalTripWay>, val now: String?, val latest: String?,
                                  val reminder: String?)

/** Pure text of «Voy a viajar» (ADR 0124), in Spanish. */
internal object BasalTripText {
    const val TITLE = "Voy a viajar"
    const val NOTHING_NOTED = "Es un cálculo. Next no anota ninguna dosis: anótala en «Anotar basal» cuando te la pongas."
    const val CHANGE = "Cambiar viaje"
    const val CANCEL_TRIP = "Cancelar viaje"
    const val CANCEL_QUESTION = "¿Cancelar el viaje? Se borra el plan; lo que hayas anotado no cambia."
    const val KEEP = "Dejarlo"
    const val SAVE = "Guardar"
    const val CLOSE = "Cerrar"
    const val HOME = "Sales de"
    const val DESTINATION = "Destino (ciudad o país)"
    const val DEPARTURE = "Salida, hora de origen (dd/mm/aaaa hh:mm)"
    const val RETURN = "Vuelta: cuándo sales de allí, hora de allí. En blanco si no lo sabes"
    const val UNITS = "Tu basal de siempre (U)"
    const val HOUR = "Tu hora de siempre, en origen (hh:mm)"
    const val CALENDAR = "Calendario"
    const val EAST = "Hacia el este"
    const val WEST = "Hacia el oeste"
    const val ASK_OUT = "A la ida son justo 12 horas de diferencia. ¿Hacia dónde vuelas?"
    const val ASK_BACK = "A la vuelta son justo 12 horas de diferencia. ¿Hacia dónde vuelas?"
    const val NO_CITY = "Ninguna ciudad se llama así. Prueba con el país o con otra ciudad de la misma hora."
    const val HOW_TITLE = "Cómo se calcula"
    val HOW = listOf(
        "Menos de ${BasalTripRules.MIN_ZONES} horas de diferencia, o viaje de menos de ${BasalTripRules.MIN_TRIP_DAYS} días: " +
            "la dosis de siempre a la hora de casa.",
        "Hacia el oeste, ${BasalTripRules.MIN_ZONES} horas o más: la mitad a la hora de casa, la otra mitad a esa misma hora " +
            "en el destino y, desde el día siguiente, la dosis de siempre a esa hora.",
        "Hacia el este, ${BasalTripRules.MIN_ZONES} horas o más: una sola dosis reducida a la hora de casa, la de siempre × " +
            "(0,9 − horas de diferencia / 24), y luego la de siempre a esa misma hora en el destino.",
        "Las dosis cambiadas se redondean hacia abajo a unidades enteras. El viaje cuenta desde que sales hasta que " +
            "sales de vuelta.",
        "La regla es la opinión de expertos de un artículo de 2013 (doi 10.1186/2251-6581-12-59), con ejemplos de " +
            "glargina y ninguno de Toujeo. No mira tu glucosa ni lo que hayas anotado.",
    )

    fun notStored(code: String) = "No se ha guardado ($code)."
    fun unavailable(code: String) = "No se puede leer si hay un viaje guardado ($code)."

    private fun units(text: String) = DoseHistoryText.units(text)

    /** «6 h» or «5 h 30 min». */
    fun hours(seconds: Int): String = listOfNotNull((seconds / 3_600).takeIf { it > 0 }?.let { "$it h" },
        (seconds % 3_600 / 60).takeIf { it > 0 }?.let { "$it min" }).joinToString(" ").ifEmpty { "0 h" }

    private fun daily(dose: TripDose, city: (String) -> String) = "${units(dose.unitsText)} U cada día a las " +
        "${BasalTripTimes.clock(dose.atEpochMs, dose.zoneId)}, hora de ${city(dose.zoneId)} (${BasalTripTimes.other(dose, city)})."

    /** [state] null leaves the notes out: the card says why it cannot read them. */
    fun view(plan: BasalTripPlan.Ready, nowEpochMs: Long, doses: List<BasalEvent.Dose>?, reminderSet: Boolean,
             city: (String) -> String): BasalTripView {
        val offsets = AndroidZoneOffsets::secondsAt
        val trip = plan.trip
        fun near(at: Long, zoneId: String) = BasalTripTimes.near(at, zoneId, nowEpochMs)
        val placed = BasalTripRules.noted(plan, doses.orEmpty())
        fun row(due: TripDose): BasalTripRow {
            val noted = placed[due].orEmpty()
            val differs = BasalTripRules.differs(due, noted)
            val said = noted.joinToString(" y ") { "${units(it.unitsText)} U, ${near(it.takenAtEpochMs, due.zoneId)}" }
            return BasalTripRow(near(due.atEpochMs, due.zoneId).replaceFirstChar(Char::uppercase) +
                ", hora de ${city(due.zoneId)}: ${units(due.unitsText)} U" + if (due.kind == TripDoseKind.USUAL) ", y así cada día" else "",
                BasalTripTimes.other(due, city), when {
                    differs -> "Anotada: $said. El plan contaba con ${units(due.unitsText)} U: no lo descuenta ni se recalcula."
                    noted.isNotEmpty() -> "Anotada: $said"
                    doses != null && due.atEpochMs < nowEpochMs -> "Sin anotar"
                    else -> null
                }, differs)
        }
        fun way(name: String, leg: BasalTripLeg, startEpochMs: Long): BasalTripWay {
            val towards = when (leg.direction) {
                TripDirection.EAST -> ", hacia el este"
                TripDirection.WEST -> ", hacia el oeste"
                null -> ""
            }
            val heading = "$name$towards · ${hours(leg.zoneSeconds)} de diferencia"
            val why = when (leg.unchanged) {
                null -> return BasalTripWay(heading, leg.doses.map(::row), emptyList())
                BasalTripUnchanged.SHORT_TRIP -> "El viaje dura menos de ${BasalTripRules.MIN_TRIP_DAYS} días."
                BasalTripUnchanged.FEW_ZONES -> "Son menos de ${BasalTripRules.MIN_ZONES} horas de diferencia."
            }
            val due = BasalTripRules.next(plan, maxOf(nowEpochMs, startEpochMs), offsets)
            return BasalTripWay(heading, emptyList(), listOfNotNull(due?.let { "Sin cambios: ${daily(it, city)}" }, why,
                // The basal is at the hour of the destination and the rule has nothing for so few zones.
                if (name == BACK) "Next no tiene una regla para pasarla a la hora de ${city(trip.homeZone)}." else null))
        }
        // A way that ended a day ago is over: what counts then is the dose of every day.
        fun shown(leg: BasalTripLeg) = leg.doses.lastOrNull()?.let { nowEpochMs < it.atEpochMs + DAY_MS } ?: true
        val out = way(OUT, plan.outbound, trip.departureEpochMs)
        val back = plan.back?.let { way(BACK, it, checkNotNull(trip.returnEpochMs)) }
        val steady = if (shown(plan.outbound)) null else BasalTripRules.around(plan, nowEpochMs, offsets).second
            ?.takeIf { next -> next.kind == TripDoseKind.USUAL && next !in plan.doses }
        fun clockAt(at: Long) = plan.doses.lastOrNull { it.atEpochMs <= at }?.zoneId ?: trip.homeZone
        val latest = doses?.maxByOrNull { it.takenAtEpochMs }?.takeIf { dose -> placed.values.none { dose in it } }
        val half = listOfNotNull(plan.outbound, plan.back).firstOrNull { nowEpochMs < (it.doses.getOrNull(1)?.atEpochMs ?: 0L) }
        return BasalTripView(
            "${city(trip.homeZone)} → ${city(trip.destinationZone)} · sales ${near(trip.departureEpochMs, trip.homeZone)}, " +
                "hora de ${city(trip.homeZone)}" + (trip.returnEpochMs?.let {
                    " · vuelves ${near(it, trip.destinationZone)}, hora de ${city(trip.destinationZone)}" } ?: " · sin fecha de vuelta"),
            listOfNotNull(out.takeIf { shown(plan.outbound) }, back),
            steady?.let { "Ahora, ${daily(it, city)}" },
            latest?.let { "Última basal anotada: ${units(it.unitsText)} U, ${near(it.takenAtEpochMs, clockAt(it.takenAtEpochMs))}, " +
                "hora de ${city(clockAt(it.takenAtEpochMs))}." },
            if (reminderSet && half?.direction == TripDirection.WEST)
                "Si anotas la primera mitad, el recordatorio de basal puede no avisarte de la segunda." else null)
    }

    /** Why the trip is not saved or not calculated, in plain words, with its stable code. */
    fun refused(code: String): String = when (code) {
        BasalTripEditing.HOME_MISSING -> "Elige de la lista la ciudad de la que sales"
        BasalTripEditing.DESTINATION_MISSING -> "Elige el destino de la lista"
        BasalTripEditing.DEPARTURE_INVALID -> "Escribe la salida como dd/mm/aaaa hh:mm"
        BasalTripEditing.RETURN_INVALID -> "Escribe la vuelta como dd/mm/aaaa hh:mm, o déjala en blanco"
        BasalTripEditing.DEPARTURE_AMBIGUOUS -> "La hora de salida no existe o se repite por el cambio de hora; elige otra"
        BasalTripEditing.RETURN_AMBIGUOUS -> "La hora de vuelta no existe o se repite por el cambio de hora; elige otra"
        BasalTripEditing.LOG_UNREADABLE -> "No se puede leer el registro de basal, y sin él no se sabe si te la pones una vez al día"
        BasalTripEditing.SEVERAL_A_DAY -> "En el registro hay un día reciente con más de una basal, y la regla es para una al día"
        BasalTripEditing.OVER -> "Ese viaje ya ha terminado"
        BasalTripCodes.UNITS_INVALID -> "Escribe tu basal de siempre, mayor que cero"
        BasalTripCodes.HOUR_INVALID -> "Escribe tu hora de siempre como hh:mm, por ejemplo 22:00"
        BasalTripCodes.UNKNOWN_ZONE -> "El móvil no conoce una de las dos zonas horarias"
        BasalTripCodes.SAME_ZONE -> "El origen y el destino son la misma zona horaria"
        BasalTripCodes.RETURN_BEFORE_DEPARTURE -> "La vuelta tiene que ser posterior a la salida"
        BasalTripCodes.OUTBOUND_DIRECTION_NEEDED -> "Elige hacia dónde vuelas a la ida"
        BasalTripCodes.RETURN_DIRECTION_NEEDED -> "Elige hacia dónde vuelas a la vuelta"
        BasalTripCodes.DOSE_ROUNDS_TO_ZERO -> "Con esa dosis la regla da menos de 1 U: no hay cálculo que enseñar"
        BasalTripCodes.OVERLAP -> "Las dosis cambiadas se juntan con las del otro viaje o de la otra ida: no se calcula"
        else -> "No se puede calcular el viaje"
    } + " ($code)."

    private const val OUT = "Ida"
    private const val BACK = "Vuelta"
    private const val DAY_MS = 24L * 3_600_000L
}
