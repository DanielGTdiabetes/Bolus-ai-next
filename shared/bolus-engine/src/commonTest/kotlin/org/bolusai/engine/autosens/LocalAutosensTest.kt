package org.bolusai.engine.autosens

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.SegmentValue
import org.bolusai.engine.iob.CarbCurves
import org.bolusai.engine.iob.InsulinCurve
import org.bolusai.engine.iob.InsulinCurves
import org.bolusai.engine.iob.LegacyWalshReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** ADR 0097: Legacy vectors whose result changes with the published Walsh activity. */
private val LOCAL_AUTOSENS_WALSH_DIVERGENT: Set<String> = setOf(
    "absorption_of_two_hundred_forty",
    "boluses_every_three_hours_falling",
    "boluses_every_three_hours_flat",
    "boluses_walsh_6",
    "future_treatment",
    "meal_four_hours_ago",
    "meal_two_hours_ago",
    "meal_with_dual_note",
    "same_instant_kept_in_order",
    "schedule_moved",
    "sick_note_eleven_hours_ago",
    "sick_note_without_amounts",
    "slots_with_their_own_factors",
    "small_boluses_falling_normal_band",
    "small_boluses_normal_band",
    "treatment_inside_the_extra_eight_hours",
    "zero_insulin_and_carbs",
)

class LocalAutosensTest {
    private fun legacyRequest(v: LocalAutosensVector): LocalAutosensRequest = LocalAutosensRequest(
        nowEpochMs = v.nowEpochMs,
        readings = Input.Provided(v.readings.flatMap { s ->
            s.values.mapIndexed { i, value ->
                val at = s.startEpochMs + i * s.stepMs
                AutosensReading(at, utcMinute(at), value)
            }
        }),
        treatments = Input.Provided(v.treatments.map { AutosensTreatment(it.id, it.atEpochMs, it.insulin, it.carbs, it.notes) }),
        action = Input.Provided(action(InsulinCurve.fromCode(v.curve)!!, v.diaHours, Input.Provided(v.peakMinutes))),
        sensitivity = Input.Provided(slotSegments(v.breakfastHour, v.lunchHour, v.dinnerHour, v.cf)),
        carbRatio = Input.Provided(slotSegments(v.breakfastHour, v.lunchHour, v.dinnerHour, v.cr)),
        carbAbsorptionMinutes = Input.Provided(v.absorptionMinutes),
        minRatio = Input.Provided(v.minRatio),
        maxRatio = Input.Provided(v.maxRatio),
    )

    @Test
    fun activityCurvesEqualLegacy() {
        assertEquals(LocalAutosensRules.LEGACY_SHA, ACTIVITY_CURVE_VECTORS_SHA)
        assertEquals(391, ACTIVITY_CURVE_VECTORS.size)
        for (v in ACTIVITY_CURVE_VECTORS) {
            val where = "${v.model} ${v.durationMinutes} ${v.peakMinutes} ${v.tMinutes}"
            val curve = InsulinCurve.fromCode(v.model)!!
            val mine = InsulinCurves.activity(curve, v.tMinutes, v.durationMinutes, v.peakMinutes)
            if (curve == InsulinCurve.WALSH && InsulinCurves.walshTau(v.peakMinutes, v.durationMinutes) > 0.0) {
                // ADR 0097: the vector proves Legacy's formula; the engine follows the published model instead.
                assertEquals(v.activity, LegacyWalshReference.activity(v.tMinutes, v.peakMinutes, v.durationMinutes), where)
                if (v.activity != 0.0) assertNotEquals(v.activity, mine, where)
            } else {
                assertEquals(v.activity, mine, where)
            }
        }
        assertEquals(96, CARB_ABSORPTION_VECTORS.size)
        for (v in CARB_ABSORPTION_VECTORS) {
            assertEquals(v.rate, CarbCurves.variableAbsorption(v.tMinutes, v.durationMinutes), "${v.durationMinutes} ${v.tMinutes}")
        }
    }

