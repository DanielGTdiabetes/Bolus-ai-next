package org.bolusai.engine.candidate

import kotlin.math.max
import kotlin.math.round

/**
 * Provenance of the dual plan (ADR 0038): how Legacy splits a total into a dose now and a second dose later for a pen
 * user. Observed, not approved: [VALIDATION] stays pending. The numbers a plan uses (percentage, minutes) come from the
 * profile; nothing here is a default.
 */
public object DualSplitRules {
    public const val ID: String = "legacy-dual-plan-candidate-v1"
    public const val LEGACY_REPOSITORY: String = "DanielGTdiabetes/bolus_ai"
    public const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    public const val LEGACY_SOURCE: String = "backend/app/services/bolus_split.py::create_plan (mode dual); " +
        "backend/app/models/bolus_split.py::DualSplit; frontend/src/modules/core/store.js::getDualPlan; " +
        "frontend/src/pages/BolusPage.jsx"
    public const val VALIDATION: String = "pending"

    /** Bounds of `DualSplit.percent_now` and of `DualBolusConfig.percent_now` in Legacy. */
    public const val LEGACY_PERCENT_NOW_MIN: Int = 10
    public const val LEGACY_PERCENT_NOW_MAX: Int = 90

    /** Bounds of `DualSplit.later_after_min` in Legacy; outside them its plan request is rejected. */
    public const val LEGACY_AFTER_MINUTES_MIN: Int = 15
    public const val LEGACY_AFTER_MINUTES_MAX: Int = 360

    /** The web of Legacy forgets a pending plan six hours after it was created. Kept by the owner on 2026-12-03. */
    public const val LEGACY_PLAN_EXPIRY_MS: Long = 6 * 3_600_000L

    /**
     * The web of Legacy switches dual delivery on by itself from 15 g of fat or 20 g of protein
     * (`frontend/src/pages/BolusPage.jsx:261`, `hasMacroTrigger`). Owner decision of 2026-12-06 (ADR 0089): the amounts
     * are his, declared in the profile (content schema 10); those two numbers are only the starting values of the form
     * (`DualAutoFormStart` in the profile module), never a value here.
     */
    public const val LEGACY_AUTO_ENABLE_SOURCE: String = "frontend/src/pages/BolusPage.jsx:261 hasMacroTrigger"
}

public sealed interface DualSplitOutcome {
    /** [nowUnits] and [laterUnits] are each rounded to the step; as in Legacy they may not add up to the total. */
    public data class Split(public val nowUnits: Double, public val laterUnits: Double, public val afterMinutes: Int) :
        DualSplitOutcome

    public data class Blocked(public val causes: List<String>) : DualSplitOutcome {
        init { require(causes.isNotEmpty()) { "engine.blocked_without_cause" } }
    }
}

/**
 * Single implementation of the dual plan split (ADR 0038). Pure. It never changes the total and it blocks, with stable
 * causes, on anything Legacy would reject or that has no meaning; it never substitutes a value.
 */
public object DualSplit {
    public fun calculate(totalUnits: Double, roundStep: Double, percentNow: Int, afterMinutes: Int): DualSplitOutcome {
        val causes = mutableListOf<String>()
        if (!(totalUnits > 0.0) || totalUnits.isInfinite()) causes += "dual.total_not_positive"
        if (!(roundStep > 0.0)) causes += "round_step.not_positive"
        if (percentNow !in DualSplitRules.LEGACY_PERCENT_NOW_MIN..DualSplitRules.LEGACY_PERCENT_NOW_MAX) {
            causes += "dual.percent_now.out_of_range"
        }
        if (afterMinutes !in DualSplitRules.LEGACY_AFTER_MINUTES_MIN..DualSplitRules.LEGACY_AFTER_MINUTES_MAX) {
            causes += "dual.after_minutes.out_of_range"
        }
        if (causes.isNotEmpty()) return DualSplitOutcome.Blocked(causes)
        // Legacy `round_to_step`: Python round() is half-even, like Kotlin round().
        val now = round(totalUnits * (percentNow / 100.0) / roundStep) * roundStep
        val later = round(max(0.0, totalUnits - now) / roundStep) * roundStep
        return DualSplitOutcome.Split(now, later, afterMinutes)
    }

    /**
     * Whether the meal reaches an amount from which the dual bolus is preselected, the rule of the web of Legacy
     * (`fat >= 15 || protein >= 20`) with the amounts the user declared (ADR 0089). A nutrient counts only when both its
     * grams and its amount are known: an unknown nutrient never reaches anything (absent is not zero) and an amount not
     * configured never fires. This only preselects a switch the user can change; it never changes a dose.
     */
    public fun autoEnabled(fatGrams: Double?, proteinGrams: Double?, fatAmount: Double?, proteinAmount: Double?): Boolean {
        fun reaches(grams: Double?, amount: Double?): Boolean =
            grams != null && amount != null && grams.isFinite() && amount > 0.0 && grams >= amount
        return reaches(fatGrams, fatAmount) || reaches(proteinGrams, proteinAmount)
    }
}
