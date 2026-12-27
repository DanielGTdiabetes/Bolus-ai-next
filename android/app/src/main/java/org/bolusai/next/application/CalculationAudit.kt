package org.bolusai.next.application

import org.bolusai.engine.candidate.CandidateCodec
import org.bolusai.engine.candidate.CandidateRequest
import org.bolusai.engine.candidate.CandidateResult
import org.bolusai.engine.autosens.DynamicIsfOutcome
import org.bolusai.engine.autosens.LocalAutosensOutcome
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.SensitivityAdjustment
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.engine.candidate.KetoneMeasure
import org.bolusai.engine.candidate.MealAdditionRules
import org.bolusai.engine.candidate.TemporaryModeCodes
import org.bolusai.engine.candidate.TemporaryModeRules
import org.bolusai.engine.candidate.TrendRounding
import org.bolusai.engine.candidate.TrendRoundingOutcome
import org.bolusai.engine.candidate.TrendRoundingRules
import org.bolusai.engine.iob.IobCodec
import org.bolusai.engine.iob.IobOutcome
import org.bolusai.engine.iob.IobRequest
import org.bolusai.engine.iob.IobResult
import org.bolusai.engine.prebolus.PreBolusOutcome
import org.bolusai.engine.prebolus.PreBolusResult
import org.bolusai.insulin.CalculationRecord
import java.security.MessageDigest

/**
 * Builds the immutable audit record stored with a dose noted from a test calculation (ADR 0028, AGENTS.md section 6):
 * the canonical request the engine received and a line-per-fact text of what it returned. Nothing here calculates or
 * rounds; doubles are written with their exact shortest representation.
 *
 * The record explains itself without the stored settings (ADR 0034, «Copias antiguas de los ajustes»): the candidate
 * request carries every profile value used, and since result codec v2 the IOB lines also name the insulin action of
 * the IOB request (profile version and fingerprint, curve, DIA and peak, or why it was unavailable) and the dose
 * history it covered. Since v3 (ADR 0069) the record ends with the pre-bolus wait notice shown with the result: its rule
 * set, input fingerprint and stable code. Since v4 (ADR 0074) a calculation made with Autosens on ends with its block:
 * the ratio and reason the bolus used, the hybrid state, its causes and the identity of the hybrid, local and TDD
 * results, so a stored calculation explains its ratio. Since v5 (ADR 0079) a calculation made with a temporary mode on
 * ends with the block of the modes: the rule set, the sick-day decision with its ketones, fraction, TDD and its origin,
 * the supplement and when the next is possible, and the correction alcohol mode withheld. A calculation without
 * Autosens and without modes is still written as v3, byte for byte; one with Autosens only, as v4. Since v6 (ADR 0088)
 * a calculation with something the person declared ends with the `entry.*` block. Since v7 (ADR 0090)
 * a calculation made with the rounding by the arrow on ends with its block, after `entry.*` when there is one: the
 * rule set, the decision and its cause, the trend, the maximum change and the nearest, proposed and applied upfront units; with the rounding off nothing of
 * this is written and the version is the one of before. Since v8 (ADR 0107) a calculation declared as an addition to a
 * meal already dosed ends with its block: the rule set and the correction it withheld. Records already stored stay as they were written: nothing in
 * the app or in tools parses any version, the text is only kept and shown. The one exception is `MealReviewInputs.target`
 * (ADR 0128), which reads the target back from the request text to say how a meal went, never to calculate.
 */
internal object CalculationAudit {
    const val MISMATCH = "calculation_audit.request_does_not_match_result"
    /** The IOB result was not computed from the IOB request given, or only one of the two was given. */
    const val IOB_MISMATCH = "calculation_audit.iob_request_does_not_match_iob_result"
    /** The pre-bolus notice was not computed at the instant of the calculation it is recorded with. */
    const val PRE_BOLUS_MISMATCH = "calculation_audit.pre_bolus_does_not_match_result"
    /** The Autosens of the record is not the adjustment the request carried, or one of the two is missing. */
    const val AUTOSENS_MISMATCH = "calculation_audit.autosens_does_not_match_request"
    const val RESULT_CODEC = "bolus-ai-next/calculation-audit-result/v3"
    const val RESULT_CODEC_AUTOSENS = "bolus-ai-next/calculation-audit-result/v4"
    const val RESULT_CODEC_MODES = "bolus-ai-next/calculation-audit-result/v5"
    /**
     * ADR 0088: a calculation with something the person declared (a value confirmed as correct, an IOB typed as a
     * fallback) ends with the `entry.*` block. Without it the record is the v3, v4 or v5 of before, byte for byte.
     */
    const val RESULT_CODEC_ENTRY = "bolus-ai-next/calculation-audit-result/v6"
    /**
     * ADR 0090: a calculation made with the rounding by the arrow on ends with the `trend_rounding.*` block, after the
     * `entry.*` block when there is one. v6 keeps the meaning ADR 0088 gave it, so records already written stay readable.
     */
    const val RESULT_CODEC_TREND = "bolus-ai-next/calculation-audit-result/v7"
    /**
     * ADR 0107: a calculation declared as an addition to a meal already dosed ends with the `meal_addition.*` block,
     * after every other one. Without the declaration the record is the one of before, byte for byte.
     */
    const val RESULT_CODEC_MEAL_ADDITION = "bolus-ai-next/calculation-audit-result/v8"
    /** A declared value is not the one of the request or result it is recorded with. */
    const val ENTRY_MISMATCH = "calculation_audit.entry_does_not_match_calculation"

