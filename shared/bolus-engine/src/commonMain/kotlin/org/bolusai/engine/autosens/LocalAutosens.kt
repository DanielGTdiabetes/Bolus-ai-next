package org.bolusai.engine.autosens

import org.bolusai.engine.EngineIdentity
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.SegmentValue
import org.bolusai.engine.iob.CarbCurves
import org.bolusai.engine.iob.InsulinAction
import org.bolusai.engine.iob.InsulinCurves
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Local Autosens of bolus_ai (ADR 0071): over the last 24 hours, how far the glucose moved beyond what the insulin and
 * carbohydrate model expected, turned into a sensitivity ratio. A candidate rule observed in Legacy
 * `autosens_service.py::AutosensService.calculate_autosens` at [LEGACY_SHA], with its literals as they are there.
 * [VALIDATION] stays pending: results are never usable for treatment.
 *
 * Differences with Legacy, because Next has no defaults and no meal slots (ADR 0071 §4):
 * - `min_ratio` and `max_ratio` are inputs; Legacy's 0.7 and 1.2 are never filled in.
 * - The ISF and carb ratio of each reading come from the profile segments at the reading's local minute, not from a
 *   meal slot with a dinner fallback; a reading whose segment has none makes the result unavailable.
 * - The carbohydrate absorption time is an input; Legacy's `absorption.lunch` (180) is never filled in.
 * - The insulin action is the profile's, confirmed and coherent; Legacy's 4 h, Walsh and 75 min are never used.
 * - Next has no compression detector: no reading is ever flagged as compression.
 * - Absent readings or treatments are unavailable, not an empty Nightscout answer.
 */
public object LocalAutosensRules {
    /** v2 since ADR 0084: bounds that leave out the neutral ratio 1 are refused, as invalid bounds were. */
    public const val ID: String = "legacy-autosens-local-candidate-v2"
    public const val LEGACY_REPOSITORY: String = "DanielGTdiabetes/bolus_ai"
    public const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    public const val LEGACY_SOURCE: String = "backend/app/services/autosens_service.py::AutosensService.calculate_autosens"
    public const val VALIDATION: String = "pending"

    /** Legacy `window_hours = 24`. */
    public const val WINDOW_HOURS: Int = 24

    /** Readings from `start_calcs - timedelta(minutes=15)` to now, both included (Nightscout `$gte`/`$lte`). */
    public const val READINGS_EXTRA_MINUTES: Int = 15

    /** Treatments from `data_start = start_calcs - timedelta(hours=8)`. */
    public const val TREATMENTS_EXTRA_HOURS: Int = 8

    /** Legacy `AutosensConfig.min_cgm_points = 12`, not editable in its screen. */
    public const val MIN_CGM_POINTS: Int = 12

    /** Legacy `AutosensConfig.recent_hypo_hours = 12`, not editable in its screen. */
    public const val RECENT_HYPO_HOURS: Int = 12

    /** Legacy `entry["sgv"] < 70` in `_guardrail_flags`. */
    public const val HYPO_BELOW_MG_DL: Double = 70.0

    /** Legacy `AutosensConfig.min_deviation_points = 10`, not editable in its screen. */
    public const val MIN_DEVIATION_POINTS: Int = 10

    /** A pair of readings is used only when `200 <= dt_sec <= 400` (Legacy `if dt_sec < 200 or dt_sec > 400`). */
    public const val MIN_PAIR_SECONDS: Double = 200.0
    public const val MAX_PAIR_SECONDS: Double = 400.0

    /** Insulin with one of these words in its note is basal and has no rapid activity (Legacy list). */
    public val BASAL_WORDS: List<String> = listOf("basal", "tresiba", "lantus", "toujeo", "levemir")

    /** Legacy `if 'alcohol' in notes: abs_time = 480` and `elif 'dual' in notes: abs_time = 360`. */
    public const val ALCOHOL_WORD: String = "alcohol"
    public const val ALCOHOL_ABSORPTION_MINUTES: Double = 480.0
    public const val DUAL_WORD: String = "dual"
    public const val DUAL_ABSORPTION_MINUTES: Double = 360.0

    /** A note with one of these excludes the pairs of the next 10 hours (Legacy `0 <= age_min < 600`). */
    public val EXCLUSION_WORDS: List<String> = listOf("alcohol", "sick", "enfermedad")
    public const val EXCLUSION_MINUTES: Double = 600.0

