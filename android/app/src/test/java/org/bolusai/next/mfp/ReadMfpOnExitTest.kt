package org.bolusai.next.mfp

import org.bolusai.meals.DraftField
import org.bolusai.meals.MealFailure
import org.bolusai.meals.MealRead
import org.bolusai.meals.MealRecord
import org.bolusai.meals.MealSave
import org.bolusai.mfp.MfpDate
import org.bolusai.mfp.MfpFailure
import org.bolusai.mfp.MfpImportKind
import org.bolusai.mfp.MfpMeal
import org.bolusai.mfp.MfpMealId
import org.bolusai.mfp.MfpStableReading
import org.bolusai.next.application.ImportMfpMeal
import org.bolusai.next.application.MfpExitRead
import org.bolusai.next.application.ReadMfpOnExit
import org.bolusai.next.mfp.MfpTestData.milk
import org.bolusai.next.mfp.MfpTestData.oats
import org.bolusai.next.ui.MfpExitText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR 0035: the reading started by leaving MyFitnessPal, with a synthetic diary and a meal store in memory. */
class ReadMfpOnExitTest {
    private val stored = mutableListOf<MealRecord>()
    private var saveFails = false
    private val asked = mutableListOf<MfpDate>()
    private val import = ImportMfpMeal(
        drafts = { MealRead.Loaded(stored.toList()) },
        save = { editor ->
            if (saveFails) MealSave.Failed(MealFailure.SAVE_FAILED) else {
                val saved = editor.copy(revision = editor.revision + 1)
                stored.removeAll { it.id == saved.id }
                stored += saved
                MealSave.Saved(saved)
            }
        },
    )

    private val breakfast = MfpTestData.meal(oats, milk)
    private val dinner = MfpTestData.meal(oats, header = listOf("Dinner") + MfpTestData.header.drop(1))

    private fun useCase(today: String = "2026-01-15", reading: () -> MfpStableReading) =
        ReadMfpOnExit({ today }, { asked += it; reading() }, { 1_768_471_200_000 }, import::import)

    private fun stable(vararg meals: MfpMeal, changed: List<MfpMealId> = emptyList()) =
        MfpStableReading.Stable(MfpTestData.date, meals.toList(), changed, 2)

    @Test fun readsTheDayOfThePhoneAndSavesEveryStableMealAsADraft() {
        val outcome = useCase { stable(breakfast, dinner) }.run() as MfpExitRead.Read
        assertEquals(listOf(MfpTestData.date), asked)
        assertEquals(listOf(breakfast to MfpImportKind.NEW_MEAL, dinner to MfpImportKind.NEW_MEAL),
            outcome.saved.map { it.meal to it.kind })
        assertTrue(outcome.notSaved.isEmpty() && outcome.changed.isEmpty())
        assertEquals(listOf("mfp:2026-01-15:breakfast", "mfp:2026-01-15:dinner"), stored.map { it.id })
        assertTrue((stored[0].content.notes as DraftField.Entered).text.contains("mfp-read-at=2026-01-15T10:00:00Z"))
        assertNull(MfpExitText.incomplete(outcome))
    }

    @Test fun theSameRevisionAgainWritesNothingAndIsNotANotice() {
        useCase { stable(breakfast) }.run()
        val before = stored.toList()
        val outcome = useCase { stable(breakfast) }.run() as MfpExitRead.Read
        assertTrue(outcome.saved.isEmpty() && outcome.notSaved.isEmpty())
        assertEquals(before, stored)
        assertEquals("ninguna comida nueva ni cambiada.", MfpExitText.summary(outcome))
    }

    @Test fun aChangedMealReplacesItsDraftAndSaysSo() {
        useCase { stable(MfpTestData.meal(oats)) }.run()
        val outcome = useCase { stable(breakfast) }.run() as MfpExitRead.Read
        assertEquals(MfpImportKind.NEW_REVISION, outcome.saved.single().kind)
        assertEquals(2L, stored.single().revision)
        assertEquals("MyFitnessPal · breakfast ha cambiado", MfpExitText.mealTitle(breakfast, MfpImportKind.NEW_REVISION))
        assertEquals("MyFitnessPal · breakfast", MfpExitText.mealTitle(breakfast, MfpImportKind.NEW_MEAL))
    }

    @Test fun aFailedReadingImportsNothingAndKeepsItsCause() {
        val outcome = useCase { MfpStableReading.Failed(MfpFailure.SESSION_REJECTED, 1) }.run()
        assertEquals(MfpExitRead.NotRead(MfpFailure.SESSION_REJECTED), outcome)
        assertTrue(stored.isEmpty())
        assertEquals("no se leyó el diario (mfp.page.session_rejected).", MfpExitText.summary(outcome))
    }

    @Test fun aDayThatIsNotADayLoadsNothing() {
        val outcome = useCase(today = "15/01/2026") { error("must not read") }.run()
        assertEquals(MfpExitRead.DayUnknown, outcome)
        assertTrue(asked.isEmpty() && stored.isEmpty())
    }

    @Test fun aMealTheStoreRefusesAndOneStillChangingAreReported() {
        saveFails = true
        val changing = MfpMealId("mfp:2026-01-15:dinner")
        val outcome = useCase { stable(breakfast, changed = listOf(changing)) }.run() as MfpExitRead.Read
        assertTrue(outcome.saved.isEmpty())
        assertEquals(listOf(breakfast to "meal.storage.save_failed"), outcome.notSaved.map { it.meal to it.code })
        assertEquals(listOf(changing), outcome.changed)
        assertEquals("breakfast no se pudo guardar (meal.storage.save_failed). Seguían cambiando y no se han importado: " +
            "mfp:2026-01-15:dinner. Vuelve a leer el diario desde Next.", MfpExitText.incomplete(outcome))
        assertTrue(stored.isEmpty())
    }

    @Test fun noticeBodyNeverShowsAnUnknownValueAsANumber() {
        // The fibre cell of the second food is unreadable, so the fibre of the meal is unknown.
        val meal = MfpTestData.meal(oats, milk.copy(cells = listOf("90", "9.6", "3", "6.2", "?")))
        assertEquals("Hidratos 36,6 g · Grasa 5,5 g · Proteína 11,2 g · Fibra sin dato. Toca para revisarla.",
            MfpExitText.mealBody(meal))
        assertEquals("Hidratos 36,6 g · Grasa 5,5 g · Proteína 11,2 g · Fibra 4 g. Toca para revisarla.",
            MfpExitText.mealBody(breakfast))
    }

    /** Seen on the Pixel on 2026-11-29: the service stayed enabled in the settings while the system had it unbound. */
    @Test fun anEnabledServiceThatTheSystemDoesNotRunIsNotShownAsWorking() {
        assertEquals(MfpExitText.WATCH_ON, MfpExitText.watch(enabledBySystem = true, connected = true))
        assertEquals(MfpExitText.WATCH_NOT_RUNNING, MfpExitText.watch(enabledBySystem = true, connected = false))
        assertEquals(MfpExitText.WATCH_OFF, MfpExitText.watch(enabledBySystem = false, connected = false))
        // A stale flag never outlives the setting.
        assertEquals(MfpExitText.WATCH_OFF, MfpExitText.watch(enabledBySystem = false, connected = true))
        assertTrue(MfpExitText.WATCH_NOT_RUNNING.contains("mfp.exit.watch_not_running"))
    }
}
