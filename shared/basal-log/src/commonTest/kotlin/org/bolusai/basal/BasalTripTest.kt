package org.bolusai.basal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR 0124 with synthetic zones: `Z+5.5` is a fixed offset in hours, and `DST` goes from +1 h to +2 h at [CHANGE]. */
class BasalTripTest {
    private val hour = 3_600_000L
    private val day = 24 * hour

    /** 02:00 of day 100 on the clock of `DST`: that night skips from 02:00 to 03:00. */
    private val change = 100 * day + hour

    private fun offsets(zone: String, at: Long): Int? = when {
        zone == "DST" -> if (at < change) 3_600 else 7_200
        zone == "BACK" -> if (at < change) 7_200 else 3_600
        zone.startsWith("Z") -> (zone.drop(1).toDouble() * 3_600).toInt()
        else -> null
    }

    /** [clock] hours of day [d] on the clock of [zone]. */
    private fun at(zone: String, d: Int, clock: Double) = (d * day + clock * hour).toLong().let { it - offsets(zone, it - offsets(zone, it)!! * 1_000L)!! * 1_000L }

    private fun trip(home: String, destination: String, departure: Long = at(home, 10, 10.0), back: Long? = null,
                     units: String = "20", minute: Int = 20 * 60, out: TripDirection? = null, home2: TripDirection? = null) =
        BasalTrip(home, destination, departure, back, units, minute, out, home2)

    private fun plan(trip: BasalTrip) = BasalTripRules.plan(trip, ::offsets)
    private fun ready(trip: BasalTrip) = plan(trip) as BasalTripPlan.Ready
    private fun code(trip: BasalTrip) = (plan(trip) as BasalTripPlan.Refused).code
    private fun units(leg: BasalTripLeg?) = leg?.doses.orEmpty().map { it.unitsText }

    @Test fun thePublishedExamplesOfTwentyUnits() {
        // New York (-5) to Honolulu (-10): 10 at 20:00 of home, 10 at 20:00 there, 20 the next day.
        val west = ready(trip("Z-5", "Z-10")).outbound
        assertEquals(TripDirection.WEST, west.direction)
        assertEquals(listOf("10", "10", "20"), units(west))
        assertEquals(listOf(at("Z-5", 10, 20.0), at("Z-10", 10, 20.0), at("Z-10", 11, 20.0)), west.doses.map { it.atEpochMs })
        assertEquals(listOf("Z-5", "Z-10", "Z-10"), west.doses.map { it.zoneId })
        // Honolulu to New York: 13 with 5 zones (13.83) and with 6 (13.0 exactly); then 20 at 20:00 there.
        for ((city, gap) in listOf("Z-5" to 19, "Z-4" to 18)) {
            val east = ready(trip("Z-10", city)).outbound
            assertEquals(TripDirection.EAST, east.direction)
            assertEquals(listOf("13", "20"), units(east))
            assertEquals(gap * hour, east.doses[1].atEpochMs - east.doses[0].atEpochMs)
        }
        // Seoul (+9) to Los Angeles across the date line: 11 with 8 zones (-7), the published figure, and 12 with the 7
        // of winter (-8), the month of the example. Sixteen hours later, as published, with 8.
        assertEquals(listOf("11", "20"), units(ready(trip("Z+9", "Z-7")).outbound))
        assertEquals(16 * hour, ready(trip("Z+9", "Z-7")).outbound.doses.let { it[1].atEpochMs - it[0].atEpochMs })
        assertEquals(listOf("12", "20"), units(ready(trip("Z+9", "Z-8")).outbound))
        // Los Angeles to Seoul: 10 and 10, eight hours apart, as published, with 8 zones.
        val toSeoul = ready(trip("Z-7", "Z+9")).outbound
        assertEquals(TripDirection.WEST, toSeoul.direction)
        assertEquals(listOf("10", "10", "20"), units(toSeoul))
        assertEquals(8 * hour, toSeoul.doses[1].atEpochMs - toSeoul.doses[0].atEpochMs)
        assertEquals(at("Z+9", 11, 20.0), toSeoul.doses[1].atEpochMs)
    }

