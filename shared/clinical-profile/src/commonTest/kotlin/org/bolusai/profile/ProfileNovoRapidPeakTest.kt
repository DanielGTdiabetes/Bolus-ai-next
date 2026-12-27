package org.bolusai.profile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** ADR 0130: the peak of the doses of NovoRapid in content schema 15. Synthetic values. */
class ProfileNovoRapidPeakTest {
    private val field = ProfileLimit.INSULIN_PEAK_NOVORAPID

    private fun schema(version: Int) =
        ProfileContent(version, mgdl, madrid, ProfileParameter.entries.map { ParameterSchedule.allDay(it, entered("10")) })

    @Test fun schemaFifteenAddsItAndEverySchemaBeforeKeepsItUnknown() {
        assertEquals("insulin_peak_novorapid", field.code)
        assertFalse(field.accepts(entered("75.5")))
        assertEquals(ProfileCatalog.limits(14).orEmpty() + field, ProfileCatalog.limits(15))
        (1..14).forEach { assertNull(schema(it).limit(field), "$it") }
    }

    @Test fun aStoredSchemaFourteenProfileIsReadUnchangedAndEnteringThePeakMovesToFifteen() {
        val fourteen = schema(14).withLimit(ProfileLimit.INSULIN_PEAK, entered("60"))
        assertEquals(fourteen, ProfileCodec.decode(ProfileCodec.encode(fourteen)))
        assertFalse(ProfileCodec.encode(fourteen).contains("insulin_peak_novorapid"))
        val editor = ProfileEditor(1, fourteen, fourteen, null).withLimit(field, entered("75"))
        assertEquals(15, editor.content.schemaVersion)
        assertEquals(entered("60"), editor.content.limit(ProfileLimit.INSULIN_PEAK))
        assertEquals(fourteen, editor.withLimit(field, ProfileValue.NotConfigured).content)
    }
}
