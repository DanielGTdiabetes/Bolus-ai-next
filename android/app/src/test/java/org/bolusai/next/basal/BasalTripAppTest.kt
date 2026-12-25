package org.bolusai.next.basal

import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalLogState
import org.bolusai.basal.BasalReminderTime
import org.bolusai.basal.BasalTrip
import org.bolusai.basal.BasalTripCodes
import org.bolusai.basal.BasalTripPlan
import org.bolusai.basal.BasalTripRules
import org.bolusai.basal.BasalTripUnchanged
import org.bolusai.basal.TripDirection
import org.bolusai.next.zone.AndroidZoneOffsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** ADR 0124 with the time zone database of the platform: the published trips, the form, the texts and the notices. */
class BasalTripAppTest {
    private fun at(zone: String, text: String) = LocalDateTime.parse(text).atZone(ZoneId.of(zone)).toInstant().toEpochMilli()

    private val madrid = "Europe/Madrid"
    private val newYork = "America/New_York"
    private val names = mapOf(madrid to "Madrid", newYork to "Nueva York", "Atlantic/Canary" to "Canarias",
        "America/Sao_Paulo" to "São Paulo", "Pacific/Auckland" to "Auckland")
    private fun city(id: String) = names[id] ?: TripCitySearch.fromId(id)

    private fun trip(home: String, destination: String, departure: String, back: String? = null, units: String = "20",
                     minute: Int = 22 * 60, out: TripDirection? = null, inbound: TripDirection? = null) =
        BasalTrip(home, destination, at(home, departure), back?.let { at(destination, it) }, units, minute, out, inbound)

    private fun ready(trip: BasalTrip) = BasalTrips.plan(trip) as BasalTripPlan.Ready
    private fun units(plan: BasalTripPlan.Ready) = plan.doses.map { it.unitsText }

    private fun dose(id: String, zone: String, text: String, units: String = "20") = at(zone, text).let {
        BasalEvent.Dose(id, it, "test", units, it, text.take(10))
    }

    private fun log(vararg doses: BasalEvent.Dose) = BasalLogRead.Available(BasalLogState(doses.toList(), emptyList(), emptyList()))

    private val christmas = trip(madrid, newYork, "2026-12-26T10:00", "2027-01-04T18:00")

    @Test fun thePublishedTripsWithTheRealZones() {
        fun one(home: String, destination: String, day: String) = units(ready(trip(home, destination, "${day}T10:00", minute = 20 * 60)))
        assertEquals(listOf("10", "10", "20"), one(newYork, "Pacific/Honolulu", "2026-01-20"))
        assertEquals(listOf("13", "20"), one("Pacific/Honolulu", newYork, "2026-01-20"))
        assertEquals(listOf("13", "20"), one("Pacific/Honolulu", newYork, "2026-07-20"))
        // The article says 8 zones and 11 U for a trip in February; the clocks are 8 apart in summer and 7 in February.
        assertEquals(listOf("11", "20"), one("Asia/Seoul", "America/Los_Angeles", "2026-07-20"))
        assertEquals(listOf("12", "20"), one("Asia/Seoul", "America/Los_Angeles", "2026-02-01"))
        assertEquals(listOf("10", "10", "20"), one("America/Los_Angeles", "Asia/Seoul", "2026-02-01"))
    }

    @Test fun madridToNewYorkAndBack() {
        val plan = ready(christmas)
        assertEquals(listOf("10", "10", "20", "13", "20"), units(plan))
        assertEquals(listOf(at(madrid, "2026-12-26T22:00"), at(newYork, "2026-12-26T22:00"), at(newYork, "2026-12-27T22:00"),
            at(newYork, "2027-01-04T22:00"), at(madrid, "2027-01-05T22:00")), plan.doses.map { it.atEpochMs })
    }

