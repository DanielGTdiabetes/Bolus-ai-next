package org.bolusai.basal

/**
 * One stay of the phone in a time zone (ADR 0123), as observed: the zone was first seen at [firstSeenEpochMs], and the
 * zone before it was last seen at [previousLastSeenEpochMs]. The change happened somewhere between both checks; when
 * exactly is not known and is never assumed. The first stay of the record has no zone before it.
 */
data class PhoneZoneStay(val zoneId: String, val firstSeenEpochMs: Long, val previousLastSeenEpochMs: Long?)

/**
 * Which nights of the past can be read with the clock of the zone in use now (ADR 0123). A night is 00:00 to 06:00 of
 * the zone of now; it only counts when the phone was, during all of it, in a zone with that same clock. Pure: the time
 * zone database comes as a function that gives the seconds east of UTC, or null for a zone it does not know.
 */
object BasalNightZones {
    const val RULE_VERSION: String = "basal_nights.same_zone_clock.v1"

    /** Every time zone changes its offset on a quarter of an hour. A technical step, not a clinical figure. */
    private const val STEP_MS = 15 * 60_000L

    /** The stay to add when [zoneId] is seen at [atEpochMs], or null when the phone is where it was. */
    fun observed(last: PhoneZoneStay?, lastCheckEpochMs: Long?, zoneId: String, atEpochMs: Long): PhoneZoneStay? = when {
        last == null -> PhoneZoneStay(zoneId, atEpochMs, null)
        last.zoneId == zoneId -> null
        else -> PhoneZoneStay(zoneId, atEpochMs, requireNotNull(lastCheckEpochMs))
    }

    /**
     * Whether the night from [fromEpochMs] to [toEpochMs], both of [zoneId], counts. [stays] are the ones recorded, in
     * order. Each one may have lasted from the last check in the zone before it to the first check in the zone after
     * it, so a night that touches a change is in both. Before the first stay nothing was recorded and no change can be
     * seen: that time belongs to the first zone. After the last one the phone is taken to be in the last recorded zone,
     * so a change not recorded yet, or that could not be recorded, leaves out the nights since then as well.
     */
    fun counts(fromEpochMs: Long, toEpochMs: Long, zoneId: String, stays: List<PhoneZoneStay>,
               offsets: (String, Long) -> Int?): Boolean {
        for (i in stays.indices) {
            val stay = stays[i]
            // Two checks out of order (the clock of the phone was moved back) span the time between them all the same.
            val from = stay.previousLastSeenEpochMs?.let { minOf(it, stay.firstSeenEpochMs) } ?: Long.MIN_VALUE
            val to = stays.getOrNull(i + 1)?.let { maxOf(it.firstSeenEpochMs, it.previousLastSeenEpochMs ?: it.firstSeenEpochMs) }
                ?: Long.MAX_VALUE
            if (from <= toEpochMs && to >= fromEpochMs && !sameClock(stay.zoneId, zoneId, fromEpochMs, toEpochMs, offsets)) {
                return false
            }
        }
        return true
    }

    /** Two zones show the same time from [from] to [to]. A zone the platform does not know is only equal to itself. */
    private fun sameClock(a: String, b: String, from: Long, to: Long, offsets: (String, Long) -> Int?): Boolean {
        if (a == b) return true
        var at = from
        while (true) {
            val seconds = offsets(a, at) ?: return false
            if (seconds != offsets(b, at)) return false
            if (at >= to) return true
            at = minOf(at + STEP_MS, to)
        }
    }
}
