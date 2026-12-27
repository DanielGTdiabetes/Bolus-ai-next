package org.bolusai.engine.isfcheck

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.iob.InsulinAction
import org.bolusai.engine.iob.InsulinCurve
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR 0097: Legacy vectors whose result changes with the published Walsh model (the IOB at the start of an event). */
private val ISF_CHECK_WALSH_DIVERGENT: Set<String> = setOf(
    "one_unit_one_hour_before_is_not",
    "small_insulin_before_is_not",
)

class IsfCheckTest {
    private val fingerprint = "a".repeat(64)
    private val hour = 3_600_000L
    private val now = 1_768_910_400_000L // 2026-01-20T12:00:00Z

    private fun action(curve: InsulinCurve = InsulinCurve.WALSH, dia: String = "4", peak: Input<Int> = Input.Provided(75),
                       confirmed: Boolean = true) = InsulinAction(1, fingerprint, confirmed, curve, Quantity(dia), peak)

    private fun utcMinute(epochMs: Long): Int = ((epochMs / 60_000L) % 1440).toInt()

    private fun legacyBuckets(breakfast: Double?, lunch: Double?, dinner: Double?): List<IsfBucketSpec> {
        val current = mapOf("madrugada" to dinner, "morn" to breakfast, "afternoon" to lunch, "night" to dinner)
        return IsfCheckRules.LEGACY_BUCKETS.map { (key, from, to) -> IsfBucketSpec(key, from, to, current.getValue(key)) }
    }

    private fun dose(id: String, at: Long, units: Double?, carbs: Double? = null, notes: String? = null) =
        IsfTreatment(id, at, utcMinute(at), units, carbs, notes)

    /** Readings every five minutes from [from] for [hours], falling linearly from [first] to [last]. */
    private fun fall(from: Long, first: Int, last: Int, hours: Int = 4): List<IsfGlucose> {
        val steps = hours * 12
        return (0..steps).map { IsfGlucose(from + it * 300_000L, first + (last - first) * it / steps) }
    }

    private fun request(
        treatments: List<IsfTreatment>, glucose: List<IsfGlucose>, days: Int = 14,
        buckets: List<IsfBucketSpec> = legacyBuckets(50.0, 50.0, 50.0), action: Input<InsulinAction> = Input.Provided(action()),
    ) = IsfCheckRequest(now, days, action, Input.Provided(treatments), Input.Provided(glucose.sortedBy { it.atEpochMs }),
        Input.Provided(buckets))

    private fun computed(request: IsfCheckRequest): IsfCheckOutcome.Computed =
        IsfCheck.run(request).outcome as IsfCheckOutcome.Computed

    @Test
    fun reproducesEveryLegacyVector() {
        assertEquals(IsfCheckRules.LEGACY_SHA, ISF_CHECK_VECTORS_SHA)
        assertEquals(63, ISF_CHECK_VECTORS.size)
        for (vector in ISF_CHECK_VECTORS) {
            val result = IsfCheck.run(IsfCheckRequest(
                vector.nowEpochMs, vector.days,
                Input.Provided(action(InsulinCurve.fromCode(vector.curve)!!, vector.diaHours, Input.Provided(vector.peakMinutes))),
                Input.Provided(vector.treatments.map { dose(it.id, it.atEpochMs, it.insulin, it.carbs, it.notes) }),
                Input.Provided(vector.glucose.flatMap { series ->
                    series.values.mapIndexed { i, value -> IsfGlucose(series.startEpochMs + i * series.stepMs, value) }
                }.sortedBy { it.atEpochMs }),
                Input.Provided(legacyBuckets(vector.breakfast, vector.lunch, vector.dinner)),
            ))
            assertFalse(result.usableForTreatment)
            val outcome = result.outcome as IsfCheckOutcome.Computed
            val name = vector.name
            val matches = runCatching { assertMatchesLegacy(vector, outcome) }
            // ADR 0097: with the published Walsh model the IOB at the start of an event changes; these vectors are the
            // declared divergence and must keep differing, every other vector still matches Legacy exactly.
            if (name in ISF_CHECK_WALSH_DIVERGENT) {
                assertEquals("walsh", vector.curve, name)
                assertTrue(matches.isFailure, "$name now matches Legacy: remove it from the divergent list")
            } else matches.getOrThrow()
        }
        assertTrue(ISF_CHECK_WALSH_DIVERGENT.all { name -> ISF_CHECK_VECTORS.any { it.name == name } })
    }

