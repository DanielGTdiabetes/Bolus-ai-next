package org.bolusai.engine.candidate

/**
 * Provenance of the rule for carbohydrates added to a meal that already has its dose (ADR 0107). It does not come from
 * Legacy: `bolus_ai` has no such declaration, and a second calculation there corrects the glucose again. Owner decision
 * of 2026-12-12 («Sí, añádelo», to «que calcule solo el extra, sin corrección»; «un recálculo, que pueda venir también
 * del escáner o de myfitnesspal o manualmente como lo hace ahora el bolo»).
 *
 * The rule adds no figure. The added carbohydrates, fibre, fat and protein are dosed by the same steps as any meal. A
 * positive correction is withheld, because the glucose is rising from the meal just eaten while its dose is still
 * acting; a negative correction still reduces the dose and the low-glucose stop still applies, as in the alcohol mode
 * (ADR 0079). The upfront part is rounded to the nearest step whatever the sensor arrow says (ADR 0090). Candidate
 * rule: [VALIDATION] stays pending and every result keeps `usableForTreatment = false`.
 */
public object MealAdditionRules {
    public const val ID: String = "meal-addition-candidate-v1"
    public const val VALIDATION: String = "pending"

    /** The request was declared as an addition to a meal already dosed. */
    public const val DECLARED: String = "meal_addition.declared"

    /** A positive correction was computed and not applied; fact `meal_addition_withheld_correction_u`. */
    public const val CORRECTION_WITHHELD: String = "meal_addition.correction_withheld"
}