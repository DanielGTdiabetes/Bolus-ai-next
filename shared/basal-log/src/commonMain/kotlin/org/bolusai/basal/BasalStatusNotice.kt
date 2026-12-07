package org.bolusai.basal

/**
 * When «Estado basal» becomes a notice on the phone (ADR 0096, part 1). The finding is the one of [AssessBasalStatus]
 * (ADR 0054, candidate rule observed in Legacy), unchanged: this object adds no threshold, no figure and no dose. It
 * only decides whether a finding is new and must be said once.
 *
 * An episode opens when the status says something other than «Basal OK» and closes when it says «Basal OK» or there is
 * no data. The notice is given once when an episode opens or its finding changes (one hypo night becomes several, a
 * high mean becomes a hypo night…); the same finding is not said again while the episode lasts. An unknown status
 * (log or nights unreadable) never opens nor closes an episode.
 */
object BasalStatusNoticeRules {
    const val RULE_VERSION: String = "basal_status_notice.episode.v1"
    const val STATUS: String = "candidate_rule_not_treatment_authority"

    /** Stable code of each finding that can open an episode, as stored. */
    fun code(finding: BasalStatusFinding): String? = when (finding) {
        BasalStatusFinding.OK -> null
        BasalStatusFinding.SEVERAL_NIGHT_HYPOS -> "several_night_hypos"
        BasalStatusFinding.ONE_NIGHT_HYPO -> "one_night_hypo"
        BasalStatusFinding.WAKE_MEAN_HIGH -> "wake_mean_high"
        BasalStatusFinding.WAKE_MEAN_LOW -> "wake_mean_low"
    }

    fun fromCode(code: String): BasalStatusFinding? =
        BasalStatusFinding.entries.firstOrNull { it != BasalStatusFinding.OK && code(it) == code }

    /** Every stored code, for the schema check. */
    val CODES: List<String> get() = BasalStatusFinding.entries.mapNotNull(::code)
}

sealed interface BasalStatusNoticeDecision {
    /** What the store must hold after this evaluation: the finding of the open episode, or null when none is open. */
    val open: BasalStatusFinding?

    /** A new episode or a new finding: say [status] once. [signal] is the notice of three high waking values. */
    data class Notify(val status: BasalStatus.Assessed, val signal: Boolean) : BasalStatusNoticeDecision {
        override val open: BasalStatusFinding get() = status.finding
    }

    /** Nothing new to say. */
    data class Quiet(override val open: BasalStatusFinding?) : BasalStatusNoticeDecision
}

object BasalStatusNoticeEpisodes {
    /**
     * [status] is «Estado basal» of the day evaluated, [signal] whether its waking values raise the notice of
     * [BasalWakeSignal], [open] the finding of the episode already said (null: none).
     */
    fun decide(status: BasalStatus, signal: Boolean, open: BasalStatusFinding?): BasalStatusNoticeDecision {
        val assessed = status as? BasalStatus.Assessed
        if (assessed == null || assessed.finding == BasalStatusFinding.OK) return BasalStatusNoticeDecision.Quiet(null)
        if (assessed.finding == open) return BasalStatusNoticeDecision.Quiet(open)
        return BasalStatusNoticeDecision.Notify(assessed, signal)
    }
}
