package org.bolusai.engine.cob

import org.bolusai.engine.EngineIdentity
import org.bolusai.engine.candidate.EngineSha256
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import kotlin.math.max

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

/** Carbohydrates of one recorded meal. Meals without carbohydrates never enter the list. */
public data class CarbEntry(
    public val id: String,
    public val eatenAtEpochMs: Long,
    public val carbsGrams: Quantity,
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
)

/** Remaining carbohydrates of one entry at the calculation instant. */
public data class CarbContribution(
    public val entryId: String,
    public val grams: Double,
    public val elapsedMinutes: Double,
    public val remainingGrams: Double,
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
}

/** Stable warning codes of the COB calculation. They never carry values. */
public object CobWarnings {
    public const val TEST_ONLY: String = "result.test_only_not_for_treatment"
    public const val RULES_NOT_APPROVED: String = "cob.candidate_validation_pending"

    /** The history starts inside the 4 hours (ADR 0055): the COB counts the entries it has, not an earlier meal. */
    public const val HISTORY_SHORTER_THAN_WINDOW: String = "cob.history.shorter_than_window"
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
        var requiredFrom = Long.MIN_VALUE
        if (history != null) {
            if (history.coveredFromEpochMs > history.coveredUntilEpochMs) causes += "cob.history.coverage_invalid"
            if (history.coveredUntilEpochMs < now) causes += "cob.history.not_current"
            if (now < Long.MIN_VALUE + CandidateCobRules.LEGACY_DURATION_MS) {
                causes += "cob.request.instant_out_of_range"
            } else {
                requiredFrom = now - CandidateCobRules.LEGACY_DURATION_MS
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
        else compute(now, history!!, requiredFrom)
        return CobResult(
            engineVersion = EngineIdentity.VERSION,
            ruleSetId = CandidateCobRules.ID,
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
    private fun compute(now: Long, history: CarbHistory, requiredFrom: Long): CobOutcome.Computed {
        var total = 0.0
        val contributions = history.entries.sortedBy { it.eatenAtEpochMs }.map { entry ->
            val grams = entry.carbsGrams.value
            // Python `(now - ts).total_seconds() / 60`: exact seconds first, then minutes.
            val elapsed = ((now - entry.eatenAtEpochMs).toDouble() / 1000.0) / 60
            val fraction = if (elapsed >= CandidateCobRules.LEGACY_DURATION_MINUTES) 0.0
            else 1.0 - (elapsed / CandidateCobRules.LEGACY_DURATION_MINUTES)
            val remaining = grams * fraction
            total += remaining
            CarbContribution(entry.id, grams, elapsed, remaining)
        }
        return CobOutcome.Computed(max(total, 0.0), contributions, requiredFrom)
    }
}

/** Canonical text of a COB request: the fingerprint covers the instant and every entry. */
public object CobCodec {
    private const val MISSING = "~"

    public fun encode(request: CobRequest): String = buildString {
        fun line(key: String, value: String) { append(key).append('=').append(value).append('\n') }
        line("codec", "bolus-ai-next/cob-request/v1")
        line("engine", EngineIdentity.VERSION)
        line("rule_set", CandidateCobRules.ID)
        line("calculation_at_ms", request.calculationAtEpochMs.toString())
        when (val history = request.history) {
            is Input.Unavailable -> line("history", "$MISSING${history.cause}")
            is Input.Provided -> {
                val value = history.value
                line("history", "${value.sourceReference}:${value.coveredFromEpochMs}-${value.coveredUntilEpochMs}")
                value.entries.forEachIndexed { index, entry ->
                    line("entry.$index", "${entry.id}:${entry.eatenAtEpochMs}:${entry.carbsGrams.text}")
                }
            }
        }
    }
}
