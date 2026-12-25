package org.bolusai.next.zone

import org.bolusai.profile.CompareZones
import org.bolusai.profile.ProfileGateState
import org.bolusai.profile.ZoneComparison
import org.bolusai.profile.ZoneOffsets
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId

/** The offsets of the phone's own time zone database, read as the calculation reads the saved zone (`ZoneId.of`). */
internal object AndroidZoneOffsets : ZoneOffsets {
    override fun secondsAt(id: String, atEpochMs: Long): Int? = try {
        ZoneId.of(id).rules.getOffset(Instant.ofEpochMilli(atEpochMs)).totalSeconds
    } catch (_: DateTimeException) {
        null
    }
}

/**
 * The zone of the phone against the zone the segments follow (ADR 0120). It reads no store: the settings are the state
 * the activity already holds in memory, and the zone of the phone is the process default, which Android updates in
 * every running process when the zone changes.
 */
internal object PhoneZone {
    fun id(): String = ZoneId.systemDefault().id

    fun compare(state: ProfileGateState?, atEpochMs: Long, phoneId: String = id()): ZoneComparison =
        CompareZones.at(atEpochMs, (state as? ProfileGateState.Evaluated)?.latest?.content?.timeZone, phoneId, AndroidZoneOffsets)
}
