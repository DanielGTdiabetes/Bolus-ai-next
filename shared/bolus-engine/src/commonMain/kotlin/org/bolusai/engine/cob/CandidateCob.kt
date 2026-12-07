package org.bolusai.engine.cob

import org.bolusai.engine.EngineIdentity
import org.bolusai.engine.candidate.EngineSha256
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Provenance of the candidate COB rule (ADR 0037). Observed in Legacy, not approved: [VALIDATION] stays pending and
 * every result is a test result. Owner decision of 2026-12-03: the COB of Next is the one of `bolus_ai`.
 */
public object CandidateCobRules {
    public const val ID: String = "legacy-cob-linear-candidate-v1"
    public const val LEGACY_REPOSITORY: String = "DanielGTdiabetes/bolus_ai"
    public const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    public const val LEGACY_SOURCE: String =
        "backend/app/services/iob.py::compute_cob_linear, called by compute_cob_from_sources with duration_hours=4.0"
    public const val VALIDATION: String = "pending"

    /**
     * Legacy literal: `compute_cob(now, unique_entries, duration_hours=4.0, model=effective_model)` with the default
     * model `linear` (`COB_MODEL` is not set in any deployment file of the audited SHA).
     */
    public const val LEGACY_DURATION_MINUTES: Double = 240.0
    public const val LEGACY_DURATION_MS: Long = 14_400_000L
}

/**
 * Provenance and literals of the carb-curve COB (ADR 0095): Legacy `COB_MODEL=carbcurves`, never active in production,
 * ported on the owner's decision of 2026-12-07 behind a switch that starts off. Observed in Legacy, not approved.
 * The literals are Legacy's own heuristics (`CarbCurves.get_biexponential_params`, `_carbcurves_remaining`), with no
 * published source; they are reproduced, not chosen.
 */
public object CandidateCobCurveRules {
    public const val ID: String = "legacy-cob-carbcurves-candidate-v1"
    public const val LEGACY_SOURCE: String =
        "backend/app/services/iob.py::_carbcurves_remaining with math/curves.py::CarbCurves.get_biexponential_params"

    /** `f = 0.7`, `t_max_r = 40.0`, `t_max_l = 90.0`: the base of `get_biexponential_params`. */
    public const val BASE_FAST_FRACTION: Double = 0.7
    public const val BASE_FAST_PEAK_MINUTES: Double = 40.0
    public const val BASE_SLOW_PEAK_MINUTES: Double = 90.0

    /** `if fiber_g >= 5.0`: fibre below it does not change the curve. */
    public const val FIBRE_FROM_GRAMS: Double = 5.0

    /** `fp_units = fat_g + (protein_g * 0.5)`; above `10` it lowers `f` by `fp_units / 100` and adds `1.5` min per unit. */
    public const val PROTEIN_WEIGHT: Double = 0.5
    public const val FAT_PROTEIN_ABOVE_UNITS: Double = 10.0
    public const val FAT_PROTEIN_FRACTION_DIVISOR: Double = 100.0
    public const val SLOW_PEAK_MINUTES_PER_UNIT: Double = 1.5

    /** Clamps of `f` and `t_max_l`. */
    public const val FAST_FRACTION_MIN: Double = 0.2
    public const val FAST_FRACTION_MAX: Double = 0.9
    public const val SLOW_PEAK_MIN_MINUTES: Double = 60.0
    public const val SLOW_PEAK_MAX_MINUTES: Double = 240.0

    /** `duration_cap = max(120.0, min(360.0, t_max_l * 3.0))`, integrated in steps of `5.0` min. */
    public const val DURATION_PER_SLOW_PEAK: Double = 3.0
    public const val DURATION_MIN_MINUTES: Double = 120.0
    public const val DURATION_MAX_MINUTES: Double = 360.0
    public const val STEP_MINUTES: Double = 5.0

    /** The longest a meal can last with the curve, and so the history the curve COB needs. */
    public const val WINDOW_MS: Long = 21_600_000L
}

/**
 * Which model the COB uses (ADR 0095). [LINEAR] is the COB of ADR 0037, byte for byte; [CARB_CURVES] only when the
 * user turned on «Curva de absorción según la comida».
 */
public enum class CobModel { LINEAR, CARB_CURVES }

/**
 * Carbohydrates of one recorded meal. Meals without carbohydrates never enter the list. Fibre, fat and protein are
 * null when the meal did not declare them (ADR 0095): unknown, never `0`. Only the carb-curve model reads them.
 */
