package org.bolusai.next.suggestions

import org.bolusai.engine.autosens.AutosensAdvice
import org.bolusai.engine.autosens.AutosensAdvisor
import org.bolusai.engine.autosens.AutosensAdvisorRules
import org.bolusai.engine.autosens.LocalAutosensResult
import org.bolusai.engine.candidate.Input
import org.bolusai.next.application.AutosensInputs
import org.bolusai.next.application.IsfCheckInputs
import org.bolusai.profile.ProfileGateState
import java.time.Instant

/** What one run of the Autosens advisor did; [code] is the stable code the technical log keeps. */
internal sealed interface AutosensAdvisorOutcome {
    val code: String

    /** A new pending suggestion was stored, and the notice was asked for. */
    data class Inserted(val suggestion: IsfSuggestion) : AutosensAdvisorOutcome {
        override val code: String get() = AutosensAdvisorTrigger.SUGGESTED
    }

    /** Nothing to store: within the noise, a change too small, no ISF now, one pending or already made today. */
    data class Skipped(override val code: String) : AutosensAdvisorOutcome

    /** The store could not be read or written. */
    data class Failed(override val code: String) : AutosensAdvisorOutcome
}

/**
 * ADR 0074: bolus_ai's `check_autosens_advisor` (`api/bolus.py`), which Legacy runs in the background after a bolus is
 * saved with Autosens on. It evaluates the LOCAL Autosens (not the hybrid) against the ISF the profile applies at that
 * instant and, out of the noise, stores one pending ISF suggestion for that segment of the profile through
 * [IsfSuggestionActions.add] and asks for its notice. Nothing is applied: only «Aceptar» writes the settings (ADR 0073).
 *
 * The id is the segment and the local date ([id]), Legacy's `match_key = autosens_{slot}_{date}`: a second dose the same
 * day never stores or notifies the same suggestion again, also after it was accepted or discarded.
 */
internal object AutosensAdvisorTrigger {
    const val SUGGESTED = "autosens_advisor.suggested"
    const val ALREADY_TODAY = "autosens_advisor.already_today"
    const val PENDING_EXISTS = "autosens_advisor.pending_exists"
    const val RUN_FAILED = "autosens_advisor.run_failed"

    /** `autosens-360-720-2026-12-05`: the segment `[fromMinute, toMinute)` and the local date in the profile's zone. */
    fun id(fromMinute: Int, toMinute: Int, localDate: String): String = "autosens-$fromMinute-$toMinute-$localDate"

    fun run(
        actions: IsfSuggestionActions,
        store: IsfSuggestionStore,
        profile: ProfileGateState?,
        local: LocalAutosensResult,
        notify: (IsfSuggestion) -> Unit,
    ): AutosensAdvisorOutcome {
        val at = local.calculatedAtEpochMs
        val (isf, segment) = AutosensInputs.currentIsf(profile, at)
        val advice = when (val evaluated = AutosensAdvisor.evaluate(local, isf)) {
            is AutosensAdvice.Unavailable -> return AutosensAdvisorOutcome.Skipped(evaluated.causes.first())
            is AutosensAdvice.NoSuggestion -> return AutosensAdvisorOutcome.Skipped(evaluated.code)
            is AutosensAdvice.Suggestion -> evaluated
        }
        // The ISF was read, so the zone and the segment are known.
        val zone = (IsfCheckInputs.zone(profile) as Input.Provided).value
        val stretch = checkNotNull(segment)
        val id = id(stretch.first, stretch.last + 1, Instant.ofEpochMilli(at).atZone(zone).toLocalDate().toString())
        when (val read = store.read()) {
            is IsfSuggestionRead.Failed -> return AutosensAdvisorOutcome.Failed(read.code)
            is IsfSuggestionRead.Available ->
                if (read.suggestions.any { it.id == id }) return AutosensAdvisorOutcome.Skipped(ALREADY_TODAY)
        }
        return when (val insert = actions.add(IsfSuggestionSource.AUTOSENS_ADVISOR, stretch.first, stretch.last + 1,
            advice.currentIsf, advice.suggestedIsf, advice.reason, AutosensAdvisorRules.ID, advice.ratio, id)) {
            is IsfSuggestionInsert.Inserted -> {
                notify(insert.suggestion)
                AutosensAdvisorOutcome.Inserted(insert.suggestion)
            }
            is IsfSuggestionInsert.AlreadyStored -> AutosensAdvisorOutcome.Skipped(ALREADY_TODAY)
            is IsfSuggestionInsert.PendingExists -> AutosensAdvisorOutcome.Skipped(PENDING_EXISTS)
            is IsfSuggestionInsert.Failed -> AutosensAdvisorOutcome.Failed(insert.code)
        }
    }
}
