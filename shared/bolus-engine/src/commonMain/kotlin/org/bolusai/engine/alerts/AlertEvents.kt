package org.bolusai.engine.alerts

import org.bolusai.engine.safety.BolusSafetyRules

/**
 * What the answer to a notice silences, and until when (ADR 0122; it takes in ADR 0114). Owner decision of 2026-12-25; it
 * is not a rule of bolus_ai, whose alerts ([CandidateGlucoseAlerts]) keep their thresholds and their parity vectors.
 * Every figure is one the owner approved or the project already had. [VALIDATION] stays pending.
 */
public object AlertEventRules {
    public const val ID: String = "alert-events-v1"
    public const val VALIDATION: String = "pending"
    public const val DECISION: String = "owner-2026-12-25"

    /** «30 min»: silence for the whole event. Also the longest time without readings an answer outlives. */
    public const val PAUSE_MINUTES: Int = CandidateGlucoseAlertRules.SNOOZE_MINUTES

    /** Level 2 hypoglycaemia, below 54 mg/dL. Source: ADA Standards of Care 2026, §6, table 6.4 (ADR 0087). */
    public const val LEVEL_2_BELOW_MGDL: Int = BolusSafetyRules.HYPO_LEVEL_2_BELOW_MGDL

    /** «Still low»: level 1 hypoglycaemia, below 70 mg/dL. Same source (ADR 0087). */
    public const val STILL_LOW_BELOW_MGDL: Int = BolusSafetyRules.HYPO_LEVEL_1_BELOW_MGDL

    /** The rule of 15: look again 15 minutes later. Source: ADA 2026 §6; SEEN 2020 (ADR 0087). */
    public const val RECHECK_MINUTES: Int = BolusSafetyRules.HYPO_RECHECK_MINUTES

    /** An answered low is over after [RECOVERED_MINUTES] at or above this, without falling. */
    public const val RECOVERED_AT_OR_ABOVE_MGDL: Int = CandidateGlucoseAlertRules.RECOVERY_AT_OR_ABOVE_MGDL
    public const val RECOVERED_MINUTES: Int = 15

    /** An answered high is over after [HIGH_CLEAR_MINUTES] in a row below this. */
    public const val HIGH_BELOW_MGDL: Int = CandidateGlucoseAlertRules.HIGH_AT_OR_ABOVE_MGDL
    public const val HIGH_CLEAR_MINUTES: Int = 30

    /** The age at which the alerts themselves call a reading stale; a stale reading never notifies again. */
    public const val FRESH_UP_TO_MINUTES: Double = CandidateGlucoseAlertRules.STALE_AFTER_MINUTES
}

/** Why an answered risk of hypoglycaemia is out again. The platform writes the words. */
public enum class AlertAgainReason(public val code: String) {
    /** A new reading below 54 mg/dL, whatever button was pressed, also inside «30 min». */
    BELOW_LEVEL_2("alert_events.below_54"),

    /** 15 minutes after «Entendido» or «Descartar», still below 70 mg/dL and without having risen. */
    STILL_LOW("alert_events.still_low"),

    /** It had recovered and is below 70 mg/dL again. */
    FELL_AGAIN("alert_events.fell_again"),
}

/** The notices of one low, from less to more serious: an answer to one never silences a more serious one. */
public enum class LowLevel(public val code: String) {
    RAPID_DROP("rapid_drop"),
    /** The earlier warning with exercise (ADR 0115). */
    EARLY("early"),
    LOW("low"),
}

/** The button pressed on a low and what is needed to know when its silence ends. */
public data class LowAnswer(
    public val action: AlertAction,
    public val atEpochMs: Long,
    /** The most serious notice the answer covers. */
    public val level: LowLevel,
    /** The last reading known at the button; null when there was none in force. */
    public val seen: AlertReading?,
    /** The start and the value of the 15 minutes being watched: first those of the button. */
    public val checkAtEpochMs: Long,
    public val checkMgDl: Int?,
    /** Whether it has been at 80 mg/dL or more, without falling, since the button. */
    public val recovered: Boolean = false,
    /** The first reading of the current stretch at 80 mg/dL or more without falling. */
    public val steadySinceEpochMs: Long? = null,
)