    fun record(request: CandidateRequest, result: CandidateResult, iob: IobResult?, iobRequest: IobRequest?,
               preBolus: PreBolusResult? = null, autosens: AutosensRun? = null,
               declared: EntryChecks.Declared = EntryChecks.Declared()): CalculationRecord {
        val requestText = CandidateCodec.encode(request)
        // The record must describe one calculation: the request text hashes to the fingerprint the result carries.
        check(sha256(requestText) == result.inputFingerprintSha256) { MISMATCH }
        // The same for the IOB: the insulin action written below is the one the IOB result was computed from.
        check((iob == null) == (iobRequest == null)) { IOB_MISMATCH }
        if (iob != null) check(sha256(IobCodec.encode(checkNotNull(iobRequest))) == iob.inputFingerprintSha256) { IOB_MISMATCH }
        check(preBolus == null || preBolus.calculationAtEpochMs == request.calculationAtEpochMs) { PRE_BOLUS_MISMATCH }
        // ADR 0074: the Autosens block describes the very adjustment the request carried, at the same instant.
        check(request.sensitivityAdjustment == (autosens?.adjustment ?: SensitivityAdjustment.Off) &&
            (autosens == null || autosens.atEpochMs == request.calculationAtEpochMs)) { AUTOSENS_MISMATCH }
        // ADR 0088: every declared value is one this very calculation asked for or used.
        check(declared.confirmed.all { it in EntryChecks.questions(request, result) }) { ENTRY_MISMATCH }
        check(declared.typedIob == null || (request.iob as? Input.Provided)?.value ==
            org.bolusai.engine.candidate.IobValue(org.bolusai.engine.candidate.Quantity(declared.typedIob.unitsText))) {
            ENTRY_MISMATCH
        }
        return CalculationRecord(result.inputFingerprintSha256, requestText,
            resultText(result, iob, iobRequest, preBolus, autosens, declared, request.trendRounding !is TrendRounding.Off,
                request.mealAddition))
    }

