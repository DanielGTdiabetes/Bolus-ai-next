package org.bolusai.next.lockscreen

import org.bolusai.dexcomg7.GlucoseChartPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PushAnimationTest {
    private val five = 5 * 60_000L

    @Test fun onlyAReadingNotSeenYetIsPlayed() {
        val view = view(110, 115, 120)
        assertNull(PushAnimation.of(view, LAST_AT))
        assertEquals(LAST_AT - five, PushAnimation.of(view, LAST_AT - five)!!.let { it.tipAtMs(it.riseMs) })
        // After Next starts only the last one is new; the line is never drawn again from its beginning.
        assertEquals(LAST_AT - five, PushAnimation.of(view, null)!!.let { it.tipAtMs(it.riseMs) })
        // Several readings with the screen dark: one push from the last one seen.
        assertEquals(LAST_AT - 2 * five, PushAnimation.of(view, LAST_AT - 2 * five)!!.let { it.tipAtMs(it.riseMs) })
    }

    @Test fun nothingIsPlayedWithAnExpiredOrLoneReadingOrWhenTheLineEndsElsewhere() {
        assertNull(PushAnimation.of(view(110, 120, now = LAST_AT + 11 * 60_000L), null))
        assertNull(PushAnimation.of(view(120), null))
        assertNull(PushAnimation.of(LockView(reading(150), chart(110, 120), null, "", LAST_AT), null))
    }

    @Test fun anAbruptChangeRisesFasterAndEveryRiseLeavesTimeToTheWave() {
        fun rise(change: Int) = PushAnimation(GlucoseChartPoint(LAST_AT - five, 200), GlucoseChartPoint(LAST_AT, 200 + change)).riseMs
        assertTrue(rise(25) < rise(2))
        assertEquals(rise(25), rise(-25))
        (-160..200).forEach { assertTrue(rise(it) + PushAnimation.PUSH_MS < PushAnimation.TOTAL_MS) }
    }

    @Test fun theFigureCountsToTheRealReadingAndStopsOnIt() {
        val animation = PushAnimation(GlucoseChartPoint(LAST_AT - five, 138), GlucoseChartPoint(LAST_AT, 166))
        val counted = (0..PushAnimation.TOTAL_MS step 10).map(animation::countedMgDl)
        assertEquals(138, counted.first())
        assertEquals(counted.sorted(), counted)
        assertEquals(166, animation.countedMgDl(animation.riseMs + PushAnimation.PUSH_MS))
        assertEquals(LAST_AT, animation.tipAtMs(PushAnimation.TOTAL_MS))
    }

    @Test fun theWaveStartsWithTheHitStaysOnTheDotAndEndsStill() {
        val animation = PushAnimation.of(view(110, 120), null)!!
        val distances = (0..20).map { it / 20.0 }
        assertTrue(distances.all { animation.wave(animation.riseMs, it) == 0.0 && animation.wave(PushAnimation.TOTAL_MS, it) == 0.0 })
        assertTrue((0..PushAnimation.TOTAL_MS step 10).all { animation.wave(it, 0.0) == 0.0 })
        assertTrue(distances.drop(1).all { d -> (0..PushAnimation.TOTAL_MS step 10).any { animation.wave(it, d) != 0.0 } })
    }
}