    @Test fun theClocksThatCountAreTheOnesOfTheTrip() {
        // Three weeks of March with 5 hours instead of 6.
        assertEquals(5 * 3_600, ready(trip(madrid, newYork, "2027-03-20T10:00")).outbound.zoneSeconds)
        assertEquals(6 * 3_600, ready(trip(madrid, newYork, "2027-04-20T10:00")).outbound.zoneSeconds)
        // São Paulo: 5 in summer, 4 in winter. A way back with 4 leaves the basal at the hour of São Paulo.
        val mixed = ready(trip(madrid, "America/Sao_Paulo", "2026-09-20T10:00", "2026-11-20T10:00"))
        assertEquals(listOf("10", "10", "20"), units(mixed))
        assertEquals(BasalTripUnchanged.FEW_ZONES, mixed.back?.unchanged)
        assertFalse(BasalTrips.over(mixed, at(madrid, "2027-06-01T10:00")))
        // Madrid and Auckland are exactly 12 hours apart in the northern winter and 10 in summer.
        assertEquals(BasalTripPlan.Refused(BasalTripCodes.OUTBOUND_DIRECTION_NEEDED), BasalTrips.plan(trip(madrid, "Pacific/Auckland", "2026-12-26T10:00")))
        assertEquals(TripDirection.EAST, ready(trip(madrid, "Pacific/Auckland", "2026-07-26T10:00")).outbound.direction)
    }

    @Test fun theNextHourOfTheClockIsTheOneOfThePlatform() {
        for (zone in listOf(madrid, newYork, "Australia/Lord_Howe", "Asia/Kolkata", "Pacific/Chatham", "America/St_Johns", "Africa/Casablanca")) {
            var day = LocalDate.parse("2026-01-01")
            while (day.year == 2026) {
                for (minute in listOf(0, 45, 90, 150, 180, 1_320, 1_439)) {
                    val expected = day.atTime(minute / 60, minute % 60).atZone(ZoneId.of(zone)).toInstant().toEpochMilli()
                    assertEquals("$zone $day $minute", expected,
                        BasalTripRules.nextAt(zone, minute, expected, true, AndroidZoneOffsets::secondsAt))
                }
                day = day.plusDays(1)
            }
        }
    }

    private val phone = TripCity(madrid, "Madrid", "España")
    private fun form(departure: String = "26/12/2026 10:00", back: String = "04/01/2027 18:00", units: String = "20", hour: String = "22:00") =
        BasalTripForm(TripPlace.of(phone), TripPlace("Nueva York (Estados Unidos)", newYork), departure, back, units, hour)
    private val now = at(madrid, "2026-12-25T12:00")
    private fun read(form: BasalTripForm, basal: BasalLogRead? = log(), stored: BasalTrip? = null, at: Long = now) =
        BasalTripEditing.read(form, basal, stored, at)

    @Test fun theFormReadsEachHourOnItsOwnClock() {
        assertEquals(BasalTripChange.Trip(christmas), read(form()))
        assertEquals(BasalTripChange.Trip(christmas.copy(returnEpochMs = null)), read(form(back = "  ")))
        assertEquals(BasalTripChange.Trip(christmas.copy(usualUnitsText = "20.5")), read(form(units = "20,5")))
    }

    @Test fun whatIsMissingWrongOrUnknownSavesNothingAndSaysWhy() {
        fun code(form: BasalTripForm, basal: BasalLogRead? = log(), stored: BasalTrip? = null, at: Long = now) =
            (read(form, basal, stored, at) as BasalTripChange.Invalid).code
        assertEquals(BasalTripEditing.HOME_MISSING, code(form().copy(home = TripPlace("Madr"))))
        assertEquals(BasalTripEditing.DESTINATION_MISSING, code(form().copy(destination = TripPlace("Nueva York (Estados Unidos)"))))
        for (text in listOf("", "26/12/2026", "31/02/2027 10:00")) assertEquals(BasalTripEditing.DEPARTURE_INVALID, code(form(departure = text)))
        assertEquals(BasalTripEditing.DEPARTURE_AMBIGUOUS, code(form(departure = "28/03/2027 02:30", back = "")))
        assertEquals(BasalTripEditing.RETURN_INVALID, code(form(back = "4 enero")))
        assertEquals(BasalTripEditing.RETURN_AMBIGUOUS, code(form(back = "14/03/2027 02:30")))
        assertEquals(BasalTripCodes.RETURN_BEFORE_DEPARTURE, code(form(back = "25/12/2026 10:00")))
        for (units in listOf("", "0", "veinte", "20 U", "1.000")) assertEquals(BasalTripCodes.UNITS_INVALID, code(form(units = units)))
        for (hour in listOf("", "25:00", "22")) assertEquals(BasalTripCodes.HOUR_INVALID, code(form(hour = hour)))
        assertEquals(BasalTripCodes.DOSE_ROUNDS_TO_ZERO, code(form(units = "1")))
        assertEquals(BasalTripEditing.OVER, code(form(), at = at(madrid, "2027-02-01T10:00")))
        assertEquals(BasalTripEditing.LOG_UNREADABLE, code(form(), BasalLogRead.Failed("basal_log.read_failed")))
        assertEquals(BasalTripEditing.LOG_UNREADABLE, code(form(), null))
        val twice = log(dose("a", madrid, "2026-12-24T09:00", "10"), dose("b", madrid, "2026-12-24T21:00", "10"))
        assertEquals(BasalTripEditing.SEVERAL_A_DAY, code(form(), twice))
        for (code in listOf(BasalTripEditing.HOME_MISSING, BasalTripEditing.SEVERAL_A_DAY, BasalTripEditing.OVER, BasalTripCodes.UNKNOWN_ZONE,
            BasalTripCodes.OVERLAP, BasalTripCodes.DOSE_ROUNDS_TO_ZERO)) assertFalse(code, BasalTripText.refused(code).startsWith("No se puede calcular"))
    }