    private fun assertMatchesLegacy(vector: IsfCheckVector, outcome: IsfCheckOutcome.Computed) {
        run {
            val name = vector.name
            assertEquals(vector.blockedRecentHypo, outcome.blockedRecentHypo, name)
            assertEquals(vector.discardedReasons, outcome.discardedReasons.toList(), name)
            assertEquals(vector.discardedCount, outcome.discardedCount, name)
            assertEquals(vector.recommendation, outcome.recommendation, name)
            assertEquals(vector.diffPercent, outcome.diffPercent, name)
            assertEquals(vector.events.size, outcome.events.size, name)
            vector.events.zip(outcome.events).forEach { (expected, event) ->
                assertEquals(expected.id, event.id, name)
                assertEquals(expected.atEpochMs, event.atEpochMs, name)
                assertEquals(expected.units, event.units, name)
                assertEquals(expected.bgStart, event.bgStartMgDl, name)
                assertEquals(expected.bgEnd, event.bgEndMgDl, name)
                assertEquals(expected.delta, event.bgDeltaMgDl, name)
                assertEquals(expected.observed, event.isfObserved, "$name ${expected.id}")
                assertEquals(expected.iob, event.iobAtStartU, "$name ${expected.id}")
                assertEquals(expected.bucket, event.bucketKey, name)
                assertEquals(expected.qualityOk, event.qualityOk, name)
                assertEquals(expected.flags, event.flags, name)
            }
            assertEquals(vector.buckets.size, outcome.buckets.size, name)
            vector.buckets.zip(outcome.buckets).forEach { (expected, stat) ->
                val where = "$name ${expected.key}"
                assertEquals(expected.key, stat.key, where)
                assertEquals(expected.events, stat.eventsCount, where)
                assertEquals(expected.current, stat.currentIsf, where)
                assertEquals(expected.median, stat.medianIsf, where)
                assertEquals(expected.rangeLow, stat.observedRange?.first, where)
                assertEquals(expected.rangeHigh, stat.observedRange?.second, where)
                assertEquals(expected.changeRatio, stat.changeRatio, where)
                assertEquals(expected.status, stat.status.code, where)
                assertEquals(expected.suggestion, stat.suggestion?.code, where)
                assertEquals(expected.suggested, stat.suggestedIsf, where)
                assertEquals(expected.confidence, stat.confidence, where)
            }
        }
    }

    @Test
    fun roundsAsPythonOnTheExactBinaryValue() {
        // 0.35 and 2.675 are stored just below the half; 0.25 and 0.125 are exact ties and go to even.
        assertEquals(0.3, PythonRound.round(0.35, 1))
        assertEquals(2.67, PythonRound.round(2.675, 2))
        assertEquals(0.2, PythonRound.round(0.25, 1))
        assertEquals(0.4, PythonRound.round(0.35000000000000003, 1))
        assertEquals(0.12, PythonRound.round(0.125, 2))
        assertEquals(28.9, PythonRound.round(27.5 * 1.05, 1))
        assertEquals(-0.3, PythonRound.round(-0.35, 1))
        assertEquals(47.1, PythonRound.round(33 / 0.7, 1))
        assertEquals(0.0, PythonRound.round(0.04, 1))
        assertEquals(200.0, PythonRound.round(200.0, 1))
        assertEquals(1e300, PythonRound.round(1e300, 2))
        assertEquals(0.0, PythonRound.round(1e-300, 2))
    }

