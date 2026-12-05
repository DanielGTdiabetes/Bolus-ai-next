package org.bolusai.engine.candidate

import org.bolusai.engine.EngineIdentity
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Provenance of the candidate rule set (ADR 0024). Observed in Legacy, not approved: [VALIDATION] stays pending and
 * every result is a test result.
 */
public object CandidateRuleSet {
    public const val ID: String = "legacy-backend-core-candidate-v6"
    public const val LEGACY_REPOSITORY: String = "DanielGTdiabetes/bolus_ai"
    public const val LEGACY_SHA: String = "bcac891d85e6fb3e84398c118061e6aeae3f73f1"
    public const val LEGACY_SOURCE: String = "backend/app/services/bolus_engine.py::_calculate_core"
    public const val VALIDATION: String = "pending"

    /** Glucose threshold observed as the Legacy hard stop `bg_mgdl < 70` (LC-007). Candidate, not approved. */
    public const val LEGACY_HYPO_STOP_MG_DL: Double = 70.0

    /** Legacy treats `cr <= 0.1` and `isf <= 5` as invalid and substitutes literals; Next blocks instead. */
    public const val LEGACY_INVALID_CARB_RATIO_AT_OR_BELOW: Double = 0.1
    public const val LEGACY_INVALID_SENSITIVITY_AT_OR_BELOW_MG_DL: Double = 5.0

    /** Warsaw literals observed in Legacy (LC-008): kcal per gram, kcal and carbohydrate grams per FPU. */
    public const val LEGACY_KCAL_PER_G_FAT: Double = 9.0
    public const val LEGACY_KCAL_PER_G_PROTEIN: Double = 4.0
    public const val LEGACY_KCAL_PER_FPU: Double = 100.0
    public const val LEGACY_CARBS_G_PER_FPU: Double = 10.0

    /** Legacy applies Warsaw only when fat and protein exceed 50 kcal (`if total_kcal > 50`). */
    public const val LEGACY_WARSAW_ABOVE_KCAL: Double = 50.0

    /**
     * Exercise reduction observed in Legacy `EXERCISE_REDUCTION_TABLE` and `calculate_exercise_reduction`: the
     * fraction at 60 and at 120 minutes per intensity, linear from 0 to 60 and from 60 to 120, constant after 120,
     * and never above [LEGACY_EXERCISE_MAX_REDUCTION]. Candidate, not approved.
     */
    public const val LEGACY_EXERCISE_MAX_REDUCTION: Double = 0.9

    public fun legacyExerciseReductionAt60(intensity: ExerciseIntensity): Double = when (intensity) {
        ExerciseIntensity.LOW -> 0.15
        ExerciseIntensity.MODERATE -> 0.30
        ExerciseIntensity.HIGH -> 0.45
    }

    public fun legacyExerciseReductionAt120(intensity: ExerciseIntensity): Double = when (intensity) {
        ExerciseIntensity.LOW -> 0.30
        ExerciseIntensity.MODERATE -> 0.55
        ExerciseIntensity.HIGH -> 0.75
    }

    /** Legacy features outside this candidate set. They are not applied and the result says so. */
    public val NOT_APPLIED: List<String> = listOf(
        "autosens", "techne_rounding",
    )

    /**
     * Legacy `_calculate_core` lines 148-160 (ADR 0071): `cr = inp.cr / effective_ratio`, `isf = inp.isf /
     * effective_ratio`, applied whenever a ratio is passed; the explain line and the «(Base …)» notes only when
     * `abs(effective_ratio - 1.0) > 0.01`. The invalid-value checks above read the adjusted values, as in Legacy.
     */
    public const val LEGACY_AUTOSENS_SHOWN_ABOVE: Double = 0.01

    /**
     * Legacy `duration_min = 240` for the extended part of a dual delivery that comes from the Warsaw component
     * (ADR 0038). The fibre extension of Legacy (120 min) never happens: its `is_high_fiber` is always false.
     */
    public const val LEGACY_DUAL_WARSAW_DURATION_MINUTES: Int = 240
}

/** Steps of the candidate rule set, in the order of Legacy `_calculate_core`. */
public enum class CandidateStep(public val code: String, public val legacyReference: String) {
    MEAL("meal", "meal_u = eff_carbs / cr (+ warsaw_ins in simple mode); eff_carbs = max(0, carbs_g - fiber_g * fiber_factor)"),
    EXTENDED("extended", "warsaw_later_u = fpu_count * 10 * warsaw_factor_dual / cr when total_kcal >= warsaw_trigger"),
    CORRECTION("correction", "corr_u = (bg_mgdl - target_mgdl) / isf"),
    CORRECTION_LIMIT("correction_limit", "if corr_u > max_correction_u: corr_u = max_correction_u"),
    IOB("iob", "upfront_net = max(0, meal_u + min(corr_u, 0) + max(max(corr_u, 0) - iob_u, 0))"),
    IOB_CEILING("iob_ceiling", "if max_iob_u > 0 and iob_u + upfront_net + later_base > max_iob_u: " +
        "allowed = max(0, max_iob_u - iob_u); upfront_net = min(upfront_net, allowed); later_base = the rest of allowed"),
    EXERCISE("exercise", "final_upfront = upfront_net * (1 - min(reduction, 0.9)); final_later likewise"),
    ROUNDING("rounding", "final_total = _round_step(final_upfront) + _round_step(final_later)"),
    MAX_BOLUS("max_bolus", "if final_total > max_bolus_u: final_total = max_bolus_u"),
    HYPO_STOP("hypo_stop", "if bg_mgdl < 70: final_total = 0"),
}

