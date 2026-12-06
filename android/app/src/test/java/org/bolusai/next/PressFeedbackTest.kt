package org.bolusai.next

import org.bolusai.next.ui.PressFeedback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR 0077: which rebuilt button shows a touch, and the colour of the ripple. Presentation rules only. */
class PressFeedbackTest {
    @Test fun onlyTheButtonWithTheTouchedTagShowsThePressAndOnlyRightAfterIt() {
        assertTrue(PressFeedback.replays("basal:form:save", "basal:form:save", 0))
        assertTrue(PressFeedback.replays("basal:form:save", "basal:form:save", PressFeedback.REPLAY_WINDOW_MS))
        // A later repaint, another button, a button without a tag or no touch at all show nothing.
        assertFalse(PressFeedback.replays("basal:form:save", "basal:form:save", PressFeedback.REPLAY_WINDOW_MS + 1))
        assertFalse(PressFeedback.replays("basal:form:save", "basal:form:save", -1))
        assertFalse(PressFeedback.replays("basal:wake:save", "basal:form:save", 0))
        assertFalse(PressFeedback.replays(null, null, 0))
        assertFalse(PressFeedback.replays("basal:form:save", null, 0))
    }

    @Test fun theRippleKeepsTheColourAndTakesItsOwnOpacity() {
        assertEquals(0x4D245BC1, PressFeedback.withAlpha(0xFF245BC1.toInt(), PressFeedback.RIPPLE_ALPHA))
        assertEquals(0x4DFFFFFF, PressFeedback.withAlpha(0xFFFFFFFF.toInt(), PressFeedback.RIPPLE_ALPHA))
    }
}
