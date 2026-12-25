package org.bolusai.exercise

/** Where an instant falls with respect to the noted exercise, for the earlier low-glucose warning (ADR 0115). */
sealed interface ExerciseMoment {
    /** No exercise in force and none ended less than [ExerciseAlertRules.AFTER_HOURS] ago. */
    data object None : ExerciseMoment

    /** Exercise is on: between its start and the end the user stated, or with no end yet. */
    data class During(val session: ExerciseEvent.Session) : ExerciseMoment

    /** Exercise ended; the warning stays raised until [untilEpochMs]. */
    data class After(val session: ExerciseEvent.Session, val untilEpochMs: Long) : ExerciseMoment
}

/**
 * The low limit the glucose alerts use because of noted exercise, only when the user turned the warning on (ADR 0115).
 * A running session counts until the user ends, corrects or voids it: there is no maximum duration, none was decided.
 */
object ExerciseAlertRules {
    const val ID: String = "exercise-low-alert-candidate-v1"

    /** Riddell et al., EASD/ISPAD position statement on CGM and exercise in type 1 diabetes, 2020. */
    const val SOURCE: String = "https://doi.org/10.1111/pedi.13105"

    /** Owner, 2026-12-25: the option «100 durante, 80 después», off by default. */
    const val DECISION: String = "owner-2026-12-25"
    const val VALIDATION: String = "pending"

    /** [SOURCE]: hypoglycaemia alert at 5.6 mmol/L (100 mg/dL) from the onset of exercise. */
    const val DURING_LOW_AT_OR_BELOW_MGDL: Int = 100

    /** [SOURCE]: 4.4 mmol/L (80 mg/dL) after exercise and in the following night. */
    const val AFTER_LOW_AT_OR_BELOW_MGDL: Int = 80

    /** [SOURCE]: late hypoglycaemia typically appears 6 to 15 hours after exercise; the end of that span. */
    const val AFTER_HOURS: Int = 15
    private const val AFTER_MS: Long = AFTER_HOURS * 3_600_000L

    /** Exercise under way wins over exercise that ended; of several, the one that lasts longest. */
    fun moment(state: ExerciseLogState, nowEpochMs: Long): ExerciseMoment {
        val started = state.sessions.filter { it.startedAtEpochMs <= nowEpochMs }
        started.filter { session -> session.endedAtEpochMs.let { it == null || nowEpochMs < it } }
            .maxByOrNull { it.endedAtEpochMs ?: Long.MAX_VALUE }?.let { return ExerciseMoment.During(it) }
        val last = started.maxByOrNull { it.endedAtEpochMs ?: Long.MIN_VALUE } ?: return ExerciseMoment.None
        val until = (last.endedAtEpochMs ?: return ExerciseMoment.None) + AFTER_MS
        return if (nowEpochMs < until) ExerciseMoment.After(last, until) else ExerciseMoment.None
    }

    /** The limit of [moment] in mg/dL, or null when the fixed rules of the alerts stay as they are. */
    fun lowAtOrBelowMgDl(moment: ExerciseMoment): Int? = when (moment) {
        ExerciseMoment.None -> null
        is ExerciseMoment.During -> DURING_LOW_AT_OR_BELOW_MGDL
        is ExerciseMoment.After -> AFTER_LOW_AT_OR_BELOW_MGDL
    }
}