/** One named number shown in the breakdown. Keys are stable codes; the UI translates them. */
public data class Fact(public val key: String, public val value: Double)

public sealed interface StepOutcome {
    public data class Computed(public val units: Double, public val facts: List<Fact>) : StepOutcome

    /** Stable causes, never a value. A step that depends on a blocked one is blocked with `depends_on.<step>`. */
    public data class Blocked(public val causes: List<String>) : StepOutcome {
        init { require(causes.isNotEmpty()) { "engine.blocked_without_cause" } }
    }
}

public data class StepResult(public val step: CandidateStep, public val outcome: StepOutcome)

/**
 * Full output: steps, total, warnings, rules not applied, engine and rule set identity and the input fingerprint.
 * [usableForTreatment] is always false.
 */
public data class CandidateResult(
    public val engineVersion: String,
    public val ruleSetId: String,
    public val legacySha: String,
    public val inputFingerprintSha256: String,
    public val steps: List<StepResult>,
    public val total: StepOutcome,
    public val warnings: List<String>,
    public val notApplied: List<String>,
    /** How [total] is delivered (ADR 0038). It never changes the total; blocked exactly when the total is. */
    public val delivery: DeliveryOutcome,
    /** The Autosens input echoed for the screen and the audit (ADR 0071); facts carry the base and adjusted ratios. */
    public val sensitivityAdjustment: SensitivityAdjustment = SensitivityAdjustment.Off,
) {
    public val usableForTreatment: Boolean get() = false
    public val ruleValidation: String get() = CandidateRuleSet.VALIDATION

    public fun step(step: CandidateStep): StepOutcome = steps.first { it.step == step }.outcome
}

/**
 * Delivery of the total, as Legacy returns `upfront_u`, `later_u` and `duration_min` (ADR 0038). With dual delivery
 * off, or without an extended part, everything is given now. The split is observed behaviour, not approved.
 */
public sealed interface DeliveryOutcome {
    public data class Split(public val upfrontUnits: Double, public val laterUnits: Double, public val durationMinutes: Int) :
        DeliveryOutcome

    public data class Blocked(public val causes: List<String>) : DeliveryOutcome {
        init { require(causes.isNotEmpty()) { "engine.blocked_without_cause" } }
    }
}

/**
 * Single implementation of the candidate calculation (ADR 0024). Deterministic and pure: same request, same result.
 * It does not decide freshness, does not convert units and never turns an absent input into zero. An absence
 * blocks only the steps that need it.
 */
