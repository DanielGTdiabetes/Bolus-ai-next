package org.bolusai.next

import org.bolusai.next.ui.ClinicalProfileModel
import org.bolusai.next.ui.DualAutoForm
import org.bolusai.profile.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR 0089: the automatic dual bolus in the «Bolo dual» card of Ajustes → Cálculo, through the same parsing and editor
 * the form uses. The starting values are the amounts of the web (owner decision of 2026-12-06: «Sí, pero voy a subir
 * los valores…»); they are typed text, never stored without «Guardar». Synthetic values otherwise.
 */
class DualAutoFormTest {
    private fun key(limit: ProfileLimit) = ClinicalProfileModel.limitKey(limit)

    /** Settings as saved before this change: content schema 9, with the dual settings declared. */
    private val schemaNine = ProfileContent(9, Setting.Declared(GlucoseUnit.MG_DL),
        Setting.Declared(ProfileTimeZone("Europe/Madrid")),
        ProfileParameter.entries.map { ParameterSchedule.allDay(it, ProfileValue.Entered(CanonicalDecimal("10"))) })
        .withLimit(ProfileLimit.DUAL_DEFAULT, ProfileValue.Entered(CanonicalDecimal("0")))

    /** What [ClinicalProfileModel.setInput] does with one typed text in a limit field. */
    private fun ProfileEditor.typed(limit: ProfileLimit, text: String): Pair<ProfileEditor, ProfileFailure?> =
        when (val parsed = DecimalInputs.parse(text)) {
            DecimalInput.Blank -> withLimit(limit, ProfileValue.NotConfigured) to null
            is DecimalInput.Invalid -> this to parsed.reason
            is DecimalInput.Valid -> ProfileValue.Entered(parsed.value).let { value ->
                limitRejection(limit, value)?.let { this to it } ?: (withLimit(limit, value) to null)
            }
        }

    /** Types every text, as [ClinicalProfileModel.setDualAutoEnabled] does with what [DualAutoForm] gives it. */
    private fun ProfileEditor.typedAll(texts: Map<String, String>): ProfileEditor = texts.entries.fold(this) { editor, (field, text) ->
        editor.typed(requireNotNull(ClinicalProfileModel.parseLimitKey(field)), text).also { assertNull(it.second) }.first
    }

    private val stored = ProfileEditor(1, schemaNine, schemaNine, null)

    @Test fun aStoredProfileOpensUnchangedWithTheBoxOffAndNothingProposed() {
        assertFalse(DualAutoForm.isOn(stored.content))
        assertFalse(stored.changed)
        DualAutoSettings.FIELDS.forEach { assertNull(stored.content.limit(it)) }
        assertEquals(emptyMap<String, ProfileFailure>(), DualAutoForm.saveErrors(stored))
    }

    @Test fun tickingTheBoxProposesFifteenAndTwentyOnlyInEmptyFields() {
        val shown = DualAutoForm.startingTexts(stored.content) { "" }
        assertEquals(mapOf(key(ProfileLimit.DUAL_AUTO_FAT) to "15", key(ProfileLimit.DUAL_AUTO_PROTEIN) to "20"), shown)
        val ticked = stored.typedAll(shown)
        assertTrue(DualAutoForm.isOn(ticked.content))
        assertEquals(10, ticked.content.schemaVersion)
        // The proposal is typed text of this session: the stored start is untouched until «Guardar».
        assertEquals(schemaNine, ticked.start)
        assertTrue(ticked.changed)
        // A typed value wins, even one that is not valid yet; so does an entered one.
        val typed = mapOf(key(ProfileLimit.DUAL_AUTO_FAT) to "30")
        assertEquals(setOf(key(ProfileLimit.DUAL_AUTO_PROTEIN)), DualAutoForm.startingTexts(stored.content) { typed[it].orEmpty() }.keys)
        val raised = stored.typedAll(mapOf(key(ProfileLimit.DUAL_AUTO_PROTEIN) to "35"))
        assertEquals(setOf(key(ProfileLimit.DUAL_AUTO_FAT)), DualAutoForm.startingTexts(raised.content) { "" }.keys)
    }

    @Test fun theAmountsCanBeRaisedAndSavingPersistsExactlyWhatTheFormShows() {
        val raised = stored.typedAll(DualAutoForm.startingTexts(stored.content) { "" })
            .typedAll(mapOf(key(ProfileLimit.DUAL_AUTO_FAT) to "27,5", key(ProfileLimit.DUAL_AUTO_PROTEIN) to "40"))
        assertEquals(emptyMap<String, ProfileFailure>(), DualAutoForm.saveErrors(raised))
        val text = ProfileCodec.encode(raised.content)
        listOf("schema=10", "limit=dual_auto_fat:27.5", "limit=dual_auto_protein:40", "limit=dual_default:0")
            .forEach { assertTrue(it, it in text.lines()) }
    }

    @Test fun untickingEmptiesBothAndGoesBackToTheStoredSettings() {
        val ticked = stored.typedAll(DualAutoForm.startingTexts(stored.content) { "" })
        val unticked = ticked.typedAll(DualAutoForm.CLEARED)
        assertFalse(DualAutoForm.isOn(unticked.content))
        assertEquals(schemaNine, unticked.content)
        assertFalse(unticked.changed)
    }

    @Test fun anAmountOfZeroIsRefusedWithItsCauseOnTheField() {
        val zero = stored.typedAll(mapOf(key(ProfileLimit.DUAL_AUTO_FAT) to "0", key(ProfileLimit.DUAL_AUTO_PROTEIN) to "20"))
        assertEquals(mapOf(key(ProfileLimit.DUAL_AUTO_FAT) to ProfileFailure.DUAL_AUTO_NOT_POSITIVE), DualAutoForm.saveErrors(zero))
        assertEquals(R.string.profile_dual_auto_error_not_positive, DualAutoForm.message(ProfileFailure.DUAL_AUTO_NOT_POSITIVE))
        DualAutoForm.SAVE_FAILURES.forEach { assertTrue(it.code, DualAutoForm.message(it) != null) }
        assertNull(DualAutoForm.message(ProfileFailure.AUTOSENS_NOT_POSITIVE))
        assertEquals(ProfileFailure.INVALID_VALUE, stored.typed(ProfileLimit.DUAL_AUTO_FAT, "-15").second)
        // Only one amount is a legitimate state: the other nutrient never preselects anything.
        assertEquals(emptyMap<String, ProfileFailure>(),
            DualAutoForm.saveErrors(stored.typedAll(mapOf(key(ProfileLimit.DUAL_AUTO_PROTEIN) to "25"))))
    }

    @Test fun onlyTheKeysOfTheAmountsClearTheSectionErrors() {
        DualAutoSettings.FIELDS.forEach { assertTrue(DualAutoForm.isDualAutoKey(key(it))) }
        assertFalse(DualAutoForm.isDualAutoKey(key(ProfileLimit.DUAL_DEFAULT)))
        assertFalse(DualAutoForm.isDualAutoKey(ClinicalProfileModel.TIME_ZONE))
    }
}