    private fun resultText(result: CandidateResult, iob: IobResult?, iobRequest: IobRequest?, preBolus: PreBolusResult?,
                           autosens: AutosensRun?, declared: EntryChecks.Declared, trendRounding: Boolean,
                           mealAddition: Boolean): String = buildString {
        fun line(key: String, value: Any) { append(key).append('=').append(value).append('\n') }
        fun outcome(key: String, outcome: StepOutcome) = when (outcome) {
            is StepOutcome.Blocked -> line(key, "blocked:" + outcome.causes.joinToString(","))
            is StepOutcome.Computed -> {
                line(key, outcome.units)
                outcome.facts.forEach { line("$key.fact.${it.key}", it.value) }
            }
        }
        line("codec", when {
            mealAddition -> RESULT_CODEC_MEAL_ADDITION
            trendRounding -> RESULT_CODEC_TREND
            !declared.isEmpty -> RESULT_CODEC_ENTRY
            result.sickDay != null || result.warnings.contains(TemporaryModeCodes.ALCOHOL_ACTIVE) -> RESULT_CODEC_MODES
            autosens == null -> RESULT_CODEC
            else -> RESULT_CODEC_AUTOSENS
        })
        line("engine", result.engineVersion)
        line("rule_set", result.ruleSetId)
        line("legacy_sha", result.legacySha)
        line("validation", result.ruleValidation)
        line("usable_for_treatment", result.usableForTreatment)
        line("input_sha256", result.inputFingerprintSha256)
        result.steps.forEach { outcome("step.${it.step.code}", it.outcome) }
        outcome("total", result.total)
        result.warnings.forEach { line("warning", it) }
        result.notApplied.forEach { line("not_applied", it) }
        if (iob != null) {
            line("iob.rule_set", iob.ruleSetId)
            line("iob.legacy_sha", iob.legacySha)
            line("iob.validation", iob.ruleValidation)
            line("iob.calculation_at_ms", iob.calculationAtEpochMs)
            line("iob.input_sha256", iob.inputFingerprintSha256)
            when (val action = checkNotNull(iobRequest).action) {
                is Input.Unavailable -> line("iob.action", "unavailable:" + action.cause)
                is Input.Provided -> {
                    line("iob.action.profile_version", action.value.profileVersion)
                    line("iob.action.profile_sha256", action.value.profileFingerprintSha256)
                    line("iob.action.data_confirmed", action.value.dataConfirmed)
                    line("iob.action.curve", action.value.curve.code)
                    line("iob.action.dia_h", action.value.diaHours.text)
                    when (val peak = action.value.peakMinutes) {
                        is Input.Unavailable -> line("iob.action.peak_min", "unavailable:" + peak.cause)
                        is Input.Provided -> line("iob.action.peak_min", peak.value)
                    }
                }
            }
            when (val history = iobRequest.history) {
                is Input.Unavailable -> line("iob.history", "unavailable:" + history.cause)
                is Input.Provided -> line("iob.history", "${history.value.sourceReference}:" +
                    "${history.value.coveredFromEpochMs}-${history.value.coveredUntilEpochMs}:" +
                    "max_ext_min=${history.value.maxExtendedMinutes}")
            }
            when (val o = iob.outcome) {
                is IobOutcome.Blocked -> line("iob.units", "blocked:" + o.causes.joinToString(","))
                is IobOutcome.Computed -> {
                    line("iob.units", o.units)
                    line("iob.effective_action_min", o.effectiveActionMinutes)
                    line("iob.required_coverage_from_ms", o.requiredCoverageFromEpochMs)
                    line("iob.doses_in_history", o.contributions.size)
                    val ownPeaks = (iobRequest.history as? Input.Provided)?.value?.doses.orEmpty()
                        .mapNotNull { dose -> dose.ownPeakMinutes?.let { dose.id to it } }.toMap()
                    // Doses with nothing left are in the ledger itself; only those that counted are repeated here.
                    o.contributions.filter { it.remainingUnits > 0.0 }.forEach {
                        line("iob.dose.${it.doseId}", "units:${it.units};elapsed_min:${it.elapsedMinutes};remaining:${it.remainingUnits}" +
                            // ADR 0130: only a dose of the other rapid insulin has its own peak.
                            (ownPeaks[it.doseId]?.let { peak -> ";own_peak_min:$peak" } ?: ""))
                    }
                }
            }
            iob.warnings.forEach { line("iob.warning", it) }
        }
        if (preBolus != null) {
            line("pre_bolus.rule_set", preBolus.ruleSetId)
            line("pre_bolus.legacy_sha", preBolus.legacySha)
            line("pre_bolus.validation", preBolus.ruleValidation)
            line("pre_bolus.input_sha256", preBolus.inputFingerprintSha256)
            when (val o = preBolus.outcome) {
                is PreBolusOutcome.Advised -> line("pre_bolus.outcome", "${o.code}:${o.minutes}")
                is PreBolusOutcome.NotAdvised -> line("pre_bolus.outcome", o.code + o.causes.joinToString("") { ":$it" })
            }
            preBolus.warnings.forEach { line("pre_bolus.warning", it) }
        }
        if (autosens != null) autosensLines(autosens, ::line)
        if (result.sickDay != null || result.warnings.contains(TemporaryModeCodes.ALCOHOL_ACTIVE)) modeLines(result, ::line)
        if (!declared.isEmpty) {
            line("entry.rule_set", EntryChecks.RULE_SET)
            line("entry.validation", EntryChecks.VALIDATION)
            declared.lines().forEach { line("entry.declared", it) }
        }
        if (trendRounding) trendRoundingLines(result.trendRounding, ::line)
        // ADR 0107: what the declaration did; nothing here is computed again.
        if (mealAddition) {
            line("meal_addition.rule_set", MealAdditionRules.ID)
            line("meal_addition.validation", MealAdditionRules.VALIDATION)
            line("meal_addition.withheld_correction_u", result.mealAdditionWithheldCorrectionUnits ?: "none")
        }
    }

    /**
     * ADR 0090: what explains the rounding of the upfront part; nothing here is computed again. A calculation blocked
     * before the rounding step never reached it and says so.
     */
    private fun trendRoundingLines(outcome: TrendRoundingOutcome?, line: (String, Any) -> Unit) {
        line("trend_rounding.rule_set", TrendRoundingRules.ID)
        line("trend_rounding.validation", TrendRoundingRules.VALIDATION)
        if (outcome == null) {
            line("trend_rounding.decision", "not_reached")
            return
        }
        line("trend_rounding.decision", outcome.decision)
        outcome.cause?.let { line("trend_rounding.cause", it) }
        outcome.trend?.let { line("trend_rounding.trend", it.code) }
        outcome.maxChangeUnits?.let { line("trend_rounding.max_change_u", it) }
        outcome.nearestUnits?.let { line("trend_rounding.nearest_upfront_u", it) }
        outcome.proposedUnits?.let { line("trend_rounding.proposed_upfront_u", it) }
        line("trend_rounding.applied_upfront_u", outcome.appliedUnits)
    }

