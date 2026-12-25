package org.bolusai.profile

/** Time zone database of the platform, seen from here: what a zone is worth at one instant. */
fun interface ZoneOffsets {
    /** Seconds east of UTC of [id] at [atEpochMs], or null when the platform does not know the zone. */
    fun secondsAt(id: String, atEpochMs: Long): Int?
}

/** A known zone at one instant: its offset and its wall-clock minute of the day (0 to 1439). */
data class ZoneClock(val id: String, val offsetSeconds: Int, val minuteOfDay: Int)

/**
 * The zone saved in the settings, whose hours choose the segments, against the zone of the phone, whose hours the
 * screens show (ADR 0120). Presentation only: it never enters a calculation.
 */
sealed interface ZoneComparison {
    /** Both clocks show the same hour now, whatever the zones are called. */
    data class Same(val saved: ZoneClock, val phone: ZoneClock) : ZoneComparison

    /** The clocks differ now, so the hours on screen are not the ones the segments follow. */
    data class Different(val saved: ZoneClock, val phone: ZoneClock) : ZoneComparison {
        /** How far the clock of the saved zone is ahead of the phone's; negative when it is behind. */
        val savedAheadSeconds: Int get() = saved.offsetSeconds - phone.offsetSeconds
        val pair: ZonePair get() = ZonePair(saved.id, phone.id)
    }

    /** The comparison cannot be made, with its stable cause. It is never read as [Same]. */
    data class Unknown(val cause: String) : ZoneComparison
}

object CompareZones {
    /** The causes the calculation already gives for a saved zone it cannot use, kept word for word. */
    const val UNAVAILABLE = "profile.time_zone.unavailable"
    const val NOT_CONFIGURED = "profile.time_zone.not_configured"
    const val UNRECOGNIZED = "profile.time_zone.unrecognized"
    const val PHONE_UNRECOGNIZED = "phone.time_zone.unrecognized"

    /**
     * Two zones differ when their offsets differ at [atEpochMs]: Europe/Madrid and Europe/Paris never do, Europe/Madrid
     * and Atlantic/Canary always do, and two zones that change to summer time on different days do only in between.
     * [saved] is null while the settings are not read, missing or unreadable.
     */
    fun at(atEpochMs: Long, saved: Setting<ProfileTimeZone>?, phoneId: String, offsets: ZoneOffsets): ZoneComparison {
        val savedId = when (saved) {
            null -> return ZoneComparison.Unknown(UNAVAILABLE)
            Setting.NotConfigured -> return ZoneComparison.Unknown(NOT_CONFIGURED)
            is Setting.Declared -> saved.value.id
        }
        val savedClock = clock(savedId, atEpochMs, offsets) ?: return ZoneComparison.Unknown(UNRECOGNIZED)
        val phoneClock = clock(phoneId, atEpochMs, offsets) ?: return ZoneComparison.Unknown(PHONE_UNRECOGNIZED)
        return if (savedClock.offsetSeconds == phoneClock.offsetSeconds) ZoneComparison.Same(savedClock, phoneClock)
        else ZoneComparison.Different(savedClock, phoneClock)
    }

    private fun clock(id: String, atEpochMs: Long, offsets: ZoneOffsets): ZoneClock? {
        val seconds = offsets.secondsAt(id, atEpochMs) ?: return null
        val localMinutes = (atEpochMs + seconds * MS_PER_SECOND).floorDiv(MS_PER_MINUTE)
        return ZoneClock(id, seconds, localMinutes.mod(MINUTES_PER_DAY))
    }

    private const val MS_PER_SECOND = 1_000L
    private const val MS_PER_MINUTE = 60_000L
    private const val MINUTES_PER_DAY = 1_440
}

/** The two zones of a difference already said, by identifier. */
data class ZonePair(val savedId: String, val phoneId: String)

/** What one check of the zones does with its notice (ADR 0120). `said` is what is remembered from then on. */
sealed interface ZoneNoticeStep {
    /** Say [difference] now; [said] ends with its pair. */
    data class Notify(val difference: ZoneComparison.Different, val said: List<ZonePair>) : ZoneNoticeStep

    /** A notice still on screen is no longer about the zones of now: it goes, and nothing is said. */
    data class Withdraw(val said: List<ZonePair>) : ZoneNoticeStep

    /** The difference of now is the last one said, or it is unknown: nothing is shown, withdrawn or forgotten. */
    data object Keep : ZoneNoticeStep
}

object ZoneNoticeRule {
    /**
     * At most one notice per pair of zones until the clocks agree again, when every pair is forgotten. [said] holds the
     * pairs already said, the last one shown at the end. An unknown comparison changes nothing.
     */
    fun decide(comparison: ZoneComparison, said: List<ZonePair>): ZoneNoticeStep = when (comparison) {
        is ZoneComparison.Unknown -> ZoneNoticeStep.Keep
        is ZoneComparison.Same -> ZoneNoticeStep.Withdraw(emptyList())
        is ZoneComparison.Different -> when (comparison.pair) {
            said.lastOrNull() -> ZoneNoticeStep.Keep
            in said -> ZoneNoticeStep.Withdraw(said - comparison.pair + comparison.pair)
            else -> ZoneNoticeStep.Notify(comparison, said + comparison.pair)
        }
    }
}
