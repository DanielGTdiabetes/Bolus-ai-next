package org.bolusai.next.application

import org.bolusai.engine.candidate.CandidateRequest
import org.bolusai.engine.candidate.CandidateResult
import org.bolusai.engine.candidate.DeliveryOutcome
import org.bolusai.engine.candidate.DualSplit
import org.bolusai.engine.candidate.DualSplitOutcome
import org.bolusai.engine.candidate.DualSplitRules
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.MealNutrition
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.insulin.DualPlan
import org.bolusai.insulin.DualPlanRead
import org.bolusai.profile.ProfileGateState
import org.bolusai.profile.ProfileLimit
import org.bolusai.profile.ProfileValue

/** The dual delivery settings of the profile version in use (ADR 0038). Nothing here is a default. */
internal data class DualSettings(val enabledByDefault: Boolean, val percentNow: Int, val afterMinutes: Int)

/** How the total of a calculation is given. */
internal sealed interface BolusDelivery {
    /**
     * Everything now. [dualUnavailable] is the stable cause when dual delivery was asked for and no plan could be made;
     * the total is never changed or split by guesswork.
     */
    data class Single(val units: Double, val dualUnavailable: String? = null) : BolusDelivery

    /**
     * [nowUnits] now and [laterUnits] as a second dose [afterMinutes] later. [byPercentage] tells the percentage plan of
     * the profile from the split of the engine (its Warsaw part), which Legacy uses when there are no carbohydrates.
     */
    data class Dual(val nowUnits: Double, val laterUnits: Double, val afterMinutes: Int, val totalUnits: Double,
                    val byPercentage: Boolean) : BolusDelivery
}

/**
 * Dual delivery as the web of Legacy does it (ADR 0038). It only translates and routes: the percentage split and the
 * engine split are computed by the single engine module. The total never changes.
 */
internal object DualDelivery {
    fun settings(state: ProfileGateState?): Input<DualSettings> {
        val evaluated = state as? ProfileGateState.Evaluated ?: return Input.Unavailable("profile.dual.profile_unavailable")
        fun whole(limit: ProfileLimit): Input<Int> = when (val value = evaluated.latest.content.limit(limit)) {
            null -> Input.Unavailable("profile.${limit.code}.not_in_schema")
            ProfileValue.NotConfigured -> Input.Unavailable("profile.${limit.code}.not_configured")
            is ProfileValue.Entered -> value.decimal.text.toIntOrNull()?.let { Input.Provided(it) }
                ?: Input.Unavailable("profile.${limit.code}.invalid")
        }
        val default = when (val value = whole(ProfileLimit.DUAL_DEFAULT)) {
            is Input.Unavailable -> return value
            is Input.Provided -> when (value.value) {
                0 -> false
                1 -> true
                else -> return Input.Unavailable("profile.${ProfileLimit.DUAL_DEFAULT.code}.invalid")
            }
        }
        val percent = when (val value = whole(ProfileLimit.DUAL_PERCENT_NOW)) {
            is Input.Unavailable -> return value
            is Input.Provided -> value.value
        }
        val after = when (val value = whole(ProfileLimit.DUAL_SECOND_DOSE_AFTER)) {
            is Input.Unavailable -> return value
            is Input.Provided -> value.value
        }
        return Input.Provided(DualSettings(default, percent, after))
    }

    /**
     * Whether Bolo starts with dual delivery on: the default of the profile, or the amounts of fat and protein from
     * which the web of Legacy switches it on. It only preselects a switch the user can change.
     */
    fun preselected(settings: Input<DualSettings>, nutrition: MealNutrition): Boolean {
        fun grams(input: Input<org.bolusai.engine.candidate.Quantity>) = (input as? Input.Provided)?.value?.value
        return (settings as? Input.Provided)?.value?.enabledByDefault == true ||
            DualSplit.autoEnabled(grams(nutrition.fat), grams(nutrition.protein))
    }

    /** The delivery of [result], or null while its total is blocked. */
    fun resolve(request: CandidateRequest, result: CandidateResult, settings: Input<DualSettings>): BolusDelivery? {
        val total = (result.total as? StepOutcome.Computed)?.units ?: return null
        if (!request.dualDelivery) return BolusDelivery.Single(total)
        val carbs = (request.carbs as? Input.Provided)?.value?.grams?.value ?: 0.0
        if (carbs > 0.0 && total > 0.0) {
            val dual = when (settings) {
                is Input.Unavailable -> return BolusDelivery.Single(total, settings.cause)
                is Input.Provided -> settings.value
            }
            val step = ((request.profile as? Input.Provided)?.value?.roundStep as? Input.Provided)?.value?.value
                ?: return BolusDelivery.Single(total, "round_step.unknown")
            return when (val split = DualSplit.calculate(total, step, dual.percentNow, dual.afterMinutes)) {
                is DualSplitOutcome.Blocked -> BolusDelivery.Single(total, split.causes.first())
                is DualSplitOutcome.Split -> if (split.laterUnits > 0.0) {
                    BolusDelivery.Dual(split.nowUnits, split.laterUnits, split.afterMinutes, total, byPercentage = true)
                } else BolusDelivery.Single(total)
            }
        }
        // Without carbohydrates Legacy keeps the split of the engine, when it has one.
        val engine = result.delivery as? DeliveryOutcome.Split ?: return BolusDelivery.Single(total)
        return if (engine.laterUnits > 0.0) {
            BolusDelivery.Dual(engine.upfrontUnits, engine.laterUnits, engine.durationMinutes, total, byPercentage = false)
        } else BolusDelivery.Single(total)
    }

    /** The plan the user still has to act on, as Legacy forgets it six hours after it was made. Unknown is no plan shown. */
    fun pending(plans: DualPlanRead?, atEpochMs: Long): DualPlan? =
        (plans as? DualPlanRead.Available)?.state?.pending(atEpochMs, DualSplitRules.LEGACY_PLAN_EXPIRY_MS)
}