public object CandidateEngine {
    public fun calculate(request: CandidateRequest): CandidateResult {
        val warnings = linkedSetOf(Warnings.TEST_ONLY, Warnings.RULES_NOT_APPROVED)
        // ADR 0071: Autosens divides both ratios; Off changes nothing at all, not even the facts.
        val autosens = request.sensitivityAdjustment as? SensitivityAdjustment.Applied
        if (autosens != null) warnings += Warnings.AUTOSENS_APPLIED
        val profile = request.profile
        val minute = request.localMinuteOfDay

        fun parameter(name: String, segments: (ProfileSnapshot) -> List<SegmentValue>): Input<Quantity> {
            val snapshot = when (profile) {
                is Input.Unavailable -> return profile
                is Input.Provided -> profile.value
            }
            if (!snapshot.dataConfirmed) return Input.Unavailable("profile.unconfirmed")
            val at = when (minute) {
                is Input.Unavailable -> return minute
                is Input.Provided -> minute.value
            }
            val list = segments(snapshot)
            if (!coversDay(list)) return Input.Unavailable("profile.$name.segments_invalid")
            return when (val value = list.first { at >= it.startMinute && at < it.endMinute }.value) {
                is Input.Unavailable -> Input.Unavailable("profile.$name.not_configured")
                is Input.Provided -> value
            }
        }

        /** A profile-wide limit of the confirmed version; the producer's cause travels unchanged when it is absent. */
        fun limit(select: (ProfileSnapshot) -> Input<Quantity>): Input<Quantity> = when (profile) {
            is Input.Unavailable -> profile
            is Input.Provided ->
                if (!profile.value.dataConfirmed) Input.Unavailable("profile.unconfirmed") else select(profile.value)
        }

        val carbRatio = parameter("carb_ratio") { it.carbRatio }
        val sensitivity = parameter("sensitivity") { it.sensitivity }
        val target = parameter("target") { it.target }
        val profileUnit: Input<GlucoseUnitCode> = when (profile) {
            is Input.Unavailable -> profile
            is Input.Provided -> when (val unit = profile.value.glucoseUnit) {
                is Input.Unavailable -> Input.Unavailable("profile.glucose_unit.not_configured")
                is Input.Provided -> unit
            }
        }

        val glucose = request.glucose
        if (glucose is Input.Provided) {
            warnings += Warnings.FRESHNESS_NOT_APPROVED
            if (!glucose.value.measurementTimeVerified) warnings += Warnings.MEASUREMENT_TIME_UNVERIFIED
            if (glucose.value.origin == GlucoseOrigin.DEXCOM_PERMISSION_SET) warnings += Warnings.DEXCOM_NOT_ATTRIBUTED
        }
        (request.iob as? Input.Provided)?.let {
            warnings += when (it.value.origin) {
                IobValue.CALCULATED -> Warnings.CALCULATED_IOB
                IobValue.REPLAYED -> Warnings.REPLAYED_IOB
                else -> Warnings.MANUAL_IOB
            }
        }
        val roundStep = limit { it.roundStep }
        val maxBolus = limit { it.maxBolus }
        val maxCorrection = limit { it.maxCorrection }
        val fiberFactor = limit { it.nutritionRules.fiberFactor }
        val fiberThreshold = limit { it.nutritionRules.fiberThresholdG }
        val warsawSimple = limit { it.nutritionRules.warsawFactorSimple }
        val warsawDual = limit { it.nutritionRules.warsawFactorDual }
        val warsawTrigger = limit { it.nutritionRules.warsawTriggerKcal }
        val maxIob = limit { it.maxIob }
        val minBolusInterval = limit { it.minBolusIntervalMin }

        val steps = mutableListOf<StepResult>()

        // A) Meal: fibre deduction, carbohydrates and Warsaw (ADR 0029). Zero grams needs no ratio, as in Legacy.
        // The extended Warsaw component is kept apart until rounding, as Legacy keeps `warsaw_later_u`.
        var extendedU = 0.0
        val meal: StepOutcome = run {
            val causes = mutableListOf<String>()
            val facts = mutableListOf<Fact>()
            fun <T> read(input: Input<T>): T? = when (input) {
                is Input.Unavailable -> { causes += input.cause; null }
                is Input.Provided -> input.value
            }
            fun isZero(input: Input<Quantity>) = input is Input.Provided && input.value.value == 0.0
            val carbs = when (val c = request.carbs) {
                is Input.Unavailable -> return@run blocked(c.cause)
                is Input.Provided -> c.value.grams.value
            }
            facts += Fact("carbs_g", carbs)

            // Fibre. A factor of 0 is the Legacy switch off: the fibre amount is then not read.
            var effectiveCarbs = carbs
            if (carbs > 0.0 && !isZero(fiberFactor)) {
                val fiber = read(request.nutrition.fiber)?.value
                if (fiber != null) {
                    facts += Fact("fiber_g", fiber)
                    if (fiber >= carbs) {
                        // Legacy high-fibre rule: nothing is deducted.
                        facts += Fact("fiber_at_or_above_carbs", 1.0)
                    } else if (fiber > 0.0) {
                        val factor = read(fiberFactor)?.value
                        val threshold = read(fiberThreshold)?.value
                        if (factor != null && threshold != null && fiber > threshold) {
                            val deduction = fiber * factor
                            effectiveCarbs = max(0.0, carbs - deduction)
                            facts += Fact("fiber_deduction_g", deduction)
                        }
                    }
                }
            }
            facts += Fact("effective_carbs_g", effectiveCarbs)

            // Warsaw. Both factors at 0 are the Legacy switch off: fat and protein are then not read.
            var warsawSimpleCarbs: Double? = null
            var warsawExtendedCarbs: Double? = null
            if (!(isZero(warsawSimple) && isZero(warsawDual))) {
                val fat = read(request.nutrition.fat)?.value
                val protein = read(request.nutrition.protein)?.value
                if (fat != null && protein != null && (fat > 0.0 || protein > 0.0)) {
                    val kcalFat = fat * CandidateRuleSet.LEGACY_KCAL_PER_G_FAT
                    val kcalProtein = protein * CandidateRuleSet.LEGACY_KCAL_PER_G_PROTEIN
                    val kcal = kcalFat + kcalProtein
                    facts += Fact("warsaw_kcal", kcal)
                    if (kcal > CandidateRuleSet.LEGACY_WARSAW_ABOVE_KCAL) {
                        val fpu = kcal / CandidateRuleSet.LEGACY_KCAL_PER_FPU
                        facts += Fact("warsaw_fpu", fpu)
                        // The strategy is read only here, where it decides between the two factors (ADR 0048).
                        val dual = when (read(request.warsawStrategy)) {
                            WarsawStrategy.NORMAL -> false
                            WarsawStrategy.AUTO -> read(warsawTrigger)?.value?.let { kcal >= it }
                            null -> null
                        }
                        when (dual) {
                            true -> read(warsawDual)?.value?.let {
                                warsawExtendedCarbs = fpu * CandidateRuleSet.LEGACY_CARBS_G_PER_FPU * it
                                facts += Fact("warsaw_factor_dual", it)
                            }
                            false -> read(warsawSimple)?.value?.let {
                                warsawSimpleCarbs = fpu * CandidateRuleSet.LEGACY_CARBS_G_PER_FPU * it
                                facts += Fact("warsaw_factor_simple", it)
                            }
                            null -> Unit
                        }
                    }
                }
            }
            if (causes.isNotEmpty()) return@run StepOutcome.Blocked(causes.distinct())

            val needsRatio = effectiveCarbs > 0.0 || warsawSimpleCarbs != null || warsawExtendedCarbs != null
            if (!needsRatio) return@run StepOutcome.Computed(0.0, facts)
            val baseCr = when (carbRatio) {
                is Input.Unavailable -> return@run blocked(carbRatio.cause)
                is Input.Provided -> carbRatio.value.value
            }
            val cr = if (autosens == null) baseCr else baseCr / autosens.ratio
            if (cr <= CandidateRuleSet.LEGACY_INVALID_CARB_RATIO_AT_OR_BELOW) {
                return@run blocked(if (autosens == null) "profile.carb_ratio.invalid_for_candidate"
                    else "autosens.carb_ratio_adjusted.invalid_for_candidate")
            }
            facts += Fact("carb_ratio_g_per_u", cr)
            if (autosens != null) {
                facts += Fact("carb_ratio_base_g_per_u", baseCr)
                facts += Fact("autosens_ratio", autosens.ratio)
            }
            var mealU = if (effectiveCarbs > 0.0) effectiveCarbs / cr else 0.0
            warsawSimpleCarbs?.let {
                val units = it / cr
                mealU += units
                facts += Fact("warsaw_simple_u", units)
            }
            warsawExtendedCarbs?.let { extendedU = it / cr }
            StepOutcome.Computed(mealU, facts)
        }
        steps += StepResult(CandidateStep.MEAL, meal)
        val extended: StepOutcome = after(meal, CandidateStep.MEAL) { StepOutcome.Computed(extendedU, emptyList()) }
        steps += StepResult(CandidateStep.EXTENDED, extended)

        // B) Correction. Traced only in mg/dL; nothing is converted.
        val glucoseMgDl: Input<Double> = when (glucose) {
            is Input.Unavailable -> glucose
            is Input.Provided ->
                if (glucose.value.unit != GlucoseUnitCode.MG_DL) Input.Unavailable("glucose.unit_not_traced_for_candidate")
                else Input.Provided(glucose.value.value.value)
        }
        // ADR 0039, as Legacy `bg_mgdl=None` and a stale reading: without a usable glucose there is no correction, the
        // meal is still dosed and the result says so. Only an absent glucose does this; a glucose in a unit this rule
        // set does not trace still blocks.
        val noGlucose = glucose is Input.Unavailable
        if (noGlucose) warnings += Warnings.NO_GLUCOSE_NO_CORRECTION
        val correction: StepOutcome = run {
            if (noGlucose) return@run StepOutcome.Computed(0.0, listOf(Fact("glucose_known", 0.0)))
            val causes = mutableListOf<String>()
            if (glucoseMgDl is Input.Unavailable) causes += glucoseMgDl.cause
            when (profileUnit) {
                is Input.Unavailable -> causes += profileUnit.cause
                is Input.Provided -> if (profileUnit.value != GlucoseUnitCode.MG_DL) {
                    causes += "profile.glucose_unit.not_traced_for_candidate"
                }
            }
            if (target is Input.Unavailable) causes += target.cause
            if (sensitivity is Input.Unavailable) causes += sensitivity.cause
            if (causes.isNotEmpty()) return@run StepOutcome.Blocked(causes.distinct())
            val bg = (glucoseMgDl as Input.Provided).value
            val tgt = (target as Input.Provided).value.value
            val baseIsf = (sensitivity as Input.Provided).value.value
            val isf = if (autosens == null) baseIsf else baseIsf / autosens.ratio
            if (isf <= CandidateRuleSet.LEGACY_INVALID_SENSITIVITY_AT_OR_BELOW_MG_DL) {
                return@run blocked(if (autosens == null) "profile.sensitivity.invalid_for_candidate"
                    else "autosens.sensitivity_adjusted.invalid_for_candidate")
            }
            val facts = mutableListOf(Fact("glucose_mg_dl", bg), Fact("target_mg_dl", tgt), Fact("sensitivity_mg_dl_per_u", isf))
            if (autosens != null) {
                facts += Fact("sensitivity_base_mg_dl_per_u", baseIsf)
                facts += Fact("autosens_ratio", autosens.ratio)
            }
            StepOutcome.Computed((bg - tgt) / isf, facts)
        }
        steps += StepResult(CandidateStep.CORRECTION, correction)

        val limited: StepOutcome = after(correction, CandidateStep.CORRECTION) { raw ->
            // No correction to limit: the maximum correction is not needed, as in Legacy.
            if (noGlucose) return@after StepOutcome.Computed(0.0, listOf(Fact("glucose_known", 0.0)))
            val limit = when (val m = maxCorrection) {
                is Input.Unavailable -> return@after blocked(m.cause)
                is Input.Provided -> m.value.value
            }
            val value = if (raw > limit) limit else raw
            StepOutcome.Computed(value, listOf(Fact("raw_u", raw), Fact("max_correction_u", limit),
                Fact("limited", if (raw > limit) 1.0 else 0.0)))
        }
        steps += StepResult(CandidateStep.CORRECTION_LIMIT, limited)

        // C) IOB only offsets a positive correction; a negative correction reduces the meal component.
        val upfront: StepOutcome = run {
            val causes = mutableListOf<String>()
            if (meal is StepOutcome.Blocked) causes += "depends_on.${CandidateStep.MEAL.code}"
            if (limited is StepOutcome.Blocked) causes += "depends_on.${CandidateStep.CORRECTION_LIMIT.code}"
            val iob = request.iob
            if (iob is Input.Unavailable) causes += iob.cause
            if (causes.isNotEmpty()) return@run StepOutcome.Blocked(causes)
            val mealU = (meal as StepOutcome.Computed).units
            val corrU = (limited as StepOutcome.Computed).units
            val iobU = (iob as Input.Provided).value.unitsValue
            val positive = max(corrU, 0.0)
            val lowAdjustment = min(corrU, 0.0)
            val afterIob = max(positive - iobU, 0.0)
            val applied = positive - afterIob
            StepOutcome.Computed(max(0.0, mealU + lowAdjustment + afterIob), listOf(
                Fact("iob_u", iobU), Fact("iob_applied_to_correction_u", applied),
                Fact("correction_after_iob_u", afterIob), Fact("low_glucose_adjustment_u", lowAdjustment)))
        }
        steps += StepResult(CandidateStep.IOB, upfront)

        // 4b) Stacking warning (ADR 0033). Legacy only warns; it never changes the dose, and neither does this. What
        // Legacy leaves unsaid (no interval, no last bolus) is said here with its own code.
        when (minBolusInterval) {
            is Input.Unavailable -> warnings += Warnings.STACKING_INTERVAL_UNKNOWN
            is Input.Provided -> {
                val interval = minBolusInterval.value.value
                // An interval of 0 is the Legacy switch off: the last bolus is then not read.
                if (interval > 0.0) when (val last = request.lastBolus) {
                    is Input.Unavailable -> warnings += Warnings.STACKING_LAST_BOLUS_UNKNOWN
                    is Input.Provided -> when (val known = last.value) {
                        is LastBolus.MinutesAgo -> if (known.minutes < interval) warnings += Warnings.STACKING_BELOW_MIN_INTERVAL
                        // No dose in a window shorter than the interval does not prove there was none inside it.
                        is LastBolus.NoneInLast -> if (known.minutes < interval) warnings += Warnings.STACKING_LAST_BOLUS_UNKNOWN
                    }
                }
            }
        }

        // 4c) IOB ceiling (ADR 0033), before the exercise reduction as in Legacy. The upfront part is cut first and the
        // extended part gets what is left. A ceiling of 0 is the Legacy "no limit", declared.
        var extendedAfterCeiling = 0.0
        val ceiled: StepOutcome = after(upfront, CandidateStep.IOB) { value ->
            val later = (extended as StepOutcome.Computed).units
            val ceiling = when (maxIob) {
                is Input.Unavailable -> return@after blocked(maxIob.cause)
                is Input.Provided -> maxIob.value.value
            }
            extendedAfterCeiling = later
            if (ceiling <= 0.0) {
                return@after StepOutcome.Computed(value, listOf(Fact("max_iob_u", ceiling), Fact("limited", 0.0)))
            }
            val iobU = (request.iob as Input.Provided).value.unitsValue
            val projected = iobU + value + later
            if (projected <= ceiling) {
                return@after StepOutcome.Computed(value, listOf(Fact("max_iob_u", ceiling), Fact("iob_u", iobU),
                    Fact("projected_iob_u", projected), Fact("limited", 0.0)))
            }
            val allowed = max(0.0, ceiling - iobU)
            val cutUpfront: Double
            if (value > allowed) {
                cutUpfront = allowed
                extendedAfterCeiling = 0.0
            } else {
                cutUpfront = value
                extendedAfterCeiling = max(0.0, allowed - value)
            }
            warnings += Warnings.MAX_IOB_LIMITED
            StepOutcome.Computed(cutUpfront, listOf(Fact("max_iob_u", ceiling), Fact("iob_u", iobU),
                Fact("projected_iob_u", projected), Fact("allowed_u", allowed), Fact("before_ceiling_u", value),
                Fact("extended_before_ceiling_u", later), Fact("extended_after_ceiling_u", extendedAfterCeiling),
                Fact("limited", 1.0)))
        }
        steps += StepResult(CandidateStep.IOB_CEILING, ceiled)

        // 5) Exercise (ADR 0031). The same reduction applies to the upfront and to the extended part, before rounding.
        var extendedAfterExercise = 0.0
        val exercised: StepOutcome = after(ceiled, CandidateStep.IOB_CEILING) { value ->
            val later = extendedAfterCeiling
            val plan = when (val e = request.exercise) {
                is Input.Unavailable -> return@after blocked(e.cause)
                is Input.Provided -> e.value
            }
            when (plan) {
                ExercisePlan.NotPlanned -> {
                    extendedAfterExercise = later
                    StepOutcome.Computed(value, listOf(Fact("exercise_planned", 0.0)))
                }
                is ExercisePlan.Planned -> {
                    val reduction = min(exerciseReduction(plan.minutes, plan.intensity),
                        CandidateRuleSet.LEGACY_EXERCISE_MAX_REDUCTION)
                    // Legacy applies it only when minutes > 0; with 0 minutes the reduction is 0 and nothing changes.
                    extendedAfterExercise = if (plan.minutes > 0) later * (1.0 - reduction) else later
                    StepOutcome.Computed(if (plan.minutes > 0) value * (1.0 - reduction) else value, listOf(
                        Fact("exercise_planned", 1.0), Fact("exercise_minutes", plan.minutes.toDouble()),
                        Fact("exercise_reduction", reduction), Fact("before_exercise_u", value),
                        Fact("extended_after_exercise_u", extendedAfterExercise)))
                }
            }
        }
        steps += StepResult(CandidateStep.EXERCISE, exercised)

        // 6) Rounding. Kotlin round() is half-even, like Python round() in Legacy. Upfront and extended parts are
        // rounded apart and then added, as Legacy does before any delivery split.
        var deliveryUpfront = 0.0
        var deliveryLater = 0.0
        val rounded: StepOutcome = after(exercised, CandidateStep.EXERCISE) { value ->
            val later = extendedAfterExercise
            val step = when (val s = roundStep) {
                is Input.Unavailable -> return@after blocked(s.cause)
                is Input.Provided -> s.value.value
            }
            if (step <= 0.0) return@after blocked("round_step.not_positive")
            val roundedUpfront = round(value / step) * step
            val roundedLater = round(later / step) * step
            deliveryUpfront = roundedUpfront
            deliveryLater = roundedLater
            StepOutcome.Computed(roundedUpfront + roundedLater, listOf(Fact("unrounded_u", value),
                Fact("round_step_u", step), Fact("rounded_upfront_u", roundedUpfront),
                Fact("unrounded_extended_u", later), Fact("rounded_extended_u", roundedLater)))
        }
        steps += StepResult(CandidateStep.ROUNDING, rounded)

        val capped: StepOutcome = after(rounded, CandidateStep.ROUNDING) { value ->
            val limit = when (val m = maxBolus) {
                is Input.Unavailable -> return@after blocked(m.cause)
                is Input.Provided -> m.value.value
            }
            if (value > limit) {
                warnings += Warnings.MAX_BOLUS_LIMITED
                // Legacy takes the excess from the upfront part first. When the upfront part is smaller than the
                // excess, Legacy zeroes it and then subtracts the whole excess from the extended part (it reads the
                // upfront part after zeroing it), so the parts add up to less than the total. Copied as observed.
                val excess = value - limit
                if (deliveryUpfront >= excess) deliveryUpfront -= excess
                else {
                    deliveryUpfront = 0.0
                    deliveryLater = max(0.0, deliveryLater - excess)
                }
            }
            StepOutcome.Computed(if (value > limit) limit else value, listOf(Fact("before_limit_u", value),
                Fact("max_bolus_u", limit), Fact("limited", if (value > limit) 1.0 else 0.0)))
        }
        steps += StepResult(CandidateStep.MAX_BOLUS, capped)

        // Hard stop. Evaluated whenever glucose in mg/dL is known, even if the dose is blocked, so the warning shows.
        val belowHypoStop = (glucoseMgDl as? Input.Provided)?.value?.let { it < CandidateRuleSet.LEGACY_HYPO_STOP_MG_DL }
        if (belowHypoStop == true) warnings += Warnings.BELOW_HYPO_STOP
        val total: StepOutcome = after(capped, CandidateStep.MAX_BOLUS) { value ->
            when (belowHypoStop) {
                // Legacy evaluates its hard stop only with a glucose value (`if inp.bg_mgdl and inp.bg_mgdl < 70`).
                null -> if (noGlucose) StepOutcome.Computed(value, listOf(Fact("before_stop_u", value),
                    Fact("glucose_known", 0.0), Fact("applied", 0.0)))
                    else blocked((glucoseMgDl as Input.Unavailable).cause)
                true -> StepOutcome.Computed(0.0, listOf(Fact("before_stop_u", value),
                    Fact("threshold_mg_dl", CandidateRuleSet.LEGACY_HYPO_STOP_MG_DL), Fact("applied", 1.0)))
                false -> StepOutcome.Computed(value, listOf(Fact("before_stop_u", value),
                    Fact("threshold_mg_dl", CandidateRuleSet.LEGACY_HYPO_STOP_MG_DL), Fact("applied", 0.0)))
            }
        }
        steps += StepResult(CandidateStep.HYPO_STOP, total)

        // Delivery (ADR 0038), after every dosing rule and limit, as Legacy: it is metadata of the total.
        val delivery: DeliveryOutcome = when (total) {
            is StepOutcome.Blocked -> DeliveryOutcome.Blocked(total.causes)
            is StepOutcome.Computed -> {
                if (belowHypoStop == true) { deliveryUpfront = 0.0; deliveryLater = 0.0 }
                if (deliveryLater > 0 && !request.dualDelivery) { deliveryUpfront = total.units; deliveryLater = 0.0 }
                // An extended part exists only from the Warsaw component, so its duration is always the Warsaw one.
                DeliveryOutcome.Split(deliveryUpfront, deliveryLater,
                    if (deliveryLater > 0) CandidateRuleSet.LEGACY_DUAL_WARSAW_DURATION_MINUTES else 0)
            }
        }

        return CandidateResult(
            engineVersion = EngineIdentity.VERSION,
            ruleSetId = CandidateRuleSet.ID,
            legacySha = CandidateRuleSet.LEGACY_SHA,
            inputFingerprintSha256 = EngineSha256.hex(CandidateCodec.encode(request).encodeToByteArray()),
            steps = steps,
            total = total,
            warnings = warnings.toList(),
            notApplied = if (autosens == null) CandidateRuleSet.NOT_APPLIED
                else CandidateRuleSet.NOT_APPLIED.filterNot { it == "autosens" },
            delivery = delivery,
            sensitivityAdjustment = request.sensitivityAdjustment,
        )
    }

