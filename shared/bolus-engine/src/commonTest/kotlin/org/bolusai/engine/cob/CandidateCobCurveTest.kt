package org.bolusai.engine.cob

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR 0095: the carb-curve COB is Legacy `COB_MODEL=carbcurves`, bit for bit, when every nutrient of a meal is known;
 * a meal with an unknown nutrient goes linear alone; with the linear model nothing changes.
 */
class CandidateCobCurveTest {
    private val now = LEGACY_COB_CURVE_NOW_MS
    private val hour = 3_600_000L

    private fun history(entries: List<CarbEntry>, from: Long = now - 8 * hour, until: Long = now) =
        Input.Provided(CarbHistory("synthetic", from, until, entries))

    private fun q(text: String?) = text?.let(::Quantity)

    private fun entry(id: String, minutesBefore: Long, carbs: String, fibre: String?, fat: String?, protein: String?) =
        CarbEntry(id, now - minutesBefore * 60_000, Quantity(carbs), q(fibre), q(fat), q(protein))

    private fun curve(vararg entries: CarbEntry, from: Long = now - 8 * hour) =
        CandidateCob.calculate(CobRequest(now, history(entries.toList(), from), CobModel.CARB_CURVES))

    private fun computed(result: CobResult) = result.outcome as CobOutcome.Computed

    @Test fun everyLegacyVectorIsReproducedExactly() {
        assertEquals(CandidateCobRules.LEGACY_SHA, LEGACY_COB_CURVE_VECTORS_SHA)
        assertTrue(LEGACY_COB_CURVE_VECTORS.size >= 15)
        for (vector in LEGACY_COB_CURVE_VECTORS) {
            val entries = vector.entries.map {
                CarbEntry(it.id, now - it.secondsBefore * 1000, Quantity(it.carbs), Quantity(it.fibre), Quantity(it.fat),
                    Quantity(it.protein))
            }
            val result = CandidateCob.calculate(CobRequest(now, history(entries), CobModel.CARB_CURVES))
            val out = computed(result)
            assertEquals(vector.totalG.toRawBits(), out.grams.toRawBits(), vector.name)
            for (legacy in vector.entries) {
                val mine = out.contributions.single { it.entryId == legacy.id }
                val shape = mine.curve!!
                assertEquals(legacy.f.toRawBits(), shape.fastFraction.toRawBits(), "${vector.name} ${legacy.id} f")
                assertEquals(legacy.tMaxR.toRawBits(), shape.fastPeakMinutes.toRawBits(), "${vector.name} ${legacy.id} tR")
                assertEquals(legacy.tMaxL.toRawBits(), shape.slowPeakMinutes.toRawBits(), "${vector.name} ${legacy.id} tL")
                assertEquals(legacy.remainingG.toRawBits(), mine.remainingGrams.toRawBits(), "${vector.name} ${legacy.id}")
                assertNull(mine.linearBecause)
            }
            assertEquals(CandidateCobCurveRules.ID, result.ruleSetId)
            assertEquals(CobModel.CARB_CURVES, result.model)
            assertFalse(result.usableForTreatment)
            assertEquals("pending", result.ruleValidation)
            assertEquals(listOf(CobWarnings.TEST_ONLY, CobWarnings.RULES_NOT_APPROVED), result.warnings)
        }
    }

    @Test fun theDurationIsThreeSlowPeaksBetweenTwoAndSixHoursAndEndsAtExactlyZero() {
        val plain = computed(curve(entry("a", 0, "60", "0", "0", "0"))).contributions.single().curve!!
        assertEquals(270.0, plain.durationMinutes)
        val heavy = computed(curve(entry("a", 0, "60", "0", "80", "60"))).contributions.single().curve!!
        assertEquals(240.0, heavy.slowPeakMinutes)
        assertEquals(0.2, heavy.fastFraction)
        assertEquals(360.0, heavy.durationMinutes)
        assertEquals(0.0, computed(curve(entry("a", 270, "60", "0", "0", "0"))).grams)
        assertTrue(computed(curve(entry("a", 269, "60", "0", "0", "0"))).grams > 0.0)
        assertEquals(0.0, computed(curve(entry("a", 360, "60", "0", "80", "60"))).grams)
        assertEquals(60.0, computed(curve(entry("a", 0, "60", "0", "0", "0"))).grams)
    }

