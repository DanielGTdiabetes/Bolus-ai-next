package org.bolusai.engine.prebolus

import org.bolusai.engine.EngineIdentity
import org.bolusai.engine.candidate.EngineSha256
import org.bolusai.engine.candidate.GlucoseUnitCode
import org.bolusai.engine.candidate.GlucoseValue
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity

/**
 * Provenance of the candidate pre-bolus wait notice (ADR 0066). Observed in Legacy, not approved: [VALIDATION] stays
 * pending and every result is a test result. Owner decision of 2026-12-05: the rule is ported, but the three numbers
 * Legacy hard-codes or defaults (wait 15 min, glucose 90 mg/dL, reading age 20 min) are declared by the user in Ajustes.
 */
public object CandidatePreBolusRules {
    public const val ID: String = "legacy-pre-bolus-wait-candidate-v1"
    public const val LEGACY_REPOSITORY: String = "DanielGTdiabetes/bolus_ai"
    public const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
    public const val LEGACY_SOURCE: String =
        "backend/app/bot/service.py::on_new_meal_received (wait_message, is_stale_reading, _resolve_bolus_delivery); " +
            "backend/app/api/integrations.py::_nightscout_direction (DEXCOM_TO_NIGHTSCOUT_TREND)"
    public const val VALIDATION: String = "pending"
}

/** Stable codes of the notice, one per case. They never carry values. */
public object PreBolusCodes {
    public const val ADVISED: String = "pre_bolus.advised"
    public const val NOT_CONFIGURED: String = "pre_bolus.not_configured"
    public const val GLUCOSE_UNAVAILABLE: String = "pre_bolus.glucose_unavailable"
    public const val READING_IN_THE_FUTURE: String = "pre_bolus.reading_in_the_future"
    public const val READING_TOO_OLD: String = "pre_bolus.reading_too_old"
    public const val GLUCOSE_UNIT_MISMATCH: String = "pre_bolus.glucose_unit_mismatch"
    public const val GLUCOSE_LOW: String = "pre_bolus.glucose_low"
    public const val TREND_UNAVAILABLE: String = "pre_bolus.trend_unavailable"
    public const val TREND_UNKNOWN: String = "pre_bolus.trend_unknown"
    public const val TREND_FALLING: String = "pre_bolus.trend_falling"
    public const val DOSE_UNAVAILABLE: String = "pre_bolus.dose_unavailable"
    public const val NO_IMMEDIATE_DOSE: String = "pre_bolus.no_immediate_dose"

    public const val TEST_ONLY: String = "result.test_only_not_for_treatment"
    public const val RULES_NOT_APPROVED: String = "pre_bolus.candidate_validation_pending"
}

/**
 * The three settings of content schema 8 (ADR 0066), copied from the profile version without defaults. [lowGlucose] is
 * in [glucoseUnit], the unit of that same version; both minutes are whole numbers.
 */
public data class PreBolusSettings(
    public val waitMinutes: Input<Quantity>,
    public val lowGlucose: Input<Quantity>,
    public val glucoseUnit: Input<GlucoseUnitCode>,
    public val maxReadingAgeMinutes: Input<Quantity>,
)

/**
 * Everything one notice reads. [trend] is the sensor's literal trend name as received (ADR 0023, B5: not interpreted
 * anywhere else); [immediateDoseUnits] is what the bolus calculation gives now, Legacy `rec_u`. The calculation instant
 * is injected; the rule has no clock.
 */
public data class PreBolusRequest(
    public val calculationAtEpochMs: Long,
    public val settings: PreBolusSettings,
    public val glucose: Input<GlucoseValue>,
    public val trend: Input<String>,
    public val immediateDoseUnits: Input<Double>,
)

public sealed interface PreBolusOutcome {
    public val code: String

    /** Wait [minutes] between the injection and the meal, as declared. It never changes the dose. */
    public data class Advised(public val minutes: Int) : PreBolusOutcome {
        override val code: String get() = PreBolusCodes.ADVISED
    }

    /** No wait is advised; [code] says why and [causes] carries the producer causes behind it, if any. */
    public data class NotAdvised(override val code: String, public val causes: List<String> = emptyList()) : PreBolusOutcome
}