    @Test
    fun reproducesEveryLegacyVector() {
        assertEquals(LocalAutosensRules.LEGACY_SHA, LOCAL_AUTOSENS_VECTORS_SHA)
        assertEquals(LEGACY_DEFAULT_RECENT_HYPO_HOURS, LocalAutosensRules.RECENT_HYPO_HOURS)
        assertEquals(LEGACY_DEFAULT_MIN_CGM_POINTS, LocalAutosensRules.MIN_CGM_POINTS)
        assertEquals(LEGACY_DEFAULT_MIN_DEVIATION_POINTS, LocalAutosensRules.MIN_DEVIATION_POINTS)
        assertEquals(65, LOCAL_AUTOSENS_VECTORS.size)
        for (v in LOCAL_AUTOSENS_VECTORS) {
            val result = LocalAutosens.calculate(legacyRequest(v))
            assertFalse(result.usableForTreatment)
            val outcome = result.outcome as? LocalAutosensOutcome.Computed ?: error("${v.name}: ${result.outcome}")
            val matches = runCatching {
                assertEquals(v.ratio, outcome.ratio, v.name)
                assertEquals(v.reason, outcome.reason, v.name)
                assertEquals(v.flags, outcome.reasonFlags, v.name)
                assertEquals(v.clampApplied, outcome.clampApplied, v.name)
                assertEquals(AutosensInputSummary(v.numCgmPoints, v.numTreatments, v.bgMin, v.bgMax, v.bgAvg),
                    outcome.inputSummary, v.name)
            }
            // ADR 0097: the published Walsh activity changes the expected glucose impact of insulin; these vectors are
            // the declared divergence and must keep differing, every other vector still matches Legacy exactly.
            if (v.name in LOCAL_AUTOSENS_WALSH_DIVERGENT) {
                assertEquals("walsh", v.curve, v.name)
                assertTrue(matches.isFailure, "${v.name} now matches Legacy: remove it from the divergent list")
            } else matches.getOrThrow()
        }
        assertTrue(LOCAL_AUTOSENS_WALSH_DIVERGENT.all { name -> LOCAL_AUTOSENS_VECTORS.any { it.name == name } })
    }

    private fun base(): LocalAutosensRequest = legacyRequest(LOCAL_AUTOSENS_VECTORS.first { it.name == "boluses_every_three_hours_flat" })

    private fun causes(request: LocalAutosensRequest): List<String> =
        (LocalAutosens.calculate(request).outcome as LocalAutosensOutcome.Unavailable).causes

    @Test
    fun everyAbsentInputIsACauseNeverADefault() {
        val missing = base().copy(
            readings = Input.Unavailable("glucose.log.unreadable"),
            treatments = Input.Unavailable("autosens.doses.not_read"),
            action = Input.Unavailable("iob.action.not_configured"),
            sensitivity = Input.Unavailable("profile.unavailable"),
            carbRatio = Input.Unavailable("profile.unavailable"),
            carbAbsorptionMinutes = Input.Unavailable("profile.carb_absorption.not_configured"),
            minRatio = Input.Unavailable("profile.autosens_min_ratio.not_configured"),
            maxRatio = Input.Unavailable("profile.autosens_max_ratio.not_configured"),
        )
        assertEquals(listOf("glucose.log.unreadable", "autosens.doses.not_read", "iob.action.not_configured",
            "profile.unavailable", "profile.carb_absorption.not_configured", "profile.autosens_min_ratio.not_configured",
            "profile.autosens_max_ratio.not_configured"), causes(missing))
    }

    @Test
    fun invalidValuesAreCauses() {
        val b = base()
        assertEquals(listOf(AutosensCauses.RATIO_BOUNDS_INVALID), causes(b.copy(minRatio = Input.Provided(1.3))))
        assertEquals(listOf(AutosensCauses.RATIO_BOUNDS_INVALID), causes(b.copy(minRatio = Input.Provided(0.0))))
        assertEquals(listOf(AutosensCauses.RATIO_BOUNDS_INVALID), causes(b.copy(maxRatio = Input.Provided(Double.NaN))))
        // ADR 0084: valid bounds that leave out the neutral ratio 1 are refused with their own cause.
        assertEquals(listOf(AutosensCauses.RATIO_BOUNDS_EXCLUDE_NEUTRAL),
            causes(b.copy(minRatio = Input.Provided(1.01), maxRatio = Input.Provided(1.2))))
        assertEquals(listOf(AutosensCauses.RATIO_BOUNDS_EXCLUDE_NEUTRAL),
            causes(b.copy(minRatio = Input.Provided(0.7), maxRatio = Input.Provided(0.99))))
        assertEquals(listOf(AutosensCauses.ABSORPTION_NOT_POSITIVE), causes(b.copy(carbAbsorptionMinutes = Input.Provided(0.0))))
        assertEquals(listOf(AutosensCauses.PROFILE_UNCONFIRMED), causes(b.copy(action = Input.Provided(action(confirmed = false)))))
        assertEquals(listOf(AutosensCauses.DIA_NOT_POSITIVE), causes(b.copy(action = Input.Provided(action(dia = "0")))))
        assertEquals(listOf(AutosensCauses.PEAK_NOT_POSITIVE), causes(b.copy(action = Input.Provided(action(peak = Input.Provided(0))))))
        assertEquals(listOf(AutosensCauses.PEAK_NOT_BEFORE_END),
            causes(b.copy(action = Input.Provided(action(peak = Input.Provided(240))))))
        assertEquals(listOf(AutosensCauses.WALSH_PEAK_INCOMPATIBLE),
            causes(b.copy(action = Input.Provided(action(peak = Input.Provided(150))))))
        // Legacy `get_activity` reads the peak of the linear curve (its `else` is bilinear).
        assertEquals(listOf("profile.peak.not_used_by_curve"), causes(b.copy(action = Input.Provided(
            action(InsulinCurve.LINEAR, peak = Input.Unavailable("profile.peak.not_used_by_curve"))))))
        // The tabulated curves do not read it.
        assertTrue(LocalAutosens.calculate(b.copy(action = Input.Provided(action(InsulinCurve.FIASP, "5",
            Input.Unavailable("profile.peak.not_used_by_curve"))))).outcome is LocalAutosensOutcome.Computed)
        assertEquals(listOf(AutosensCauses.SENSITIVITY_SEGMENTS_INVALID),
            causes(b.copy(sensitivity = Input.Provided(listOf(SegmentValue(0, 720, Input.Provided(quantity(50.0))))))))
        assertEquals(listOf(AutosensCauses.TREATMENT_INVALID), causes(b.copy(treatments = Input.Provided(listOf(
            AutosensTreatment("x", NOW - HOUR, -1.0, null, null))))))
    }