    @Test
    fun anAbsentInputBlocksAndNeverTakesTheLegacyDefault() {
        val start = now - 29 * hour
        val one = listOf(dose("c1", start, 2.0))
        fun causes(request: IsfCheckRequest) = (IsfCheck.run(request).outcome as IsfCheckOutcome.Blocked).causes
        val base = request(one, fall(start, 200, 100))
        assertEquals(listOf("profile.insulin_dia.not_configured"),
            causes(base.copy(action = Input.Unavailable("profile.insulin_dia.not_configured"))))
        assertEquals(listOf("isf_check.doses.unreadable", "isf_check.glucose.log_unreadable"), causes(base.copy(
            treatments = Input.Unavailable("isf_check.doses.unreadable"),
            glucose = Input.Unavailable("isf_check.glucose.log_unreadable"))))
        assertEquals(listOf("profile.time_zone.not_configured"),
            causes(base.copy(buckets = Input.Unavailable("profile.time_zone.not_configured"))))
        assertEquals(listOf("profile.insulin_peak.not_configured"),
            causes(base.copy(action = Input.Provided(action(peak = Input.Unavailable("profile.insulin_peak.not_configured"))))))
        assertEquals(listOf("profile.unconfirmed"), causes(base.copy(action = Input.Provided(action(confirmed = false)))))
        assertEquals(listOf("iob.action.dia_not_positive"), causes(base.copy(action = Input.Provided(action(dia = "0")))))
        assertEquals(listOf("iob.action.peak_not_before_end"),
            causes(base.copy(action = Input.Provided(action(peak = Input.Provided(240))))))
        assertEquals(listOf("isf_check.days.not_positive"), causes(base.copy(days = 0)))
        assertEquals(listOf("isf_check.buckets.not_the_whole_day"), causes(base.copy(
            buckets = Input.Provided(listOf(IsfBucketSpec("a", 0, 700, 50.0), IsfBucketSpec("b", 720, 1440, 50.0))))))
        assertEquals(listOf("isf_check.glucose.not_ascending"),
            causes(base.copy(glucose = Input.Provided(fall(start, 200, 100).reversed()))))
        // A curve that does not read the peak does not need one.
        val fiasp = base.copy(action = Input.Provided(action(InsulinCurve.FIASP, peak = Input.Unavailable("profile.insulin_peak.not_configured"))))
        assertTrue(IsfCheck.run(fiasp).outcome is IsfCheckOutcome.Computed)
    }

    @Test
    fun aStretchWithoutConfiguredIsfIsNeverComparedWithADefault() {
        val starts = (1..5).map { now - it * 24 * hour - 5 * hour }
        val outcome = computed(request(starts.mapIndexed { i, at -> dose("c$i", at, 2.0) },
            starts.flatMap { fall(it, 220, 100) }, buckets = legacyBuckets(null, 50.0, 0.0)))
        val morning = outcome.buckets.single { it.key == "morn" }
        assertEquals(IsfBucketStatus.ISF_NOT_CONFIGURED, morning.status)
        assertEquals(5, morning.eventsCount)
        assertEquals(60.0, morning.medianIsf)
        assertNull(morning.currentIsf)
        assertNull(morning.suggestedIsf)
        assertNull(morning.suggestion)
        assertEquals(0.0, morning.changeRatio)
        // A configured zero cannot be compared with either, and a bucket without events says the same.
        assertEquals(IsfBucketStatus.ISF_NOT_CONFIGURED, outcome.buckets.single { it.key == "night" }.status)
        assertEquals(IsfBucketStatus.INSUFFICIENT_DATA, outcome.buckets.single { it.key == "afternoon" }.status)
        assertEquals("none", outcome.recommendation)
    }