    private fun blocked(cause: String) = StepOutcome.Blocked(listOf(cause))

    /** Legacy `calculate_exercise_reduction`, with its operation order. */
    internal fun exerciseReduction(minutes: Int, intensity: ExerciseIntensity): Double {
        if (minutes <= 0) return 0.0
        val at60 = CandidateRuleSet.legacyExerciseReductionAt60(intensity)
        val at120 = CandidateRuleSet.legacyExerciseReductionAt120(intensity)
        return when {
            minutes <= 60 -> at60 * (minutes / 60.0)
            minutes <= 120 -> at60 + (at120 - at60) * ((minutes - 60) / 60.0)
            else -> at120
        }
    }

    private inline fun after(previous: StepOutcome, step: CandidateStep, next: (Double) -> StepOutcome): StepOutcome =
        when (previous) {
            is StepOutcome.Blocked -> blocked("depends_on.${step.code}")
            is StepOutcome.Computed -> next(previous.units)
        }

    private fun coversDay(segments: List<SegmentValue>): Boolean =
        segments.isNotEmpty() && segments.first().startMinute == 0 &&
            segments.last().endMinute == CandidateRequest.MINUTES_PER_DAY &&
            segments.all { it.endMinute > it.startMinute } &&
            segments.zipWithNext().all { (a, b) -> a.endMinute == b.startMinute }
}

