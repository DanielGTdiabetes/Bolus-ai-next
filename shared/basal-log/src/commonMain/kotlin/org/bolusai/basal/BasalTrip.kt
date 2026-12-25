package org.bolusai.basal

/**
 * The basal of a trip to another time zone (ADR 0124). The rule and its only figures are the ones the owner approved,
 * from doi 10.1186/2251-6581-12-59 (expert opinion, with glargine as its example):
 *
 * - fewer than 5 zones, or a trip of less than 3 days: the usual dose at the usual hour of home;
 * - west, 5 zones or more: half the usual dose at the usual hour of home, half at the same clock hour of the
 *   destination, and from the next day the usual dose at that hour of the destination;
 * - east, 5 zones or more: once, the usual dose × (0.9 − zones / 24) at the usual hour of home, and then the usual dose
 *   at the same clock hour of the destination.
 *
 * It is a calculation the person reads: it notes nothing and no other rule reads it. Pure: the clock is a parameter and
 * the time zone database a function that gives the seconds east of UTC, or null for a zone it does not know.
 */
object BasalTripRules {
    const val RULE_VERSION: String = "basal_trip.single_change.pmc7962589.candidate.v1"
    const val STATUS: String = "candidate_rule_not_treatment_authority"
    const val USABLE_FOR_TREATMENT: Boolean = false

    /** Zones from which the basal changes, and the length of a trip from which it does (departure to return). */
    const val MIN_ZONES: Int = 5
    const val MIN_TRIP_DAYS: Int = 3

    /** Days with doses looked at to know that the basal is once a day: the days of «Estado basal». Not a clinical figure. */
    const val RECENT_DAYS: Int = BasalStatusRules.STATUS_DAYS

    private const val HOUR_S = 3_600
    private const val DAY_S = 24 * HOUR_S
    private const val DAY_MS = DAY_S * 1_000L

    /** 0.9 of a day in seconds, so `0.9 − zones / 24` is exact in whole numbers. */
    private const val NINE_TENTHS_OF_DAY_S = 77_760L

    private val UNITS = Regex("^(0|[1-9][0-9]{0,5})(\\.[0-9]{0,2}[1-9])?$")

    /** Thousandths of a unit of a canonical text, or null when it is not one or is zero. */
    internal fun milliUnits(text: String): Long? {
        if (!UNITS.matches(text)) return null
        val (whole, fraction) = text.split('.').let { it[0] to it.getOrElse(1) { "" } }
        return (whole.toLong() * 1_000 + fraction.padEnd(3, '0').toLong()).takeIf { it > 0 }
    }

    /** Half the usual dose, rounded down to whole units. */
    fun halfUnits(usualMilliUnits: Long): Long = usualMilliUnits / 2_000

    /** The single dose of an eastward leg, rounded down to whole units. [zoneSeconds] is at most half a day. */
    fun eastUnits(usualMilliUnits: Long, zoneSeconds: Int): Long =
        usualMilliUnits * (NINE_TENTHS_OF_DAY_S - zoneSeconds) / (DAY_S * 1_000L)

    /** Seconds from the clock of [from] to the clock of [to] by the shorter way round: east is positive. */
    private fun shift(from: Int, to: Int): Int {
        var seconds = to - from
        while (seconds > DAY_S / 2) seconds -= DAY_S
        while (seconds < -DAY_S / 2) seconds += DAY_S
        return seconds
    }