/** What is remembered of the lows. The default is «nothing answered»: forgetting it always sounds. */
public data class LowEvent(
    /** The last reading taken into account. */
    public val latest: AlertReading? = null,
    public val answer: LowAnswer? = null,
    /** When the notice below 54 mg/dL was used; cleared by a reading of 54 or more. */
    public val level2AtEpochMs: Long? = null,
    /** The most serious notice that has sounded and waits for an answer. */
    public val sounded: LowLevel? = null,
)

/** The button pressed on a high. */
public data class HighAnswer(public val action: AlertAction, public val atEpochMs: Long)

/** What is remembered of the current high: a rise, a sustained high and the review after a meal are one event. */
public data class HighEvent(
    public val latestAtEpochMs: Long? = null,
    public val answer: HighAnswer? = null,
    /** When this high last sounded, whichever of its notices it was; null when no high is in course. */
    public val notifiedAtEpochMs: Long? = null,
    /** The first reading of the current stretch below 180 mg/dL. */
    public val belowSinceEpochMs: Long? = null,
)

public data class AlertEventState(public val low: LowEvent = LowEvent(), public val high: HighEvent = HighEvent())

/**
 * One evaluation. [AlertCycle.notify] is the one episode that sounds now, if any; [again] says why when it had been
 * answered; [silent] is one to show without sound.
 */
public data class AlertEventCycle(
    public val cycle: AlertCycle,
    public val state: AlertEventState,
    public val again: AlertAgainReason?,
    public val silent: AlertEpisode?,
    public val ruleSetId: String = AlertEventRules.ID,
) {
    /** The alerts are informative: they never become an input of a dose. */
    public val usableForTreatment: Boolean get() = false
}

/** The episodes after a button, with what is remembered of the event. */
public data class AlertEventAnswer(public val episodes: List<AlertEpisode>, public val state: AlertEventState)

/**
 * The events behind the episodes (ADR 0122). [CandidateGlucoseAlerts] says what a reading shows, unchanged; this decides
 * what of it sounds. An answer belongs to the event, not to the episode that was on screen, so an episode that closes and
 * opens again does not lose it. Pure and deterministic.
 *
 * Whatever cannot be told ends the silence, never extends it: no remembered state, a clock moved back or more than
 * [AlertEventRules.PAUSE_MINUTES] without readings.
 */