    @Test fun theDirectionIsAskedOnlyAtTwelveHoursAndKeptOnlyThere() {
        val auckland = form(back = "").copy(destination = TripPlace("Auckland", "Pacific/Auckland"))
        assertEquals(BasalTripChange.Invalid(BasalTripCodes.OUTBOUND_DIRECTION_NEEDED), read(auckland))
        assertEquals(TripDirection.WEST, (read(auckland.copy(outbound = TripDirection.WEST)) as BasalTripChange.Trip).trip.outboundDirection)
        assertNull((read(form().copy(outbound = TripDirection.EAST)) as BasalTripChange.Trip).trip.outboundDirection)
    }

    @Test fun theUsualDoseAndHourAreOnlyProposedFromWhatThePersonHas() {
        val blank = BasalTripEditing.new(phone, log(), null, null)
        assertEquals("" to "", blank.units to blank.hour)
        assertNull(blank.unitsFrom)
        assertEquals("" to "", blank.departure to blank.destination.text)
        val fromLog = BasalTripEditing.new(phone, log(dose("a", madrid, "2026-12-24T22:07", "18.5")), null, null)
        assertEquals("18,5" to "22:07", fromLog.units to fromLog.hour)
        assertEquals("De la basal anotada el 24/12/2026 22:07. Cámbiala si no es la de siempre.", fromLog.unitsFrom)
        val reminded = BasalTripEditing.new(phone, log(dose("a", madrid, "2026-12-24T22:07")), BasalReminderTime(1_290), null)
        assertEquals("21:30", reminded.hour)
        assertEquals("De tu recordatorio de basal. Cámbiala si no es la de siempre.", reminded.hourFrom)
        assertEquals("", BasalTripEditing.new(phone, BasalLogRead.Failed("x"), null, null).units)
        // From another city the hour read on the clock of Madrid is not known; the one of the reminder stays.
        val lisbon = TripPlace("Lisboa", "Europe/Lisbon")
        assertEquals("" to "18,5", BasalTripEditing.withHome(fromLog, lisbon).let { it.hour to it.units })
        assertEquals("21:30", BasalTripEditing.withHome(reminded, lisbon).hour)
    }

    @Test fun theReducedDosesOfATripAreNeverTheUsualOne() {
        val plan = ready(christmas.copy(returnEpochMs = null))
        val halves = log(dose("y", madrid, "2026-12-25T22:00"), dose("a", madrid, "2026-12-26T22:05", "10"), dose("b", newYork, "2026-12-26T22:00", "10"))
        assertEquals("20", BasalTripEditing.new(phone, halves, null, plan.trip).units)
        // Adding the date of the way back while away: both halves of the same day are the trip, not two basals a day.
        val away = at(newYork, "2026-12-28T10:00")
        assertEquals(BasalTripChange.Trip(christmas), read(form(), halves, plan.trip, away))
    }