    @Test fun fatAndProteinKeepMoreCarbsForLonger() {
        fun left(fat: String, protein: String, minutes: Long) =
            computed(curve(entry("a", minutes, "60", "0", fat, protein))).grams
        for (minutes in listOf(60L, 120L, 180L, 240L)) assertTrue(left("40", "40", minutes) > left("0", "0", minutes), "$minutes")
        // After 4 h the linear COB is empty; the fatty meal still has carbohydrates to absorb.
        assertTrue(left("40", "40", 300) > 0.0)
    }

    @Test fun aMealWithAnUnknownNutrientGoesLinearAloneNeverAsZero() {
        for ((fibre, fat, protein) in listOf(Triple(null, "10", "10"), Triple("2", null, "10"), Triple("2", "10", null))) {
            val result = curve(entry("known", 60, "40", "0", "0", "0"), entry("unknown", 60, "40", fibre, fat, protein))
            val out = computed(result)
            val unknown = out.contributions.single { it.entryId == "unknown" }
            assertNull(unknown.curve)
            assertEquals(CobWarnings.CURVE_MACROS_UNKNOWN_LINEAR, unknown.linearBecause)
            // The 4 h line of ADR 0037: 40 g eaten 60 min ago leave 30 g.
            assertEquals(30.0, unknown.remainingGrams)
            val known = out.contributions.single { it.entryId == "known" }
            assertNotEquals(null, known.curve)
            assertNotEquals(30.0, known.remainingGrams)
            // Not the curve of a meal with that nutrient at 0 g.
            val asZero = computed(curve(entry("unknown", 60, "40", fibre ?: "0", fat ?: "0", protein ?: "0")))
            assertNotEquals(asZero.grams, unknown.remainingGrams)
            assertTrue(CobWarnings.CURVE_MACROS_UNKNOWN_LINEAR in result.warnings)
        }
    }

    @Test fun theCurveAsksForSixHoursOfHistory() {
        val full = curve(entry("a", 300, "60", "0", "40", "40"), from = now - 6 * hour)
        assertEquals(now - 6 * hour, computed(full).requiredCoverageFromEpochMs)
        assertTrue(CobWarnings.HISTORY_SHORTER_THAN_WINDOW !in full.warnings)
        val short = curve(entry("a", 60, "60", "0", "0", "0"), from = now - 5 * hour)
        assertTrue(CobWarnings.HISTORY_SHORTER_THAN_WINDOW in short.warnings)
        assertTrue(computed(short).grams > 0.0)
    }

    @Test fun theLinearModelIsUnchangedByteForByteWhateverTheNutrients() {
        val withNutrients = listOf(entry("a", 90, "60", "3", "20", "20"))
        val plain = listOf(CarbEntry("a", now - 90 * 60_000, Quantity("60")))
        val linear = CandidateCob.calculate(CobRequest(now, history(withNutrients)))
        val before = CandidateCob.calculate(CobRequest(now, history(plain)))
        assertEquals(before, linear)
        assertEquals(CandidateCobRules.ID, linear.ruleSetId)
        assertEquals(CobModel.LINEAR, linear.model)
        assertEquals(CobCodec.encode(CobRequest(now, history(plain))), CobCodec.encode(CobRequest(now, history(withNutrients))))
        assertTrue("cob_model" !in CobCodec.encode(CobRequest(now, history(withNutrients))))
        assertEquals(now - 4 * hour, computed(linear).requiredCoverageFromEpochMs)
    }

    @Test fun theFingerprintCoversTheModelAndEveryNutrient() {
        fun print(entry: CarbEntry, model: CobModel) = CandidateCob.calculate(CobRequest(now, history(listOf(entry)), model))
            .inputFingerprintSha256
        val base = entry("a", 90, "60", "3", "20", "20")
        assertNotEquals(print(base, CobModel.LINEAR), print(base, CobModel.CARB_CURVES))
        assertNotEquals(print(base, CobModel.CARB_CURVES), print(entry("a", 90, "60", "3", "21", "20"), CobModel.CARB_CURVES))
        assertNotEquals(print(base, CobModel.CARB_CURVES), print(entry("a", 90, "60", null, "20", "20"), CobModel.CARB_CURVES))
        assertEquals(print(base, CobModel.CARB_CURVES), print(base, CobModel.CARB_CURVES))
    }

    @Test fun anUnknownHistoryStillBlocksAndIsNeverZero() {
        val result = CandidateCob.calculate(CobRequest(now, Input.Unavailable("cob.history.unreadable"), CobModel.CARB_CURVES))
        assertEquals(listOf("cob.history.unreadable"), (result.outcome as CobOutcome.Blocked).causes)
    }
}
