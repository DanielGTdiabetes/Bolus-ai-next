package org.bolusai.next.application

import org.bolusai.engine.candidate.CandidateRequest
import org.bolusai.engine.candidate.CandidateResult
import org.bolusai.engine.candidate.CarbsOrigin
import org.bolusai.engine.candidate.CarbsValue
import org.bolusai.engine.candidate.GlucoseOrigin
import org.bolusai.engine.candidate.GlucoseUnitCode
import org.bolusai.engine.candidate.GlucoseValue
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.IobValue
import org.bolusai.engine.candidate.MealNutrition
import org.bolusai.engine.candidate.NutritionRules
import org.bolusai.engine.candidate.ProfileSnapshot
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.candidate.SegmentValue
import org.bolusai.engine.safety.BolusSafetyRules
import org.bolusai.engine.safety.HypoGuide
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs
import java.math.BigDecimal
import java.security.MessageDigest

/**
 * One number of the emergency calculator (ADR 0125). [min] and [max] are the limits `bolus_ai` checks in its own
 * emergency calculator, `frontend/src/lib/manualBolusCore.js::MANUAL_BOLUS_LIMITS` at
 * `e48c4ab896751091f323379b17c6211aff793487`; null where that calculator has no such field, and then nothing is
 * invented. [fromSettings] marks the ones proposed from the settings in use.
 */
internal enum class EmergencyField(val code: String, min: String?, max: String?, val fromSettings: Boolean) {
    GLUCOSE("glucose", "40", "400", false),
    CARBS("carbs", "0", "500", false),
    IOB("iob", "0", "30", false),
    CARB_RATIO("carb_ratio", "1", "200", true),
    SENSITIVITY("sensitivity", "5", "500", true),
    TARGET("target", "60", "250", true),
    MAX_BOLUS("max_bolus", "0.05", "50", true),
    ROUND_STEP("round_step", "0.01", "1", true),
    /** Not in the emergency calculator of `bolus_ai`; the single engine needs both, and Bolo applies them. */
    MAX_CORRECTION("max_correction", null, null, true),
    MAX_IOB("max_iob", null, null, true),
    ;

    val min: BigDecimal? = min?.let(::BigDecimal)
    val max: BigDecimal? = max?.let(::BigDecimal)
}

/** What the emergency calculator answers. A blank or unusable number never becomes a zero nor a default. */
internal sealed interface EmergencyOutcome {
    /** Fields still blank; nothing is wrong yet. */
    data class Incomplete(val missing: List<EmergencyField>) : EmergencyOutcome

    /** Fields that are not a number or are outside their limits. */
    data class Invalid(val fields: List<EmergencyField>) : EmergencyOutcome

    /** The glucose was typed too long ago to be the current one (ADR 0082). */
    data object GlucoseExpired : EmergencyOutcome

    data class Calculated(val request: CandidateRequest, val result: CandidateResult) : EmergencyOutcome
}

/**
 * «Calculadora de emergencia» (ADR 0125, LF-008): a dose from typed numbers only. It reads no register, sensor nor
 * network, and it has no formula of its own: it writes what was typed as an explicit request of the single engine,
 * with fibre, Warsaw, exercise, Autosens and the temporary modes declared off, as the one of `bolus_ai` has none.
 * The result stays in memory and is never usable for treatment.
 */
internal object EmergencyCalculation {
    /**
     * What the settings in use propose for each field at this hour. Only settings in use and in mg/dL propose anything;
     * a value they do not have is left blank.
     */
    fun proposed(profile: Input<ProfileSnapshot>, localMinute: Input<Int>): Map<EmergencyField, String> {
        val snapshot = (profile as? Input.Provided)?.value?.takeIf { it.dataConfirmed } ?: return emptyMap()
        val minute = (localMinute as? Input.Provided)?.value
        fun at(segments: List<SegmentValue>): Input<Quantity>? =
            minute?.let { segments.singleOrNull { s -> it >= s.startMinute && it < s.endMinute }?.value }
        val inMgDl = (snapshot.glucoseUnit as? Input.Provided)?.value == GlucoseUnitCode.MG_DL
        return listOf(
            EmergencyField.CARB_RATIO to at(snapshot.carbRatio),
            EmergencyField.SENSITIVITY to at(snapshot.sensitivity).takeIf { inMgDl },
            EmergencyField.TARGET to at(snapshot.target).takeIf { inMgDl },
            EmergencyField.MAX_BOLUS to snapshot.maxBolus,
            EmergencyField.ROUND_STEP to snapshot.roundStep,
            EmergencyField.MAX_CORRECTION to snapshot.maxCorrection,
            EmergencyField.MAX_IOB to snapshot.maxIob,
        ).mapNotNull { (field, value) ->
            (value as? Input.Provided)?.let { field to it.value.text.replace('.', ',') }
        }.toMap()
    }

    fun glucoseExpired(enteredAtEpochMs: Long?, atEpochMs: Long): Boolean =
        enteredAtEpochMs == null || atEpochMs - enteredAtEpochMs !in 0..TestCalculation.MANUAL_GLUCOSE_MAX_AGE_MS

