package org.bolusai.profile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR 0038: dual delivery settings in content schema 6. No defaults, no ranges, whole numbers. */
class ProfileDualDeliveryTest {
    private val fields = ProfileLimit.of(ProfileFieldGroup.DUAL_DELIVERY)
    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private fun schema5() = ProfileContent(4, Setting.Declared(GlucoseUnit.MG_DL), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
        ProfileParameter.entries.map { ParameterSchedule.allDay(it, entered("10")) }).withLimit(ProfileLimit.MAX_IOB, entered("0"))

    @Test fun theFieldsAreTheSwitchThePercentageAndOneTime() {
        assertEquals(listOf("dual_default", "dual_percent_now", "dual_second_dose_after"), fields.map { it.code })
        assertEquals(listOf("0/1", "%", "min"), fields.map { it.unitLabel(Setting.NotConfigured) })
        assertTrue(fields.all { it.wholeNumber })
        assertFalse(ProfileLimit.DUAL_PERCENT_NOW.accepts(entered("70.5")))
    }

    @Test fun newProfilesStartWithNothingDeclaredAndEarlierSchemasKeepThemUnknown() {
        val empty = ProfileContent.empty()
        assertEquals(13, empty.schemaVersion)
        assertEquals(ProfileCatalog.CURRENT_SCHEMA, empty.schemaVersion)
        // Legacy would read these as off, 70 % and 120 minutes; here they are not configured.
        fields.forEach { assertEquals(ProfileValue.NotConfigured, empty.limit(it), it.code) }
        val old = schema5()
        assertEquals(5, old.schemaVersion)
        fields.forEach { assertNull(old.limit(it), it.code) }
        (1..5).forEach { schema -> fields.forEach { assertFalse(it in ProfileCatalog.limits(schema).orEmpty(), "$schema ${it.code}") } }
        assertEquals(ProfileCatalog.limits(5).orEmpty() + fields, ProfileCatalog.limits(6))
    }

    @Test fun enteringOneMovesToSchemaSixAndNothingElseIsFilledIn() {
        val next = schema5().withLimit(ProfileLimit.DUAL_PERCENT_NOW, entered("70"))
        assertEquals(6, next.schemaVersion)
        assertEquals(entered("70"), next.limit(ProfileLimit.DUAL_PERCENT_NOW))
        assertEquals(ProfileValue.NotConfigured, next.limit(ProfileLimit.DUAL_DEFAULT))
        assertEquals(ProfileValue.NotConfigured, next.limit(ProfileLimit.DUAL_SECOND_DOSE_AFTER))
        assertEquals(entered("0"), next.limit(ProfileLimit.MAX_IOB))
        assertEquals(5, next.withLimit(ProfileLimit.DUAL_PERCENT_NOW, ProfileValue.NotConfigured).compactedTo(5).schemaVersion)
    }

    @Test fun theCanonicalTextCarriesThemAndASchemaFiveTextDidNotChange() {
        val content = schema5().withLimit(ProfileLimit.DUAL_DEFAULT, entered("1"))
        val text = ProfileCodec.encode(content)
        for (line in listOf("schema=6", "limit=dual_default:1", "limit=dual_percent_now:~", "limit=dual_second_dose_after:~")) {
            assertTrue(line in text.lines(), line)
        }
        assertEquals(content, ProfileCodec.decode(text))
        val old = ProfileCodec.encode(schema5())
        assertFalse(old.contains("dual_"))
        assertTrue("schema=5" in old.lines())
    }
}