    @Test fun aTripWhoseChangedDosesMeetTheOnesOfTheLastOneIsRefused() {
        val after = at(madrid, "2027-01-07T10:00")
        val again = form(departure = "05/01/2027 20:00", back = "")
        assertEquals(BasalTripChange.Invalid(BasalTripCodes.OVERLAP), read(again, log(), christmas, after))
        assertTrue(read(again.copy(departure = "06/01/2027 20:00"), log(), christmas, after) is BasalTripChange.Trip)
    }

    @Test fun goingOnToAThirdCityWaitsForTheDosesOfTheFirstFlight() {
        // The first half was already due in Madrid: a flight on from New York that same night would mix both plans.
        fun onwards(departure: String) = form(departure = departure, back = "")
            .copy(home = TripPlace("Nueva York", newYork), destination = TripPlace("Tokio", "Asia/Tokyo"))
        val night = at(newYork, "2026-12-26T18:00")
        assertEquals(BasalTripChange.Invalid(BasalTripCodes.OVERLAP), read(onwards("26/12/2026 20:00"), log(), christmas, night))
        assertTrue(read(onwards("28/12/2026 10:00"), log(), christmas, night) is BasalTripChange.Trip)
        // A flight of this same trip that leaves later is only corrected.
        assertTrue(read(form(departure = "27/12/2026 10:00"), log(), christmas, night) is BasalTripChange.Trip)
    }

    @Test fun editingShowsTheTripAsItWasTyped() {
        val form = BasalTripEditing.edit(christmas) { TripCity(it, city(it), null) }
        assertEquals(listOf("26/12/2026 10:00", "04/01/2027 18:00", "20", "22:00"), listOf(form.departure, form.back, form.units, form.hour))
        assertEquals(BasalTripChange.Trip(christmas), read(form))
        // The choice is dropped with the first letter changed.
        assertNull(BasalTripEditing.typed(form.destination, "Nueva").id)
        assertEquals(newYork, BasalTripEditing.typed(form.destination, form.destination.text).id)
    }

    private fun view(trip: BasalTrip, at: Long, vararg doses: BasalEvent.Dose, reminder: Boolean = false) =
        BasalTripText.view(ready(trip), at, doses.toList(), reminder, ::city)

    @Test fun theCardSaysEachDoseWithBothClocks() {
        val view = view(christmas, at(madrid, "2026-12-26T09:00"), dose("y", madrid, "2026-12-25T22:03"), reminder = true)
        assertEquals("Madrid → Nueva York · sales hoy 10:00, hora de Madrid · vuelves lun 04/01 18:00, hora de Nueva York", view.route)
        assertEquals(listOf("Ida, hacia el oeste · 6 h de diferencia", "Vuelta, hacia el este · 6 h de diferencia"), view.ways.map { it.heading })
        assertEquals(listOf("Hoy 22:00, hora de Madrid: 10 U" to "16:00 en Nueva York",
            "Hoy 22:00, hora de Nueva York: 10 U" to "04:00 del dom 27/12 en Madrid",
            "Mañana 22:00, hora de Nueva York: 20 U, y así cada día" to "04:00 del lun 28/12 en Madrid"),
            view.ways[0].rows.map { it.line to it.other })
        assertEquals(listOf("Lun 04/01 22:00, hora de Nueva York: 13 U" to "04:00 del mar 05/01 en Madrid",
            "Mar 05/01 22:00, hora de Madrid: 20 U, y así cada día" to "16:00 en Nueva York"), view.ways[1].rows.map { it.line to it.other })
        assertEquals("Última basal anotada: 20 U, ayer 22:03, hora de Madrid.", view.latest)
        assertEquals("Si anotas la primera mitad, el recordatorio de basal puede no avisarte de la segunda.", view.reminder)
        assertTrue(view.ways.flatMap { it.rows }.all { it.noted == null })
    }

