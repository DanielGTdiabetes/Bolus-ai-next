package org.bolusai.engine.forecast

import kotlin.test.*

class MealLearningTest {
    private val t = 1766408400000L

    @Test fun scoresAreComputedBeforeIncludingEachOutcome() {
        val learner = MealLearning()
        learner.observe(t, 100, listOf(110, 125))
        assertNull(learner.report().first().median)
        learner.observe(t + 3600000, 150, listOf(180, 170))
        assertEquals(20.0, learner.report().first().median)
        assertNull(learner.report().first().meanAbsoluteError)
        learner.observe(t + 7200000, 90, listOf(95))
        val row = learner.report().first()
        assertEquals(1, row.tested)
        assertEquals(15.0, row.meanAbsoluteError)
        assertEquals(5.0, row.unchangedError)
        assertEquals(10.0, row.median)
        assertFalse(row.usableForTreatment)
        assertEquals(2, learner.report().last().cases)
        assertNull(learner.report().last().meanAbsoluteError)
    }

    @Test fun overlappingAndMalformedRowsCannotEnterTheHistory() {
        val learner = MealLearning()
        learner.observe(t, 100, listOf(90))
        assertFailsWith<IllegalArgumentException> { learner.observe(t + 300000, 100, listOf(110)) }
        assertFailsWith<IllegalArgumentException> { learner.observe(t + 360000, 0, listOf(110)) }
        assertFailsWith<IllegalArgumentException> { learner.observe(t + 360000, 100, List(73) { 90 }) }
        assertEquals(1, learner.report().single().cases)
    }

    @Test fun thousandsOfRepeatsKeepOnlyTheSame72Bins() {
        val learner = MealLearning()
        repeat(1500) { i -> learner.observe(t + i * 86400000L, 120, List(72) { 100 }) }
        assertEquals(72, learner.report().size)
        assertTrue(learner.report().all { it.median == -20.0 && it.tested == 1498 && it.meanAbsoluteError == 0.0 })
    }
}