public data class CarbEntry(
    public val id: String,
    public val eatenAtEpochMs: Long,
    public val carbsGrams: Quantity,
    public val fibreGrams: Quantity? = null,
    public val fatGrams: Quantity? = null,
    public val proteinGrams: Quantity? = null,
) {
    init {
        require(id.isNotBlank() && '\n' !in id && ':' !in id) { "engine.cob.invalid_entry_id" }
    }
}

/**
 * The carbohydrate history the producer vouches for, with the interval it covers completely. A producer that cannot
 * vouch for completeness must pass [Input.Unavailable] instead of an empty list.
 */
public data class CarbHistory(
    public val sourceReference: String,
    public val coveredFromEpochMs: Long,
    public val coveredUntilEpochMs: Long,
    public val entries: List<CarbEntry>,
) {
    init {
        require(sourceReference.isNotBlank() && '\n' !in sourceReference) { "engine.cob.invalid_source_reference" }
    }
}

/** Everything one COB calculation reads. [calculationAtEpochMs] is injected by the caller; the engine has no clock. */
public data class CobRequest(
    public val calculationAtEpochMs: Long,
    public val history: Input<CarbHistory>,
    public val model: CobModel = CobModel.LINEAR,
)

/**
 * The carb curve of one meal (ADR 0095): the fast fraction [fastFraction], the peaks of the fast and slow parts and the
 * minutes after which it is absorbed in full.
 */
public data class CarbCurve(
    public val fastFraction: Double,
    public val fastPeakMinutes: Double,
    public val slowPeakMinutes: Double,
    public val durationMinutes: Double,
)

/**
 * Remaining carbohydrates of one entry at the calculation instant. With the carb-curve model, [curve] is the curve the
 * entry followed, or null when it went linear because a nutrient is unknown; [linearBecause] then says so.
 */
public data class CarbContribution(
    public val entryId: String,
    public val grams: Double,
    public val elapsedMinutes: Double,
    public val remainingGrams: Double,
    public val curve: CarbCurve? = null,
    public val linearBecause: String? = null,
)

public sealed interface CobOutcome {
    /** [grams] is the COB, never negative. [contributions] lists every entry, including those with nothing left. */
    public data class Computed(
        public val grams: Double,
        public val contributions: List<CarbContribution>,
        public val requiredCoverageFromEpochMs: Long,
    ) : CobOutcome

    public data class Blocked(public val causes: List<String>) : CobOutcome {
        init { require(causes.isNotEmpty()) { "engine.blocked_without_cause" } }
    }
}

/** Output of one COB calculation. [usableForTreatment] is always false. */
public data class CobResult(
    public val engineVersion: String,
    public val ruleSetId: String,
    public val legacySha: String,
    public val calculationAtEpochMs: Long,
    public val inputFingerprintSha256: String,
    public val outcome: CobOutcome,
    public val warnings: List<String>,
) {
    public val usableForTreatment: Boolean get() = false
    public val ruleValidation: String get() = CandidateCobRules.VALIDATION
    public val model: CobModel get() = if (ruleSetId == CandidateCobCurveRules.ID) CobModel.CARB_CURVES else CobModel.LINEAR
}

/** Stable warning codes of the COB calculation. They never carry values. */
public object CobWarnings {
    public const val TEST_ONLY: String = "result.test_only_not_for_treatment"
    public const val RULES_NOT_APPROVED: String = "cob.candidate_validation_pending"

    /** The history starts inside the 4 hours (ADR 0055): the COB counts the entries it has, not an earlier meal. */
    public const val HISTORY_SHORTER_THAN_WINDOW: String = "cob.history.shorter_than_window"

    /**
     * Carb-curve model (ADR 0095): at least one meal has an unknown fibre, fat or protein and goes linear for 4 h, only
     * that meal. Never as if the nutrient were `0`.
     */
    public const val CURVE_MACROS_UNKNOWN_LINEAR: String = "cob.curve.macros_unknown_linear"
}

/**
 * Single implementation of the candidate COB (ADR 0037): the linear model of Legacy. Deterministic and pure. It
 * computes only from a history the producer vouches for; anything missing or inconsistent blocks with stable causes
 * and never becomes `0 g`. A history that starts inside the 4 hours does not block (ADR 0055): the COB is that of its
 * entries, with a warning code. The COB is informative: it enters no dose, as in Legacy.
 *
 * Deliberate differences from Legacy, both fail-closed: an entry after the calculation instant blocks (Legacy counts
 * it in full) and an entry without positive carbohydrates blocks (Legacy skips it; the producer never emits one).
 * Legacy's merge of duplicated sources is not ported: the producer of Next is a single ledger with identities.
 *
 * With [CobModel.CARB_CURVES] (ADR 0095) a meal whose fibre, fat and protein are all known follows Legacy's carb curve
 * and the history must cover 6 h; a meal with any of them unknown follows the 4 h line, alone, with
 * [CobWarnings.CURVE_MACROS_UNKNOWN_LINEAR]. Declared difference: Legacy turns the whole COB linear or counts the
 * missing nutrient as `0`.
 */
