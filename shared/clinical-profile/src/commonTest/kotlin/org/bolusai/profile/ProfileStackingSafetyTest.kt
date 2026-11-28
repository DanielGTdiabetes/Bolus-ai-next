package org.bolusai.profile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR 0033: IOB ceiling and bolus interval in content schema 5. No defaults, no ranges, `0` is a configured value. */
class ProfileStackingSafetyTest {
    private val fields = ProfileLimit.of(ProfileFieldGroup.STACKING_SAFETY)
    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private fun schema4() = ProfileContent(4, Setting.Declared(GlucoseUnit.MG_DL), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
        ProfileParameter.entries.map { ParameterSchedule.allDay(it, entered("10")) })

    @Test fun theFieldsAreExactlyTheTwoLegacySettings() {
        assertEquals(listOf("max_iob", "min_bolus_interval"), fields.map { it.code })
        assertEquals(listOf("U", "min"), fields.map { it.unitLabel })
        assertEquals(listOf(ProfileLimit.MIN_BOLUS_INTERVAL), fields.filter { it.wholeNumber })
    }

    @Test fun newProfilesStartWithBothNotConfiguredAndNothingDefaulted() {
        val empty = ProfileContent.empty()
        assertEquals(5, empty.schemaVersion)
        assertEquals(ProfileCatalog.CURRENT_SCHEMA, empty.schemaVersion)
        // Legacy would read these as "no limit" and 0 minutes; here they are not configured.
        fields.forEach { assertEquals(ProfileValue.NotConfigured, empty.limit(it), it.code) }
    }

    @Test fun earlierSchemasHaveNeitherAndKeepThemUnknown() {
        val old = schema4()
        fields.forEach { assertNull(old.limit(it), it.code) }
        assertEquals(old, old.withLimit(ProfileLimit.MAX_IOB, ProfileValue.NotConfigured))
        (1..4).forEach { schema -> fields.forEach { assertFalse(it in ProfileCatalog.limits(schema).orEmpty(), "$schema ${it.code}") } }
        assertEquals(ProfileCatalog.limits(4).orEmpty() + fields, ProfileCatalog.limits(5))
    }

    @Test fun enteringOneMovesToSchemaFiveAndLeavesTheOtherNotConfigured() {
        val next = schema4().withLimit(ProfileLimit.FIBER_FACTOR, entered("0.5")).withLimit(ProfileLimit.MAX_IOB, entered("6"))
        assertEquals(5, next.schemaVersion)
        assertEquals(entered("6"), next.limit(ProfileLimit.MAX_IOB))
        assertEquals(ProfileValue.NotConfigured, next.limit(ProfileLimit.MIN_BOLUS_INTERVAL))
        assertEquals(entered("0.5"), next.limit(ProfileLimit.FIBER_FACTOR))
        // Clearing the only one lets an editor return to the schema it started from.
        assertEquals(4, next.withLimit(ProfileLimit.MAX_IOB, ProfileValue.NotConfigured).compactedTo(4).schemaVersion)
    }

    @Test fun zeroIsAConfiguredValueThatSwitchesTheRuleOffAndIsNotTheSameAsNotConfigured() {
        val off = ProfileContent.empty().withLimit(ProfileLimit.MAX_IOB, entered("0"))
        assertEquals(entered("0"), off.limit(ProfileLimit.MAX_IOB))
        assertNotEquals(ProfileCodec.sha256(ProfileContent.empty()), ProfileCodec.sha256(off))
    }

    @Test fun theIntervalIsWholeMinutesAndIsNeverRounded() {
        assertTrue(ProfileLimit.MIN_BOLUS_INTERVAL.accepts(entered("120")))
        assertFalse(ProfileLimit.MIN_BOLUS_INTERVAL.accepts(entered("90.5")))
        assertTrue(ProfileLimit.MAX_IOB.accepts(entered("6.5")))
    }

    @Test fun theCanonicalTextCarriesBothAndRoundTrips() {
        val content = ProfileContent.empty().withLimit(ProfileLimit.MAX_IOB, entered("6.5"))
        val text = ProfileCodec.encode(content)
        for (line in listOf("schema=5", "limit=max_iob:6.5", "limit=min_bolus_interval:~")) {
            assertTrue(line in text.lines(), line)
        }
        assertEquals(content, ProfileCodec.decode(text))
        // A schema 4 text has neither line, so its fingerprint did not change with schema 5.
        val old = ProfileCodec.encode(schema4())
        assertFalse(old.contains("max_iob") || old.contains("min_bolus_interval"))
        assertTrue("schema=4" in old.lines())
    }
}
