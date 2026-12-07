package org.bolusai.engine.candidate

import org.bolusai.engine.prebolus.PreBolusTrend
import org.bolusai.engine.prebolus.TrendDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ADR 0090: the single normalisation of the literal sensor trend, Legacy `_nightscout_direction` at `e48c4ab`. */
class SensorTrendsTest {
    private fun of(literal: String) = SensorTrends.fromLiteral(literal)

    @Test
    fun everyNameOfLegacysTableHasItsDirection() {
        val expected = mapOf(
            "DoubleUp" to SensorTrend.DOUBLE_UP, "DOUBLE_UP" to SensorTrend.DOUBLE_UP, "RISING_QUICKLY" to SensorTrend.DOUBLE_UP,
            "SingleUp" to SensorTrend.SINGLE_UP, "SINGLE_UP" to SensorTrend.SINGLE_UP, "RISING" to SensorTrend.SINGLE_UP,
            "FortyFiveUp" to SensorTrend.FORTY_FIVE_UP, "FORTY_FIVE_UP" to SensorTrend.FORTY_FIVE_UP,
            "SlightUp" to SensorTrend.FORTY_FIVE_UP, "RISING_SLOWLY" to SensorTrend.FORTY_FIVE_UP,
            "Flat" to SensorTrend.FLAT, "STEADY" to SensorTrend.FLAT,
            "FortyFiveDown" to SensorTrend.FORTY_FIVE_DOWN, "FORTY_FIVE_DOWN" to SensorTrend.FORTY_FIVE_DOWN,
            "SlightDown" to SensorTrend.FORTY_FIVE_DOWN, "FALLING_SLOWLY" to SensorTrend.FORTY_FIVE_DOWN,
            "SingleDown" to SensorTrend.SINGLE_DOWN, "SINGLE_DOWN" to SensorTrend.SINGLE_DOWN, "FALLING" to SensorTrend.SINGLE_DOWN,
            "DoubleDown" to SensorTrend.DOUBLE_DOWN, "DOUBLE_DOWN" to SensorTrend.DOUBLE_DOWN,
            "FALLING_QUICKLY" to SensorTrend.DOUBLE_DOWN,
        )
        for ((literal, trend) in expected) assertEquals(Input.Provided(trend), of(literal), literal)
    }

    @Test
    fun spacesHyphensAndCaseAreNormalisedAsLegacyDoes() {
        assertEquals(Input.Provided(SensorTrend.FORTY_FIVE_UP), of("  rising slowly "))
        assertEquals(Input.Provided(SensorTrend.DOUBLE_DOWN), of("falling-quickly"))
        assertEquals(Input.Provided(SensorTrend.FLAT), of("flat\n"))
    }

    @Test
    fun aTrendWithoutDirectionOrOutsideTheTableIsNeverADirection() {
        for (literal in listOf("NOT COMPUTABLE", "NotComputable", "RATE OUT OF RANGE", "RateOutOfRange", "NONE", "None")) {
            assertEquals(Input.Unavailable(SensorTrends.NO_DIRECTION), of(literal), literal)
        }
        for (literal in listOf("", " ", "UP", "DOWN", "↘", "SINGLE__UP", "FortyFive Up")) {
            assertEquals(Input.Unavailable(SensorTrends.UNRECOGNIZED), of(literal), literal)
        }
    }

    @Test
    fun risingAndFallingAreLegacysSetsAndFlatIsNeither() {
        assertEquals(setOf(SensorTrend.DOUBLE_UP, SensorTrend.SINGLE_UP, SensorTrend.FORTY_FIVE_UP),
            SensorTrend.entries.filter { it.rising }.toSet())
        assertEquals(setOf(SensorTrend.DOUBLE_DOWN, SensorTrend.SINGLE_DOWN, SensorTrend.FORTY_FIVE_DOWN),
            SensorTrend.entries.filter { it.falling }.toSet())
        assertFalse(SensorTrend.FLAT.rising || SensorTrend.FLAT.falling)
    }

    @Test
    fun thePreBolusNoticeReadsTheSameNormalisation() {
        assertEquals(TrendDirection.FALLING, PreBolusTrend.direction("FALLING_SLOWLY"))
        assertEquals(TrendDirection.NOT_FALLING, PreBolusTrend.direction("Flat"))
        assertEquals(TrendDirection.NOT_FALLING, PreBolusTrend.direction("DoubleUp"))
        assertEquals(TrendDirection.UNKNOWN, PreBolusTrend.direction("NOT COMPUTABLE"))
        assertEquals(TrendDirection.UNKNOWN, PreBolusTrend.direction("sideways"))
        assertTrue(SensorTrend.entries.all { PreBolusTrend.direction(it.legacyName) != TrendDirection.UNKNOWN })
    }
}
