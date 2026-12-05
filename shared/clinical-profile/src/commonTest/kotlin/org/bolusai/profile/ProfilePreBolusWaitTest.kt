package org.bolusai.profile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR 0069: pre-bolus wait settings in content schema 8. No defaults, no ranges; the glucose is in the version's unit. */
class ProfilePreBolusWaitTest {
    private val fields = ProfileLimit.of(ProfileFieldGroup.PRE_BOLUS_WAIT)
    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))
    private val madrid = Setting.Declared(ProfileTimeZone("Europe/Madrid"))

    private fun schema(version: Int, unit: Setting<GlucoseUnit> = Setting.Declared(GlucoseUnit.MG_DL)) =
        ProfileContent(version, unit, madrid, ProfileParameter.entries.map { ParameterSchedule.allDay(it) })

    @Test fun theFieldsAreTheWaitTheGlucoseAndTheAge() {
        assertEquals(listOf("pre_bolus_wait", "pre_bolus_low_glucose", "pre_bolus_max_reading_age"), fields.map { it.code })
        assertEquals(listOf("min", "mg/dL", "min"), fields.map { it.unitLabel(Setting.Declared(GlucoseUnit.MG_DL)) })
        assertEquals(listOf("min", "mmol/L", "min"), fields.map { it.unitLabel(Setting.Declared(GlucoseUnit.MMOL_L)) })
        assertEquals(listOf("min", null, "min"), fields.map { it.unitLabel(Setting.NotConfigured) })
        assertEquals(listOf(true, false, true), fields.map { it.wholeNumber })
        assertEquals(listOf(ProfileLimit.PRE_BOLUS_LOW_GLUCOSE), ProfileLimit.entries.filter { it.glucoseDependent })
        assertFalse(ProfileLimit.PRE_BOLUS_WAIT.accepts(entered("15.5")))
        assertTrue(ProfileLimit.PRE_BOLUS_LOW_GLUCOSE.accepts(entered("4.5")))
    }

    @Test fun newProfilesStartWithNothingDeclaredAndEverySchemaBeforeEightKeepsThemUnknown() {
        val empty = ProfileContent.empty()
        assertEquals(8, ProfileCatalog.firstSchemaWith(ProfileLimit.PRE_BOLUS_WAIT, 1))
        // Legacy would use 15 min, 90 mg/dL and 20 min; here they are not configured.
        fields.forEach { assertEquals(ProfileValue.NotConfigured, empty.limit(it), it.code) }
        (1..7).forEach { version ->
            fields.forEach { assertNull(schema(version).limit(it), "$version ${it.code}") }
        }
        assertEquals(ProfileCatalog.limits(7).orEmpty() + fields, ProfileCatalog.limits(8))
        assertTrue(ProfileCatalog.hasWarsawStrategy(8) && ProfileCatalog.hasInsulinCurve(8))
    }

    @Test fun enteringOneMovesToSchemaEightKeepingEverythingElseAndClearingGoesBack() {
        val seven = schema(7).withLimit(ProfileLimit.MAX_IOB, entered("0"))
            .withWarsawStrategy(Setting.Declared(WarsawStrategyCode.AUTO))
        val next = seven.withLimit(ProfileLimit.PRE_BOLUS_WAIT, entered("15"))
        assertEquals(8, next.schemaVersion)
        assertEquals(entered("15"), next.limit(ProfileLimit.PRE_BOLUS_WAIT))
        assertEquals(ProfileValue.NotConfigured, next.limit(ProfileLimit.PRE_BOLUS_LOW_GLUCOSE))
        assertEquals(ProfileValue.NotConfigured, next.limit(ProfileLimit.PRE_BOLUS_MAX_READING_AGE))
        assertEquals(entered("0"), next.limit(ProfileLimit.MAX_IOB))
        assertEquals(Setting.Declared(WarsawStrategyCode.AUTO), next.warsawStrategy)
        assertEquals(seven, next.withLimit(ProfileLimit.PRE_BOLUS_WAIT, ProfileValue.NotConfigured).compactedTo(7))
        // From schema 1 straight to 8: nothing older is filled in either.
        val one = schema(1).withLimit(ProfileLimit.PRE_BOLUS_MAX_READING_AGE, entered("20"))
        assertEquals(8, one.schemaVersion)
        assertEquals(ProfileValue.NotConfigured, one.limit(ProfileLimit.ROUND_STEP))
        assertEquals(Setting.NotConfigured, one.insulinCurve)
        assertEquals(Setting.NotConfigured, one.warsawStrategy)
    }

    @Test fun theGlucoseNeedsAUnitAndIsClearedWhenTheUnitChanges() {
        assertFailsWith<IllegalArgumentException> {
            schema(8, Setting.NotConfigured).withLimit(ProfileLimit.PRE_BOLUS_LOW_GLUCOSE, entered("90"))
        }
        val declared = schema(8).withLimit(ProfileLimit.PRE_BOLUS_LOW_GLUCOSE, entered("90"))
            .withLimit(ProfileLimit.PRE_BOLUS_WAIT, entered("15"))
        assertTrue(declared.hasGlucoseDependentValues)
        val mmol = declared.withGlucoseUnit(Setting.Declared(GlucoseUnit.MMOL_L))
        assertEquals(ProfileValue.NotConfigured, mmol.limit(ProfileLimit.PRE_BOLUS_LOW_GLUCOSE))
        assertEquals(entered("15"), mmol.limit(ProfileLimit.PRE_BOLUS_WAIT))
        assertFalse(mmol.hasGlucoseDependentValues)
        assertEquals(ProfileValue.NotConfigured,
            declared.withGlucoseUnit(Setting.NotConfigured).limit(ProfileLimit.PRE_BOLUS_LOW_GLUCOSE))
    }

    @Test fun theEditorRejectsWhatCannotBeEnteredAndLocksTheGlucoseDuringAUnitChange() {
        val start = schema(8).withLimit(ProfileLimit.PRE_BOLUS_LOW_GLUCOSE, entered("90"))
        val editor = ProfileEditor(1, start, start, null)
        assertNull(editor.limitRejection(ProfileLimit.PRE_BOLUS_LOW_GLUCOSE, entered("85")))
        assertEquals(ProfileFailure.NOT_WHOLE_NUMBER, editor.limitRejection(ProfileLimit.PRE_BOLUS_WAIT, entered("15.5")))
        val changing = editor.copy(content = start.withGlucoseUnit(Setting.Declared(GlucoseUnit.MMOL_L)))
        assertEquals(ProfileFailure.UNIT_CHANGE_WITH_VALUES,
            changing.limitRejection(ProfileLimit.PRE_BOLUS_LOW_GLUCOSE, entered("5")))
        assertNull(changing.limitRejection(ProfileLimit.PRE_BOLUS_WAIT, entered("15")))
        assertNull(changing.limitRejection(ProfileLimit.PRE_BOLUS_LOW_GLUCOSE, ProfileValue.NotConfigured))
        val noUnit = ProfileEditor(0, ProfileContent.empty(), ProfileContent.empty(), null)
        assertEquals(ProfileFailure.UNIT_REQUIRED, noUnit.limitRejection(ProfileLimit.PRE_BOLUS_LOW_GLUCOSE, entered("90")))
    }

    @Test fun theCanonicalTextCarriesThemAndASchemaSevenTextDidNotChange() {
        val content = schema(7).withLimit(ProfileLimit.PRE_BOLUS_LOW_GLUCOSE, entered("90"))
        val text = ProfileCodec.encode(content)
        for (line in listOf("schema=8", "limit=pre_bolus_low_glucose:90", "limit=pre_bolus_max_reading_age:~",
            "limit=pre_bolus_wait:~")) {
            assertTrue(line in text.lines(), line)
        }
        assertEquals(content, ProfileCodec.decode(text))
        val old = ProfileCodec.encode(schema(7))
        assertFalse(old.contains("pre_bolus"))
        assertTrue("schema=7" in old.lines())
        // A stored text with an entered glucose but no unit is corrupt, never read.
        assertNull(ProfileCodec.decode(text.replace("glucose_unit=mg/dL", "glucose_unit=~")))
    }
}