    /** Legacy `if not (70 <= prev['sgv'] <= 250)`. */
    public const val VALID_PREVIOUS_FROM_MG_DL: Double = 70.0
    public const val VALID_PREVIOUS_TO_MG_DL: Double = 250.0

    /** Legacy `if abs(delta_real) > 15`. */
    public const val MAX_ABS_DELTA_MG_DL: Double = 15.0

    /** Legacy `if hours_ago <= 8` for the short window. */
    public const val SHORT_WINDOW_HOURS: Double = 8.0

    /** Legacy `k = 0.05`: `ratio = 1.0 + (k * median)`. */
    public const val K: Double = 0.05

    /** Reason thresholds: Legacy `if final_ratio > 1.02` and `elif final_ratio < 0.98`. */
    public const val RESISTANCE_ABOVE: Double = 1.02
    public const val SENSITIVITY_BELOW: Double = 0.98

    public const val FLAG_INSUFFICIENT_DATA: String = "insufficient_data"
    public const val FLAG_RECENT_HYPOS: String = "recent_hypos"
    public const val REASON_INSUFFICIENT: String = "Datos insuficientes"
    public const val REASON_GUARDRAILS: String = "Guardrails activos"
}

/** One stored reading, mg/dL. [localMinuteOfDay] is the wall-clock minute in the zone of the profile. */
public data class AutosensReading(public val atEpochMs: Long, public val localMinuteOfDay: Int, public val mgDl: Int) {
    init { require(localMinuteOfDay in 0 until MINUTES_PER_DAY) { "engine.autosens.invalid_local_minute" } }
}

/**
 * One note of rapid insulin, carbohydrates or both, as Legacy reads a treatment row. A null amount is what Legacy reads
 * as `r.insulin or 0`: the note has none. The text of [notes] is read as Legacy reads it (basal words, alcohol, …).
 */
public data class AutosensTreatment(
    public val id: String,
    public val atEpochMs: Long,
    public val insulinU: Double?,
    public val carbsG: Double?,
    public val notes: String?,
    /** ADR 0130: as `InsulinDose.ownPeakMinutes`; null acts as the action of the request. */
    public val ownPeakMinutes: Int? = null,
)

/**
 * Everything one local Autosens reads. [readings] and [treatments] may cover more than the windows: the rule keeps
 * readings from 24 h 15 min ago to [nowEpochMs] and treatments from 32 h ago. [sensitivity] and [carbRatio] are the
 * profile segments (local minutes); [carbAbsorptionMinutes] replaces Legacy `absorption.lunch`.
 */
public data class LocalAutosensRequest(
    public val nowEpochMs: Long,
    public val readings: Input<List<AutosensReading>>,
    public val treatments: Input<List<AutosensTreatment>>,
    public val action: Input<InsulinAction>,
    public val sensitivity: Input<List<SegmentValue>>,
    public val carbRatio: Input<List<SegmentValue>>,
    public val carbAbsorptionMinutes: Input<Double>,
    public val minRatio: Input<Double>,
    public val maxRatio: Input<Double>,
)

/** Legacy `_build_input_summary`; the glucose figures are null when there are no readings. */
public data class AutosensInputSummary(
    public val numCgmPoints: Int,
    public val numTreatments: Int,
    public val bgMin: Double?,
    public val bgMax: Double?,
    public val bgAvg: Double?,
)

public sealed interface LocalAutosensOutcome {
    /**
     * What Legacy returns. A ratio of 1.0 with [reasonFlags] (`insufficient_data`, `recent_hypos`) is a computed result,
     * as in Legacy, not an unavailable one.
     */
    public data class Computed(
        public val ratio: Double,
        public val reason: String,
        public val reasonFlags: List<String>,
        public val clampApplied: Boolean,
        public val inputSummary: AutosensInputSummary,
        public val deviations8h: Int,
        public val deviations24h: Int,
    ) : LocalAutosensOutcome

    /** Stable causes, never a ratio. */
    public data class Unavailable(public val causes: List<String>) : LocalAutosensOutcome {
        init { require(causes.isNotEmpty()) { "engine.blocked_without_cause" } }
    }
}