    @Test fun thereAndBackHasItsOwnCalculationEachWay() {
        val plan = ready(trip("Z+1", "Z-5", back = at("Z-5", 20, 18.0)))
        assertEquals(listOf("10", "10", "20"), units(plan.outbound))
        assertEquals(listOf("13", "20"), units(plan.back))
        checkNotNull(plan.back)
        assertEquals("Z-5", plan.back.doses[0].zoneId)
        assertEquals(at("Z-5", 20, 20.0), plan.back.doses[0].atEpochMs)
        assertEquals(at("Z+1", 21, 20.0), plan.back.doses[1].atEpochMs)
        assertEquals("Z+1", plan.back.doses[1].zoneId)
    }

    @Test fun fewerThanFiveZonesChangeNothing() {
        for (zone in listOf("Z+1.5", "Z-3.75", "Z+5.75")) {
            val leg = ready(trip("Z+1", zone)).outbound
            assertEquals(BasalTripUnchanged.FEW_ZONES, leg.unchanged)
            assertEquals(emptyList(), leg.doses)
        }
        assertEquals(TripDirection.WEST, ready(trip("Z+1", "Z-4")).outbound.direction)
        assertEquals(TripDirection.EAST, ready(trip("Z+1", "Z+6")).outbound.direction)
        assertEquals(listOf("10", "10", "20"), units(ready(trip("Z+1", "Z-4")).outbound))
        // A way back does not calculate anything for a basal that never left the hour of home.
        assertNull(ready(trip("Z+1", "Z-2", back = at("Z-2", 30, 10.0))).back)
    }

    @Test fun aTripUnderThreeDaysChangesNothingAndThreeWholeDaysDo() {
        val out = at("Z+1", 10, 10.0)
        val short = ready(trip("Z+1", "Z-5", out, out + 3 * day - 1))
        assertEquals(BasalTripUnchanged.SHORT_TRIP, short.outbound.unchanged)
        assertTrue(short.doses.isEmpty())
        assertNull(short.back)
        assertEquals(5, ready(trip("Z+1", "Z-5", out, out + 3 * day)).doses.size)
        // Half a day away for a short trip needs no direction: nothing changes.
        assertEquals(BasalTripUnchanged.SHORT_TRIP, ready(trip("Z+1", "Z+13", out, out + day)).outbound.unchanged)
    }

    @Test fun exactlyTwelveHoursIsNeverAssumed() {
        assertEquals(BasalTripCodes.OUTBOUND_DIRECTION_NEEDED, code(trip("Z+1", "Z+13")))
        assertEquals(BasalTripCodes.OUTBOUND_DIRECTION_NEEDED, code(trip("Z+13", "Z+1")))
        assertEquals(BasalTripCodes.OUTBOUND_DIRECTION_NEEDED, code(trip("Z+2", "Z-10")))
        assertEquals(listOf("8", "20"), units(ready(trip("Z+1", "Z+13", out = TripDirection.EAST)).outbound))
        assertEquals(listOf("10", "10", "20"), units(ready(trip("Z+1", "Z+13", out = TripDirection.WEST)).outbound))
        val back = at("Z+13", 30, 10.0)
        assertEquals(BasalTripCodes.RETURN_DIRECTION_NEEDED, code(trip("Z+1", "Z+13", back = back, out = TripDirection.EAST)))
        assertEquals(listOf("10", "10", "20"),
            units(ready(trip("Z+1", "Z+13", back = back, out = TripDirection.EAST, home2 = TripDirection.WEST)).back))
        // Any other difference has a shorter way, whatever was declared.
        assertEquals(TripDirection.EAST, ready(trip("Z+1", "Z+12.75", out = TripDirection.WEST)).outbound.direction)
        assertEquals(TripDirection.WEST, ready(trip("Z+1", "Z+13.75", out = TripDirection.EAST)).outbound.direction)
    }

    @Test fun zonesOfHalfAndQuarterHoursAreNotRounded() {
        // 20 × (0.9 − 5.5/24) = 13.41; 24 × (0.9 − 5.75/24) = 15.85.
        val india = ready(trip("Z+0", "Z+5.5")).outbound
        assertEquals(19_800, india.zoneSeconds)
        assertEquals(listOf("13", "20"), units(india))
        assertEquals(listOf("15", "24"), units(ready(trip("Z+0", "Z+5.75", units = "24")).outbound))
    }