/** Output of one notice. [usableForTreatment] is always false. */
public data class PreBolusResult(
    public val engineVersion: String,
    public val ruleSetId: String,
    public val legacySha: String,
    public val calculationAtEpochMs: Long,
    public val inputFingerprintSha256: String,
    public val outcome: PreBolusOutcome,
    public val warnings: List<String>,
) {
    public val usableForTreatment: Boolean get() = false
    public val ruleValidation: String get() = CandidatePreBolusRules.VALIDATION
}

/**
 * Direction of the sensor trend as Legacy reads it. Legacy turns the literal of the G7 broadcast into a Nightscout
 * direction with `_nightscout_direction` (strip, upper case, `-` and space to `_`, then its table) and the bot treats
 * `DoubleDown`, `SingleDown` and `FortyFiveDown` as falling. `NOT COMPUTABLE`, `RATE OUT OF RANGE`, `NONE` and any name
 * outside the table carry no direction: Legacy then advises the wait, Next does not (fail closed, ADR 0066).
 */
public enum class TrendDirection { FALLING, NOT_FALLING, UNKNOWN }

public object PreBolusTrend {
    private val FALLING = setOf("FORTYFIVEDOWN", "FORTY_FIVE_DOWN", "SLIGHTDOWN", "FALLING_SLOWLY", "FALLING",
        "FALLING_QUICKLY", "SINGLEDOWN", "SINGLE_DOWN", "DOUBLEDOWN", "DOUBLE_DOWN")
    private val NOT_FALLING = setOf("DOUBLEUP", "DOUBLE_UP", "SINGLEUP", "SINGLE_UP", "FORTYFIVEUP", "FORTY_FIVE_UP",
        "SLIGHTUP", "RISING_SLOWLY", "RISING", "RISING_QUICKLY", "FLAT", "STEADY")

    public fun direction(literal: String): TrendDirection {
        val normalized = literal.trim().uppercase().replace('-', '_').replace(' ', '_')
        return when (normalized) {
            in FALLING -> TrendDirection.FALLING
            in NOT_FALLING -> TrendDirection.NOT_FALLING
            else -> TrendDirection.UNKNOWN
        }
    }
}

/**
 * Single implementation of the candidate pre-bolus wait notice (ADR 0066). Deterministic and pure. Order of Legacy's
 * bot: an unreliable glucose (absent or older than the maximum) first, then a low or falling glucose, then no dose now,
 * and only then the declared wait. Before all of them, settings that are not declared say so: the notice is not
 * configured. Deliberate differences, all fail-closed: no trend or a trend without direction, a reading in the future
 * and a glucose in another unit advise no wait, where Legacy would advise it or clamp the age to 0. The notice never
 * enters or changes the dose.
 */
public object CandidatePreBolusWait {
    private const val MS_PER_MINUTE: Long = 60_000L

    public fun calculate(request: PreBolusRequest): PreBolusResult = PreBolusResult(
        engineVersion = EngineIdentity.VERSION,
        ruleSetId = CandidatePreBolusRules.ID,
        legacySha = CandidatePreBolusRules.LEGACY_SHA,
        calculationAtEpochMs = request.calculationAtEpochMs,
        inputFingerprintSha256 = EngineSha256.hex(PreBolusCodec.encode(request).encodeToByteArray()),
        outcome = outcome(request),
        warnings = listOf(PreBolusCodes.TEST_ONLY, PreBolusCodes.RULES_NOT_APPROVED),
    )

