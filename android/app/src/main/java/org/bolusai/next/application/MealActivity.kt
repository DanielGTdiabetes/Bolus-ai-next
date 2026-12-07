package org.bolusai.next.application

import org.bolusai.engine.candidate.CandidateRequest
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.cob.CandidateCob
import org.bolusai.engine.cob.CarbEntry
import org.bolusai.engine.cob.CarbHistory
import org.bolusai.engine.cob.CobModel
import org.bolusai.engine.cob.CobRequest
import org.bolusai.engine.cob.CobResult
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealNote
import org.bolusai.profile.CarbCurveProfile
import org.bolusai.profile.CarbCurveSettings
import org.bolusai.profile.ProfileGateState

/**
 * The local meal log as the input of the candidate COB, and the meal of a test calculation as a note for that log
 * (ADR 0037). It only translates: the COB is computed by the single engine, and anything the log cannot vouch for is
 * [Input.Unavailable] with a stable cause, never an empty history.
 */
internal object MealActivity {
    const val MEAL_LOG_SOURCE = "next_local_meal_log_v1"

    /**
     * The log vouches from the instant the user started it until now. Meals stated with `0` carbohydrates are facts of
     * the history but not carbohydrate entries. Fibre, fat and protein go with each entry as noted; one not noted stays
     * null, unknown (ADR 0095). Only the carb curve reads them.
     */
    fun carbHistory(atEpochMs: Long, meals: MealLogRead?): Input<CarbHistory> = when (meals) {
        null -> Input.Unavailable("cob.history.read_pending")
        is MealLogRead.Failed -> Input.Unavailable("cob.history.unreadable")
        is MealLogRead.Available -> when (val since = meals.state.trackingSinceEpochMs) {
            null -> Input.Unavailable("cob.history.tracking_not_started")
            else -> Input.Provided(CarbHistory(MEAL_LOG_SOURCE, since, atEpochMs,
                meals.state.meals.filter { it.carbsText != "0" }.map {
                    CarbEntry(it.eventId, it.takenAtEpochMs, Quantity(it.carbsText), it.fiberText?.let(::Quantity),
                        it.fatText?.let(::Quantity), it.proteinText?.let(::Quantity))
                }))
        }
    }

    /**
     * The COB request at [atEpochMs] with the model of the latest profile version (ADR 0095): the carb curve only when
     * «Curva de absorción según la comida» is `1`. Off, never chosen, a version before content schema 12, no profile or
     * an unreadable one is the 4 h line of ADR 0037, the request of before byte for byte. A switch that cannot be read
     * leaves the COB without a value, with its cause: never a model guessed.
     */
    fun cobRequest(atEpochMs: Long, meals: MealLogRead?, profile: ProfileGateState? = null): CobRequest {
        val content = (profile as? ProfileGateState.Evaluated)?.latest?.content
        return when (val read = content?.let(CarbCurveSettings::read) ?: CarbCurveProfile.Off) {
            CarbCurveProfile.Off -> CobRequest(atEpochMs, carbHistory(atEpochMs, meals))
            CarbCurveProfile.On -> CobRequest(atEpochMs, carbHistory(atEpochMs, meals), CobModel.CARB_CURVES)
            is CarbCurveProfile.Unavailable -> CobRequest(atEpochMs, Input.Unavailable(read.cause))
        }
    }

    /** The candidate COB at [atEpochMs]. Deterministic: the same instant, log and profile give the same result. */
    fun cob(atEpochMs: Long, meals: MealLogRead?, profile: ProfileGateState? = null): CobResult =
        CandidateCob.calculate(cobRequest(atEpochMs, meals, profile))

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