public object CandidateCob {
    public fun calculate(request: CobRequest): CobResult {
        val now = request.calculationAtEpochMs
        val causes = mutableListOf<String>()
        val warnings = mutableListOf(CobWarnings.TEST_ONLY, CobWarnings.RULES_NOT_APPROVED)
        val history = when (val h = request.history) {
            is Input.Unavailable -> { causes += h.cause; null }
            is Input.Provided -> h.value
        }
        val curve = request.model == CobModel.CARB_CURVES
        // ADR 0095: a meal can last up to 6 h with the curve, so the curve COB asks for 6 h of history.
        val window = if (curve) CandidateCobCurveRules.WINDOW_MS else CandidateCobRules.LEGACY_DURATION_MS
        var requiredFrom = Long.MIN_VALUE
        if (history != null) {
            if (history.coveredFromEpochMs > history.coveredUntilEpochMs) causes += "cob.history.coverage_invalid"
            if (history.coveredUntilEpochMs < now) causes += "cob.history.not_current"
            if (now < Long.MIN_VALUE + window) {
                causes += "cob.request.instant_out_of_range"
            } else {
                requiredFrom = now - window
                // ADR 0055: a history younger than the window computes from the entries it has, as Legacy does.
                if (history.coveredFromEpochMs > requiredFrom) warnings += CobWarnings.HISTORY_SHORTER_THAN_WINDOW
            }
            val ids = HashSet<String>()
            for (entry in history.entries) {
                if (!ids.add(entry.id)) causes += "cob.history.duplicate_identity"
                if (entry.eatenAtEpochMs > now) causes += "cob.history.future_entry"
                if (entry.eatenAtEpochMs < 0 && now > Long.MAX_VALUE + entry.eatenAtEpochMs) {
                    causes += "cob.request.instant_out_of_range"
                }
                if (entry.eatenAtEpochMs < history.coveredFromEpochMs || entry.eatenAtEpochMs > history.coveredUntilEpochMs) {
                    causes += "cob.history.entry_outside_coverage"
                }
                if (entry.carbsGrams.value == 0.0) causes += "cob.history.non_positive_carbs"
            }
        }
        val outcome: CobOutcome = if (causes.isNotEmpty()) CobOutcome.Blocked(causes.distinct())
        else compute(now, history!!, requiredFrom, curve)
        if (outcome is CobOutcome.Computed && outcome.contributions.any { it.linearBecause != null }) {
            warnings += CobWarnings.CURVE_MACROS_UNKNOWN_LINEAR
        }
        return CobResult(
            engineVersion = EngineIdentity.VERSION,
            ruleSetId = if (curve) CandidateCobCurveRules.ID else CandidateCobRules.ID,
            legacySha = CandidateCobRules.LEGACY_SHA,
            calculationAtEpochMs = now,
            inputFingerprintSha256 = EngineSha256.hex(CobCodec.encode(request).encodeToByteArray()),
            outcome = outcome,
            warnings = warnings,
        )
    }

    /**
     * Legacy loop of `compute_cob_linear`. Legacy sorts the entries by time (a stable sort) before adding them, so
     * the floating-point sum is taken in that order whatever order the producer gives.
     */
    private fun compute(now: Long, history: CarbHistory, requiredFrom: Long, curve: Boolean): CobOutcome.Computed {
        var total = 0.0
        val contributions = history.entries.sortedBy { it.eatenAtEpochMs }.map { entry ->
            val grams = entry.carbsGrams.value
            // Python `(now - ts).total_seconds() / 60`: exact seconds first, then minutes.
            val elapsed = ((now - entry.eatenAtEpochMs).toDouble() / 1000.0) / 60
            val fibre = entry.fibreGrams
            val fat = entry.fatGrams
            val protein = entry.proteinGrams
            val contribution = if (curve && fibre != null && fat != null && protein != null) {
                val shape = CobCurves.curve(grams, fibre.value, fat.value, protein.value)
                CarbContribution(entry.id, grams, elapsed, grams * CobCurves.remainingFraction(shape, elapsed), shape)
            } else {
                val fraction = if (elapsed >= CandidateCobRules.LEGACY_DURATION_MINUTES) 0.0
                else 1.0 - (elapsed / CandidateCobRules.LEGACY_DURATION_MINUTES)
                CarbContribution(entry.id, grams, elapsed, grams * fraction,
                    linearBecause = if (curve) CobWarnings.CURVE_MACROS_UNKNOWN_LINEAR else null)
            }
            total += contribution.remainingGrams
            contribution
        }
        return CobOutcome.Computed(max(total, 0.0), contributions, requiredFrom)
    }
}