    fun plan(trip: BasalTrip, offsets: (String, Long) -> Int?): BasalTripPlan {
        fun refused(code: String) = BasalTripPlan.Refused(code)
        val usual = milliUnits(trip.usualUnitsText) ?: return refused(BasalTripCodes.UNITS_INVALID)
        if (trip.usualMinuteOfDay !in 0 until 24 * 60) return refused(BasalTripCodes.HOUR_INVALID)
        if (offsets(trip.homeZone, trip.departureEpochMs) == null || offsets(trip.destinationZone, trip.departureEpochMs) == null) {
            return refused(BasalTripCodes.UNKNOWN_ZONE)
        }
        if (trip.homeZone == trip.destinationZone) return refused(BasalTripCodes.SAME_ZONE)
        val back = trip.returnEpochMs
        if (back != null && back <= trip.departureEpochMs) return refused(BasalTripCodes.RETURN_BEFORE_DEPARTURE)
        val short = back != null && back - trip.departureEpochMs < MIN_TRIP_DAYS * DAY_MS

        /** One way, from [from] to [to], or the code of its refusal. */
        fun leg(from: String, to: String, startEpochMs: Long, declared: TripDirection?, ambiguous: String): Pair<BasalTripLeg?, String?> {
            val first = nextAt(from, trip.usualMinuteOfDay, startEpochMs, true, offsets) ?: return null to BasalTripCodes.UNKNOWN_ZONE
            val seconds = shift(offsets(from, first) ?: return null to BasalTripCodes.UNKNOWN_ZONE,
                offsets(to, first) ?: return null to BasalTripCodes.UNKNOWN_ZONE)
            val size = if (seconds < 0) -seconds else seconds
            if (short) return BasalTripLeg(from, to, size, null, BasalTripUnchanged.SHORT_TRIP, emptyList()) to null
            if (size < MIN_ZONES * HOUR_S) return BasalTripLeg(from, to, size, null, BasalTripUnchanged.FEW_ZONES, emptyList()) to null
            // Half a day is as far one way as the other: the person says which, it is never assumed.
            val direction = if (size == DAY_S / 2) declared ?: return null to ambiguous
            else if (seconds > 0) TripDirection.EAST else TripDirection.WEST
            val second = nextAt(to, trip.usualMinuteOfDay, first, false, offsets) ?: return null to BasalTripCodes.UNKNOWN_ZONE
            val doses = if (direction == TripDirection.EAST) {
                val once = eastUnits(usual, size)
                if (once <= 0) return null to BasalTripCodes.DOSE_ROUNDS_TO_ZERO
                listOf(TripDose(first, once.toString(), from, to, TripDoseKind.REDUCED),
                    TripDose(second, trip.usualUnitsText, to, from, TripDoseKind.USUAL))
            } else {
                val half = halfUnits(usual)
                if (half <= 0) return null to BasalTripCodes.DOSE_ROUNDS_TO_ZERO
                val third = nextAt(to, trip.usualMinuteOfDay, second, false, offsets) ?: return null to BasalTripCodes.UNKNOWN_ZONE
                listOf(TripDose(first, half.toString(), from, to, TripDoseKind.HALF),
                    TripDose(second, half.toString(), to, from, TripDoseKind.HALF),
                    TripDose(third, trip.usualUnitsText, to, from, TripDoseKind.USUAL))
            }
            return BasalTripLeg(from, to, size, direction, null, doses) to null
        }

        val (out, outRefused) = leg(trip.homeZone, trip.destinationZone, trip.departureEpochMs, trip.outboundDirection,
            BasalTripCodes.OUTBOUND_DIRECTION_NEEDED)
        if (out == null) return refused(checkNotNull(outRefused))
        // A basal that never left the hour of home has nothing to bring back.
        if (back == null || out.unchanged != null) return BasalTripPlan.Ready(trip, out, null)
        val (home, homeRefused) = leg(trip.destinationZone, trip.homeZone, back, trip.returnDirection,
            BasalTripCodes.RETURN_DIRECTION_NEEDED)
        if (home == null) return refused(checkNotNull(homeRefused))
        if (home.doses.isNotEmpty() && home.doses.first().atEpochMs <= out.doses.last().atEpochMs) return refused(BasalTripCodes.OVERLAP)
        return BasalTripPlan.Ready(trip, out, home)
    }

    /**
     * The first instant from [fromEpochMs] on, itself only when [inclusive], at which the clock of [zone] shows
     * [minuteOfDay]. An hour the clock skips is taken later by what it skips, and one it repeats, the first time.
     */
    fun nextAt(zone: String, minuteOfDay: Int, fromEpochMs: Long, inclusive: Boolean, offsets: (String, Long) -> Int?): Long? {
        val local = fromEpochMs + (offsets(zone, fromEpochMs) ?: return null) * 1_000L
        for (day in local.floorDiv(DAY_MS) - 1..local.floorDiv(DAY_MS) + 3) {
            val wall = day * DAY_MS + minuteOfDay * 60_000L
            val before = wall - (offsets(zone, wall - DAY_MS) ?: return null) * 1_000L
            val after = wall - (offsets(zone, wall + DAY_MS) ?: return null) * 1_000L
            fun shows(at: Long) = offsets(zone, at)?.let { at + it * 1_000L == wall } == true
            val at = if (shows(before) || !shows(after)) before else after
            if (at > fromEpochMs || (inclusive && at == fromEpochMs)) return at
        }
        return null
    }