    /** ADR 0079: what explains the sick-day supplement or the withheld correction; nothing here is computed again. */
    private fun modeLines(result: CandidateResult, line: (String, Any) -> Unit) {
        line("modes.rule_set", TemporaryModeRules.ID)
        line("modes.validation", TemporaryModeRules.VALIDATION)
        result.sickDay?.let { sick ->
            line("modes.sick.decision", sick.decision)
            line("modes.sick.ketones", when (val k = sick.ketones) {
                null -> "none"
                is KetoneMeasure.Blood -> "blood_mmol_l:${k.mmolPerL.text}"
                is KetoneMeasure.Urine -> "urine:${k.level.code}"
            })
            sick.ketonesCode?.let { line("modes.sick.ketones_code", it) }
            sick.fraction?.let { line("modes.sick.fraction", it) }
            sick.tdd?.let { line("modes.sick.tdd", "${it.units}:${it.origin}:days=${it.daysCounted}") }
            sick.supplementUnits?.let { line("modes.sick.supplement_u", it) }
            sick.supplementPossibleAtEpochMs?.let { line("modes.sick.supplement_possible_at_ms", it) }
        }
        if (result.warnings.contains(TemporaryModeCodes.ALCOHOL_ACTIVE)) {
            line("modes.alcohol.withheld_correction_u", result.alcoholWithheldCorrectionUnits ?: "none")
        }
    }

    /** ADR 0074: everything that explains the Autosens ratio of the calculation; nothing here is computed again. */
    private fun autosensLines(run: AutosensRun, line: (String, Any) -> Unit) {
        val hybrid = run.hybrid
        line("autosens.ratio", hybrid.ratio)
        line("autosens.reason", hybrid.reason)
        line("autosens.state", hybrid.state.code)
        line("autosens.reference", run.adjustment.reference)
        line("autosens.settings", "min=${run.settings.minRatio.text};max=${run.settings.maxRatio.text};" +
            "absorption_min=${run.settings.carbAbsorptionMinutes};typical_tdd=" + when (val tdd = run.settings.typicalDailyDose) {
                is org.bolusai.profile.SettingRead.Provided -> tdd.value.text
                is org.bolusai.profile.SettingRead.Unavailable -> "unavailable:" + tdd.cause
            })
        line("autosens.hybrid.rule_set", hybrid.ruleSetId)
        line("autosens.hybrid.legacy_sha", hybrid.legacySha)
        line("autosens.hybrid.validation", hybrid.ruleValidation)
        line("autosens.hybrid.input_sha256", hybrid.inputFingerprintSha256)
        line("autosens.hybrid.raw_ratio", hybrid.rawRatio ?: "none")
        line("autosens.hybrid.blocked", hybrid.blocked)
        hybrid.blockingFlags.forEach { line("autosens.hybrid.blocking_flag", it) }
        hybrid.causes.forEach { line("autosens.hybrid.cause", it) }
        val local = run.local
        line("autosens.local.rule_set", local.ruleSetId)
        line("autosens.local.input_sha256", local.inputFingerprintSha256)
        when (val o = local.outcome) {
            is LocalAutosensOutcome.Unavailable -> line("autosens.local.outcome", "unavailable:" + o.causes.joinToString(","))
            is LocalAutosensOutcome.Computed -> {
                line("autosens.local.ratio", o.ratio)
                line("autosens.local.reason", o.reason)
                o.reasonFlags.forEach { line("autosens.local.flag", it) }
                line("autosens.local.clamp_applied", o.clampApplied)
                line("autosens.local.readings", o.inputSummary.numCgmPoints)
                line("autosens.local.treatments", o.inputSummary.numTreatments)
                line("autosens.local.deviations", "8h=${o.deviations8h};24h=${o.deviations24h}")
            }
        }
        val tdd = run.dynamic
        line("autosens.tdd.rule_set", tdd.ruleSetId)
        line("autosens.tdd.input_sha256", tdd.inputFingerprintSha256)
        when (val o = tdd.outcome) {
            is DynamicIsfOutcome.Unavailable -> line("autosens.tdd.outcome", "unavailable:" + o.causes.joinToString(","))
            is DynamicIsfOutcome.Computed -> {
                line("autosens.tdd.ratio", o.ratio)
                line("autosens.tdd.basal_source", o.debug.basalSource)
                line("autosens.tdd.recent_u", o.debug.recentTdd)
                line("autosens.tdd.week_avg_u", o.debug.weekAvgTdd)
                line("autosens.tdd.baseline_u", o.debug.baselineTdd)
                o.debug.safetyReason?.let { line("autosens.tdd.safety", it) }
            }
        }
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