/**
 * The carb curve of Legacy `COB_MODEL=carbcurves` (ADR 0095), operation by operation so that the result is the same
 * double as Legacy's: `get_biexponential_params`, `biexponential_absorption` (two `t / T² · e^(−t/T)` shapes weighted
 * by `f` and `1 − f`) and the 5-minute integration of `_carbcurves_remaining`, cut at the duration and normalised.
 */
internal object CobCurves {
    fun curve(carbs: Double, fibre: Double, fat: Double, protein: Double): CarbCurve {
        val r = CandidateCobCurveRules
        var f = r.BASE_FAST_FRACTION
        val fastPeak = r.BASE_FAST_PEAK_MINUTES
        var slowPeak = r.BASE_SLOW_PEAK_MINUTES
        var fibreRatio = 0.0
        if (fibre >= r.FIBRE_FROM_GRAMS && carbs > 0) fibreRatio = fibre / carbs
        f -= max(0.0, fibreRatio * 1.0)
        val units = fat + (protein * r.PROTEIN_WEIGHT)
        if (units > r.FAT_PROTEIN_ABOVE_UNITS) {
            f -= (units / r.FAT_PROTEIN_FRACTION_DIVISOR)
            slowPeak += (units * r.SLOW_PEAK_MINUTES_PER_UNIT)
        }
        f = max(r.FAST_FRACTION_MIN, min(r.FAST_FRACTION_MAX, f))
        slowPeak = max(r.SLOW_PEAK_MIN_MINUTES, min(r.SLOW_PEAK_MAX_MINUTES, slowPeak))
        val duration = max(r.DURATION_MIN_MINUTES, min(r.DURATION_MAX_MINUTES, slowPeak * r.DURATION_PER_SLOW_PEAK))
        return CarbCurve(f, fastPeak, slowPeak, duration)
    }

    /** Fraction of the meal not yet absorbed [elapsedMinutes] after eating it; exactly 0 from the duration on. */
    fun remainingFraction(curve: CarbCurve, elapsedMinutes: Double): Double {
        val elapsed = max(0.0, elapsedMinutes)
        var absorbed = 0.0
        var total = 0.0
        var t = 0.0
        while (t < curve.durationMinutes) {
            val next = min(curve.durationMinutes, t + CandidateCobCurveRules.STEP_MINUTES)
            val rate = rate(t, curve)
            val dt = next - t
            total += rate * dt
            if (elapsed > t) absorbed += rate * min(dt, max(0.0, elapsed - t))
            t = next
        }
        if (total <= 0) return 1.0
        return max(0.0, 1.0 - min(1.0, absorbed / total))
    }

    private fun rate(t: Double, curve: CarbCurve): Double =
        (curve.fastFraction * shape(t, curve.fastPeakMinutes)) + ((1 - curve.fastFraction) * shape(t, curve.slowPeakMinutes))

    private fun shape(t: Double, peak: Double): Double =
        if (t <= 0 || peak <= 0) 0.0 else (t / (peak * peak)) * exp(-t / peak)
}

/** Canonical text of a COB request: the fingerprint covers the instant and every entry. */
public object CobCodec {
    private const val MISSING = "~"

    public fun encode(request: CobRequest): String = buildString {
        fun line(key: String, value: String) { append(key).append('=').append(value).append('\n') }
        line("codec", "bolus-ai-next/cob-request/v1")
        line("engine", EngineIdentity.VERSION)
        val curve = request.model == CobModel.CARB_CURVES
        line("rule_set", if (curve) CandidateCobCurveRules.ID else CandidateCobRules.ID)
        line("calculation_at_ms", request.calculationAtEpochMs.toString())
        when (val history = request.history) {
            is Input.Unavailable -> line("history", "$MISSING${history.cause}")
            is Input.Provided -> {
                val value = history.value
                line("history", "${value.sourceReference}:${value.coveredFromEpochMs}-${value.coveredUntilEpochMs}")
                value.entries.forEachIndexed { index, entry ->
                    // ADR 0095: the nutrients only enter the fingerprint of the curve COB; the linear one is unchanged.
                    val nutrients = if (!curve) "" else listOf(entry.fibreGrams, entry.fatGrams, entry.proteinGrams)
                        .joinToString("") { ":" + (it?.text ?: MISSING) }
                    line("entry.$index", "${entry.id}:${entry.eatenAtEpochMs}:${entry.carbsGrams.text}$nutrients")
                }
            }
        }
    }
}
