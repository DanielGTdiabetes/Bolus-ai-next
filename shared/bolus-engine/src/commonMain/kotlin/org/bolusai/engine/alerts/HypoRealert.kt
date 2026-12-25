package org.bolusai.engine.alerts

import org.bolusai.engine.safety.BolusSafetyRules

/**
 * When an answered risk of hypoglycaemia notifies again (ADR 0114). Owner decision of 2026-12-25; it is not a rule of
 * bolus_ai, whose alerts ([CandidateGlucoseAlerts]) stay unchanged and keep their parity vectors. Every figure is one the
 * project already had, with its published source; none is new. [VALIDATION] stays pending.
 */
public object HypoRealertRules {
    public const val ID: String = "hypo-realert-v1"
    public const val VALIDATION: String = "pending"
    public const val DECISION: String = "owner-2026-12-25"

    /** Level 2 hypoglycaemia, below 54 mg/dL. Source: ADA Standards of Care 2026, §6, table 6.4 (ADR 0087). */
    public const val LEVEL_2_BELOW_MGDL: Int = BolusSafetyRules.HYPO_LEVEL_2_BELOW_MGDL

    /** «Still low»: level 1 hypoglycaemia, below 70 mg/dL. Same source (ADR 0087). */
    public const val STILL_LOW_BELOW_MGDL: Int = BolusSafetyRules.HYPO_LEVEL_1_BELOW_MGDL

    /** The rule of 15: look again 15 minutes later. Source: ADA 2026 §6; SEEN 2020 (ADR 0087). */
    public const val RECHECK_MINUTES: Int = BolusSafetyRules.HYPO_RECHECK_MINUTES

    /** The age at which the alerts themselves call a reading stale; a stale reading never notifies again. */
    public const val FRESH_UP_TO_MINUTES: Double = CandidateGlucoseAlertRules.STALE_AFTER_MINUTES
}

/** Why an answered episode is out again. The platform writes the words. */
public enum class HypoRealertReason(public val code: String) {
    /** A new reading below 54 mg/dL; once per episode, whatever button was pressed, also inside a snooze. */
    BELOW_LEVEL_2("hypo_realert.below_54"),

    /** 15 minutes after «Entendido» or «Descartar», still below 70 mg/dL and not higher than at the button. */
    STILL_LOW("hypo_realert.still_low"),
}

/**
 * What the rule remembers of the one open risk of hypoglycaemia. It belongs to one opening of the episode: when the
 * episode is resolved, or reopened with another [openedAtEpochMs], it starts again from nothing.
 */
public data class HypoFollowUp(
    public val episodeId: String,
    public val openedAtEpochMs: Long,
    /** The last fresh reading evaluated while the episode was open. */
    public val latest: AlertReading?,
    /** [latest] when a button was last pressed; null before any button, or when it was not known then. */
    public val answered: AlertReading?,
    /** When the one notice below 54 mg/dL of this episode was used. */
    public val level2AtEpochMs: Long?,
) {
    init { require(episodeId.isNotBlank() && '\n' !in episodeId) { "engine.alerts.invalid_episode_id" } }

    internal fun belongsTo(episode: AlertEpisode): Boolean =
        episodeId == episode.id && openedAtEpochMs == episode.openedAtEpochMs
}

/** One evaluation with the rule applied. [reopened] is set only when this evaluation notifies an answered episode. */
public data class HypoRealertCycle(
    public val cycle: AlertCycle,
    public val followUp: HypoFollowUp?,
    public val reopened: HypoRealertReason?,
    public val ruleSetId: String = HypoRealertRules.ID,
) {
    /** The alerts are informative: they never become an input of a dose. */
    public val usableForTreatment: Boolean get() = false
}

/** The episodes after a button, with what the rule keeps of it. */
public data class HypoRealertAnswer(public val episodes: List<AlertEpisode>, public val followUp: HypoFollowUp?)

/**
 * The step around [CandidateGlucoseAlerts] that lets an answered risk of hypoglycaemia notify again (ADR 0114). Pure and
 * deterministic. It only decides whether the episode goes back to «open» before the unchanged evaluation runs, so the
 * modes, the quiet hours, the severity order and the repeats are those of ADR 0053. Without an answered episode of this
 * kind the result is, field by field, the one of [CandidateGlucoseAlerts.cycle].
 */
