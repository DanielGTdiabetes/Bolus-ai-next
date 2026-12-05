package org.bolusai.engine.isfcheck

import kotlin.math.abs

/**
 * «Sugerencias de ISF» of bolus_ai (ADR 0073): which stretches of a «Comprobar ISF» result become a suggestion the user
 * may accept or discard. A candidate rule observed in Legacy `suggestion_engine.py::generate_isf_suggestions` at
 * [LEGACY_SHA], with its literals and texts as they are there. [VALIDATION] stays pending: a proposal is never applied
 * by itself, and nothing here reads or writes a profile.
 *
 * At [LEGACY_SHA] that function reads `item.bucket_name`, a field Legacy's `IsfBucketStat` does not have (it is
 * `bucket`), so in Legacy the first non-trivial actionable stretch raises and no ISF suggestion is ever stored. The
 * capture script records that, and records the rule again with `bucket_name` read as `bucket`, its evident intent; Next
 * implements the second one (ADR 0073, «Auditoría de Legacy»). Differences with Legacy, all because Next has no meal
 * slots:
 * - a stretch is a range of local minutes, not a slot name; a pending suggestion blocks another one for any range that
 *   overlaps it, which for Legacy's four disjoint slots is the same as «the same slot»;
 * - the label of a stretch cut by the profile ([IsfCheckRules.LEGACY_BUCKETS] pieces) names its own minutes.
 */
public object IsfSuggestionRules {
    public const val ID: String = "legacy-isf-suggestions-candidate-v1"
    public const val LEGACY_REPOSITORY: String = "DanielGTdiabetes/bolus_ai"
    public const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    public const val LEGACY_SOURCE: String = "backend/app/services/suggestion_engine.py::generate_isf_suggestions"
    public const val VALIDATION: String = "pending"

    /** Legacy `ParameterSuggestion.parameter == "isf"`. */
    public const val PARAMETER: String = "isf"

    /** Legacy `evidence["source"]`. */
    public const val LEGACY_EVIDENCE_SOURCE: String = "isf_analysis_service"

    /** Legacy `b.status in ["strong_drop", "weak_drop"]`. */
    public val ACTIONABLE_STATUSES: Set<IsfBucketStatus> = setOf(IsfBucketStatus.STRONG_DROP, IsfBucketStatus.WEAK_DROP)

    /** Legacy `b.confidence == "high"`. */
    public const val ACTIONABLE_CONFIDENCE: String = "high"

    /** A change smaller than this is skipped (mg/dL per U), Legacy `abs(item.current_isf - item.suggested_isf) < 1.0`. */
    public const val MIN_CHANGE: Double = 1.0

    /** Legacy `BUCKET_LABELS` of `isf_analysis_service.py`, by key of [IsfCheckRules.LEGACY_BUCKETS]. */
    public val LEGACY_LABELS: Map<String, String> = mapOf(
        "madrugada" to "Madrugada (00-06)", "morn" to "Mañana (06-12)", "afternoon" to "Tarde (12-18)",
        "night" to "Noche (18-24)",
    )

    /** Legacy `reason_text`: the label, then one sentence per direction. */
    public fun reason(label: String, direction: IsfSuggestion): String =
        "Análisis ISF ($label): Detectado cambio significativo. " + when (direction) {
            IsfSuggestion.INCREASE -> "La insulina está cayendo MÁS de lo esperado (Sensible). Se sugiere subir factor."
            IsfSuggestion.DECREASE -> "La insulina está cayendo MENOS de lo esperado (Resistente). Se sugiere bajar factor."
        }
}

/** A stretch of the day `[fromMinute, toMinute)` that already has a pending ISF suggestion, whatever its source. */
public data class PendingIsfRange(public val fromMinute: Int, public val toMinute: Int) {
    public fun overlaps(fromMinute: Int, toMinute: Int): Boolean = this.fromMinute < toMinute && fromMinute < this.toMinute
}