public object AlertEvents {
    public fun cycle(
        state: AlertEventState,
        episodes: List<AlertEpisode>,
        preferences: AlertPreferences,
        input: AlertInput,
        localSecondOfDay: Int,
        newId: () -> String,
    ): AlertEventCycle {
        if (!preferences.enabled) return AlertEventCycle(
            CandidateGlucoseAlerts.cycle(episodes, preferences, input, localSecondOfDay, newId), AlertEventState(), null, null)
        CandidateGlucoseAlerts.check(episodes, localSecondOfDay)
        val now = input.nowEpochMs
        val placed = episodes.map { inTime(it, now) }
        val before = placed.associateBy { it.fingerprint }
        val seen = CandidateGlucoseAlerts.observe(placed, input, newId)
        val rows = seen.rows
        // The rules were evaluated: there is a reading and they do not call it stale.
        val hasData = seen.snapshot.dataAgeMinutes.let { it != null && it <= AlertEventRules.FRESH_UP_TO_MINUTES }
        val readings = (input.glucose as? AlertGlucose.Readings)?.readings.orEmpty()
            .filter { it.measuredAtEpochMs <= now }.sortedBy { it.measuredAtEpochMs }
        val answeredBefore = state.low.answer != null
        var low = advanceLow(state.low, readings, now, hasData, input.raisedLowAtOrBelowMgDl)
        var high = advanceHigh(state.high, readings, now, hasData)

        fun seenKind(kind: AlertKind) = rows.any { it.kind == kind && it.fingerprint in seen.observed }
        val hypoSeen = seenKind(AlertKind.HYPO_RISK)
        var again: AlertAgainReason? = null
        val fresh = readings.lastOrNull()?.takeIf { isFresh(it, now) }
        if (hypoSeen && fresh != null) {
            low.answer?.let { answer ->
                val (reason, watched) = watch(answer, low.level2AtEpochMs, fresh, now)
                again = reason
                low = low.copy(answer = if (reason == null) watched else null,
                    level2AtEpochMs = if (reason == AlertAgainReason.BELOW_LEVEL_2) now else low.level2AtEpochMs)
            }
        }

        val paused = paused(low.answer?.action, low.answer?.atEpochMs, now) || paused(high.answer?.action, high.answer?.atEpochMs, now)
        for (i in rows.indices) {
            val row = rows[i]
            val observed = row.fingerprint in seen.observed
            rows[i] = when (row.kind) {
                AlertKind.HYPO_RISK -> hypo(row, before[row.fingerprint], observed, hasData, low, again != null,
                    seenKind(AlertKind.HYPO_RECOVERY), paused, now)
                AlertKind.RAPID_DROP -> settled(row, observed, hasData, low.answer?.action, low.answer?.atEpochMs, now)
                AlertKind.SUSTAINED_HIGH, AlertKind.POSTMEAL_HIGH, AlertKind.RAPID_RISE ->
                    settled(row, observed, hasData, high.answer?.action, high.answer?.atEpochMs, now)
                // A new low ends the notice that said it had risen, so the recovery of this low is a new one.
                AlertKind.HYPO_RECOVERY -> if (hypoSeen) resolved(row, now) else row
                AlertKind.DATA_QUALITY -> if (observed) row else resolved(row, now)
            }
        }
        if (rows.none { it.kind == AlertKind.HYPO_RISK && isOpen(it) }) low = low.copy(sounded = null)

        val visible = CandidateGlucoseAlerts.listActive(rows, now, seen.touched)
        var loud: AlertEpisode? = null
        var silent: AlertEpisode? = null
        for (row in visible) {
            if (!CandidateGlucoseAlerts.isDue(row, preferences, now, localSecondOfDay)) continue
            when (voice(row, visible, hasData, answeredBefore || low.answer != null, high, preferences, now)) {
                Voice.LOUD -> if (loud == null) loud = row
                Voice.SILENT -> if (silent == null) silent = row
                Voice.NONE -> Unit
            }
        }
        fun shown(row: AlertEpisode, at: Long): AlertEpisode {
            val shown = row.copy(status = AlertStatus.NOTIFIED, lastNotifiedAtEpochMs = at, updatedAtEpochMs = now)
            rows[rows.indexOfFirst { it.id == row.id }] = shown
            return shown
        }
        silent = silent?.let { shown(it, if (it.kind in HIGHS) high.notifiedAtEpochMs ?: now else now) }
        loud = loud?.let { shown(it, now) }
        loud?.let {
            if (it.kind == AlertKind.HYPO_RISK) low = low.copy(sounded = maxOf(level(it), low.sounded ?: level(it)))
            if (it.kind in HIGHS) high = high.copy(notifiedAtEpochMs = now,
                belowSinceEpochMs = if (high.notifiedAtEpochMs == null) null else high.belowSinceEpochMs)
        }
        return AlertEventCycle(AlertCycle(rows.toList(), seen.snapshot, loud), AlertEventState(low, high),
            again.takeIf { loud?.kind == AlertKind.HYPO_RISK }, silent)
    }