    @Test
    fun notesOlderThanTheAnalysedDaysAreContextNotCandidates() {
        // Seven days: the correction is 6 days and 23 hours old; the carbohydrates two hours before it are older than
        // the span. Legacy would not have fetched them; here they still leave the correction out.
        val start = now - 7 * 24 * hour + hour
        val correction = dose("c1", start, 2.0)
        val glucose = fall(start, 200, 100)
        val alone = computed(request(listOf(correction), glucose, days = 7))
        assertEquals(1, alone.events.size)
        val withCarbs = computed(request(listOf(correction, dose("m", start - 2 * hour, null, 30.0)), glucose, days = 7))
        assertEquals(mapOf("overlapping_food_or_insulin" to 1), withCarbs.discardedReasons)
        val withInsulin = computed(request(listOf(correction, dose("b", start - 90 * 60_000L, 3.0)), glucose, days = 7))
        assertEquals(mapOf("high_iob_at_start" to 1), withInsulin.discardedReasons)
        // And a correction older than the span is not analysed at all.
        val older = computed(request(listOf(dose("c0", start - 2 * hour, 2.0)), fall(start - 2 * hour, 200, 100), days = 7))
        assertTrue(older.events.isEmpty() && older.discardedReasons.isEmpty())
    }

    @Test
    fun bucketsOfTheProfileSplitTheDayAsGiven() {
        val starts = (1..5).map { now - it * 24 * hour - 5 * hour } // 07:00 UTC
        val buckets = listOf(IsfBucketSpec("00:00-07:00", 0, 420, 40.0), IsfBucketSpec("07:00-08:30", 420, 510, 30.0),
            IsfBucketSpec("08:30-24:00", 510, 1440, 60.0))
        val outcome = computed(request(starts.mapIndexed { i, at -> dose("c$i", at, 2.0) },
            starts.flatMap { fall(it, 220, 100) }, buckets = buckets))
        assertEquals(listOf(0, 5, 0), outcome.buckets.map { it.eventsCount })
        val stat = outcome.buckets[1]
        assertEquals(IsfBucketStatus.STRONG_DROP, stat.status)
        assertEquals(1.0, stat.changeRatio)
        assertEquals(33.0, stat.suggestedIsf)
        assertEquals(5, outcome.cleanEvents)
        assertEquals("increase", outcome.recommendation)
        assertEquals(100.0, outcome.diffPercent)
    }

    @Test
    fun theResultNamesItsRulesAndIsNeverForTreatment() {
        val result = IsfCheck.run(request(emptyList(), emptyList()))
        assertFalse(result.usableForTreatment)
        assertEquals("pending", result.ruleValidation)
        assertEquals(IsfCheckRules.ID, result.ruleSetId)
        assertEquals(IsfCheckRules.LEGACY_SHA, result.legacySha)
        assertEquals(now, result.calculatedAtEpochMs)
        assertEquals(listOf(7, 14, 30), IsfCheckRules.WINDOW_DAYS)
    }

    /** ADR 0130: the insulin on board of an earlier dose with its own peak is that of an action with that peak. */
    @Test
    fun anEarlierDoseWithItsOwnPeakCountsWithIt() {
        val at = now - 48 * hour
        fun run(ownPeak: Int?, peak: Int) = request(listOf(dose("c", at, 1.0), dose("before", at - 3 * hour, 1.0).copy(ownPeakMinutes = ownPeak)),
            fall(at, 200, 150), action = Input.Provided(action(peak = Input.Provided(peak))))
        val own = computed(run(75, 50)).events.single { it.id == "c" }
        assertEquals(computed(run(null, 75)).events.single { it.id == "c" }, own)
        assertTrue(own.iobAtStartU > computed(run(null, 50)).events.single { it.id == "c" }.iobAtStartU)
        assertEquals(IsfCheckOutcome.Blocked(listOf("iob.action.own_peak_incompatible")), IsfCheck.run(run(0, 50)).outcome)
    }
}
