package org.bolusai.next

import org.bolusai.engine.candidate.CandidateStep
import org.bolusai.engine.candidate.GlucoseUnitCode
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.ProfileSnapshot
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.candidate.SegmentValue
import org.bolusai.engine.candidate.StepOutcome
import org.bolusai.engine.safety.HypoGuide
import org.bolusai.next.application.EmergencyCalculation
import org.bolusai.next.application.EmergencyField
import org.bolusai.next.application.EmergencyField.*
import org.bolusai.next.application.EmergencyOutcome
import org.bolusai.next.ui.EmergencyModel
import org.bolusai.next.ui.EmergencyText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR 0125: the emergency calculator over the single engine. The cases of [legacyCases] are those of `bolus_ai`,
 * `frontend/tests/manualBolusCore.test.js` at `e48c4ab896751091f323379b17c6211aff793487`, inputs and totals.
 */
class EmergencyCalculationTest {
    private val at = 1_791_793_800_000L
    private val tenMinutes = 600_000L

    /** The inputs of the `calc()` helper of Legacy; the two limits it does not have are declared without effect. */
    private val base = mapOf(GLUCOSE to "110", CARBS to "20", TARGET to "110", SENSITIVITY to "30", CARB_RATIO to "10",
        IOB to "0", MAX_BOLUS to "15", ROUND_STEP to "0,05", MAX_CORRECTION to "100", MAX_IOB to "0")

    private fun evaluate(vararg changes: Pair<EmergencyField, String>, enteredAt: Long? = at) =
        EmergencyCalculation.evaluate(at, base + changes, enteredAt)

    private fun calculated(vararg changes: Pair<EmergencyField, String>) = evaluate(*changes) as EmergencyOutcome.Calculated

    private fun total(vararg changes: Pair<EmergencyField, String>) =
        (calculated(*changes).result.total as StepOutcome.Computed).units

    @Test fun legacyCases() {
        assertEquals(2.0, total(), 1e-9)
        assertEquals("IOB must not consume new-carb coverage", 2.0, total(IOB to "3.5"), 1e-9)
        assertEquals(3.0, total(GLUCOSE to "170", IOB to "1"), 1e-9)
        assertEquals(0.0, total(GLUCOSE to "170", CARBS to "0", IOB to "3.5"), 1e-9)
        assertEquals(1.0, total(GLUCOSE to "80", IOB to "3.5"), 1e-9)
        assertEquals(0.0, total(GLUCOSE to "65"), 0.0)
        assertEquals(10.0, total(GLUCOSE to "300", CARBS to "300", MAX_BOLUS to "10"), 1e-9)
        assertEquals(EmergencyOutcome.Invalid(listOf(GLUCOSE)), evaluate(GLUCOSE to "0"))
        assertEquals(EmergencyOutcome.Incomplete(listOf(IOB)), evaluate(IOB to ""))
        assertEquals(EmergencyOutcome.Invalid(listOf(CARBS)), evaluate(CARBS to "501"))
    }

    @Test fun everyFieldIsRequiredAndABlankIsNeverAZeroNorADefault() {
        EmergencyField.entries.forEach { assertEquals(EmergencyOutcome.Incomplete(listOf(it)), evaluate(it to " ")) }
        assertEquals("Falta: IOB, Bolo máximo", EmergencyText.cause(evaluate(IOB to "", MAX_BOLUS to "")))
    }

    @Test fun theLimitsAreInclusiveAndTheCauseSaysThem() {
        EmergencyField.entries.forEach { field ->
            val min = field.min ?: return@forEach
            val max = field.max!!
            listOf(min, max).forEach { assertTrue("$field $it", evaluate(field to it.toPlainString()) is EmergencyOutcome.Calculated ||
                field == SENSITIVITY) }
            assertEquals(EmergencyOutcome.Invalid(listOf(field)), evaluate(field to (max + java.math.BigDecimal("0.01")).toPlainString()))
        }
        assertEquals("Glucosa: tiene que ser un número entre 40 y 400", EmergencyText.cause(evaluate(GLUCOSE to "401")))
        assertEquals("Corrección máxima: no es un número válido", EmergencyText.cause(evaluate(MAX_CORRECTION to "1,2,3")))
        // An ISF of exactly 5 passes the range of the field and is refused by the engine: no total, with its cause.
        val isf = evaluate(SENSITIVITY to "5") as EmergencyOutcome.Calculated
        assertTrue(isf.result.total is StepOutcome.Blocked)
        assertNull(EmergencyText.total(isf.result))
        assertFalse(EmergencyText.cause(isf).isNullOrBlank())
    }

    @Test fun theLimitsOfBoloApplyAndAreSaid() {
        assertEquals(listOf("Corrección limitada por la corrección máxima"),
            EmergencyText.notices(calculated(GLUCOSE to "290", MAX_CORRECTION to "2")))
        assertEquals(4.0, total(GLUCOSE to "290", MAX_CORRECTION to "2"), 1e-9)
        assertEquals(listOf("Limitado por el IOB máximo"), EmergencyText.notices(calculated(IOB to "3", MAX_IOB to "4")))
        assertEquals(listOf("Limitado por el bolo máximo"), EmergencyText.notices(calculated(CARBS to "100", MAX_BOLUS to "5")))
        assertEquals(listOf("Sin insulina: la glucosa está por debajo de 70 mg/dL"),
            EmergencyText.notices(calculated(GLUCOSE to "65")))
        assertEquals(listOf("Son más de 12 U: comprueba lo que has escrito"), EmergencyText.notices(calculated(CARBS to "130")))
    }

