package org.bolusai.engine.coverage

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CandidateMealCoverageTest {
    private fun nutrients(grams: Grams) = MealNutrients(parse(grams.carbs), parse(grams.fat), parse(grams.protein),
        parse(grams.fiber))

    private fun parse(text: String): NutrientGrams = requireNotNull(NutrientGrams.parse(text)) { text }

    private fun texts(value: MealNutrients) = value.all.map { (it as NutrientGrams.Known).text }
    private fun texts(grams: Grams) = listOf(grams.carbs, grams.fat, grams.protein, grams.fiber)

    @Test
    fun vectorsArePinnedToTheRuleSha() {
        assertEquals(CandidateMealCoverageRules.LEGACY_SHA, MEAL_COVERAGE_VECTORS_SHA)
        assertEquals("pending", CandidateMealCoverageRules.VALIDATION)
    }

    @Test
    fun incrementalMatchesLegacy() {
        INCREMENTAL_VECTORS.forEach { vector ->
            val result = CandidateMealCoverage.incremental(nutrients(vector.current), nutrients(vector.covered))
            assertEquals(texts(vector.expectedCurrent), texts(result.current), vector.name)
            assertEquals(texts(vector.expectedCovered), texts(result.covered), vector.name)
            assertEquals(texts(vector.delta), texts(result.delta), vector.name)
            assertEquals(texts(vector.reductions), texts(result.reductions), vector.name)
            assertFalse(result.usableForTreatment)
        }
    }

    @Test
    fun allocationMatchesLegacy() {
        ALLOCATION_VECTORS.forEach { vector ->
            val result = CandidateMealCoverage.allocate(nutrients(vector.coveredBefore), CoverageDose(nutrients(vector.delta),
                vector.accepted.toDouble(), vector.recommended, vector.correction, vector.roundStep.toDouble()))
            assertEquals(texts(vector.coveredAfter), texts(result.coveredAfter), vector.name)
            assertEquals(vector.fraction, result.fraction, vector.name)
            assertEquals(vector.foodAllocated, result.foodAllocatedUnits, vector.name)
            assertEquals(vector.correctionAllocated, result.correctionAllocatedUnits, vector.name)
        }
    }

    /** The coverage folded from the doses in force equals Legacy's running state at every step. */
    @Test
    fun sequencesMatchLegacy() {
        SEQUENCE_VECTORS.forEach { vector ->
            val doses = mutableListOf<CoverageDose>()
            vector.steps.forEachIndexed { index, step ->
                val covered = CandidateMealCoverage.covered(doses)
                val state = CandidateMealCoverage.incremental(nutrients(step.current), covered)
                assertEquals(texts(step.delta), texts(state.delta), "${vector.name} #$index delta")
                assertEquals(texts(step.reductions), texts(state.reductions), "${vector.name} #$index reductions")
                step.accepted?.let {
                    doses += CoverageDose(state.delta, it.toDouble(), step.recommended, step.correction, step.roundStep.toDouble())
                }
                assertEquals(texts(step.coveredAfter), texts(CandidateMealCoverage.covered(doses)), "${vector.name} #$index")
            }
        }
    }

    @Test
    fun aVoidedDoseIsUndoneAndACorrectedOneReallocated() {
        val first = CoverageDose(nutrients(Grams("60", "20", "15", "5")), 6.0, 6.0, 0.0, 0.5)
        val second = CoverageDose(nutrients(Grams("20", "5", "0", "1")), 2.0, 2.0, 0.0, 0.5)
        // Voiding the first dose leaves only what the second one covered.
        assertEquals(listOf("20.0", "5.0", "0.0", "1.0"), texts(CandidateMealCoverage.covered(listOf(second))))
        // Correcting the first one to half its units covers half of what it was calculated for.
        assertEquals(listOf("50.0", "15.0", "7.5", "3.5"),
            texts(CandidateMealCoverage.covered(listOf(first.copy(acceptedUnits = 3.0), second))))
        // Voiding both: nothing covered, the whole meal is new again.
        val state = CandidateMealCoverage.incremental(nutrients(Grams("80", "25", "15", "6")), CandidateMealCoverage.covered(emptyList()))
        assertEquals(listOf("80.0", "25.0", "15.0", "6.0"), texts(state.delta))
        assertFalse(state.isUpdate)
    }

    @Test
    fun anUnknownNutrientStaysUnknownAndNeverZero() {
        val unknownFiber = NutrientGrams.Unknown("meal.fiber.missing")
        val current = MealNutrients(parse("60"), parse("20"), parse("15"), unknownFiber)
        val state = CandidateMealCoverage.incremental(current, MealNutrients.NONE)
        assertEquals(unknownFiber, state.delta.fiber)
        assertEquals(unknownFiber, state.reductions.fiber)
        val covered = CandidateMealCoverage.covered(listOf(CoverageDose(state.delta, 6.0, 6.0, 0.0, 0.5)))
        assertEquals(unknownFiber, covered.fiber)
        assertEquals(NutrientGrams.Known(600), covered.carbs)
        // Later the fibre is known, but what the earlier dose covered of it is not.
        val later = CandidateMealCoverage.incremental(current.copy(fiber = parse("5")), covered)
        assertEquals(unknownFiber, later.delta.fiber)
        assertEquals(NutrientGrams.Known(0), later.delta.carbs)
    }

    @Test
    fun reductionIsFlaggedWithoutNegativeDelta() {
        val state = CandidateMealCoverage.incremental(nutrients(Grams("40", "20", "15", "5")),
            nutrients(Grams("60", "20", "15", "5")))
        assertTrue(state.reduced)
        assertTrue(state.isUpdate)
        assertEquals(listOf("0.0", "0.0", "0.0", "0.0"), texts(state.delta))
    }

    @Test
    fun decimalProductUsesTheShortestTextOfTheFraction() {
        assertEquals("15" to -2, ShortestDecimal.decimal(0.15))
        assertEquals("30000000000000004" to -17, ShortestDecimal.decimal(0.1 + 0.2))
        assertEquals("15" to -6, ShortestDecimal.decimal(1.5E-5))
        // 1.0 g × 0.15 is a tie in decimal (0.15) though the binary 0.15 is below it: Legacy rounds it up.
        assertEquals(2L, ShortestDecimal.timesHalfUp(10, 0.15))
        // 0.5 g × 0.30000000000000004 is just above the tie 0.15.
        assertEquals(2L, ShortestDecimal.timesHalfUp(5, 0.1 + 0.2))
        assertEquals(1L, ShortestDecimal.timesHalfUp(5, 0.29999999999999993))
        assertEquals(0L, ShortestDecimal.timesHalfUp(0, 0.7))
        assertEquals("121932631112635269", ShortestDecimal.multiply("123456789", "987654321"))
    }

    @Test
    fun parseQuantizesHalfUpAndRejectsWhatIsNotADecimal() {
        assertEquals(NutrientGrams.Known(124), NutrientGrams.parse("12.35"))
        assertEquals(NutrientGrams.Known(123), NutrientGrams.parse("12.345"))
        assertEquals(NutrientGrams.Known(0), NutrientGrams.parse("0.049"))
        listOf("", "-1", "1,5", "1.2345", "01", "abc").forEach { assertNull(NutrientGrams.parse(it), it) }
    }

    @Test
    fun recordsRoundTripExactlyAndRejectAnythingElse() {
        val record = CoverageRecord(nutrients(Grams("80", "25", "15", "6")), nutrients(Grams("60", "20", "15", "5")),
            MealNutrients(parse("20"), parse("5"), parse("0"), NutrientGrams.Unknown("meal.fiber.missing")),
            4.5 + 1.5000000000000002, 0.3, 0.5)
        val text = CoverageRecordCodec.encode(record)
        assertEquals(record, CoverageRecordCodec.decode(text))
        assertNull(CoverageRecordCodec.decode(text.replace("meal-coverage-v1", "meal-coverage-v2")))
        assertNull(CoverageRecordCodec.decode(text.replace("total=80.0", "total=80")))
        assertNull(CoverageRecordCodec.decode(text + ";x=1"))
        assertNull(CoverageRecordCodec.decode(""))
    }
}