/** Output of one local Autosens. [usableForTreatment] is always false. */
public data class LocalAutosensResult(
    public val engineVersion: String,
    public val ruleSetId: String,
    public val legacySha: String,
    public val calculatedAtEpochMs: Long,
    public val inputFingerprintSha256: String,
    public val outcome: LocalAutosensOutcome,
) {
    public val windowHours: Int get() = LocalAutosensRules.WINDOW_HOURS
    public val usableForTreatment: Boolean get() = false
    public val ruleValidation: String get() = LocalAutosensRules.VALIDATION
}

/** Single implementation of the local Autosens. Deterministic and pure: no clock, store, calendar or network. */
public object LocalAutosens {
    public fun calculate(request: LocalAutosensRequest): LocalAutosensResult {
        val causes = mutableListOf<String>()
        val readings = request.readings.orCause(causes)
        val treatments = request.treatments.orCause(causes)
        val action = activityAction(request.action, causes)
        val isf = request.sensitivity.orCause(causes)
        val icr = request.carbRatio.orCause(causes)
        val absorption = request.carbAbsorptionMinutes.orCause(causes)
        val bounds = ratioBounds(request.minRatio, request.maxRatio, causes)
        if (isf != null && !coversDay(isf)) causes += AutosensCauses.SENSITIVITY_SEGMENTS_INVALID
        if (icr != null && !coversDay(icr)) causes += AutosensCauses.CARB_RATIO_SEGMENTS_INVALID
        if (absorption != null && !(absorption.isFinite() && absorption > 0)) causes += AutosensCauses.ABSORPTION_NOT_POSITIVE
        if (treatments != null && treatments.any { t ->
                listOfNotNull(t.insulinU, t.carbsG).any { !it.isFinite() || it < 0 }
            }) causes += AutosensCauses.TREATMENT_INVALID
        if (treatments != null && action != null && treatments.any { t ->
                t.ownPeakMinutes != null && !InsulinCurves.ownPeakValid(t.ownPeakMinutes, action.first)
            }) causes += InsulinCurves.OWN_PEAK_INCOMPATIBLE
        val outcome = if (causes.isNotEmpty()) LocalAutosensOutcome.Unavailable(causes.distinct())
        else compute(request.nowEpochMs, readings!!, treatments!!, request.action.let { (it as Input.Provided).value },
            action!!, isf!!, icr!!, absorption!!, bounds!!)
        return LocalAutosensResult(EngineIdentity.VERSION, LocalAutosensRules.ID, LocalAutosensRules.LEGACY_SHA,
            request.nowEpochMs, fingerprint(request), outcome)
    }

    /** Canonical text of a request; its SHA-256 is [LocalAutosensResult.inputFingerprintSha256]. */
    public fun encode(request: LocalAutosensRequest): String = buildString {
        fun line(key: String, value: String) { append(key).append('=').append(value).append('\n') }
        line("codec", "bolus-ai-next/local-autosens-request/v1")
        line("engine", EngineIdentity.VERSION)
        line("rule_set", LocalAutosensRules.ID)
        line("now_ms", request.nowEpochMs.toString())
        line("readings", inputText(request.readings) { list ->
            list.joinToString(",") { "${it.atEpochMs}/${it.localMinuteOfDay}/${it.mgDl}" }
        })
        line("treatments", inputText(request.treatments) { list ->
            list.joinToString(",") {
                "${AutosensCodec.text(it.id)}/${it.atEpochMs}/${it.insulinU?.let(AutosensCodec::double) ?: "~"}/" +
                    "${it.carbsG?.let(AutosensCodec::double) ?: "~"}/${AutosensCodec.text(it.notes)}" +
                    (it.ownPeakMinutes?.let { peak -> "/own_peak=$peak" } ?: "")
            }
        })
        line("action", inputText(request.action, ::actionText))
        line("sensitivity", inputText(request.sensitivity, ::segmentsText))
        line("carb_ratio", inputText(request.carbRatio, ::segmentsText))
        line("carb_absorption_min", inputText(request.carbAbsorptionMinutes, AutosensCodec::double))
        line("min_ratio", inputText(request.minRatio, AutosensCodec::double))
        line("max_ratio", inputText(request.maxRatio, AutosensCodec::double))
    }

    private fun fingerprint(request: LocalAutosensRequest): String = AutosensCodec.sha256(encode(request))