    /**
     * A button. On a notice of a low or of a high it answers the whole event: every notice of it that is not more serious.
     * On a recovery or on the state of the readings it is [CandidateGlucoseAlerts.act], for that episode only. Pressing
     * again replaces the answer.
     */
    public fun act(state: AlertEventState, episodes: List<AlertEpisode>, episodeId: String, action: AlertAction,
                   nowEpochMs: Long): AlertEventAnswer {
        val after = CandidateGlucoseAlerts.act(episodes, episodeId, action, nowEpochMs)
        val row = episodes.first { it.id == episodeId }
        if (!row.status.active) return AlertEventAnswer(after, state)
        return when (row.kind) {
            AlertKind.HYPO_RISK, AlertKind.RAPID_DROP -> {
                val level = if (row.kind == AlertKind.HYPO_RISK) maxOf(level(row), state.low.sounded ?: level(row)) else level(row)
                val current = state.low.answer?.takeIf { it.action != AlertAction.SNOOZE || paused(it.action, it.atEpochMs, nowEpochMs) }
                // A button on a lesser notice does not replace the answer to a more serious one.
                if (current != null && current.level > level) return AlertEventAnswer(after, state)
                val known = state.low.latest?.takeIf { isFresh(it, nowEpochMs) }
                val answer = LowAnswer(action, nowEpochMs, level, known, nowEpochMs, known?.mgDl)
                AlertEventAnswer(after.map {
                    if (it.status.active && it.kind in LOWS && level(it) <= level) silenced(it, action, nowEpochMs, nowEpochMs) else it
                }, state.copy(low = state.low.copy(answer = answer,
                    sounded = if (row.kind == AlertKind.HYPO_RISK) null else state.low.sounded)))
            }
            in HIGHS -> AlertEventAnswer(after.map {
                if (it.status.active && it.kind in HIGHS) silenced(it, action, nowEpochMs, nowEpochMs) else it
            }, state.copy(high = state.high.copy(answer = HighAnswer(action, nowEpochMs), belowSinceEpochMs = null)))
            else -> AlertEventAnswer(after, state)
        }
    }

    // ---- What the readings do to an answer ----------------------------------------------------------------------

    private fun advanceLow(from: LowEvent, readings: List<AlertReading>, now: Long, hasData: Boolean, raised: Int?): LowEvent {
        // Only a clock moved back leaves something remembered after now.
        if (after(from.latest?.measuredAtEpochMs, now) || after(from.answer?.atEpochMs, now)) return LowEvent()
        var answer = from.answer?.takeIf { it.action != AlertAction.SNOOZE || paused(it.action, it.atEpochMs, now) }
        var latest = from.latest
        var level2 = from.level2AtEpochMs
        val fresh = readings.lastOrNull()?.takeIf { isFresh(it, now) }
        if (fresh == null) {
            val known = latest?.measuredAtEpochMs ?: answer?.atEpochMs
            // The rules use a reading this cannot place in time: after a gap, the answer no longer holds.
            if (hasData && known != null && gap(known, now) && answer?.action != AlertAction.SNOOZE) answer = null
            return from.copy(answer = answer)
        }
        for (reading in newer(readings, latest?.measuredAtEpochMs, fresh)) {
            val at = reading.measuredAtEpochMs
            if (reading.mgDl >= AlertEventRules.LEVEL_2_BELOW_MGDL || latest?.let { gap(it.measuredAtEpochMs, at) } == true) level2 = null
            answer = answer?.let { step(it, latest, reading, readings, raised) }
            latest = AlertReading(at, reading.mgDl)
        }
        return from.copy(latest = latest, answer = answer, level2AtEpochMs = level2)
    }