    @Test fun aNotedDoseIsShownNextToThePlanAndNeverChangesIt() {
        val early = dose("e", madrid, "2026-12-26T08:00")
        // 20 U the morning of the departure, fourteen hours before: nearer to the dose of the evening before.
        assertEquals("Última basal anotada: 20 U, hoy 08:00, hora de Madrid.", view(christmas, at(madrid, "2026-12-26T09:00"), early).latest)
        val whole = dose("w", madrid, "2026-12-26T21:00")
        val view = view(christmas, at(madrid, "2026-12-26T23:00"), whole)
        assertEquals("Anotada: 20 U, hoy 21:00. El plan contaba con 10 U: no lo descuenta ni se recalcula.", view.ways[0].rows[0].noted)
        assertTrue(view.ways[0].rows[0].differs)
        assertEquals("Hoy 22:00, hora de Nueva York: 10 U", view.ways[0].rows[1].line)
        assertNull(view.latest)
        val right = view(christmas, at(madrid, "2026-12-26T23:00"), dose("h", madrid, "2026-12-26T22:05", "10"))
        assertEquals("Anotada: 10 U, hoy 22:05", right.ways[0].rows[0].noted)
        assertFalse(right.ways[0].rows[0].differs)
        assertEquals("Sin anotar", view(christmas, at(madrid, "2026-12-26T23:00")).ways[0].rows[0].noted)
        assertNull(BasalTripText.view(ready(christmas), at(madrid, "2026-12-26T23:00"), null, false, ::city).ways[0].rows[0].noted)
    }

    @Test fun whileAwayTheDoseOfEveryDayIsTheOneOfTheDestination() {
        val away = view(christmas, at(newYork, "2026-12-30T12:00"))
        assertEquals(listOf("Vuelta, hacia el este · 6 h de diferencia"), away.ways.map { it.heading })
        assertEquals("Ahora, 20 U cada día a las 22:00, hora de Nueva York (04:00 del jue 31/12 en Madrid).", away.now)
        assertEquals(null, view(christmas, at(newYork, "2027-01-04T12:00")).now)
    }

    @Test fun aTripThatChangesNothingSaysSoAndWhy() {
        val canary = view(trip(madrid, "Atlantic/Canary", "2026-12-26T10:00"), now)
        assertEquals("Ida · 1 h de diferencia", canary.ways.single().heading)
        assertEquals(listOf("Sin cambios: 20 U cada día a las 22:00, hora de Madrid (21:00 en Canarias).", "Son menos de 5 horas de diferencia."),
            canary.ways.single().unchanged)
        assertEquals("El viaje dura menos de 3 días.",
            view(trip(madrid, newYork, "2026-12-26T10:00", "2026-12-28T10:00"), now).ways.single().unchanged[1])
        val saoPaulo = view(trip(madrid, "America/Sao_Paulo", "2026-09-20T10:00", "2026-11-20T10:00"), at(madrid, "2026-11-19T10:00"))
        assertEquals(listOf("Sin cambios: 20 U cada día a las 22:00, hora de São Paulo (02:00 del sáb 21/11 en Madrid).",
            "Son menos de 5 horas de diferencia.", "Next no tiene una regla para pasarla a la hora de Madrid."), saoPaulo.ways.single().unchanged)
        assertEquals("5 h 30 min", BasalTripText.hours(19_800))
    }

    private fun reminder(trip: BasalTrip?, at: Long, vararg doses: BasalEvent.Dose) =
        BasalTripNoticeText.reminder(BasalTrips.at(BasalTripRead.Available(trip), at), at, log(*doses), ::city)

    @Test fun theReminderNeverAsksForTheWholeDoseWhenThePlanHasHalf() {
        val last = dose("y", madrid, "2026-12-25T22:00")
        val usual = "¿Te has puesto la basal de hoy? Última anotada: 20 U."
        assertEquals(usual, reminder(null, at(madrid, "2026-12-26T22:00"), last))
        assertEquals(usual, reminder(christmas, at(madrid, "2026-12-25T21:00"), last))
        // A reminder a little before the hour already says that the next one is half.
        val before = reminder(christmas, at(madrid, "2026-12-26T21:30"), last)
        assertEquals("¿Te has puesto la basal de hoy? Según tu viaje: 10 U, sáb 26/12 22:00, hora de Madrid (16:00 en Nueva York). Es un cálculo.", before)
        assertEquals("¿Te has puesto la basal de hoy? Según tu viaje: 10 U, sáb 26/12 22:00, hora de Madrid (16:00 en Nueva York). " +
            "Después: 10 U, sáb 26/12 22:00, hora de Nueva York (04:00 del dom 27/12 en Madrid). Es un cálculo.",
            reminder(christmas, at(madrid, "2026-12-26T22:10"), last))
        // The whole dose already noted: no other amount is named.
        assertEquals("¿Te has puesto la basal de hoy? Lo que has anotado no es lo que decía el plan de tu viaje: míralo en Basal.",
            reminder(christmas, at(newYork, "2026-12-26T22:00"), dose("w", madrid, "2026-12-26T22:00")))
        // A log that cannot be read could hold a dose already taken: no amount either.
        val unread = BasalTripNoticeText.reminder(BasalTrips.at(BasalTripRead.Available(christmas), at(madrid, "2026-12-26T22:10")),
            at(madrid, "2026-12-26T22:10"), BasalLogRead.Failed("x"), ::city)
        assertEquals("¿Te has puesto la basal de hoy? No se puede leer lo que has anotado: mira el plan de tu viaje en Basal.", unread)
        // The reduced dose of the way back is never offered as the last one.
        val home = reminder(christmas, at(madrid, "2027-01-05T22:10"), dose("r", newYork, "2027-01-04T22:00", "13"))
        assertTrue(home, home.contains("Según tu viaje: 20 U, mar 05/01 22:00, hora de Madrid"))
        assertEquals("¿Te has puesto la basal de hoy? Última anotada: 20 U.",
            reminder(christmas, at(madrid, "2027-01-06T22:00"), dose("n", madrid, "2027-01-05T22:00")))
    }

