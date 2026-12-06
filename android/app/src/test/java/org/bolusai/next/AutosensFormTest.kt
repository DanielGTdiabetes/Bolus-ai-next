package org.bolusai.next

import org.bolusai.next.ui.AutosensForm
import org.bolusai.next.ui.ClinicalProfileModel
import org.bolusai.profile.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR 0072: the Autosens section of Ajustes → Cálculo, through the same parsing and editor the form uses. Synthetic
 * values only; the starting values are the ones the owner uses in bolus_ai (decision of 2026-12-05).
 */
class AutosensFormTest {
    private fun key(limit: ProfileLimit) = ClinicalProfileModel.limitKey(limit)

    private val schemaEight = ProfileContent(8, Setting.Declared(GlucoseUnit.MG_DL),
        Setting.Declared(ProfileTimeZone("Europe/Madrid")),
        ProfileParameter.entries.map { ParameterSchedule.allDay(it, ProfileValue.Entered(CanonicalDecimal("10"))) })

    /** What [ClinicalProfileModel.setInput] does with one typed text in a limit field. */
    private fun ProfileEditor.typed(limit: ProfileLimit, text: String): Pair<ProfileEditor, ProfileFailure?> =
        when (val parsed = DecimalInputs.parse(text)) {
            DecimalInput.Blank -> withLimit(limit, ProfileValue.NotConfigured) to null
            is DecimalInput.Invalid -> this to parsed.reason
            is DecimalInput.Valid -> ProfileValue.Entered(parsed.value).let { value ->
                limitRejection(limit, value)?.let { this to it } ?: (withLimit(limit, value) to null)
            }
        }

    private fun ProfileEditor.typedAll(vararg texts: Pair<ProfileLimit, String>): ProfileEditor =
        texts.fold(this) { editor, (limit, text) -> editor.typed(limit, text).also { assertNull(it.second) }.first }

    private val stored = ProfileEditor(1, schemaEight, schemaEight, null)

    @Test fun aStoredProfileWithoutTheSectionOpensUnchangedWithTheSwitchOff() {
        assertFalse(AutosensForm.isOn(stored.content))
        assertFalse(stored.changed)
        assertEquals(emptyMap<String, ProfileFailure>(), AutosensForm.saveErrors(stored))
        AutosensSettings.FIELDS.forEach { assertNull(stored.content.limit(it)) }
    }

    @Test fun switchingOnProposesTheLegacyValuesOnlyInEmptyFields() {
        val on = stored.typedAll(ProfileLimit.AUTOSENS_ENABLED to "1")
        assertTrue(AutosensForm.isOn(on.content))
        assertEquals(mapOf(key(ProfileLimit.AUTOSENS_MIN_RATIO) to "0.7", key(ProfileLimit.AUTOSENS_MAX_RATIO) to "1.2",
            key(ProfileLimit.CARB_ABSORPTION) to "180"), AutosensForm.startingTexts(on.content) { "" })
        // A typed value wins, even one that is not valid yet; so does an entered one.
        val typed = mapOf(key(ProfileLimit.AUTOSENS_MAX_RATIO) to "1,5", key(ProfileLimit.CARB_ABSORPTION) to "abc")
        assertEquals(setOf(key(ProfileLimit.AUTOSENS_MIN_RATIO)),
            AutosensForm.startingTexts(on.content) { typed[it].orEmpty() }.keys)
        val entered = on.typedAll(ProfileLimit.AUTOSENS_MIN_RATIO to "0,8")
        assertFalse(key(ProfileLimit.AUTOSENS_MIN_RATIO) in AutosensForm.startingTexts(entered.content) { "" })
        // Neither the switch nor the daily dose is ever proposed.
        assertFalse(key(ProfileLimit.TDD_TYPICAL) in AutosensForm.startingTexts(on.content) { "" })
    }

    @Test fun savingPersistsExactlyWhatTheFormShows() {
        val on = stored.typedAll(ProfileLimit.AUTOSENS_ENABLED to "1")
        val shown = AutosensForm.startingTexts(on.content) { "" }
        val filled = shown.entries.fold(on) { editor, (field, text) ->
            editor.typedAll(requireNotNull(ClinicalProfileModel.parseLimitKey(field)) to text)
        }
        assertEquals(emptyMap<String, ProfileFailure>(), AutosensForm.saveErrors(filled))
        assertEquals(9, filled.content.schemaVersion)
        val text = ProfileCodec.encode(filled.content)
        listOf("limit=autosens_enabled:1", "limit=autosens_min_ratio:0.7", "limit=autosens_max_ratio:1.2",
            "limit=carb_absorption:180", "limit=tdd_typical:~").forEach { assertTrue(it, it in text.lines()) }
    }

