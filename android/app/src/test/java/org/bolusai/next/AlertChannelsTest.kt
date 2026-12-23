package org.bolusai.next

import org.bolusai.next.ui.GlucoseAlertText
import org.junit.Assert.*
import org.junit.Test

class AlertChannelsTest {
    @Test fun readsAndroidChoicesInsteadOfAssumingTheInitialChannelSettings() {
        val full = GlucoseAlertText.channelState(3, true, true, true)
        assertTrue(full.contains("Normal") && full.contains("tono configurado") && full.contains("vibración activada"))
        val regular = GlucoseAlertText.channelState(4, true, false, false)
        assertTrue(regular.contains("Alta") && regular.contains("vibración desactivada") && regular.contains("respeta"))
        assertTrue(GlucoseAlertText.channelState(0, true, true, true).contains("bloqueado"))
        assertTrue(GlucoseAlertText.channelState(4, false, true, false).contains("sin tono"))
    }

    @Test fun trialRequiresSavedChoicesAndNoActiveNotice() {
        for (mask in 0..31) {
            fun bit(i: Int) = mask and (1 shl i) != 0
            assertEquals(mask in setOf(3, 15), org.bolusai.next.alerts.HypoTrial.eligible(
                bit(0), bit(1), bit(2), bit(3), bit(4)))
        }
    }

    @Test fun separateChannelsPreserveTheOriginalChoices() {
        assertEquals("glucose-alerts-full-screen", org.bolusai.next.alerts.HypoFullScreen.channelId(false))
        assertEquals("hypo-insistent", org.bolusai.next.alerts.HypoFullScreen.channelId(true))
    }
}
