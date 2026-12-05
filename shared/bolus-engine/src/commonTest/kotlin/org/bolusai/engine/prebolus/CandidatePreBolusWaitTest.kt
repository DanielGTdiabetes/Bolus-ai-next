package org.bolusai.engine.prebolus

import org.bolusai.engine.candidate.GlucoseOrigin
import org.bolusai.engine.candidate.GlucoseUnitCode
import org.bolusai.engine.candidate.GlucoseValue
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CandidatePreBolusWaitTest {
    private val now = 1_760_263_200_000L

    private fun settings(wait: String = "15", low: String = "90", unit: GlucoseUnitCode = GlucoseUnitCode.MG_DL,
                         maxAge: String = "20") = PreBolusSettings(Input.Provided(Quantity(wait)), Input.Provided(Quantity(low)),
        Input.Provided(unit), Input.Provided(Quantity(maxAge)))

    private fun glucose(value: String, ageMs: Long, unit: GlucoseUnitCode = GlucoseUnitCode.MG_DL): Input<GlucoseValue> =
        Input.Provided(GlucoseValue(Quantity(value), unit, GlucoseOrigin.DEXCOM_PERMISSION_SET, now - ageMs,
            measurementTimeVerified = false, sourceReference = "synthetic"))

    private fun request(
        settings: PreBolusSettings = settings(),
        glucose: Input<GlucoseValue> = glucose("120", 300_000),
        trend: Input<String> = Input.Provided("FLAT"),
        dose: Input<Double> = Input.Provided(3.0),
    ) = PreBolusRequest(now, settings, glucose, trend, dose)

    private fun outcome(request: PreBolusRequest) = CandidatePreBolusWait.calculate(request).outcome

    @Test fun legacyVectorsWithTheLegacyValuesDeclared() {
        assertEquals(CandidatePreBolusRules.LEGACY_SHA, PRE_BOLUS_LEGACY_VECTORS_SHA)
        val divergences = mapOf(
            "divergence_not_computable" to PreBolusCodes.TREND_UNKNOWN,
            "divergence_none" to PreBolusCodes.TREND_UNKNOWN,
            "divergence_unrecognized_literal" to PreBolusCodes.TREND_UNKNOWN,
        )
        for (v in PRE_BOLUS_LEGACY_VECTORS) {
            // Legacy uses 90 mg/dL and 20 min as literals and pre_bolus_min as the wait: here all three are declared.
            val result = outcome(PreBolusRequest(now, settings(wait = v.preBolusMin.toString()),
                v.glucoseMgDl?.let { glucose(it.toString(), checkNotNull(v.ageSeconds) * 1000) }
                    ?: Input.Unavailable("glucose.missing"),
                Input.Provided(v.trend), Input.Provided(v.immediateDose.toDouble())))
            divergences[v.name]?.let {
                assertTrue(v.message.startsWith("Espera orientativa"), v.name)
                assertEquals(PreBolusOutcome.NotAdvised(it), result, v.name)
                return@let
            } ?: when {
                v.message.startsWith("Espera orientativa") -> assertEquals(PreBolusOutcome.Advised(checkNotNull(v.waitMinutes)), result, v.name)
                v.message.contains("sin estimar") -> assertTrue(result.code in setOf(PreBolusCodes.GLUCOSE_UNAVAILABLE,
                    PreBolusCodes.READING_TOO_OLD), "${v.name}: ${result.code}")
                v.message.contains("no recomendada") -> assertTrue(result.code in setOf(PreBolusCodes.GLUCOSE_LOW,
                    PreBolusCodes.TREND_FALLING), "${v.name}: ${result.code}")
                v.message.contains("no aplica") -> assertEquals(PreBolusCodes.NO_IMMEDIATE_DOSE, result.code, v.name)
                else -> error("unexpected Legacy message in ${v.name}")
            }
            if (!v.message.startsWith("Espera orientativa")) assertEquals(null, v.waitMinutes, v.name)
        }
        assertEquals(26, PRE_BOLUS_LEGACY_VECTORS.size)
    }

    @Test fun absentSettingsSayNotConfiguredWithTheirCauses() {
        val absent = PreBolusSettings(Input.Unavailable("profile.pre_bolus_wait.not_in_schema"),
            Input.Unavailable("profile.pre_bolus_low_glucose.not_in_schema"), Input.Provided(GlucoseUnitCode.MG_DL),
            Input.Unavailable("profile.pre_bolus_max_reading_age.not_in_schema"))
        assertEquals(PreBolusOutcome.NotAdvised(PreBolusCodes.NOT_CONFIGURED, listOf("profile.pre_bolus_wait.not_in_schema",
            "profile.pre_bolus_low_glucose.not_in_schema", "profile.pre_bolus_max_reading_age.not_in_schema")),
            outcome(request(settings = absent)))
        val one = settings().copy(waitMinutes = Input.Unavailable("profile.pre_bolus_wait.not_configured"))
        assertEquals(PreBolusOutcome.NotAdvised(PreBolusCodes.NOT_CONFIGURED, listOf("profile.pre_bolus_wait.not_configured")),
            outcome(request(settings = one)))
        val noUnit = settings().copy(glucoseUnit = Input.Unavailable("profile.glucose_unit.not_configured"))
        assertEquals(PreBolusCodes.NOT_CONFIGURED, outcome(request(settings = noUnit)).code)
        // Not configured comes first: it is said even without glucose.
        assertEquals(PreBolusCodes.NOT_CONFIGURED, outcome(request(settings = one, glucose = Input.Unavailable("glucose.missing"))).code)
        assertEquals(PreBolusCodes.NOT_CONFIGURED, outcome(request(settings = settings(wait = "15.5"))).code)
    }

    @Test fun glucoseAbsentOldFutureOrInAnotherUnitAdvisesNoWait() {
        assertEquals(PreBolusOutcome.NotAdvised(PreBolusCodes.GLUCOSE_UNAVAILABLE, listOf("glucose.reading_expired")),
            outcome(request(glucose = Input.Unavailable("glucose.reading_expired"))))
        assertEquals(PreBolusOutcome.Advised(15), outcome(request(glucose = glucose("120", 20 * 60_000L))))
        assertEquals(PreBolusCodes.READING_TOO_OLD, outcome(request(glucose = glucose("120", 20 * 60_000L + 1))).code)
        assertEquals(PreBolusCodes.READING_TOO_OLD, outcome(request(settings = settings(maxAge = "5"),
            glucose = glucose("120", 5 * 60_000L + 1))).code)
        assertEquals(PreBolusCodes.READING_IN_THE_FUTURE, outcome(request(glucose = glucose("120", -1))).code)
        assertEquals(PreBolusOutcome.Advised(15), outcome(request(glucose = glucose("120", 0))))
        assertEquals(PreBolusCodes.GLUCOSE_UNIT_MISMATCH,
            outcome(request(settings = settings(low = "5", unit = GlucoseUnitCode.MMOL_L))).code)
    }

    @Test fun mmolSettingsCompareInMmol() {
        val mmol = settings(low = "5", unit = GlucoseUnitCode.MMOL_L)
        assertEquals(PreBolusOutcome.Advised(15), outcome(request(settings = mmol, glucose = glucose("5", 0, GlucoseUnitCode.MMOL_L))))
        assertEquals(PreBolusCodes.GLUCOSE_LOW,
            outcome(request(settings = mmol, glucose = glucose("4.9", 0, GlucoseUnitCode.MMOL_L))).code)
    }

    @Test fun lowThresholdIsStrict() {
        assertEquals(PreBolusOutcome.Advised(15), outcome(request(settings = settings(low = "100"), glucose = glucose("100", 0))))
        assertEquals(PreBolusCodes.GLUCOSE_LOW, outcome(request(settings = settings(low = "100"), glucose = glucose("99", 0))).code)
    }

    @Test fun trendIsNeverAssumedStable() {
        assertEquals(PreBolusOutcome.NotAdvised(PreBolusCodes.TREND_UNAVAILABLE, listOf("trend.manual_entry")),
            outcome(request(trend = Input.Unavailable("trend.manual_entry"))))
        for (literal in listOf("", "  ", "NONE", "NotComputable", "RATE_OUT_OF_RANGE", "down", "Flat\n")) {
            val code = outcome(request(trend = Input.Provided(literal))).code
            if (literal == "Flat\n") assertEquals(PreBolusCodes.ADVISED, code, literal) // Legacy strips whitespace too.
            else assertEquals(PreBolusCodes.TREND_UNKNOWN, code, literal)
        }
        assertEquals(TrendDirection.FALLING, PreBolusTrend.direction("falling slowly"))
        assertEquals(TrendDirection.NOT_FALLING, PreBolusTrend.direction("Forty-Five-Up"))
    }

    @Test fun doseNowDecidesLast() {
        assertEquals(PreBolusOutcome.NotAdvised(PreBolusCodes.DOSE_UNAVAILABLE, listOf("depends_on.meal")),
            outcome(request(dose = Input.Unavailable("depends_on.meal"))))
        assertEquals(PreBolusCodes.NO_IMMEDIATE_DOSE, outcome(request(dose = Input.Provided(0.0))).code)
        assertEquals(PreBolusCodes.NO_IMMEDIATE_DOSE, outcome(request(dose = Input.Provided(Double.NaN))).code)
        assertEquals(PreBolusOutcome.Advised(15), outcome(request(dose = Input.Provided(0.05))))
        // A falling trend is said before the absent dose, as Legacy orders them.
        assertEquals(PreBolusCodes.TREND_FALLING, outcome(request(trend = Input.Provided("SINGLEDOWN"),
            dose = Input.Unavailable("depends_on.meal"))).code)
    }

    @Test fun resultIsATestResultWithProvenanceAndFingerprint() {
        val result = CandidatePreBolusWait.calculate(request())
        assertFalse(result.usableForTreatment)
        assertEquals("pending", result.ruleValidation)
        assertEquals(CandidatePreBolusRules.ID, result.ruleSetId)
        assertEquals(listOf(PreBolusCodes.TEST_ONLY, PreBolusCodes.RULES_NOT_APPROVED), result.warnings)
        assertEquals(result, CandidatePreBolusWait.calculate(request()))
        val fingerprints = listOf(request(), request(trend = Input.Provided("SINGLEUP")), request(dose = Input.Provided(2.0)),
            request(settings = settings(wait = "10")), request(trend = Input.Unavailable("trend.manual_entry")),
            request(glucose = glucose("120", 1))).map { CandidatePreBolusWait.calculate(it).inputFingerprintSha256 }
        assertEquals(fingerprints.size, fingerprints.toSet().size)
        assertEquals("trend=a\\nb", PreBolusCodec.encode(request(trend = Input.Provided("a\nb"))).lines().first { it.startsWith("trend=") })
    }
}