    @Test
    fun aSegmentWithoutValueMakesTheResultUnavailable() {
        val b = base()
        assertEquals(listOf(AutosensCauses.SENSITIVITY_NOT_CONFIGURED), causes(b.copy(sensitivity = Input.Provided(allDay(null)))))
        assertEquals(listOf(AutosensCauses.CARB_RATIO_NOT_CONFIGURED), causes(b.copy(carbRatio = Input.Provided(allDay(null)))))
        assertEquals(listOf(AutosensCauses.SENSITIVITY_NOT_POSITIVE), causes(b.copy(sensitivity = Input.Provided(allDay(0.0)))))
        assertEquals(listOf(AutosensCauses.CARB_RATIO_NOT_POSITIVE), causes(b.copy(carbRatio = Input.Provided(allDay(0.0)))))
        // A segment that no reading pair falls into is not needed.
        val night = listOf(SegmentValue(0, 60, Input.Unavailable("profile.sensitivity.not_configured")),
            SegmentValue(60, 1440, Input.Provided(quantity(50.0))))
        val onlyDay = b.copy(readings = Input.Provided((0 until 60).map {
            val at = NOW - it * 300_000L
            AutosensReading(at, utcMinute(at), 120)
        }), sensitivity = Input.Provided(night))
        assertTrue(LocalAutosens.calculate(onlyDay).outcome is LocalAutosensOutcome.Computed)
    }

    @Test
    fun insufficientReadingsAreAComputedNeutralRatioAsInLegacy() {
        val few = base().copy(readings = Input.Provided(emptyList()))
        val outcome = LocalAutosens.calculate(few).outcome as LocalAutosensOutcome.Computed
        assertEquals(1.0, outcome.ratio)
        assertEquals(listOf(LocalAutosensRules.FLAG_INSUFFICIENT_DATA), outcome.reasonFlags)
    }

    @Test
    fun identityAndFingerprint() {
        val result = LocalAutosens.calculate(base())
        assertEquals(LocalAutosensRules.ID, result.ruleSetId)
        assertEquals("pending", result.ruleValidation)
        assertEquals(24, result.windowHours)
        assertEquals(result.inputFingerprintSha256, LocalAutosens.calculate(base()).inputFingerprintSha256)
        assertNotEquals(result.inputFingerprintSha256,
            LocalAutosens.calculate(base().copy(maxRatio = Input.Provided(1.3))).inputFingerprintSha256)
        assertEquals(64, result.inputFingerprintSha256.length)
    }

    /** ADR 0130: every dose with its own peak is the same Autosens as an action with that peak. */
    @Test
    fun aDoseWithItsOwnPeakActsWithIt() {
        val request = base()
        val treatments = (request.treatments as Input.Provided).value
        fun with(peak: Int?, action: Input<Int>) = request.copy(
            action = Input.Provided(action(InsulinCurve.WALSH, "4", action)),
            treatments = Input.Provided(treatments.map { it.copy(ownPeakMinutes = peak) }))
        val own = with(75, Input.Provided(50))
        assertEquals(LocalAutosens.calculate(with(null, Input.Provided(75))).outcome, LocalAutosens.calculate(own).outcome)
        assertFalse("own_peak" in LocalAutosens.encode(with(null, Input.Provided(50))))
        assertTrue("/own_peak=75" in LocalAutosens.encode(own))
        assertEquals(listOf("iob.action.own_peak_incompatible"), causes(with(0, Input.Provided(50))))
    }
}