    @Test fun everyChangedDoseRoundsDown() {
        assertEquals(listOf("10", "10", "21"), units(ready(trip("Z+1", "Z-5", units = "21")).outbound))
        assertEquals(listOf("10", "10", "21.5"), units(ready(trip("Z+1", "Z-5", units = "21.5")).outbound))
        // 21.5 × 0.65 = 13.975.
        assertEquals(listOf("13", "21.5"), units(ready(trip("Z-5", "Z+1", units = "21.5")).outbound))
        // An exact whole number stays: 20 × (0.9 − 6/24) = 13, never 12 for a rounding of the machine.
        for (usual in 1L..200L) for (zones in 5..12) {
            val milliDays = usual * (216L - 10L * zones)
            assertEquals(milliDays / 240, BasalTripRules.eastUnits(usual * 1_000, zones * 3_600), "$usual U, $zones")
            assertTrue(BasalTripRules.halfUnits(usual * 1_000) * 2 <= usual)
        }
    }

    @Test fun aDoseThatRoundsToZeroIsRefusedAndNeverSaidAsZeroUnits() {
        assertEquals(BasalTripCodes.DOSE_ROUNDS_TO_ZERO, code(trip("Z+1", "Z-5", units = "1.5")))
        assertEquals(BasalTripCodes.DOSE_ROUNDS_TO_ZERO, code(trip("Z-5", "Z+1", units = "1.5")))
        assertEquals(listOf("1", "1", "2"), units(ready(trip("Z+1", "Z-5", units = "2")).outbound))
    }

    @Test fun whatIsMissingOrWrongIsRefusedWithItsCause() {
        for (units in listOf("", "0", "abc", "20,5", "-4", "1e3", "20.0")) assertEquals(BasalTripCodes.UNITS_INVALID, code(trip("Z+1", "Z-5", units = units)))
        assertEquals(BasalTripCodes.HOUR_INVALID, code(trip("Z+1", "Z-5", minute = 1_440)))
        assertEquals(BasalTripCodes.HOUR_INVALID, code(trip("Z+1", "Z-5", minute = -1)))
        assertEquals(BasalTripCodes.UNKNOWN_ZONE, code(trip("Z+1", "Nowhere")))
        assertEquals(BasalTripCodes.UNKNOWN_ZONE, code(trip("Nowhere", "Z+1", departure = 0)))
        assertEquals(BasalTripCodes.SAME_ZONE, code(trip("Z+1", "Z+1")))
        val out = at("Z+1", 10, 10.0)
        assertEquals(BasalTripCodes.RETURN_BEFORE_DEPARTURE, code(trip("Z+1", "Z-5", out, out)))
        assertEquals(BasalTripCodes.RETURN_BEFORE_DEPARTURE, code(trip("Z+1", "Z-5", out, out - day)))
    }

    @Test fun theFirstChangedDoseIsTheOneDueAtOrAfterTheDeparture() {
        assertEquals(at("Z+1", 10, 20.0), ready(trip("Z+1", "Z-5", at("Z+1", 10, 20.0))).doses.first().atEpochMs)
        assertEquals(at("Z+1", 11, 20.0), ready(trip("Z+1", "Z-5", at("Z+1", 10, 20.0) + 60_000)).doses.first().atEpochMs)
    }

    @Test fun theDifferenceIsTheOneOfTheFirstDoseAndNotOfToday() {
        // DST to Z-4: 5 hours before the change of time and 6 after it.
        fun zones(d: Int) = ready(trip("DST", "Z-4", at("DST", d, 10.0))).outbound.zoneSeconds / 3_600
        assertEquals(5, zones(90))
        assertEquals(6, zones(110))
        // Z-3: 4 before, no change; 5 after it, a change.
        assertEquals(BasalTripUnchanged.FEW_ZONES, ready(trip("DST", "Z-3", at("DST", 90, 10.0))).outbound.unchanged)
        assertNull(ready(trip("DST", "Z-3", at("DST", 110, 10.0))).outbound.unchanged)
    }

