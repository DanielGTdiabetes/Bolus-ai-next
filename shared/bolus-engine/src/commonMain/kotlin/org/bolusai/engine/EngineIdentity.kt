package org.bolusai.engine

/**
 * Identifies the shared engine artifact.
 *
 * Since 2026-10-12 the engine contains candidate rules observed in Legacy (ADR 0024), implemented under the owner's
 * development and testing authorization (AGENTS.md §3). None of them is clinically approved: every result is a test
 * result that cannot be used for treatment. [IMPLEMENTS_APPROVED_CLINICAL_RULES] stays false until a rule is approved.
 * Since 0.3.0 the rounding step and both maximums come from the profile version used (ADR 0025). Since 0.4.0 the
 * engine also computes a candidate IOB from an explicit dose history (ADR 0026). Since 0.10.0 the Warsaw strategy is an
 * input that may be unavailable, and blocks only a meal that needs it (ADR 0048). Since 0.11.0 a dose or meal history younger than its window computes from
 * what it has instead of blocking (ADR 0055). Since 0.12.0 a typed glucose that cannot be read blocks the correction
 * and the total instead of counting as no glucose (ADR 0082). Since 0.13.0 a total cut by a maximum bolus that is not a
 * multiple of the rounding step goes down to that multiple (ADR 0085). Since 0.14.0 the Walsh curve is the published
 * exponential model of oref0 and Loop instead of Legacy's (ADR 0097). Since 0.15.0 the fibre is never deducted from
 * the carbohydrates, which already come without it (ADR 0127).
 */
public object EngineIdentity {
    public const val ARTIFACT_NAME: String = "bolus-engine"
    public const val VERSION: String = "0.15.0-candidate"
    public const val IMPLEMENTS_APPROVED_CLINICAL_RULES: Boolean = false
}