/** One suggestion to store as pending, with Legacy's evidence fields. Nothing is applied by proposing it. */
public data class IsfSuggestionProposal(
    public val bucketKey: String,
    public val fromMinute: Int,
    public val toMinute: Int,
    public val label: String,
    public val direction: IsfSuggestion,
    public val reason: String,
    public val oldIsf: Double,
    public val newIsf: Double,
    public val changeRatio: Double,
    public val confidence: String,
    public val medianObserved: Double,
    public val daysAnalyzed: Int,
)

/** Legacy's answer `{"created": …, "skipped": …}`: the proposals and how many actionable stretches were skipped. */
public data class IsfSuggestionSelection(
    public val proposals: List<IsfSuggestionProposal>,
    public val skipped: Int,
) {
    public val ruleSetId: String get() = IsfSuggestionRules.ID
    public val ruleValidation: String get() = IsfSuggestionRules.VALIDATION
}

/** Single implementation of the selection. Deterministic and pure: no clock, store or network. */
public object IsfSuggestions {
    /**
     * The suggestions [result] gives, per `generate_isf_suggestions`: high-confidence `strong_drop` or `weak_drop`
     * stretches whose change is at least [IsfSuggestionRules.MIN_CHANGE], unless [pending] already holds a suggestion
     * for an overlapping range. A blocked check proposes nothing.
     */
    public fun propose(result: IsfCheckResult, pending: List<PendingIsfRange>): IsfSuggestionSelection {
        val outcome = result.outcome as? IsfCheckOutcome.Computed ?: return IsfSuggestionSelection(emptyList(), 0)
        val proposals = mutableListOf<IsfSuggestionProposal>()
        var skipped = 0
        for (item in outcome.buckets) {
            if (item.status !in IsfSuggestionRules.ACTIONABLE_STATUSES ||
                item.confidence != IsfSuggestionRules.ACTIONABLE_CONFIDENCE) continue
            // An actionable stretch always carries both values; without them there is nothing to propose.
            val current = item.currentIsf ?: continue
            val suggested = item.suggestedIsf ?: continue
            val median = item.medianIsf ?: continue
            // Legacy `"decrease" if item.suggestion_type == "decrease" else "increase"`.
            val direction = if (item.suggestion == IsfSuggestion.DECREASE) IsfSuggestion.DECREASE else IsfSuggestion.INCREASE
            if (abs(current - suggested) < IsfSuggestionRules.MIN_CHANGE) { skipped += 1; continue }
            if (pending.any { it.overlaps(item.fromMinute, item.toMinute) }) { skipped += 1; continue }
            val label = label(item.key, item.fromMinute, item.toMinute)
            proposals += IsfSuggestionProposal(item.key, item.fromMinute, item.toMinute, label, direction,
                IsfSuggestionRules.reason(label, direction), current, suggested, item.changeRatio, item.confidence, median,
                result.days)
        }
        return IsfSuggestionSelection(proposals, skipped)
    }

    /**
     * Legacy's label of a whole stretch of [IsfCheckRules.LEGACY_BUCKETS]; a piece cut by the profile names its own
     * minutes, as `Mañana (06:00-09:30)`. [key] is the Legacy key or a key that starts with it and `_`.
     */
    public fun label(key: String, fromMinute: Int, toMinute: Int): String {
        val legacyKey = key.substringBefore('_')
        val whole = IsfCheckRules.LEGACY_BUCKETS.firstOrNull { it.first == legacyKey }
        val legacyLabel = IsfSuggestionRules.LEGACY_LABELS[legacyKey] ?: return "${time(fromMinute)}-${time(toMinute)}"
        if (whole != null && whole.second == fromMinute && whole.third == toMinute) return legacyLabel
        return "${legacyLabel.substringBefore(" (")} (${time(fromMinute)}-${time(toMinute)})"
    }

    private fun time(minute: Int): String {
        val hours = minute / 60
        val minutes = minute % 60
        return "${if (hours < 10) "0" else ""}$hours:${if (minutes < 10) "0" else ""}$minutes"
    }
}
