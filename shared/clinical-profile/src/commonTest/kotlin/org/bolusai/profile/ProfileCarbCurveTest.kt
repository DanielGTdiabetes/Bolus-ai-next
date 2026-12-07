package org.bolusai.profile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR 0095: the switch «Curva de absorción según la comida» in content schema 12. No stored default: empty or an earlier
 * schema is the linear COB of before; only `0` or `1` can be stored. Synthetic values.
 */
class ProfileCarbCurveTest {
    private fun schema(version: Int) =
        ProfileContent(version, mgdl, madrid, ProfileParameter.entries.map { ParameterSchedule.allDay(it, entered("10")) })

    private fun curve(text: String?) =
        schema(12).withLimit(ProfileLimit.CARB_CURVE_ENABLED, text?.let { entered(it) } ?: ProfileValue.NotConfigured)

    @Test fun theFieldIsOneWholeSwitch() {
        assertEquals(listOf("carb_curve_enabled"), CarbCurveSettings.FIELDS.map { it.code })
        assertEquals("0/1", ProfileLimit.CARB_CURVE_ENABLED.unitLabel(Setting.NotConfigured))
        assertTrue(ProfileLimit.CARB_CURVE_ENABLED.wholeNumber)
        assertFalse(ProfileLimit.CARB_CURVE_ENABLED.glucoseDependent)
    }

    @Test fun schemaTwelveAddsItAndEverySchemaBeforeKeepsItUnknownAndLinear() {
        // ADR 0096: schema 13 came after, with the basal adjustment suggestion.
        assertEquals(13, ProfileCatalog.CURRENT_SCHEMA)
        assertEquals(ProfileCatalog.limits(11).orEmpty() + CarbCurveSettings.FIELDS, ProfileCatalog.limits(12))
        val empty = ProfileContent.empty()
        assertEquals(ProfileValue.NotConfigured, empty.limit(ProfileLimit.CARB_CURVE_ENABLED))
        (1..11).forEach { assertNull(schema(it).limit(ProfileLimit.CARB_CURVE_ENABLED), "$it") }
        // Never chosen is the COB of before, never the curve.
        assertEquals(CarbCurveProfile.Off, CarbCurveSettings.read(empty))
        assertEquals(CarbCurveProfile.Off, CarbCurveSettings.read(schema(11)))
        assertEquals(emptyMap(), CarbCurveSettings.problems(schema(11)))
    }

    @Test fun theReaderGivesOffOnOrTheCause() {
        assertEquals(CarbCurveProfile.Off, CarbCurveSettings.read(curve("0")))
        assertEquals(CarbCurveProfile.On, CarbCurveSettings.read(curve("1")))
        assertEquals(CarbCurveProfile.Off, CarbCurveSettings.read(curve(null)))
        assertEquals(CarbCurveProfile.Unavailable("profile.carb_curve_enabled.invalid"), CarbCurveSettings.read(curve("2")))
    }

    @Test fun aStoredSchemaElevenProfileIsReadUnchangedAndTickingMovesToTwelve() {
        val eleven = schema(11).withLimit(ProfileLimit.TREND_ROUNDING_ENABLED, entered("0"))
        assertEquals(ProfileCompleteness.Complete, eleven.completeness(knownZones))
        assertEquals(eleven, ProfileCodec.decode(ProfileCodec.encode(eleven)))
        assertFalse(ProfileCodec.encode(eleven).contains("carb_curve"))
        val editor = ProfileEditor(1, eleven, eleven, null).withLimit(ProfileLimit.CARB_CURVE_ENABLED, entered("1"))
        assertEquals(12, editor.content.schemaVersion)
        assertEquals(entered("0"), editor.content.limit(ProfileLimit.TREND_ROUNDING_ENABLED))
        assertTrue("limit=carb_curve_enabled:1" in ProfileCodec.encode(editor.content).lines())
        assertEquals(eleven, editor.withLimit(ProfileLimit.CARB_CURVE_ENABLED, ProfileValue.NotConfigured).content)
    }

    @Test fun onlyZeroOrOneIsStored() {
        assertEquals(mapOf(ProfileLimit.CARB_CURVE_ENABLED to ProfileFailure.CARB_CURVE_SWITCH_INVALID),
            CarbCurveSettings.problems(curve("2")))
        assertEquals(emptyMap(), CarbCurveSettings.problems(curve("1")))
        val repository = MemoryProfileRepository()
        val profiles = profiles(repository)
        val start = profiles.newProfile().with(schema(12))
        assertEquals(ProfileSave.Failed(ProfileFailure.CARB_CURVE_SWITCH_INVALID),
            profiles.save(start.withLimit(ProfileLimit.CARB_CURVE_ENABLED, entered("2"))))
        assertEquals(0, repository.versions.size)
        val saved = profiles.saved(start.withLimit(ProfileLimit.CARB_CURVE_ENABLED, entered("1")))
        assertEquals(CarbCurveProfile.On, CarbCurveSettings.read(saved.content))
    }
}
