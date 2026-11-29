package org.bolusai.next.mfp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR 0035: when leaving the MyFitnessPal app starts a reading. Synthetic package names and times. */
class MfpExitTrackerTest {
    private val mfp = MfpExitTracker.PACKAGE
    private val other = "org.example.launcher"
    private val wait = MfpExitTracker.WAIT_BEFORE_READING_MS

    @Test fun timingsAreTheOnesObservedInLegacy() {
        assertEquals("com.myfitnesspal.android", MfpExitTracker.PACKAGE)
        assertEquals(4_000L, MfpExitTracker.CONFIRMATION_MS)
        assertEquals(2_000L, MfpExitTracker.WRITE_DELAY_MS)
        assertEquals(6_000L, wait)
        assertEquals(30_000L, MfpExitTracker.COOLDOWN_MS)
    }

    @Test fun anotherAppWithoutMyFitnessPalBeforeIsNotAnExit() {
        val tracker = MfpExitTracker()
        assertFalse(tracker.cares(other))
        assertNull(tracker.shown(other, 1_000))
        assertNull(tracker.shown("org.example.second", 2_000))
    }

    @Test fun leavingMyFitnessPalIsConfirmedOnlyAfterTheWait() {
        val tracker = MfpExitTracker()
        assertTrue(tracker.cares(mfp))
        assertNull(tracker.shown(mfp, 1_000))
        assertTrue(tracker.cares(other))
        val candidate = tracker.shown(other, 5_000)
        assertEquals(5_000L, candidate)
        assertFalse(tracker.confirm(5_000, 5_000 + wait - 1))
        assertTrue(tracker.confirm(5_000, 5_000 + wait))
        // One exit starts one reading.
        assertFalse(tracker.confirm(5_000, 5_000 + wait + 1))
    }

    @Test fun comingBackToMyFitnessPalCancelsTheExit() {
        val tracker = MfpExitTracker()
        tracker.shown(mfp, 0)
        val candidate = requireNotNull(tracker.shown(other, 1_000))
        tracker.shown(mfp, 3_000)
        assertFalse(tracker.confirm(candidate, 1_000 + wait))
        // The later exit is its own candidate.
        val second = requireNotNull(tracker.shown(other, 9_000))
        assertFalse(tracker.confirm(candidate, 9_000 + wait))
        assertTrue(tracker.confirm(second, 9_000 + wait))
    }

    @Test fun moreAppsAfterTheExitDoNotStartAnotherCandidate() {
        val tracker = MfpExitTracker()
        tracker.shown(mfp, 0)
        val candidate = requireNotNull(tracker.shown(other, 1_000))
        assertNull(tracker.shown("org.example.second", 2_000))
        assertTrue(tracker.confirm(candidate, 1_000 + wait))
    }

    @Test fun anExitWithinTheCooldownOfTheLastReadingIsIgnored() {
        val tracker = MfpExitTracker()
        tracker.shown(mfp, 0)
        val first = requireNotNull(tracker.shown(other, 1_000))
        assertTrue(tracker.confirm(first, 7_000))

        tracker.shown(mfp, 8_000)
        val second = requireNotNull(tracker.shown(other, 9_000))
        assertFalse(tracker.confirm(second, 7_000 + MfpExitTracker.COOLDOWN_MS))

        tracker.shown(mfp, 40_000)
        val third = requireNotNull(tracker.shown(other, 41_000))
        assertTrue(tracker.confirm(third, 41_000 + wait))
    }

    @Test fun resetForgetsThatMyFitnessPalWasInFront() {
        val tracker = MfpExitTracker()
        tracker.shown(mfp, 0)
        val candidate = requireNotNull(tracker.shown(other, 1_000))
        tracker.reset()
        assertFalse(tracker.confirm(candidate, 1_000 + wait))
        tracker.shown(mfp, 10_000)
        tracker.reset()
        assertNull(tracker.shown(other, 11_000))
    }
}