    @Test fun aWayBackUnderFiveZonesLeavesTheHourOfTheDestination() {
        // Out with 5 zones in summer, back with 4 in winter.
        val plan = ready(trip("BACK", "Z-3", at("BACK", 90, 10.0), at("Z-3", 110, 10.0)))
        assertEquals(3, plan.outbound.doses.size)
        assertEquals(BasalTripUnchanged.FEW_ZONES, plan.back?.unchanged)
        assertNull(BasalTripRules.overAt(plan, ::offsets))
        val later = BasalTripRules.next(plan, at("Z-3", 120, 12.0), ::offsets)!!
        assertEquals("Z-3" to "20", later.zoneId to later.unitsText)
        // The other way about: out with 4, nothing changed, so the 5 of the way back change nothing either.
        val still = ready(trip("DST", "Z-3", at("DST", 90, 10.0), at("Z-3", 110, 10.0)))
        assertTrue(still.doses.isEmpty())
        assertNull(still.back)
        assertEquals("DST", BasalTripRules.next(still, at("DST", 105, 12.0), ::offsets)!!.zoneId)
    }

    @Test fun anHourTheClockSkipsOrRepeatsGivesOneInstant() {
        // 02:30 does not exist that night in DST: half an hour after the change, 03:30.
        assertEquals(change + hour / 2, BasalTripRules.nextAt("DST", 150, change - 6 * hour, true, ::offsets))
        // BACK goes from 03:00 to 02:00: 02:30 happens twice, the first one counts and the second is not another dose.
        val first = change - hour / 2
        assertEquals(first, BasalTripRules.nextAt("BACK", 150, change - 6 * hour, true, ::offsets))
        assertEquals(first + day + hour, BasalTripRules.nextAt("BACK", 150, first, false, ::offsets))
    }

    @Test fun neverTwoUsualDosesTogetherAndNeverMoreThanTheUsualDoseBetweenTwoOfThem() {
        val zones = (-12..14).map { "Z$it" } + listOf("Z5.5", "Z-3.5", "Z12.75", "DST", "BACK")
        for (home in zones) for (destination in zones) for (minute in listOf(0, 150, 720, 1_320, 1_439)) for (direction in TripDirection.entries) {
            val out = 99 * day + 7 * hour
            val plan = plan(trip(home, destination, out, out + 3 * day, "20", minute, direction, direction)) as? BasalTripPlan.Ready ?: continue
            var last: TripDose? = null
            var changed = 0L
            var due = BasalTripRules.next(plan, out - 3 * day, ::offsets)
            repeat(14) {
                val dose = checkNotNull(due)
                last?.let { before ->
                    val gap = dose.atEpochMs - before.atEpochMs
                    val where = "$home $destination $minute $direction"
                    if (dose.kind == TripDoseKind.USUAL && before.kind == TripDoseKind.USUAL) assertTrue(gap in 23 * hour..25 * hour, where)
                    // A changed dose follows the usual one of the day before, and both halves are at most the usual dose.
                    if (dose.kind != TripDoseKind.USUAL && before.kind == TripDoseKind.USUAL) {
                        assertTrue(gap in 23 * hour..25 * hour, where)
                        changed = 0
                    }
                    if (dose.kind != TripDoseKind.USUAL) changed += dose.unitsText.toLong()
                    assertTrue(changed <= 20, where)
                    // Coming from the east dose, the units never pass the share of the day they cover.
                    if (before.kind == TripDoseKind.REDUCED) assertTrue(before.unitsText.toLong() * day <= 20 * gap, where)
                }
                last = dose
                due = BasalTripRules.next(plan, dose.atEpochMs, ::offsets)
            }
        }
    }

