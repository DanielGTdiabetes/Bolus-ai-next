package org.bolusai.next.application

import org.bolusai.engine.candidate.CandidateRequest
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.cob.CandidateCob
import org.bolusai.engine.cob.CarbEntry
import org.bolusai.engine.cob.CarbHistory
import org.bolusai.engine.cob.CobRequest
import org.bolusai.engine.cob.CobResult
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealNote

/**
 * The local meal log as the input of the candidate COB, and the meal of a test calculation as a note for that log
 * (ADR 0037). It only translates: the COB is computed by the single engine, and anything the log cannot vouch for is
 * [Input.Unavailable] with a stable cause, never an empty history.
 */
internal object MealActivity {
    const val MEAL_LOG_SOURCE = "next_local_meal_log_v1"

    /**
     * The log vouches from the instant the user started it until now. Meals stated with `0` carbohydrates are facts of
     * the history but not carbohydrate entries.
     */
    fun carbHistory(atEpochMs: Long, meals: MealLogRead?): Input<CarbHistory> = when (meals) {
        null -> Input.Unavailable("cob.history.read_pending")
        is MealLogRead.Failed -> Input.Unavailable("cob.history.unreadable")
        is MealLogRead.Available -> when (val since = meals.state.trackingSinceEpochMs) {
            null -> Input.Unavailable("cob.history.tracking_not_started")
            else -> Input.Provided(CarbHistory(MEAL_LOG_SOURCE, since, atEpochMs,
                meals.state.meals.filter { it.carbsText != "0" }.map { CarbEntry(it.eventId, it.takenAtEpochMs, Quantity(it.carbsText)) }))
        }
    }

    fun cobRequest(atEpochMs: Long, meals: MealLogRead?): CobRequest = CobRequest(atEpochMs, carbHistory(atEpochMs, meals))

    /** The candidate COB at [atEpochMs]. Deterministic: the same instant and log give the same result and fingerprint. */
    fun cob(atEpochMs: Long, meals: MealLogRead?): CobResult = CandidateCob.calculate(cobRequest(atEpochMs, meals))

    /**
     * What a test calculation says was eaten, for the meal noted together with its dose. Null when the calculation had
     * no known carbohydrates or declared none: there is no meal to note. A nutrient the request did not have stays
     * unknown.
     */
    fun note(request: CandidateRequest, name: String?): MealNote? {
        val carbs = (request.carbs as? Input.Provided)?.value?.grams?.text?.takeIf { it != "0" } ?: return null
        fun known(input: Input<Quantity>): String? = (input as? Input.Provided)?.value?.text
        return MealNote(carbs, known(request.nutrition.fiber), known(request.nutrition.fat), known(request.nutrition.protein),
            name?.trim()?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }?.take(org.bolusai.meallog.MealEvents.MAX_NAME_LENGTH))
    }
}