    /** The first dose due after [afterEpochMs], the ones of the plan and the usual ones around them. */
    fun next(plan: BasalTripPlan.Ready, afterEpochMs: Long, offsets: (String, Long) -> Int?): TripDose? {
        val doses = plan.doses
        val last = doses.lastOrNull { it.atEpochMs <= afterEpochMs }
        val planned = doses.firstOrNull { it.atEpochMs > afterEpochMs }
        // Between two doses of the same way nothing else is due.
        if (last != null && last.kind != TripDoseKind.USUAL) return planned
        val zone = last?.zoneId ?: plan.trip.homeZone
        val other = last?.otherZoneId ?: plan.trip.destinationZone
        val usual = nextAt(zone, plan.trip.usualMinuteOfDay, afterEpochMs, false, offsets) ?: return planned
        // At the same instant the dose of the plan takes the place of the usual one: never both.
        return if (planned != null && planned.atEpochMs <= usual) planned
        else TripDose(usual, plan.trip.usualUnitsText, zone, other, TripDoseKind.USUAL)
    }

    /** The last dose due up to [nowEpochMs] and the next one after it. */
    fun around(plan: BasalTripPlan.Ready, nowEpochMs: Long, offsets: (String, Long) -> Int?): Pair<TripDose?, TripDose?> {
        var latest: TripDose? = null
        var due = next(plan, nowEpochMs - 2 * DAY_MS, offsets)
        while (due != null && due.atEpochMs <= nowEpochMs) {
            latest = due
            due = next(plan, due.atEpochMs, offsets)
        }
        return latest to due
    }

    /**
     * Whether the trip already decides the basal at [nowEpochMs]: from the last usual dose before the first one of the
     * plan, or from the departure when nothing changes.
     */
    fun started(plan: BasalTripPlan.Ready, nowEpochMs: Long, offsets: (String, Long) -> Int?): Boolean {
        val first = plan.doses.firstOrNull() ?: return nowEpochMs >= plan.trip.departureEpochMs
        val due = next(plan, nowEpochMs, offsets) ?: return true
        return due.atEpochMs >= first.atEpochMs
    }

    /**
     * The instant from which the trip is over, or null while nothing says so: a trip without return, or one that leaves
     * the basal at the hour of the destination, lasts until the person changes or cancels it.
     */
    fun overAt(plan: BasalTripPlan.Ready, offsets: (String, Long) -> Int?): Long? {
        val back = plan.trip.returnEpochMs ?: return null
        if (plan.outbound.unchanged != null) return back
        val last = plan.back?.doses?.lastOrNull() ?: return null
        return nextAt(last.zoneId, plan.trip.usualMinuteOfDay, last.atEpochMs, false, offsets)
    }

    /**
     * The doses noted that fall on each dose of the plan: the nearest one, up to half a day away. Only a way of placing
     * them side by side; it changes no dose.
     */
    fun noted(plan: BasalTripPlan.Ready, doses: List<BasalEvent.Dose>): Map<TripDose, List<BasalEvent.Dose>> {
        val placed = LinkedHashMap<TripDose, MutableList<BasalEvent.Dose>>()
        for (dose in doses.sortedBy { it.takenAtEpochMs }) {
            fun distance(due: TripDose) = (due.atEpochMs - dose.takenAtEpochMs).let { if (it < 0) -it else it }
            val due = plan.doses.minWithOrNull(compareBy<TripDose> { distance(it) }.thenByDescending { it.atEpochMs })
            if (due != null && distance(due) <= DAY_MS / 2) placed.getOrPut(due) { mutableListOf() } += dose
        }
        return placed
    }

    /** Whether what was noted for [due] is not what the plan had there. Nothing noted is not a difference. */
    fun differs(due: TripDose, noted: List<BasalEvent.Dose>): Boolean = noted.isNotEmpty() &&
        noted.sumOf { milliUnits(it.unitsText) ?: 0L } != milliUnits(due.unitsText)