    @Test fun theDoseOfThePlanTakesThePlaceOfTheUsualOne() {
        val plan = ready(trip("Z+1", "Z-5", back = at("Z-5", 20, 18.0)))
        fun around(at: Long) = BasalTripRules.around(plan, at, ::offsets).let { (a, b) -> a?.unitsText to b?.unitsText }
        assertEquals("20" to "20", around(at("Z+1", 9, 12.0)))
        assertEquals("20" to "10", around(at("Z+1", 9, 20.0)))
        assertEquals("10" to "10", around(at("Z+1", 10, 20.0)))
        assertEquals("10" to "20", around(at("Z-5", 10, 20.0)))
        assertEquals("20" to "20", around(at("Z-5", 11, 21.0)))
        assertEquals("20" to "13", around(at("Z-5", 20, 12.0)))
        assertEquals("13" to "20", around(at("Z-5", 20, 20.5)))
        assertFalse(BasalTripRules.started(plan, at("Z+1", 9, 19.9), ::offsets))
        assertTrue(BasalTripRules.started(plan, at("Z+1", 9, 20.0), ::offsets))
        assertEquals(at("Z+1", 22, 20.0), BasalTripRules.overAt(plan, ::offsets))
        assertNull(BasalTripRules.overAt(ready(trip("Z+1", "Z-5")), ::offsets))
        val near = ready(trip("Z+1", "Z+0", back = at("Z+0", 20, 10.0)))
        assertEquals(at("Z+0", 20, 10.0), BasalTripRules.overAt(near, ::offsets))
        assertFalse(BasalTripRules.started(near, near.trip.departureEpochMs - 1, ::offsets))
        assertTrue(BasalTripRules.started(near, near.trip.departureEpochMs, ::offsets))
    }

    private fun note(id: String, at: Long, units: String, date: String = "2026-01-01") =
        BasalEvent.Dose(id, at, "test", units, at, date)

    @Test fun whatWasNotedGoesNextToTheNearestDoseAndADifferenceIsSaid() {
        val plan = ready(trip("Z+1", "Z-5"))
        val (first, second) = plan.doses
        // The whole dose taken the morning of the departure instead of the half.
        val early = note("a", first.atEpochMs - 7 * hour, "20")
        val yesterday = note("y", first.atEpochMs - day, "20")
        val half = note("b", second.atEpochMs + hour / 2, "10")
        val noted = BasalTripRules.noted(plan, listOf(half, yesterday, early))
        assertEquals(mapOf(first to listOf(early), second to listOf(half)), noted)
        assertTrue(BasalTripRules.differs(first, noted.getValue(first)))
        assertFalse(BasalTripRules.differs(second, noted.getValue(second)))
        assertFalse(BasalTripRules.differs(second, emptyList()))
        assertTrue(BasalTripRules.differs(second, listOf(half, half.copy(eventId = "c"))))
        // It is said from the day before until the usual dose is due again, also when the second half is due.
        assertEquals(first, BasalTripRules.differing(plan, early.takenAtEpochMs, listOf(early)))
        assertEquals(first, BasalTripRules.differing(plan, second.atEpochMs, listOf(early)))
        assertNull(BasalTripRules.differing(plan, plan.doses[2].atEpochMs, listOf(early)))
        assertNull(BasalTripRules.differing(plan, second.atEpochMs, listOf(yesterday, half)))
    }

    @Test fun theUsualDoseNeverComesFromAChangedOneAndTwoADayAreSeen() {
        val plan = ready(trip("Z+1", "Z-5"))
        val doses = listOf(note("y", plan.doses[0].atEpochMs - day, "20", "2026-01-10"),
            note("a", plan.doses[0].atEpochMs, "10", "2026-01-11"), note("b", plan.doses[1].atEpochMs, "10", "2026-01-11"))
        val state = BasalLogState(doses, emptyList(), emptyList())
        assertEquals(listOf("y"), BasalTripRules.usualDoses(state, plan).map { it.eventId })
        assertNull(BasalTripRules.severalOn(BasalTripRules.usualDoses(state, plan)))
        assertEquals("2026-01-11", BasalTripRules.severalOn(BasalTripRules.usualDoses(state, null)))
        // Only the last three days with a dose are recent.
        val old = listOf("01", "01", "02", "03", "04").mapIndexed { i, d -> note("o$i", i * day, "20", "2026-01-$d") }
        assertNull(BasalTripRules.severalOn(old))
        assertEquals("2026-01-01", BasalTripRules.severalOn(old.dropLast(1)))
    }

    @Test fun theRuleIsACandidate() {
        assertFalse(BasalTripRules.USABLE_FOR_TREATMENT)
        assertEquals("candidate_rule_not_treatment_authority", BasalTripRules.STATUS)
    }
}