    /** [values] are the texts on screen, so what is calculated is always what is seen. */
    fun evaluate(atEpochMs: Long, values: Map<EmergencyField, String>, glucoseEnteredAtEpochMs: Long?): EmergencyOutcome {
        val missing = mutableListOf<EmergencyField>()
        val invalid = mutableListOf<EmergencyField>()
        val read = mutableMapOf<EmergencyField, Quantity>()
        EmergencyField.entries.forEach { field ->
            when (val parsed = DecimalInputs.parse(values[field].orEmpty())) {
                DecimalInput.Blank -> missing += field
                is DecimalInput.Invalid -> invalid += field
                is DecimalInput.Valid -> {
                    val number = BigDecimal(parsed.value.text)
                    if ((field.min != null && number < field.min) || (field.max != null && number > field.max)) invalid += field
                    else read[field] = Quantity(parsed.value.text)
                }
            }
        }
        // As in `bolus_ai`, a range is judged once every field is filled, not while a number is being typed.
        if (missing.isNotEmpty()) return EmergencyOutcome.Incomplete(missing)
        if (invalid.isNotEmpty()) return EmergencyOutcome.Invalid(invalid)
        if (glucoseExpired(glucoseEnteredAtEpochMs, atEpochMs)) return EmergencyOutcome.GlucoseExpired
        val request = request(atEpochMs, read, checkNotNull(glucoseEnteredAtEpochMs))
        return EmergencyOutcome.Calculated(request, TestCalculation.calculate(request))
    }

    /**
     * ADR 0087: the guide for a low typed glucose, also before the other fields are filled. Below the lower limit of the
     * field it waits until nothing is [missing], because «1» may be the start of «150».
     */
    fun hypoGuide(glucoseText: String, missing: Boolean): HypoGuide? {
        val value = (DecimalInputs.parse(glucoseText) as? DecimalInput.Valid)?.let { BigDecimal(it.value.text) } ?: return null
        if (missing && value < checkNotNull(EmergencyField.GLUCOSE.min)) return null
        return when {
            value < BigDecimal(BolusSafetyRules.HYPO_LEVEL_2_BELOW_MGDL) -> HypoGuide.LEVEL_2
            value < BigDecimal(BolusSafetyRules.HYPO_LEVEL_1_BELOW_MGDL) -> HypoGuide.LEVEL_1
            else -> null
        }
    }

    private fun request(atEpochMs: Long, read: Map<EmergencyField, Quantity>, glucoseEnteredAtEpochMs: Long): CandidateRequest {
        fun value(field: EmergencyField) = Input.Provided(read.getValue(field))
        fun allDay(field: EmergencyField) = listOf(SegmentValue(0, CandidateRequest.MINUTES_PER_DAY, value(field)))
        val off = Input.Provided(Quantity("0"))
        val settings = EmergencyField.entries.filter { it.fromSettings }
            .joinToString("\n", prefix = "$SETTINGS_ID\n") { "${it.code}=${read.getValue(it).text}" }
        return CandidateRequest(
            calculationAtEpochMs = atEpochMs,
            // The typed values hold for the whole day: the minute chooses nothing.
            localMinuteOfDay = Input.Provided(0),
            profile = Input.Provided(ProfileSnapshot(
                version = 1,
                fingerprintSha256 = sha256(settings),
                dataConfirmed = true,
                glucoseUnit = Input.Provided(GlucoseUnitCode.MG_DL),
                timeZoneId = Input.Unavailable("emergency.time_zone.not_used"),
                carbRatio = allDay(EmergencyField.CARB_RATIO),
                sensitivity = allDay(EmergencyField.SENSITIVITY),
                target = allDay(EmergencyField.TARGET),
                roundStep = value(EmergencyField.ROUND_STEP),
                maxBolus = value(EmergencyField.MAX_BOLUS),
                maxCorrection = value(EmergencyField.MAX_CORRECTION),
                nutritionRules = NutritionRules(off, off, off, off, off),
                maxIob = value(EmergencyField.MAX_IOB),
                minBolusIntervalMin = off,
            )),
            carbs = Input.Provided(CarbsValue(read.getValue(EmergencyField.CARBS), CarbsOrigin.MANUAL_ENTRY)),
            glucose = Input.Provided(GlucoseValue(read.getValue(EmergencyField.GLUCOSE), GlucoseUnitCode.MG_DL,
                GlucoseOrigin.MANUAL_ENTRY, glucoseEnteredAtEpochMs, measurementTimeVerified = false,
                sourceReference = "manual_entry")),
            iob = Input.Provided(IobValue(read.getValue(EmergencyField.IOB))),
            // Not asked, so not declared: with the factors at 0 the engine reads none of them.
            nutrition = MealNutrition.UNKNOWN,
            warsawStrategy = Input.Unavailable("emergency.warsaw.not_used"),
        )
    }

    private const val SETTINGS_ID = "next-emergency-settings/v1"

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
}