    private fun outcome(request: PreBolusRequest): PreBolusOutcome {
        val s = request.settings
        val missing = listOf(s.waitMinutes, s.lowGlucose, s.glucoseUnit, s.maxReadingAgeMinutes)
            .filterIsInstance<Input.Unavailable>().map { it.cause }
        if (missing.isNotEmpty()) return PreBolusOutcome.NotAdvised(PreBolusCodes.NOT_CONFIGURED, missing)
        val wait = wholeMinutes((s.waitMinutes as Input.Provided).value)
        val maxAge = wholeMinutes((s.maxReadingAgeMinutes as Input.Provided).value)
        if (wait == null || maxAge == null) {
            return PreBolusOutcome.NotAdvised(PreBolusCodes.NOT_CONFIGURED, listOf("profile.pre_bolus.minutes_not_whole"))
        }
        val low = (s.lowGlucose as Input.Provided).value
        val unit = (s.glucoseUnit as Input.Provided).value

        val glucose = when (val g = request.glucose) {
            is Input.Unavailable -> return PreBolusOutcome.NotAdvised(PreBolusCodes.GLUCOSE_UNAVAILABLE, listOf(g.cause))
            is Input.Provided -> g.value
        }
        val ageMs = request.calculationAtEpochMs - glucose.recordedAtEpochMs
        if (ageMs < 0) return PreBolusOutcome.NotAdvised(PreBolusCodes.READING_IN_THE_FUTURE)
        // Legacy `bg_age > 20`: exactly the maximum is still recent enough.
        if (ageMs > maxAge * MS_PER_MINUTE) return PreBolusOutcome.NotAdvised(PreBolusCodes.READING_TOO_OLD)
        if (glucose.unit != unit) return PreBolusOutcome.NotAdvised(PreBolusCodes.GLUCOSE_UNIT_MISMATCH)
        // Legacy `bg_val < 90`: exactly the threshold is not low.
        if (glucose.value.value < low.value) return PreBolusOutcome.NotAdvised(PreBolusCodes.GLUCOSE_LOW)
        when (val t = request.trend) {
            is Input.Unavailable -> return PreBolusOutcome.NotAdvised(PreBolusCodes.TREND_UNAVAILABLE, listOf(t.cause))
            is Input.Provided -> when (PreBolusTrend.direction(t.value)) {
                TrendDirection.UNKNOWN -> return PreBolusOutcome.NotAdvised(PreBolusCodes.TREND_UNKNOWN)
                TrendDirection.FALLING -> return PreBolusOutcome.NotAdvised(PreBolusCodes.TREND_FALLING)
                TrendDirection.NOT_FALLING -> Unit
            }
        }
        when (val d = request.immediateDoseUnits) {
            is Input.Unavailable -> return PreBolusOutcome.NotAdvised(PreBolusCodes.DOSE_UNAVAILABLE, listOf(d.cause))
            // Legacy `rec_u <= 0`.
            is Input.Provided -> if (!(d.value > 0.0)) return PreBolusOutcome.NotAdvised(PreBolusCodes.NO_IMMEDIATE_DOSE)
        }
        return PreBolusOutcome.Advised(wait.toInt())
    }

    private fun wholeMinutes(value: Quantity): Long? =
        value.text.takeIf { '.' !in it }?.toLongOrNull()?.takeIf { it <= Int.MAX_VALUE }
}

/** Canonical text of a notice request: the fingerprint covers every input, including the causes of absent ones. */
public object PreBolusCodec {
    private const val MISSING = "~"

    public fun encode(request: PreBolusRequest): String = buildString {
        fun line(key: String, value: String) { append(key).append('=').append(value).append('\n') }
        fun <T> input(key: String, value: Input<T>, text: (T) -> String) = line(key, when (value) {
            is Input.Unavailable -> "$MISSING${value.cause}"
            is Input.Provided -> text(value.value)
        })
        line("codec", "bolus-ai-next/pre-bolus-request/v1")
        line("engine", EngineIdentity.VERSION)
        line("rule_set", CandidatePreBolusRules.ID)
        line("calculation_at_ms", request.calculationAtEpochMs.toString())
        input("settings.wait_min", request.settings.waitMinutes) { it.text }
        input("settings.low_glucose", request.settings.lowGlucose) { it.text }
        input("settings.glucose_unit", request.settings.glucoseUnit) { it.code }
        input("settings.max_reading_age_min", request.settings.maxReadingAgeMinutes) { it.text }
        input("glucose", request.glucose) {
            "${it.value.text}:${it.unit.code}:${it.origin.code}:${it.recordedAtEpochMs}:" +
                "verified=${it.measurementTimeVerified}:${it.sourceReference}"
        }
        // The literal is the producer's: newlines would break the line format, so they are escaped.
        input("trend", request.trend) { it.replace("\\", "\\\\").replace("\n", "\\n") }
        input("immediate_dose_u", request.immediateDoseUnits) { it.toString() }
    }
}