    @Test fun theBreakdownIsTheOneOfTheEngineAndNothingIsForTreatment() {
        val outcome = calculated(GLUCOSE to "170", IOB to "1")
        assertEquals(listOf("Comida" to "2 U", "Corrección" to "2 U", "IOB restado a la corrección" to "1 U",
            "Antes de redondear" to "3 U"), EmergencyText.breakdown(outcome.result))
        assertEquals("3 U", EmergencyText.total(outcome.result))
        assertFalse(outcome.result.usableForTreatment)
        assertTrue(outcome.result.step(CandidateStep.EXTENDED) is StepOutcome.Computed)
    }

    @Test fun aGlucoseIsUsableTenMinutesAndTheTypedMomentGoesWithIt() {
        assertTrue(evaluate(enteredAt = at - tenMinutes) is EmergencyOutcome.Calculated)
        assertEquals(EmergencyOutcome.GlucoseExpired, evaluate(enteredAt = at - tenMinutes - 1))
        assertEquals("a clock set back is not trusted", EmergencyOutcome.GlucoseExpired, evaluate(enteredAt = at + 1))
        assertEquals(EmergencyOutcome.GlucoseExpired, evaluate(enteredAt = null))

        val model = EmergencyModel()
        model.type(IOB, "1", at)
        model.type(CARBS, "30", at)
        model.type(TARGET, "120", at)
        model.type(GLUCOSE, "150", at)
        assertFalse(model.dropExpired(at + tenMinutes))
        assertTrue(model.dropExpired(at + tenMinutes + 1))
        assertTrue(model.expired)
        val left = model.values(mapOf(TARGET to "110", CARB_RATIO to "10"))
        listOf(GLUCOSE, CARBS, IOB).forEach { assertEquals("", left[it]) }
        assertEquals("a ratio typed here stays", "120", left[TARGET])
        assertEquals("10", left[CARB_RATIO])
        model.type(GLUCOSE, "140", at)
        assertFalse(model.expired)
    }

    @Test fun aProposedValueErasedByThePersonStaysErased() {
        val model = EmergencyModel()
        model.type(MAX_BOLUS, "", at)
        assertEquals("", model.values(mapOf(MAX_BOLUS to "15"))[MAX_BOLUS])
    }

    @Test fun aLowGlucoseShowsTheGuideAlsoWithoutTheOtherFields() {
        assertEquals(HypoGuide.LEVEL_1, EmergencyCalculation.hypoGuide("69", missing = true))
        assertEquals(HypoGuide.LEVEL_2, EmergencyCalculation.hypoGuide("53", missing = true))
        assertNull("«1» may be the start of «150»", EmergencyCalculation.hypoGuide("1", missing = true))
        assertEquals(HypoGuide.LEVEL_2, EmergencyCalculation.hypoGuide("35", missing = false))
        assertNull(EmergencyCalculation.hypoGuide("70", missing = false))
        assertNull(EmergencyCalculation.hypoGuide("", missing = false))
    }

    private fun snapshot(confirmed: Boolean = true, unit: GlucoseUnitCode = GlucoseUnitCode.MG_DL): ProfileSnapshot {
        fun q(text: String) = Input.Provided(Quantity(text))
        fun day(text: String) = listOf(SegmentValue(0, 1440, q(text)))
        return ProfileSnapshot(1, "a".repeat(64), confirmed, Input.Provided(unit), Input.Provided("Europe/Madrid"),
            listOf(SegmentValue(0, 720, q("8")), SegmentValue(720, 1440, q("10.5"))), day("40"), day("110"),
            q("0.5"), q("15"), Input.Unavailable("profile.max_correction.not_configured"), maxIob = q("0"))
    }

    @Test fun onlySettingsInUseProposeAndOnlyWhatTheyHave() {
        fun proposed(profile: Input<ProfileSnapshot>, minute: Int = 720) =
            EmergencyCalculation.proposed(profile, Input.Provided(minute))
        assertEquals(mapOf(CARB_RATIO to "10,5", SENSITIVITY to "40", TARGET to "110", MAX_BOLUS to "15",
            ROUND_STEP to "0,5", MAX_IOB to "0"), proposed(Input.Provided(snapshot())))
        assertEquals("8", proposed(Input.Provided(snapshot()), 719)[CARB_RATIO])
        assertTrue(proposed(Input.Provided(snapshot(confirmed = false))).isEmpty())
        assertTrue(proposed(Input.Unavailable("profile.unreadable")).isEmpty())
        val mmol = proposed(Input.Provided(snapshot(unit = GlucoseUnitCode.MMOL_L)))
        assertFalse(SENSITIVITY in mmol || TARGET in mmol)
        val noHour = EmergencyCalculation.proposed(Input.Provided(snapshot()), Input.Unavailable("profile.time_zone.not_configured"))
        assertEquals(setOf(MAX_BOLUS, ROUND_STEP, MAX_IOB), noHour.keys)
    }
}