    /** One more reading under an answer to a low: null when the low is over. «30 min» only ends by its time. */
    private fun step(answer: LowAnswer, previous: AlertReading?, reading: AlertReading, readings: List<AlertReading>, raised: Int?): LowAnswer? {
        if (answer.action == AlertAction.SNOOZE) return answer
        val at = reading.measuredAtEpochMs
        if (gap(previous?.measuredAtEpochMs ?: answer.atEpochMs, at)) return null
        // «Remontada» is the one of the notice of recovery, over its half hour; «sin caer», from one reading to the next.
        val slope = CandidateGlucoseAlerts.slope(CandidateGlucoseAlerts.slopeWindow(readings.filter { it.measuredAtEpochMs <= at })) ?: 0.0
        val rising = slope > CandidateGlucoseAlertRules.RECOVERY_SLOPE_ABOVE
        val falling = previous != null && (reading.mgDl - previous.mgDl) <=
            CandidateGlucoseAlertRules.RECOVERY_SLOPE_ABOVE * ((at - previous.measuredAtEpochMs) / 60_000.0)
        val base = AlertEventRules.RECOVERED_AT_OR_ABOVE_MGDL
        // ADR 0115: the earlier warning keeps its own distance, so it does not swing around its limit.
        val earlyOver = if (raised == null) base else raised + (base - CandidateGlucoseAlertRules.LOW_AT_OR_BELOW_MGDL)
        val since = when {
            reading.mgDl < (if (answer.level == LowLevel.EARLY) earlyOver else base) -> null
            falling -> at
            else -> answer.steadySinceEpochMs ?: at
        }
        val next = answer.copy(recovered = answer.recovered || (rising && reading.mgDl >= base), steadySinceEpochMs = since)
        if (since == null || at - since < AlertEventRules.RECOVERED_MINUTES * MINUTE_MS) return next
        // The low is over. Between it and the limit of the exercise only the earlier warning stays answered.
        return if (answer.level == LowLevel.LOW && reading.mgDl < earlyOver) next.copy(level = LowLevel.EARLY, steadySinceEpochMs = null)
        else null
    }

    private fun advanceHigh(from: HighEvent, readings: List<AlertReading>, now: Long, hasData: Boolean): HighEvent {
        if (after(from.latestAtEpochMs, now) || after(from.answer?.atEpochMs, now) || after(from.notifiedAtEpochMs, now)) return HighEvent()
        var high = from.copy(answer = from.answer?.takeIf { it.action != AlertAction.SNOOZE || paused(it.action, it.atEpochMs, now) })
        fun over() = high.copy(answer = high.answer?.takeIf { it.action == AlertAction.SNOOZE }, notifiedAtEpochMs = null, belowSinceEpochMs = null)
        val fresh = readings.lastOrNull()?.takeIf { isFresh(it, now) }
        if (fresh == null) {
            val known = high.latestAtEpochMs ?: high.answer?.atEpochMs
            return if (hasData && known != null && gap(known, now)) over() else high
        }
        for (reading in newer(readings, high.latestAtEpochMs, fresh)) {
            val at = reading.measuredAtEpochMs
            val previous = high.latestAtEpochMs ?: high.answer?.atEpochMs
            if (previous != null && gap(previous, at)) high = over()
            val since = if (reading.mgDl >= AlertEventRules.HIGH_BELOW_MGDL) null else high.belowSinceEpochMs ?: at
            high = high.copy(belowSinceEpochMs = since)
            if (since != null && at - since >= AlertEventRules.HIGH_CLEAR_MINUTES * MINUTE_MS) high = over()
            high = high.copy(latestAtEpochMs = at)
        }
        return high
    }

    /** The readings after the last one taken into account; without one, only the current reading. */
    private fun newer(readings: List<AlertReading>, latestAt: Long?, fresh: AlertReading): List<AlertReading> =
        if (latestAt == null) listOf(fresh) else readings.filter { it.measuredAtEpochMs > latestAt }

