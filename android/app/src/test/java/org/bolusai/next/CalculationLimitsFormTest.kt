package org.bolusai.next

import org.bolusai.next.ui.CalculationLimitsForm
import org.bolusai.next.ui.ClinicalProfileModel
import org.bolusai.profile.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR 0085: Ajustes → Cálculo refuses «Guardar» with a maximum bolus off the rounding step, with the cause on it. */
class CalculationLimitsFormTest {
    private fun key(limit: ProfileLimit) = ClinicalProfileModel.limitKey(limit)

    private val content = ProfileContent(ProfileCatalog.CURRENT_SCHEMA, Setting.Declared(GlucoseUnit.MG_DL),
        Setting.Declared(ProfileTimeZone("Europe/Madrid")),
        ProfileParameter.entries.map { ParameterSchedule.allDay(it, ProfileValue.Entered(CanonicalDecimal("10"))) })

    private fun editor(step: String, maximum: String): ProfileEditor = ProfileEditor(1, content, content, null)
        .withLimit(ProfileLimit.ROUND_STEP, ProfileValue.Entered(CanonicalDecimal(step)))
        .withLimit(ProfileLimit.MAX_BOLUS, ProfileValue.Entered(CanonicalDecimal(maximum)))

    @Test fun aMaximumOffTheStepPutsTheCauseOnTheMaximumField() {
        assertEquals(mapOf(key(ProfileLimit.MAX_BOLUS) to ProfileFailure.MAX_BOLUS_NOT_ON_STEP),
            CalculationLimitsForm.saveErrors(editor("0.5", "7.3")))
        assertEquals(emptyMap<String, ProfileFailure>(), CalculationLimitsForm.saveErrors(editor("0.5", "7")))
        assertEquals(emptyMap<String, ProfileFailure>(), CalculationLimitsForm.saveErrors(editor("0.1", "7.3")))
    }

    @Test fun everyRefusalHasASpanishTextAndOnlyTheTwoFieldsClearIt() {
        CalculationLimitsForm.SAVE_FAILURES.forEach { assertTrue(it.code, CalculationLimitsForm.message(it) != null) }
        assertNull(CalculationLimitsForm.message(ProfileFailure.AUTOSENS_REQUIRED))
        assertTrue(CalculationLimitsForm.isRuleKey(key(ProfileLimit.ROUND_STEP)))
        assertTrue(CalculationLimitsForm.isRuleKey(key(ProfileLimit.MAX_BOLUS)))
        assertFalse(CalculationLimitsForm.isRuleKey(key(ProfileLimit.MAX_CORRECTION)))
    }
}
