package org.bolusai.next.mfp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR 0032 and ADR 0035: both switches are born off and reading on exit never outlives the link. */
class MfpLinkSwitchTest {
    @Test fun bothSwitchesAreBornOffAndNothingWasReadYet() {
        val switch = VolatileMfpLinkSwitch()
        assertFalse(switch.enabled)
        assertFalse(switch.readOnExit)
        assertNull(switch.lastExitRead)
    }

    @Test fun readingOnExitNeedsTheLinkOn() {
        val switch = VolatileMfpLinkSwitch()
        assertFalse(switch.setReadOnExit(true))
        assertFalse(switch.readOnExit)
        assertTrue(switch.set(true))
        assertFalse(switch.readOnExit)
        assertTrue(switch.setReadOnExit(true))
        assertTrue(switch.readOnExit)
    }

    @Test fun switchingTheLinkOffSwitchesReadingOnExitOffForGood() {
        val switch = VolatileMfpLinkSwitch(value = true, onExit = true)
        assertTrue(switch.readOnExit)
        assertTrue(switch.set(false))
        assertFalse(switch.readOnExit)
        assertTrue(switch.set(true))
        assertFalse(switch.readOnExit)
    }

    @Test fun theLastReadingOnExitIsKeptAsItsTextOnly() {
        val switch = VolatileMfpLinkSwitch()
        switch.noteExitRead(MfpExitNote(1_000, "ninguna comida nueva ni cambiada."))
        assertEquals(MfpExitNote(1_000, "ninguna comida nueva ni cambiada."), switch.lastExitRead)
    }
}
