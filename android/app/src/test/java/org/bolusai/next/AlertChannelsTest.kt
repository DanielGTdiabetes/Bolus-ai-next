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
}