/** Stable warning codes. They never carry values. */
public object Warnings {
    public const val TEST_ONLY: String = "result.test_only_not_for_treatment"
    public const val RULES_NOT_APPROVED: String = "rules.candidate_validation_pending"
    public const val FRESHNESS_NOT_APPROVED: String = "glucose.freshness_policy_not_approved"
    public const val MEASUREMENT_TIME_UNVERIFIED: String = "glucose.measurement_time_unverified"
    public const val DEXCOM_NOT_ATTRIBUTED: String = "glucose.sender_not_attributed_to_dexcom"
    public const val MANUAL_IOB: String = "iob.manual_entry_unverified"

    /** IOB computed by the candidate IOB rules from the local dose history (ADR 0028); validation pending. */
    public const val CALCULATED_IOB: String = "iob.calculated_candidate_unverified"
    /** IOB copied from a stored Legacy calculation for the shadow replay (ADR 0030). */
    public const val REPLAYED_IOB: String = "iob.replayed_from_legacy_trace"
    public const val MAX_BOLUS_LIMITED: String = "max_bolus.limited"

    /** The dose was cut so that IOB plus dose does not exceed the declared ceiling (ADR 0033). */
    public const val MAX_IOB_LIMITED: String = "max_iob.limited"

    /** Legacy stacking warning: the last bolus is more recent than the declared minimum interval. Dose unchanged. */
    public const val STACKING_BELOW_MIN_INTERVAL: String = "stacking.last_bolus_below_min_interval"

