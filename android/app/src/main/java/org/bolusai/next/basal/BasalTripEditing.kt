package org.bolusai.next.basal

import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalReminderTime
import org.bolusai.basal.BasalTrip
import org.bolusai.basal.BasalTripCodes
import org.bolusai.basal.BasalTripLeg
import org.bolusai.basal.BasalTripPlan
import org.bolusai.basal.BasalTripRules
import org.bolusai.basal.TripDirection
import org.bolusai.next.ui.DoseHistoryText
import org.bolusai.next.ui.HistoryEditing
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs
import java.time.ZoneId

/** A zone being looked for: what is typed and the identifier chosen, which is dropped as soon as the text changes. */
internal data class TripPlace(val text: String = "", val id: String? = null) {
    companion object {
        fun of(city: TripCity) = TripPlace(city.label, city.id)
    }
}

/** The form of «Voy a viajar». [unitsFrom] and [hourFrom] say where a proposal comes from; null when typed or blank. */
internal data class BasalTripForm(
    val home: TripPlace = TripPlace(),
    val destination: TripPlace = TripPlace(),
    val departure: String = "",
    val back: String = "",
    val units: String = "",
    val hour: String = "",
    val unitsFrom: String? = null,
    val hourFrom: String? = null,
    /** The hour was read from a noted dose on the clock of [home]: another home makes it another hour. */
    val hourOfDose: Boolean = false,
    val outbound: TripDirection? = null,
    val inbound: TripDirection? = null,
    val askOutbound: Boolean = false,
    val askInbound: Boolean = false,
)

internal sealed interface BasalTripChange {
    data class Trip(val trip: BasalTrip) : BasalTripChange
    data class Invalid(val code: String) : BasalTripChange
}

/**
 * Pure rules of the form (ADR 0124). The usual dose and hour are only proposed from the person's own basal log or
 * reminder, with where they come from in view; without them they start blank. Nothing else has a value of its own but the
 * city left from, which is the zone of the phone.
 */
internal object BasalTripEditing {
    const val HOME_MISSING = "basal_trip.form.home_missing"
    const val DESTINATION_MISSING = "basal_trip.form.destination_missing"
    const val DEPARTURE_INVALID = "basal_trip.form.departure_invalid"
    const val DEPARTURE_AMBIGUOUS = "basal_trip.form.departure_ambiguous"
    const val RETURN_INVALID = "basal_trip.form.return_invalid"
    const val RETURN_AMBIGUOUS = "basal_trip.form.return_ambiguous"
    const val LOG_UNREADABLE = "basal_trip.basal_log_unreadable"
    const val SEVERAL_A_DAY = "basal_trip.several_basals_a_day"
    const val OVER = "basal_trip.already_over"

    private const val HALF_DAY_S = 12 * 3_600

    private fun ready(trip: BasalTrip?) = trip?.let(BasalTrips::plan) as? BasalTripPlan.Ready

    /** [stored] is a trip already over: its changed doses are not the usual one. */
    fun new(phone: TripCity, read: BasalLogRead?, reminder: BasalReminderTime?, stored: BasalTrip?): BasalTripForm {
        val latest = (read as? BasalLogRead.Available)?.state?.let { BasalTripRules.usualDoses(it, ready(stored)) }
            ?.maxByOrNull { it.takenAtEpochMs }
        val zone = ZoneId.of(phone.id)
        fun from(dose: BasalEvent.Dose) = "De la basal anotada el ${HistoryEditing.whenText(dose.takenAtEpochMs, zone)}. Cámbiala si no es la de siempre."
        return BasalTripForm(home = TripPlace.of(phone), units = latest?.let { DoseHistoryText.units(it.unitsText) }.orEmpty(),
            hour = reminder?.text ?: latest?.let { BasalTripTimes.clock(it.takenAtEpochMs, phone.id) }.orEmpty(),
            unitsFrom = latest?.let(::from),
            hourFrom = if (reminder != null) "De tu recordatorio de basal. Cámbiala si no es la de siempre." else latest?.let(::from),
            hourOfDose = reminder == null && latest != null)
    }

