package org.bolusai.profile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR 0096: the switch «Sugerir ajuste de la basal» in content schema 13. No stored default: empty or an earlier schema
 * suggests nothing; only `0` or `1` can be stored. Synthetic values.
 */
class ProfileBasalAdjustmentTest {
    private fun schema(version: Int) =
        ProfileContent(version, mgdl, madrid, ProfileParameter.entries.map { ParameterSchedule.allDay(it, entered("10")) })

    private fun switch(text: String?) = schema(13).withLimit(ProfileLimit.BASAL_ADJUSTMENT_ENABLED,
        text?.let { entered(it) } ?: ProfileValue.NotConfigured)

    @Test fun theFieldIsOneWholeSwitch() {
        assertEquals(listOf("basal_adjustment_enabled"), BasalAdjustmentSettings.FIELDS.map { it.code })
        assertEquals("0/1", ProfileLimit.BASAL_ADJUSTMENT_ENABLED.unitLabel(Setting.NotConfigured))
        assertTrue(ProfileLimit.BASAL_ADJUSTMENT_ENABLED.wholeNumber)
        assertFalse(ProfileLimit.BASAL_ADJUSTMENT_ENABLED.glucoseDependent)
    }

    @Test fun schemaThirteenAddsItAndEverySchemaBeforeKeepsItUnknownAndOff() {
        // ADR 0129: schema 14 came after, with the wait with NovoRapid.
        assertEquals(14, ProfileCatalog.CURRENT_SCHEMA)
        assertEquals(ProfileCatalog.limits(12).orEmpty() + BasalAdjustmentSettings.FIELDS, ProfileCatalog.limits(13))
        val empty = ProfileContent.empty()
        assertEquals(ProfileValue.NotConfigured, empty.limit(ProfileLimit.BASAL_ADJUSTMENT_ENABLED))
        (1..12).forEach { assertNull(schema(it).limit(ProfileLimit.BASAL_ADJUSTMENT_ENABLED), "$it") }
        assertEquals(BasalAdjustmentProfile.Off, BasalAdjustmentSettings.read(empty))
        assertEquals(BasalAdjustmentProfile.Off, BasalAdjustmentSettings.read(schema(12)))
        assertEquals(emptyMap(), BasalAdjustmentSettings.problems(schema(12)))
    }

    @Test fun theReaderGivesOffOnOrTheCause() {
        assertEquals(BasalAdjustmentProfile.Off, BasalAdjustmentSettings.read(switch("0")))
        assertEquals(BasalAdjustmentProfile.On, BasalAdjustmentSettings.read(switch("1")))
        assertEquals(BasalAdjustmentProfile.Off, BasalAdjustmentSettings.read(switch(null)))
        assertEquals(BasalAdjustmentProfile.Unavailable("profile.basal_adjustment_enabled.invalid"),
            BasalAdjustmentSettings.read(switch("2")))
    }

    @Test fun aStoredSchemaTwelveProfileIsReadUnchangedAndTickingMovesToThirteen() {
        val twelve = schema(12).withLimit(ProfileLimit.CARB_CURVE_ENABLED, entered("0"))
        assertEquals(ProfileCompleteness.Complete, twelve.completeness(knownZones))
        assertEquals(twelve, ProfileCodec.decode(ProfileCodec.encode(twelve)))
        assertFalse(ProfileCodec.encode(twelve).contains("basal_adjustment"))
        val editor = ProfileEditor(1, twelve, twelve, null).withLimit(ProfileLimit.BASAL_ADJUSTMENT_ENABLED, entered("1"))
        assertEquals(13, editor.content.schemaVersion)
        assertEquals(entered("0"), editor.content.limit(ProfileLimit.CARB_CURVE_ENABLED))
        assertTrue("limit=basal_adjustment_enabled:1" in ProfileCodec.encode(editor.content).lines())
        assertEquals(twelve, editor.withLimit(ProfileLimit.BASAL_ADJUSTMENT_ENABLED, ProfileValue.NotConfigured).content)
    }

    @Test fun onlyZeroOrOneIsStored() {
        assertEquals(mapOf(ProfileLimit.BASAL_ADJUSTMENT_ENABLED to ProfileFailure.BASAL_ADJUSTMENT_SWITCH_INVALID),
            BasalAdjustmentSettings.problems(switch("2")))
        assertEquals(emptyMap(), BasalAdjustmentSettings.problems(switch("1")))
        val repository = MemoryProfileRepository()
        val profiles = profiles(repository)
        val start = profiles.newProfile().with(schema(13))
        assertEquals(ProfileSave.Failed(ProfileFailure.BASAL_ADJUSTMENT_SWITCH_INVALID),
            profiles.save(start.withLimit(ProfileLimit.BASAL_ADJUSTMENT_ENABLED, entered("2"))))
        assertEquals(0, repository.versions.size)
        val saved = profiles.saved(start.withLimit(ProfileLimit.BASAL_ADJUSTMENT_ENABLED, entered("1")))
        assertEquals(BasalAdjustmentProfile.On, BasalAdjustmentSettings.read(saved.content))
    }
}