    /** Whether an answered low sounds again with [reading], and otherwise the answer with its 15 minutes up to date. */
    private fun watch(answer: LowAnswer, level2At: Long?, reading: AlertReading, now: Long): Pair<AlertAgainReason?, LowAnswer> {
        // An answer to a lesser notice does not silence a low, so there is nothing to bring back.
        if (answer.level != LowLevel.LOW) return null to answer
        // Only a reading the person had not been told about when pressing the button counts.
        if (reading.measuredAtEpochMs <= (answer.seen?.measuredAtEpochMs ?: answer.atEpochMs)) return null to answer
        val held = answer.action != AlertAction.SNOOZE
        val recheck = AlertEventRules.RECHECK_MINUTES * MINUTE_MS
        if (reading.mgDl < AlertEventRules.LEVEL_2_BELOW_MGDL &&
            (level2At == null || (held && now - answer.atEpochMs >= recheck))) return AlertAgainReason.BELOW_LEVEL_2 to answer
        if (!held) return null to answer
        val low = reading.mgDl < AlertEventRules.STILL_LOW_BELOW_MGDL
        if (low && answer.recovered) return AlertAgainReason.FELL_AGAIN to answer
        if (now - answer.checkAtEpochMs < recheck) return null to answer
        val risen = answer.checkMgDl != null && reading.mgDl > answer.checkMgDl
        if (low && !risen) return AlertAgainReason.STILL_LOW to answer
        // It is rising: another 15 minutes, from here.
        return null to (if (risen) answer.copy(checkAtEpochMs = now, checkMgDl = reading.mgDl) else answer)
    }

    // ---- What an answer does to the episodes --------------------------------------------------------------------

    private fun hypo(row: AlertEpisode, before: AlertEpisode?, observed: Boolean, hasData: Boolean, low: LowEvent,
                     again: Boolean, recovering: Boolean, paused: Boolean, now: Long): AlertEpisode {
        val wasOpen = before != null && isOpen(before)
        val wasPending = before != null && isPending(before)
        val answer = low.answer
        val covered = answer != null && level(row) <= answer.level
        if (!observed) return when {
            !wasOpen -> row
            // A missing, late or failed reading never closes a low.
            !hasData -> if (isPending(row)) row else if (covered) held(row, answer, now) else reopened(row, now)
            recovering -> resolved(row, now)
            // One reading out of the rules does not end an answered low, nor one that sounded inside a pause.
            !isPending(row) && covered -> held(row, answer, now)
            row.status == AlertStatus.NOTIFIED && paused -> row
            else -> resolved(row, now)
        }
        val sounded = low.sounded
        // A low that sounded and nobody answered is not silenced by the answer to a lesser notice.
        val waiting = wasPending && sounded != null && (answer == null || sounded > answer.level)
        return when {
            covered && !waiting -> held(if (wasOpen) row.copy(openedAtEpochMs = before.openedAtEpochMs) else row, answer, now)
            again || !isPending(row) -> reopened(row, now)
            // From the earlier warning back to the low that had already sounded: the same notice, not another one.
            waiting && sounded == LowLevel.LOW && row.lastNotifiedAtEpochMs == null -> row.copy(status = before.status,
                openedAtEpochMs = before.openedAtEpochMs, lastNotifiedAtEpochMs = before.lastNotifiedAtEpochMs)
            else -> row
        }
    }

    private fun held(row: AlertEpisode, answer: LowAnswer?, now: Long): AlertEpisode =
        if (answer == null) row else silenced(row, answer.action, answer.atEpochMs, now)

    /** The other episodes of an event: silenced by its answer, pending without one, resolved by a reading that ends them. */
    private fun settled(row: AlertEpisode, observed: Boolean, hasData: Boolean, action: AlertAction?, at: Long?, now: Long): AlertEpisode = when {
        !isOpen(row) -> row
        !observed && hasData -> resolved(row, now)
        action != null && at != null -> silenced(row, action, at, now)
        isPending(row) -> row
        else -> reopened(row, now)
    }

    private fun silenced(row: AlertEpisode, action: AlertAction, at: Long, now: Long): AlertEpisode = row.copy(
        status = when (action) {
            AlertAction.ACKNOWLEDGE -> AlertStatus.MONITORING
            AlertAction.SNOOZE -> AlertStatus.SNOOZED
            AlertAction.DISMISS -> AlertStatus.DISMISSED
        },
        acknowledgedAtEpochMs = at, updatedAtEpochMs = now, resolvedAtEpochMs = null,
        snoozedUntilEpochMs = if (action == AlertAction.SNOOZE) at + AlertEventRules.PAUSE_MINUTES * MINUTE_MS else null)