    @Test fun blankInvalidAndWholeNumberInputAreHandledLikeEveryOtherField() {
        val on = stored.typedAll(ProfileLimit.AUTOSENS_ENABLED to "1")
        assertEquals(ProfileFailure.INVALID_VALUE, on.typed(ProfileLimit.AUTOSENS_MIN_RATIO, "-1").second)
        assertEquals(ProfileFailure.NOT_WHOLE_NUMBER, on.typed(ProfileLimit.CARB_ABSORPTION, "180,5").second)
        val blank = on.typedAll(ProfileLimit.TDD_TYPICAL to "40", ProfileLimit.TDD_TYPICAL to "")
        assertEquals(ProfileValue.NotConfigured, blank.content.limit(ProfileLimit.TDD_TYPICAL))
    }

    @Test fun saveIsRefusedWithTheCauseOnEachField() {
        val on = stored.typedAll(ProfileLimit.AUTOSENS_ENABLED to "1")
        assertEquals(mapOf(key(ProfileLimit.AUTOSENS_MIN_RATIO) to ProfileFailure.AUTOSENS_REQUIRED,
            key(ProfileLimit.AUTOSENS_MAX_RATIO) to ProfileFailure.AUTOSENS_REQUIRED,
            key(ProfileLimit.CARB_ABSORPTION) to ProfileFailure.AUTOSENS_REQUIRED), AutosensForm.saveErrors(on))
        val reversed = on.typedAll(ProfileLimit.AUTOSENS_MIN_RATIO to "1,3", ProfileLimit.AUTOSENS_MAX_RATIO to "1,2",
            ProfileLimit.CARB_ABSORPTION to "0")
        assertEquals(mapOf(key(ProfileLimit.AUTOSENS_MIN_RATIO) to ProfileFailure.AUTOSENS_MIN_ABOVE_MAX,
            key(ProfileLimit.CARB_ABSORPTION) to ProfileFailure.AUTOSENS_NOT_POSITIVE), AutosensForm.saveErrors(reversed))
        AutosensForm.SAVE_FAILURES.forEach { assertTrue(it.code, AutosensForm.message(it) != null) }
        assertNull(AutosensForm.message(ProfileFailure.INVALID_VALUE))
        // Off: the other fields may stay blank and the switch is a declaration of its own.
        val off = stored.typedAll(ProfileLimit.AUTOSENS_ENABLED to "0")
        assertEquals(emptyMap<String, ProfileFailure>(), AutosensForm.saveErrors(off))
        assertEquals(AutosensProfile.Off, AutosensSettings.read(off.content))
    }

    /** ADR 0084: «Guardar» refuses bounds that leave out 1, on the field at fault, with a readable cause. */
    @Test fun saveIsRefusedWhenTheBoundsLeaveOutOne() {
        val on = stored.typedAll(ProfileLimit.AUTOSENS_ENABLED to "1", ProfileLimit.AUTOSENS_MIN_RATIO to "0,7",
            ProfileLimit.AUTOSENS_MAX_RATIO to "1,2", ProfileLimit.CARB_ABSORPTION to "180")
        assertEquals(emptyMap<String, ProfileFailure>(), AutosensForm.saveErrors(on))
        assertEquals(mapOf(key(ProfileLimit.AUTOSENS_MAX_RATIO) to ProfileFailure.AUTOSENS_BOUNDS_EXCLUDE_ONE),
            AutosensForm.saveErrors(on.typedAll(ProfileLimit.AUTOSENS_MAX_RATIO to "0,9")))
        assertEquals(mapOf(key(ProfileLimit.AUTOSENS_MIN_RATIO) to ProfileFailure.AUTOSENS_BOUNDS_EXCLUDE_ONE),
            AutosensForm.saveErrors(on.typedAll(ProfileLimit.AUTOSENS_MIN_RATIO to "1,1")))
        assertEquals(emptyMap<String, ProfileFailure>(),
            AutosensForm.saveErrors(on.typedAll(ProfileLimit.AUTOSENS_MIN_RATIO to "1", ProfileLimit.AUTOSENS_MAX_RATIO to "1")))
        assertTrue(ProfileFailure.AUTOSENS_BOUNDS_EXCLUDE_ONE in AutosensForm.SAVE_FAILURES)
        assertEquals(R.string.profile_autosens_error_bounds_exclude_one, AutosensForm.message(ProfileFailure.AUTOSENS_BOUNDS_EXCLUDE_ONE))
    }

    @Test fun onlyAutosensKeysClearTheSectionErrors() {
        AutosensSettings.FIELDS.forEach { assertTrue(AutosensForm.isAutosensKey(key(it))) }
        assertFalse(AutosensForm.isAutosensKey(key(ProfileLimit.PRE_BOLUS_WAIT)))
        assertFalse(AutosensForm.isAutosensKey(ClinicalProfileModel.TIME_ZONE))
        assertEquals(AutosensSettings.FIELDS - ProfileLimit.AUTOSENS_ENABLED, AutosensForm.VALUE_FIELDS)
    }
}