    /**
     * While a way is being made, the first of its doses whose notes are not what the plan had there. The plan does not
     * take it into account, so whoever names the next dose has to say so instead.
     */
    fun differing(plan: BasalTripPlan.Ready, nowEpochMs: Long, doses: List<BasalEvent.Dose>): TripDose? {
        val placed = noted(plan, doses)
        return listOfNotNull(plan.outbound, plan.back).filter { leg ->
            leg.doses.isNotEmpty() && nowEpochMs >= leg.doses.first().atEpochMs - DAY_MS && nowEpochMs < leg.doses.last().atEpochMs
        }.flatMap { it.doses }.firstOrNull { differs(it, placed[it].orEmpty()) }
    }

    /** The doses of [state] that are not one changed by [plan]: what the person usually takes can be read from them. */
    fun usualDoses(state: BasalLogState, plan: BasalTripPlan.Ready?): List<BasalEvent.Dose> {
        val changed = plan?.let { noted(it, state.doses) }.orEmpty().filterKeys { it.kind != TripDoseKind.USUAL }
            .values.flatten().map { it.eventId }.toSet()
        return state.doses.filterNot { it.eventId in changed }
    }

    /** A recent day with more than one dose among [doses], the latest one, or null: the rule is for a basal once a day. */
    fun severalOn(doses: List<BasalEvent.Dose>): String? = doses.groupBy { it.effectiveDate }.entries
        .sortedByDescending { it.key }.take(RECENT_DAYS).firstOrNull { it.value.size > 1 }?.key
}

object BasalTripCodes {
    const val UNITS_INVALID = "basal_trip.usual_dose_missing_or_invalid"
    const val HOUR_INVALID = "basal_trip.usual_hour_missing_or_invalid"
    const val UNKNOWN_ZONE = "basal_trip.unknown_zone"
    const val SAME_ZONE = "basal_trip.same_zone"
    const val RETURN_BEFORE_DEPARTURE = "basal_trip.return_before_departure"
    const val OUTBOUND_DIRECTION_NEEDED = "basal_trip.outbound_direction_needed"
    const val RETURN_DIRECTION_NEEDED = "basal_trip.return_direction_needed"
    const val DOSE_ROUNDS_TO_ZERO = "basal_trip.dose_rounds_to_zero"
    const val OVERLAP = "basal_trip.changed_doses_overlap"
}

enum class TripDirection { EAST, WEST }

/**
 * A trip as the person declared it. [usualMinuteOfDay] is the usual hour of the basal on the clock of [homeZone]. The
 * directions are only declared, and only used, when the difference is exactly 12 hours.
 */
data class BasalTrip(
    val homeZone: String,
    val destinationZone: String,
    val departureEpochMs: Long,
    /** The departure of the way back, or null when it is not known: the trip then counts as long. */
    val returnEpochMs: Long?,
    val usualUnitsText: String,
    val usualMinuteOfDay: Int,
    val outboundDirection: TripDirection? = null,
    val returnDirection: TripDirection? = null,
)

enum class TripDoseKind { HALF, REDUCED, USUAL }

/** One dose due at [atEpochMs], when the clock of [zoneId] shows the usual hour. The last one of a way repeats every day. */
data class TripDose(val atEpochMs: Long, val unitsText: String, val zoneId: String, val otherZoneId: String, val kind: TripDoseKind)

/** Why a way does not change the basal, which then stays at the hour of the zone it leaves from. */
enum class BasalTripUnchanged { SHORT_TRIP, FEW_ZONES }

/** One way: [zoneSeconds] is the difference of the clocks, always positive, at its first dose. */
data class BasalTripLeg(val fromZone: String, val toZone: String, val zoneSeconds: Int, val direction: TripDirection?,
                        val unchanged: BasalTripUnchanged?, val doses: List<TripDose>)

sealed interface BasalTripPlan {
    /** [back] is null without a return and when the way out left the basal at the hour of home. */
    data class Ready(val trip: BasalTrip, val outbound: BasalTripLeg, val back: BasalTripLeg?) : BasalTripPlan {
        val doses: List<TripDose> get() = outbound.doses + back?.doses.orEmpty()
    }

    data class Refused(val code: String) : BasalTripPlan
}