    @Test fun aShortTripKeepsTheHourOfHomeInTheReminder() {
        val short = trip(madrid, newYork, "2026-12-26T10:00", "2026-12-28T10:00")
        assertTrue(reminder(short, at(newYork, "2026-12-26T22:00")).contains("Según tu viaje: 20 U, sáb 26/12 22:00, hora de Madrid (16:00 en Nueva York)."))
    }

    @Test fun withoutAPlanTheReminderNamesNoAmount() {
        val basal = log(dose("h", madrid, "2026-12-26T22:00", "10"))
        for (unknown in listOf(BasalTripNow.Unknown("basal_trip.read_failed", false), BasalTripNow.Unknown(BasalTripCodes.UNKNOWN_ZONE, true))) {
            val text = BasalTripNoticeText.reminder(unknown, now, basal, ::city)
            assertTrue(text, text.contains(unknown.code) && text.endsWith("míralo en Basal.") && !text.contains(" U"))
        }
        assertEquals(BasalTripNow.Unknown("x", false), BasalTrips.at(BasalTripRead.Failed("x"), now))
        assertEquals(BasalTripNow.None, BasalTrips.at(BasalTripRead.Available(null), now))
        assertEquals(BasalTripNow.None, BasalTrips.at(BasalTripRead.Available(christmas), at(madrid, "2027-01-07T10:00")))
    }

    @Test fun aCityIsFoundWithoutAccentsByItsNameOrItsCountry() {
        val cities = listOf(TripCity(newYork, "Nueva York", "Estados Unidos"), TripCity("America/Los_Angeles", "Los Ángeles", "Estados Unidos"),
            TripCity("Asia/Seoul", "Seúl", "Corea del Sur"), TripCity("Asia/Singapore", "Singapur", "Singapur"))
        fun ids(typed: String) = TripCitySearch.find(cities, typed).map { it.id }
        assertEquals(listOf(newYork), ids("nueva y"))
        assertEquals(listOf("Asia/Seoul"), ids("SEUL"))
        assertEquals(listOf("America/Los_Angeles", newYork), ids("estados"))
        assertEquals(listOf(newYork), ids("new york"))
        assertEquals(emptyList<String>(), ids("s"))
        assertEquals("Singapur", cities[3].label)
        assertEquals("Nueva York (Estados Unidos)", cities[0].label)
        assertEquals("Buenos Aires", TripCitySearch.fromId("America/Argentina/Buenos_Aires"))
    }

    @Test fun noTextNamesTheProjectOrOffersTheDoseAsATreatment() {
        val texts = BasalTripText.HOW + listOf(BasalTripText.NOTHING_NOTED, BasalTripText.NO_CITY, BasalTripNoticeText.ZONE_NOTICE)
        for (word in listOf("bolus_ai", "Legacy", "Hermes", "Techne", "ponte")) assertTrue(word, texts.none { it.contains(word, ignoreCase = true) })
        assertTrue(BasalTripText.HOW.last().contains("ninguno de Toujeo"))
    }
}
