package org.bolusai.next.application

import org.bolusai.engine.candidate.CandidateRequest
import org.bolusai.engine.candidate.CandidateResult
import org.bolusai.engine.candidate.GlucoseOrigin
import org.bolusai.engine.candidate.GlucoseUnitCode
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.StepOutcome
import java.math.BigDecimal

/**
 * ADR 0088: values of a Bolo calculation that the person confirms before the result is shown or its dose is noted
 * (owner decision of 2026-12-06, «Glucosa y dosis»). It is a check of the inputs and of the total the single engine
 * returned, not a dose formula: nothing here changes the request, the engine, the total or its fingerprint. A question
 * never blocks: answering «Sí, es correcto» leaves the calculation exactly as the engine made it.
 *
 * Only glucose and dose have a threshold. The owner gave none for carbohydrates or a typed IOB, so none is asked for
 * them (ADR 0088, «Pendiente»).
 */
internal object EntryChecks {
    const val RULE_SET = "next-entry-checks/v1"
    const val VALIDATION = "candidate_owner_decision_2026_12_06"

    /**
     * The range a Dexcom G7 reports, from its user guide (owner decision of 2026-12-06). It is stated in mg/dL and is
     * applied only when the profile works in mg/dL: no threshold is converted to another unit (ADR 0088, «Pendiente»).
     */
    val GLUCOSE_MIN_MG_DL: BigDecimal = BigDecimal("40")
    val GLUCOSE_MAX_MG_DL: BigDecimal = BigDecimal("400")

    /**
     * A total above this many units asks for confirmation (owner decision of 2026-12-06): the figure from which
     * `bolus_ai` asks «¿Confirmas los carbohidratos?», `backend/app/bot/llm/prompt.py:83-86` at
     * `e48c4ab896751091f323379b17c6211aff793487`. Exactly 12 U does not ask.
     */
    val DOSE_ABOVE_U: BigDecimal = BigDecimal("12")

    /** A typed glucose outside 40–400 mg/dL was confirmed by the person as correct. */
    const val GLUCOSE_CONFIRMED = "entry.glucose.outside_sensor_range.confirmed"

    /** A total above 12 U was confirmed by the person before noting the dose. */
    const val DOSE_CONFIRMED = "entry.dose.above_threshold.confirmed"

    /** Something Bolo asks before going on. Each question names the exact values it is about. */
    sealed interface Question {
        val code: String

        /** The glucose as typed (canonical text) and the instant it was typed: another value or instant asks again. */
        data class Glucose(val valueText: String, val enteredAtEpochMs: Long) : Question {
            override val code: String get() = GLUCOSE_CONFIRMED
        }

        /**
         * The total of one calculation, named by its input fingerprint and instant: a new calculation asks again, even
         * with the same total. [carbsText] and [glucoseText] are the main inputs as the request carried them, or null
         * when it had none.
         */
        data class Dose(
            val totalUnits: Double,
            val inputFingerprintSha256: String,
            val calculatedAtEpochMs: Long,
            val carbsText: String?,
            val glucoseText: String?,
            val glucoseUnit: String?,
        ) : Question {
            override val code: String get() = DOSE_CONFIRMED
        }
    }

    /**
     * The typed glucose the request uses, when it is outside 40–400 mg/dL and the profile works in mg/dL. A glucose
     * from Dexcom, an expired or unreadable typed one (the request does not use it) and any glucose with a profile in
     * another unit ask nothing.
     */
    fun glucoseQuestion(request: CandidateRequest): Question.Glucose? {
        val glucose = (request.glucose as? Input.Provided)?.value ?: return null
        if (glucose.origin != GlucoseOrigin.MANUAL_ENTRY || glucose.unit != GlucoseUnitCode.MG_DL) return null
        val profileUnit = ((request.profile as? Input.Provided)?.value?.glucoseUnit as? Input.Provided)?.value
        if (profileUnit != GlucoseUnitCode.MG_DL) return null
        val value = BigDecimal(glucose.value.text)
        if (value >= GLUCOSE_MIN_MG_DL && value <= GLUCOSE_MAX_MG_DL) return null
        return Question.Glucose(glucose.value.text, glucose.recordedAtEpochMs)
    }

    /** The computed total of [result], when it is above 12 U. A blocked total asks nothing: it cannot be noted. */
    fun doseQuestion(request: CandidateRequest, result: CandidateResult): Question.Dose? {
        val total = (result.total as? StepOutcome.Computed)?.units ?: return null
        if (BigDecimal(total.toString()) <= DOSE_ABOVE_U) return null
        val glucose = (request.glucose as? Input.Provided)?.value
        return Question.Dose(total, result.inputFingerprintSha256, request.calculationAtEpochMs,
            (request.carbs as? Input.Provided)?.value?.grams?.text, glucose?.value?.text, glucose?.unit?.code)
    }

    /** Every question of one calculation, in the order Bolo asks them: the glucose before the result, then the dose. */
    fun questions(request: CandidateRequest, result: CandidateResult): List<Question> =
        listOfNotNull(glucoseQuestion(request), doseQuestion(request, result))

    /**
     * What the person declared for one calculation, for its result and its audit record: the questions answered «Sí,
     * es correcto» and the IOB typed as a fallback. Empty when nothing was asked nor typed, and then the record is
     * written exactly as before.
     */
    data class Declared(val confirmed: List<Question> = emptyList(), val typedIob: FallbackIob.Typed? = null) {
        val isEmpty: Boolean get() = confirmed.isEmpty() && typedIob == null

        /** Stable codes with their values, one per line of the audit record and of the result. */
        fun lines(): List<String> = confirmed.map {
            when (it) {
                is Question.Glucose -> "${it.code}:value=${it.valueText};unit=mg/dL;range=$GLUCOSE_MIN_MG_DL-$GLUCOSE_MAX_MG_DL;" +
                    "entered_at_ms=${it.enteredAtEpochMs}"
                is Question.Dose -> "${it.code}:total_u=${it.totalUnits};above_u=$DOSE_ABOVE_U;" +
                    "carbs_g=${it.carbsText ?: "none"};glucose=${it.glucoseText?.let { g -> "$g ${it.glucoseUnit}" } ?: "none"}"
            }
        } + listOfNotNull(typedIob?.let { "${FallbackIob.TYPED}:value=${it.unitsText};ledger_causes=${it.causes.joinToString(",")}" })
    }
}