    fun edit(trip: BasalTrip, city: (String) -> TripCity): BasalTripForm = BasalTripForm(TripPlace.of(city(trip.homeZone)),
        TripPlace.of(city(trip.destinationZone)), HistoryEditing.whenText(trip.departureEpochMs, ZoneId.of(trip.homeZone)),
        trip.returnEpochMs?.let { HistoryEditing.whenText(it, ZoneId.of(trip.destinationZone)) }.orEmpty(),
        DoseHistoryText.units(trip.usualUnitsText), BasalReminderTime(trip.usualMinuteOfDay).text,
        outbound = trip.outboundDirection, inbound = trip.returnDirection,
        askOutbound = trip.outboundDirection != null, askInbound = trip.returnDirection != null)

    /** The form with another city of departure: an hour read from a dose on the old clock is no longer known. */
    fun withHome(form: BasalTripForm, home: TripPlace): BasalTripForm =
        if (form.hourOfDose && home.id != form.home.id) form.copy(home = home, hour = "", hourFrom = null, hourOfDose = false)
        else form.copy(home = home)

    /** A search field after typing [text]: the choice stays only while the field still shows it. */
    fun typed(place: TripPlace, text: String): TripPlace = if (place.id != null && text == place.text) place else TripPlace(text)

    /**
     * What «Guardar» amounts to. [stored] is the trip there was: the one being edited, or another one before it, whose
     * changed doses the new ones cannot reach. The basal log must be readable and hold one basal a day in its recent days.
     */
    fun read(form: BasalTripForm, read: BasalLogRead?, stored: BasalTrip?, nowEpochMs: Long): BasalTripChange {
        fun invalid(code: String) = BasalTripChange.Invalid(code)
        val home = form.home.id ?: return invalid(HOME_MISSING)
        val destination = form.destination.id ?: return invalid(DESTINATION_MISSING)
        fun time(text: String, zoneId: String, wrong: String, ambiguous: String): Pair<Long?, String?> {
            val (at, code) = HistoryEditing.instant(text, ZoneId.of(zoneId), null)
            return at to code?.let { if (it == HistoryEditing.TIME_AMBIGUOUS) ambiguous else wrong }
        }
        val (departure, departureCode) = time(form.departure, home, DEPARTURE_INVALID, DEPARTURE_AMBIGUOUS)
        if (departure == null) return invalid(checkNotNull(departureCode))
        val back = if (form.back.isBlank()) null else time(form.back, destination, RETURN_INVALID, RETURN_AMBIGUOUS)
            .let { (at, code) -> at ?: return invalid(checkNotNull(code)) }
        val units = (DecimalInputs.parse(form.units) as? DecimalInput.Valid)?.value?.text ?: return invalid(BasalTripCodes.UNITS_INVALID)
        val hour = BasalReminderTime.parse(form.hour) ?: return invalid(BasalTripCodes.HOUR_INVALID)
        val trip = BasalTrip(home, destination, departure, back, units, hour.minuteOfDay, form.outbound, form.inbound)
        val plan = when (val calculated = BasalTrips.plan(trip)) {
            is BasalTripPlan.Refused -> return invalid(calculated.code)
            is BasalTripPlan.Ready -> calculated
        }
        if (BasalTrips.over(plan, nowEpochMs)) return invalid(OVER)
        val state = (read as? BasalLogRead.Available)?.state ?: return invalid(LOG_UNREADABLE)
        val old = ready(stored)
        // The halves of this trip, or of the last one, are not two basals a day of the person.
        val usual = BasalTripRules.usualDoses(state, old).let { kept ->
            BasalTripRules.usualDoses(state, plan).filter { it in kept }
        }
        if (BasalTripRules.severalOn(usual) != null) return invalid(SEVERAL_A_DAY)
        // Another trip, not this one corrected: the ways of the last one already begun have to be finished first.
        val oldLast = old?.takeIf { BasalTrips.over(it, nowEpochMs) || it.trip.homeZone != home }
            ?.let { listOfNotNull(it.outbound, it.back) }.orEmpty()
            .lastOrNull { leg -> leg.doses.isNotEmpty() && leg.doses.first().atEpochMs <= nowEpochMs }?.doses?.last()
        val first = plan.doses.firstOrNull()
        if (oldLast != null && first != null && first.atEpochMs <= oldLast.atEpochMs) return invalid(BasalTripCodes.OVERLAP)
        // A direction is only kept where it was needed.
        fun declared(leg: BasalTripLeg?) = leg?.direction?.takeIf { leg.zoneSeconds == HALF_DAY_S }
        return BasalTripChange.Trip(trip.copy(outboundDirection = declared(plan.outbound), returnDirection = declared(plan.back)))
    }
}
