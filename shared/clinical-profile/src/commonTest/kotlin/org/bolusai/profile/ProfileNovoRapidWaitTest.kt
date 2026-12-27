package org.bolusai.profile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR 0129: the wait with NovoRapid in content schema 14, with no stored default. Synthetic values. */
class ProfileNovoRapidWaitTest {
    private val field = ProfileLimit.PRE_BOLUS_WAIT_NOVORAPID

    private fun schema(version: Int) =
        ProfileContent(version, mgdl, madrid, ProfileParameter.entries.map { ParameterSchedule.allDay(it, entered("10")) })

    @Test fun schemaFourteenAddsItAndEverySchemaBeforeKeepsItUnknown() {
        assertEquals("pre_bolus_wait_novorapid", field.code)
        assertTrue(field.wholeNumber)
        assertFalse(field.accepts(entered("15.5")))
        assertEquals(ProfileCatalog.limits(13).orEmpty() + field, ProfileCatalog.limits(14))
        assertEquals(ProfileValue.NotConfigured, ProfileContent.empty().limit(field))
        (1..13).forEach { assertNull(schema(it).limit(field), "$it") }
    }

    @Test fun aStoredSchemaThirteenProfileKeepsItsWaitForFiaspAndMovesOnlyWhenTheOtherIsEntered() {
        val thirteen = schema(13).withLimit(ProfileLimit.PRE_BOLUS_WAIT, entered("12"))
        assertEquals(thirteen, ProfileCodec.decode(ProfileCodec.encode(thirteen)))
        assertFalse(ProfileCodec.encode(thirteen).contains("novorapid"))
        val editor = ProfileEditor(1, thirteen, thirteen, null).withLimit(field, entered("15"))
        assertEquals(14, editor.content.schemaVersion)
        assertEquals(entered("12"), editor.content.limit(ProfileLimit.PRE_BOLUS_WAIT))
        assertEquals(editor.content, ProfileCodec.decode(ProfileCodec.encode(editor.content)))
        assertEquals(thirteen, editor.withLimit(field, ProfileValue.NotConfigured).content)
    }

    @Test fun theProposalFillsOnlyWhatIsEmpty() {
        assertEquals(mapOf(ProfileLimit.PRE_BOLUS_WAIT to CanonicalDecimal("5"), field to CanonicalDecimal("15")),
            PreBolusFormStart.proposals(ProfileContent.empty()))
        assertEquals(mapOf(field to CanonicalDecimal("15")),
            PreBolusFormStart.proposals(schema(13).withLimit(ProfileLimit.PRE_BOLUS_WAIT, entered("0"))))
    }
}