public object HypoRealert {
    public fun cycle(
        followUp: HypoFollowUp?,
        episodes: List<AlertEpisode>,
        preferences: AlertPreferences,
        input: AlertInput,
        localSecondOfDay: Int,
        newId: () -> String,
    ): HypoRealertCycle {
        val now = input.nowEpochMs
        val reading = fresh(input)
        val open = openHypo(episodes)
        val known = open?.let { episode -> followUp?.takeIf { it.belongsTo(episode) } }
        val reason = if (preferences.enabled && open != null && reading != null) reason(open, known, reading, now) else null
        val before = if (reason == null) episodes else episodes.map { if (it === open) reopened(it, now) else it }
        val cycle = CandidateGlucoseAlerts.cycle(before, preferences, input, localSecondOfDay, newId)
        val after = openHypo(cycle.episodes) ?: return HypoRealertCycle(cycle, null, null)
        val kept = known?.takeIf { it.belongsTo(after) } ?: HypoFollowUp(after.id, after.openedAtEpochMs, null, null, null)
        return HypoRealertCycle(cycle, kept.copy(latest = reading ?: kept.latest,
            level2AtEpochMs = if (reason == HypoRealertReason.BELOW_LEVEL_2) now else kept.level2AtEpochMs),
            reason.takeIf { cycle.notify?.id == after.id })
    }

    /**
     * [CandidateGlucoseAlerts.act], remembering the reading known at the button. Pressing a button again replaces it, so
     * the 15 minutes start again. A button of any other episode leaves [followUp] as it is.
     */
    public fun act(followUp: HypoFollowUp?, episodes: List<AlertEpisode>, episodeId: String, action: AlertAction,
                   nowEpochMs: Long): HypoRealertAnswer {
        val after = CandidateGlucoseAlerts.act(episodes, episodeId, action, nowEpochMs)
        val row = episodes.first { it.id == episodeId }
        if (row.kind != AlertKind.HYPO_RISK || !row.status.active) return HypoRealertAnswer(after, followUp)
        val known = followUp?.takeIf { it.belongsTo(row) } ?: HypoFollowUp(row.id, row.openedAtEpochMs, null, null, null)
        return HypoRealertAnswer(after, known.copy(answered = known.latest?.takeIf { isFresh(it, nowEpochMs) }))
    }

    private fun reason(episode: AlertEpisode, known: HypoFollowUp?, reading: AlertReading, now: Long): HypoRealertReason? {
        val pressedAt = episode.acknowledgedAtEpochMs ?: return null
        val watched = episode.status == AlertStatus.MONITORING || episode.status == AlertStatus.DISMISSED
        if (!watched && episode.status != AlertStatus.SNOOZED) return null
        // Only a reading the person had not been told about when pressing the button counts.
        val answered = known?.answered
        if (reading.measuredAtEpochMs <= (answered?.measuredAtEpochMs ?: pressedAt)) return null
        if (reading.mgDl < HypoRealertRules.LEVEL_2_BELOW_MGDL && known?.level2AtEpochMs == null) {
            return HypoRealertReason.BELOW_LEVEL_2
        }
        // «30 min» is thirty minutes of silence: only the rule above may break it.
        if (!watched || now - pressedAt < HypoRealertRules.RECHECK_MINUTES * 60_000L) return null
        // Without the reading of the button «not higher» cannot be told, and nothing is supposed in its place.
        if (answered == null) return null
        return HypoRealertReason.STILL_LOW.takeIf {
            reading.mgDl < HypoRealertRules.STILL_LOW_BELOW_MGDL && reading.mgDl <= answered.mgDl
        }
    }

    /** Open again and never notified, so the evaluation that follows notifies it. */
    private fun reopened(episode: AlertEpisode, now: Long): AlertEpisode = episode.copy(status = AlertStatus.OPEN,
        updatedAtEpochMs = now, lastNotifiedAtEpochMs = null, acknowledgedAtEpochMs = null, snoozedUntilEpochMs = null)

    /** The risk of hypoglycaemia still observed: active, or dismissed and not yet resolved. */
    private fun openHypo(episodes: List<AlertEpisode>): AlertEpisode? = episodes.firstOrNull {
        it.kind == AlertKind.HYPO_RISK && (it.status.active || it.status == AlertStatus.DISMISSED)
    }

    /** The latest reading, only when it is neither stale nor measured after now. */
    private fun fresh(input: AlertInput): AlertReading? = (input.glucose as? AlertGlucose.Readings)?.readings
        ?.maxByOrNull { it.measuredAtEpochMs }?.takeIf { isFresh(it, input.nowEpochMs) }

    private fun isFresh(reading: AlertReading, now: Long): Boolean =
        (now - reading.measuredAtEpochMs) / 60_000.0 in 0.0..HypoRealertRules.FRESH_UP_TO_MINUTES
}