    /** Pending again and never notified, so it is due now. */
    private fun reopened(row: AlertEpisode, now: Long): AlertEpisode = row.copy(status = AlertStatus.OPEN,
        updatedAtEpochMs = now, lastNotifiedAtEpochMs = null, acknowledgedAtEpochMs = null, snoozedUntilEpochMs = null)

    /** A clock moved back would stretch a pause or a repeat: what is dated after now is forgotten. */
    private fun inTime(row: AlertEpisode, now: Long): AlertEpisode = when {
        row.status == AlertStatus.SNOOZED && after(row.acknowledgedAtEpochMs, now) -> reopened(row, now)
        after(row.lastNotifiedAtEpochMs, now) -> row.copy(lastNotifiedAtEpochMs = null)
        else -> row
    }

    private fun resolved(row: AlertEpisode, now: Long): AlertEpisode = if (!isOpen(row)) row else
        row.copy(status = AlertStatus.RESOLVED, resolvedAtEpochMs = now, updatedAtEpochMs = now)

    // ---- What sounds --------------------------------------------------------------------------------------------

    private enum class Voice { LOUD, SILENT, NONE }

    private fun voice(row: AlertEpisode, visible: List<AlertEpisode>, hasData: Boolean, lowAnswered: Boolean, high: HighEvent,
                      preferences: AlertPreferences, now: Long): Voice {
        val shown = row.status == AlertStatus.NOTIFIED
        return when (row.kind) {
            AlertKind.HYPO_RISK, AlertKind.DATA_QUALITY -> Voice.LOUD
            // Without readings only a low insists.
            AlertKind.RAPID_DROP -> if (hasData) Voice.LOUD else Voice.NONE
            AlertKind.HYPO_RECOVERY -> if (!lowAnswered) Voice.LOUD else if (shown) Voice.NONE else Voice.SILENT
            AlertKind.SUSTAINED_HIGH, AlertKind.POSTMEAL_HIGH, AlertKind.RAPID_RISE -> {
                val last = high.notifiedAtEpochMs
                when {
                    !hasData -> Voice.NONE
                    !shown && visible.any { it.kind in HIGHS && it.status == AlertStatus.NOTIFIED } -> Voice.NONE
                    last == null || now - last >= preferences.repeatHighMinutes * MINUTE_MS -> Voice.LOUD
                    else -> if (shown) Voice.NONE else Voice.SILENT
                }
            }
        }
    }

    private fun level(row: AlertEpisode): LowLevel = when {
        row.kind == AlertKind.RAPID_DROP -> LowLevel.RAPID_DROP
        row.variant == AlertVariant.HYPO_RISK_EXERCISE -> LowLevel.EARLY
        else -> LowLevel.LOW
    }

    private fun isPending(row: AlertEpisode) = row.status == AlertStatus.OPEN || row.status == AlertStatus.NOTIFIED
    private fun isOpen(row: AlertEpisode) = row.status.active || row.status == AlertStatus.DISMISSED

    /** Inside the thirty minutes of «30 min», counted from the button. */
    private fun paused(action: AlertAction?, at: Long?, now: Long): Boolean =
        action == AlertAction.SNOOZE && at != null && now >= at && now - at < AlertEventRules.PAUSE_MINUTES * MINUTE_MS

    private fun gap(from: Long, to: Long) = to - from > AlertEventRules.PAUSE_MINUTES * MINUTE_MS
    private fun after(at: Long?, now: Long) = at != null && at > now
    private fun isFresh(reading: AlertReading, now: Long): Boolean =
        (now - reading.measuredAtEpochMs) / 60_000.0 in 0.0..AlertEventRules.FRESH_UP_TO_MINUTES

    private const val MINUTE_MS = 60_000L
    private val LOWS = setOf(AlertKind.HYPO_RISK, AlertKind.RAPID_DROP)
    private val HIGHS = setOf(AlertKind.SUSTAINED_HIGH, AlertKind.POSTMEAL_HIGH, AlertKind.RAPID_RISE)
}