    /** The interval is declared but the time of the last bolus is not known, so the check could not be made. */
    public const val STACKING_LAST_BOLUS_UNKNOWN: String = "stacking.last_bolus_unknown"

    /** No minimum interval is declared in the profile version used, so the check could not be made. */
    public const val STACKING_INTERVAL_UNKNOWN: String = "stacking.min_interval_unknown"
    /** No usable glucose: no correction was calculated and the low-glucose stop could not be checked (ADR 0039). */
    public const val NO_GLUCOSE_NO_CORRECTION: String = "glucose.unavailable_no_correction"
    public const val BELOW_HYPO_STOP: String = "glucose.below_legacy_hypo_stop"

    /** Autosens divided the carb ratio and the sensitivity by its ratio (ADR 0071); facts `autosens_ratio`, `*_base_*`. */
    public const val AUTOSENS_APPLIED: String = "autosens.ratio_applied"
}

/** Canonical text of a request: the input fingerprint covers every value, unit, origin, instant and version. */
public object CandidateCodec {
    private const val MISSING = "~"

    public fun encode(request: CandidateRequest): String = buildString {
        fun line(key: String, value: String) { append(key).append('=').append(value).append('\n') }
        fun <T> input(key: String, input: Input<T>, render: (T) -> String) = line(key, when (input) {
            is Input.Unavailable -> "$MISSING${input.cause}"
            is Input.Provided -> render(input.value)
        })
        fun segments(key: String, list: List<SegmentValue>) = list.forEach { segment ->
            input("$key.${segment.startMinute}-${segment.endMinute}", segment.value) { it.text }
        }
        line("codec", "bolus-ai-next/candidate-request/v7")
        line("engine", EngineIdentity.VERSION)
        line("rule_set", CandidateRuleSet.ID)
        line("calculation_at_ms", request.calculationAtEpochMs.toString())
        input("local_minute", request.localMinuteOfDay) { it.toString() }
        input("profile", request.profile) { "v${it.version}:${it.fingerprintSha256}:confirmed=${it.dataConfirmed}" }
        (request.profile as? Input.Provided)?.value?.let { profile ->
            input("profile.glucose_unit", profile.glucoseUnit) { it.code }
            input("profile.time_zone", profile.timeZoneId) { it }
            segments("profile.carb_ratio", profile.carbRatio)
            segments("profile.sensitivity", profile.sensitivity)
            segments("profile.target", profile.target)
            input("profile.round_step", profile.roundStep) { it.text }
            input("profile.max_bolus", profile.maxBolus) { it.text }
            input("profile.max_correction", profile.maxCorrection) { it.text }
            input("profile.max_iob", profile.maxIob) { it.text }
            input("profile.min_bolus_interval", profile.minBolusIntervalMin) { it.text }
        }
        input("carbs", request.carbs) { "${it.grams.text}:${it.origin.code}" }
        input("glucose", request.glucose) {
            "${it.value.text}:${it.unit.code}:${it.origin.code}:${it.recordedAtEpochMs}:verified=${it.measurementTimeVerified}" +
                ":source=${it.sourceReference}"
        }
        input("iob", request.iob) { "${it.reference}:${it.origin}" }
        (request.profile as? Input.Provided)?.value?.nutritionRules?.let { rules ->
            input("profile.fiber_factor", rules.fiberFactor) { it.text }
            input("profile.fiber_threshold", rules.fiberThresholdG) { it.text }
            input("profile.warsaw_factor_simple", rules.warsawFactorSimple) { it.text }
            input("profile.warsaw_factor_dual", rules.warsawFactorDual) { it.text }
            input("profile.warsaw_trigger", rules.warsawTriggerKcal) { it.text }
        }
        input("meal.fiber", request.nutrition.fiber) { it.text }
        input("meal.fat", request.nutrition.fat) { it.text }
        input("meal.protein", request.nutrition.protein) { it.text }
        input("warsaw_strategy", request.warsawStrategy) { it.code }
        line("dual_delivery", request.dualDelivery.toString())
        input("exercise", request.exercise) {
            when (it) {
                ExercisePlan.NotPlanned -> "none"
                is ExercisePlan.Planned -> "${it.minutes}:${it.intensity.code}"
            }
        }
        input("last_bolus", request.lastBolus) {
            when (it) {
                is LastBolus.MinutesAgo -> "minutes_ago:${it.minutes}"
                is LastBolus.NoneInLast -> "none_in_last:${it.minutes}"
            }
        }
        // ADR 0071: only an applied Autosens adds a line, so every fingerprint with Autosens off stays as it was.
        when (val adjustment = request.sensitivityAdjustment) {
            SensitivityAdjustment.Off -> Unit
            is SensitivityAdjustment.Applied -> line("autosens",
                "${adjustment.ratio.toRawBits().toULong().toString(16).padStart(16, '0')}:${adjustment.reference}")
        }
    }
}
