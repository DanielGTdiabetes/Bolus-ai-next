package org.bolusai.next.rescue

import org.bolusai.engine.candidate.SensorTrend
import org.bolusai.engine.safety.BolusSafetyRules
import org.bolusai.hyporescue.HypoRescueRules
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.meallog.InMemoryMealLog
import org.bolusai.meallog.MealHistoryLog
import org.bolusai.meallog.MealLogCodes
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealLogState
import org.bolusai.meallog.MealNote
import org.bolusai.next.application.MealActivity
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.ui.HistoryEditing
import org.bolusai.next.ui.HistoryText
import org.bolusai.next.ui.HistoryView
import org.bolusai.next.ui.HomeSummaryText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** ADR 0113: the form «He tomado hidratos», its texts and how a rescue is shown. Synthetic data only. */
class RescueFormTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private fun at(day: Int, hour: Int, minute: Int, second: Int = 0) =
        LocalDateTime.of(2026, 12, day, hour, minute, second).atZone(zone).toInstant().toEpochMilli()

    private val opened = at(6, 14, 5, 30)
    private val form = RescueForm.opened("r1", opened, zone)

    @Test fun theFormProposesTheRuleOf15AndTheHourOfNow() {
        assertEquals(RescueForm("r1", opened, "15", "06/12/2026 14:05"), form)
        assertEquals(BolusSafetyRules.HYPO_TREATMENT_CARBS_GRAMS, HypoRescueRules.PROPOSED_CARBS_GRAMS)
        assertEquals(BolusSafetyRules.HYPO_RECHECK_MINUTES, HypoRescueRules.RECHECK_MINUTES)
        // An hour left as it was keeps its seconds.
        assertEquals(RescueChange.Valid("15", opened), RescueEditing.read(form, zone))
    }

    @Test fun whatThePersonTypesIsWhatIsNotedAndNothingIsFilledIn() {
        assertEquals(RescueChange.Valid("7.5", at(6, 14, 0)),
            RescueEditing.read(form.copy(carbs = "7,5", whenText = "06/12/2026 14:00"), zone))
        for (carbs in listOf("", " ", "0", "0,0", "-5", "quince", "1.000")) {
            assertEquals(carbs, RescueChange.Invalid(RescueEditing.CARBS_INVALID), RescueEditing.read(form.copy(carbs = carbs), zone))
        }
        for (whenText in listOf("", "14:05", "31/02/2026 14:05")) {
            assertEquals(whenText, RescueChange.Invalid(HistoryEditing.TIME_INVALID),
                RescueEditing.read(form.copy(whenText = whenText), zone))
        }
        // The hour the clock repeats at the end of October has no single instant.
        assertEquals(RescueChange.Invalid(HistoryEditing.TIME_AMBIGUOUS),
            RescueEditing.read(form.copy(whenText = "25/10/2026 02:30"), zone))
    }

    @Test fun theConfirmationSaysWhenItWillBeTimeToLookAgain() {
        val rescue = RescueChange.Valid("7.5", at(6, 14, 5))
        assertEquals(listOf("7,5 g de hidratos a las 14:05", "Te avisaré a las 14:20 para que vuelvas a mirar la glucosa."),
            RescueText.savedLines(rescue, at(6, 14, 6), zone, noticesAllowed = true))
        assertEquals("Vuelve a mirar la glucosa a las 14:20. No puedo avisarte: las notificaciones de Next están desactivadas " +
            "en Android.", RescueText.savedLines(rescue, at(6, 14, 6), zone, noticesAllowed = false)[1])
        // Noted late there is no reminder to promise: the reminder itself does not come either.
        assertEquals("Ya han pasado 15 minutos: mira la glucosa ahora.",
            RescueText.savedLines(rescue, at(6, 14, 20), zone, noticesAllowed = true)[1])
        assertEquals(listOf("15 g de hidratos el 5/12 a las 23:55", "Te avisaré a las 00:10 para que vuelvas a mirar la glucosa."),
            RescueText.savedLines(RescueChange.Valid("15", at(5, 23, 55)), at(6, 0, 1), zone, noticesAllowed = true))
    }

    @Test fun theNoticeSaysTheReadingItsAgeAndItsArrowOrTheCause() {
        assertEquals("Tomaste 15 g de hidratos a las 14:05. Ahora 82 mg/dL ↗. Medida hace 2 min, a las 14:18.",
            RescueText.notice("15", at(6, 14, 5), at(6, 14, 20), zone,
                RescueGlucose("82 mg/dL", SensorTrend.FORTY_FIVE_UP, "Dexcom local", "Medida hace 2 min, a las 14:18")))
        assertEquals("Tomaste 15 g de hidratos a las 14:05. Ahora 82 mg/dL. Medida hace 2 min, a las 14:18.",
            RescueText.notice("15", at(6, 14, 5), at(6, 14, 20), zone,
                RescueGlucose("82 mg/dL", null, "Dexcom local", "Medida hace 2 min, a las 14:18")))
        // An expired reading has its cause and its age, never its number; without any reading, only the cause.
        assertEquals("Tomaste 15 g de hidratos a las 14:05. Lectura de glucosa caducada. Medida hace 23 min, a las 13:57.",
            RescueText.notice("15", at(6, 14, 5), at(6, 14, 20), zone,
                RescueGlucose(null, null, "Lectura de glucosa caducada", "Medida hace 23 min, a las 13:57")))
        assertEquals("Tomaste 15 g de hidratos a las 14:05. Sin lectura de glucosa.",
            RescueText.notice("15", at(6, 14, 5), at(6, 14, 20), zone, RescueGlucose(null, null, "Sin lectura de glucosa", null)))
    }

    @Test fun everyRejectionHasItsCauseAndNoTextProposesADoseOrNamesAnotherApp() {
        val codes = listOf(RescueEditing.CARBS_INVALID, HistoryEditing.TIME_INVALID, HistoryEditing.TIME_AMBIGUOUS,
            MealLogCodes.OCCURRED_AFTER_NOTE, MealLogCodes.OCCURRED_BEFORE_TRACKING, MealLogCodes.TRACKING_NOT_STARTED,
            MealLogCodes.WRITE_FAILED)
        assertEquals(codes.size, codes.map(RescueText::rejected).toSet().size)
        codes.forEach { assertTrue(RescueText.rejected(it).endsWith(" ($it).")) }
        val texts = codes.map(RescueText::rejected) + listOf(RescueText.TITLE, RescueText.NOTICE_TITLE, RescueText.CHANNEL_ABOUT,
            RescueText.STATUS, RescueText.NEXT_RUN, RescueText.notice("15", at(6, 14, 5), at(6, 14, 20), zone,
                RescueGlucose("60 mg/dL", null, "x", "Medida hace 1 min, a las 14:19")))
        for (text in texts) for (word in listOf(" u ", "unidad", "insulina", "bolo", "legacy", "bolus_ai", "hermes")) {
            assertFalse("$word in «$text»", text.lowercase().contains(word))
        }
    }

    private var now = at(6, 8, 0)
    private val store = InMemoryMealLog()
    private val log = MealHistoryLog(store, { now }, "test/synthetic")

    @Test fun historialAndInicioNameARescueAndCountItsCarbohydrates() {
        log.startTracking("t1")
        now = at(6, 13, 0)
        log.noteMeal("m1", MealNote("15", name = "Rescate"))
        now = opened
        log.noteRescue("r1", "15", opened)
        val doses = LedgerRead.Available(LedgerState(at(1, 0, 0), emptyList(), emptyList()))
        val history = HistoryText.view(doses, store.read(), zone, at(6, 14, 30), HistoryText.PAGE) as HistoryView.Loaded
        assertEquals(listOf("14:05 · Rescate · 15 g HC", "13:00 · Comida · 15 g HC · Rescate"),
            history.days.single().entries.map { it.line })
        val home = HomeSummaryText.compose(at(6, 14, 30), TestCalculation.iob(at(6, 14, 30), null, doses),
            TestCalculation.lastBolus(at(6, 14, 30), doses), doses,
            MealActivity.cob(at(6, 14, 30), store.read()), store.read(), zone, null)
        assertEquals(listOf("06/12 14:05 · Rescate · 15 g HC", "06/12 13:00 · 15 g HC · Rescate"), home.recent)
    }

    /** It counts in the active carbohydrates exactly as the same meal without the mark. */
    @Test fun aRescueCountsInTheCobAsAnyMeal() {
        log.startTracking("t1")
        now = opened
        log.noteRescue("r1", "15", opened)
        val state = (store.read() as MealLogRead.Available).state
        val unmarked = MealLogRead.Available(MealLogState(state.trackingSinceEpochMs,
            state.meals.map { it.copy(rescue = false) }, emptyList()))
        val instant = at(6, 14, 35)
        assertEquals(MealActivity.cob(instant, unmarked), MealActivity.cob(instant, store.read()))
        assertNotEquals(MealActivity.cob(instant, MealLogRead.Available(MealLogState(state.trackingSinceEpochMs, emptyList(),
            emptyList()))), MealActivity.cob(instant, store.read()))
    }
}