    private fun compute(
        now: Long, allReadings: List<AutosensReading>, allTreatments: List<AutosensTreatment>, insulinAction: InsulinAction,
        action: Pair<Double, Double>, isfSegments: List<SegmentValue>, icrSegments: List<SegmentValue>,
        absorption: Double, bounds: Pair<Double, Double>,
    ): LocalAutosensOutcome {
        val (duration, peak) = action
        val (minRatio, maxRatio) = bounds
        val startCalcs = now - LocalAutosensRules.WINDOW_HOURS * MS_PER_HOUR
        val readingsFrom = startCalcs - LocalAutosensRules.READINGS_EXTRA_MINUTES * MS_PER_MINUTE
        // Legacy sorts the Nightscout answer by time; Kotlin's sort is stable as Python's.
        val bg = allReadings.filter { it.atEpochMs in readingsFrom..now }.sortedBy { it.atEpochMs }

        if (bg.size < LocalAutosensRules.MIN_CGM_POINTS) {
            return LocalAutosensOutcome.Computed(1.0, LocalAutosensRules.REASON_INSUFFICIENT,
                listOf(LocalAutosensRules.FLAG_INSUFFICIENT_DATA), false, summary(bg, 0), 0, 0)
        }
        val dataStart = startCalcs - LocalAutosensRules.TREATMENTS_EXTRA_HOURS * MS_PER_HOUR
        val treatments = allTreatments.filter { it.atEpochMs >= dataStart }.sortedBy { it.atEpochMs }
        val inputSummary = summary(bg, treatments.size)

        val hypoFrom = now - LocalAutosensRules.RECENT_HYPO_HOURS * MS_PER_HOUR
        if (bg.any { it.mgDl < LocalAutosensRules.HYPO_BELOW_MG_DL && it.atEpochMs >= hypoFrom }) {
            return LocalAutosensOutcome.Computed(1.0, LocalAutosensRules.REASON_GUARDRAILS,
                listOf(LocalAutosensRules.FLAG_RECENT_HYPOS), false, inputSummary, 0, 0)
        }

        val missing = mutableListOf<String>()
        val deviations8h = mutableListOf<Double>()
        val deviations24h = mutableListOf<Double>()
        for (i in 1 until bg.size) {
            val curr = bg[i]
            val prev = bg[i - 1]
            val dtSec = (curr.atEpochMs - prev.atEpochMs) / 1000.0
            if (dtSec < LocalAutosensRules.MIN_PAIR_SECONDS || dtSec > LocalAutosensRules.MAX_PAIR_SECONDS) continue
            val dtMin = dtSec / 60.0
            val deltaReal = curr.mgDl.toDouble() - prev.mgDl.toDouble()

            val isf = segmentValue(isfSegments, prev.localMinuteOfDay, AutosensCauses.SENSITIVITY_NOT_CONFIGURED,
                AutosensCauses.SENSITIVITY_NOT_POSITIVE, missing)
            val icr = segmentValue(icrSegments, prev.localMinuteOfDay, AutosensCauses.CARB_RATIO_NOT_CONFIGURED,
                AutosensCauses.CARB_RATIO_NOT_POSITIVE, missing)
            if (isf == null || icr == null) continue

            var insulinRate = 0.0
            var carbRate = 0.0
            var hasActiveCarbs = false
            for (tr in treatments) {
                val ageMin = ((prev.atEpochMs - tr.atEpochMs) / 1000.0) / 60.0
                val notes = (tr.notes ?: "").lowercase()
                val insulin = tr.insulinU ?: 0.0
                if (insulin > 0 && LocalAutosensRules.BASAL_WORDS.none { it in notes }) {
                    insulinRate += InsulinCurves.activity(insulinAction.curve, ageMin, duration, peak, tr.ownPeakMinutes) * insulin
                }
                val carbs = tr.carbsG ?: 0.0
                if (carbs > 0) {
                    val absTime = when {
                        LocalAutosensRules.ALCOHOL_WORD in notes -> LocalAutosensRules.ALCOHOL_ABSORPTION_MINUTES
                        LocalAutosensRules.DUAL_WORD in notes -> LocalAutosensRules.DUAL_ABSORPTION_MINUTES
                        else -> absorption
                    }
                    carbRate += CarbCurves.variableAbsorption(ageMin, absTime) * carbs
                    if (0 < ageMin && ageMin < absTime) hasActiveCarbs = true
                }
                if (LocalAutosensRules.EXCLUSION_WORDS.any { it in notes } &&
                    0 <= ageMin && ageMin < LocalAutosensRules.EXCLUSION_MINUTES
                ) hasActiveCarbs = true
            }
            val cs = isf / icr
            val deltaModel = (carbRate * cs - insulinRate * isf) * dtMin
            val deviation = deltaReal - deltaModel

            val previous = prev.mgDl.toDouble()
            val valid = !hasActiveCarbs &&
                previous >= LocalAutosensRules.VALID_PREVIOUS_FROM_MG_DL &&
                previous <= LocalAutosensRules.VALID_PREVIOUS_TO_MG_DL &&
                abs(deltaReal) <= LocalAutosensRules.MAX_ABS_DELTA_MG_DL
            if (valid) {
                val hoursAgo = ((now - curr.atEpochMs) / 1000.0) / 3600.0
                if (hoursAgo <= LocalAutosensRules.SHORT_WINDOW_HOURS) deviations8h += deviation
                if (hoursAgo <= LocalAutosensRules.WINDOW_HOURS) deviations24h += deviation
            }
        }
        if (missing.isNotEmpty()) return LocalAutosensOutcome.Unavailable(missing.distinct())

        val minPoints = LocalAutosensRules.MIN_DEVIATION_POINTS
        if (deviations8h.size < minPoints && deviations24h.size < minPoints) {
            return LocalAutosensOutcome.Computed(1.0, LocalAutosensRules.REASON_INSUFFICIENT,
                listOf(LocalAutosensRules.FLAG_INSUFFICIENT_DATA), false, inputSummary, deviations8h.size,
                deviations24h.size)
        }

        fun ratioOf(devs: List<Double>): Pair<Double, Boolean> {
            if (devs.size < minPoints) return 1.0 to false
            val ratio = 1.0 + (LocalAutosensRules.K * median(devs))
            val clamped = max(minRatio, min(maxRatio, ratio))
            return clamped to (clamped != ratio)
        }
        val (ratio8h, clamped8h) = ratioOf(deviations8h)
        val (ratio24h, clamped24h) = ratioOf(deviations24h)
        val combined = when {
            ratio8h > 1 && ratio24h > 1 -> min(ratio8h, ratio24h)
            ratio8h < 1 && ratio24h < 1 -> max(ratio8h, ratio24h)
            else -> 1.0
        }
        val final = max(minRatio, min(maxRatio, combined))
        val clampApplied = final != combined || clamped8h || clamped24h
        val reason = when {
            final > LocalAutosensRules.RESISTANCE_ABOVE ->
                "Resistencia detectada (+${((final - 1) * 100).toInt()}% aggressive)"
            final < LocalAutosensRules.SENSITIVITY_BELOW ->
                "Sensibilidad detectada (-${((1 - final) * 100).toInt()}% conservative)"
            else -> "Normal (Ratio ${PythonText.fixed(final, 2)})"
        }
        return LocalAutosensOutcome.Computed(final, reason, emptyList(), clampApplied, inputSummary, deviations8h.size,
            deviations24h.size)
    }

    private fun segmentValue(
        segments: List<SegmentValue>, minute: Int, notConfigured: String, notPositive: String, causes: MutableList<String>,
    ): Double? = when (val value = segments.first { minute >= it.startMinute && minute < it.endMinute }.value) {
        is Input.Unavailable -> { causes += notConfigured; null }
        is Input.Provided -> value.value.value.takeIf { it > 0.0 } ?: run { causes += notPositive; null }
    }

    /** Python `statistics.median`. */
    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val n = sorted.size
        return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
    }

    private fun summary(bg: List<AutosensReading>, treatments: Int): AutosensInputSummary {
        if (bg.isEmpty()) return AutosensInputSummary(0, treatments, null, null, null)
        val values = bg.map { it.mgDl.toDouble() }
        var sum = 0.0
        for (v in values) sum += v
        return AutosensInputSummary(bg.size, treatments, values.min(), values.max(), sum / values.size)
    }
}

internal fun segmentsText(segments: List<SegmentValue>): String = segments.joinToString(",") { s ->
    "${s.startMinute}-${s.endMinute}:" + inputText(s.value) { it.text }
}
