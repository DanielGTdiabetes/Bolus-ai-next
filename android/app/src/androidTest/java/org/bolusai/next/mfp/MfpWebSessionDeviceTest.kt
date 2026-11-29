package org.bolusai.next.mfp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.mfp.MfpAmount
import org.bolusai.mfp.MfpDate
import org.bolusai.mfp.MfpDiaryInterpreter
import org.bolusai.mfp.MfpDiaryReading
import org.bolusai.mfp.MfpFailure
import org.bolusai.mfp.MfpPageLoad
import org.bolusai.mfp.MfpSha256
import org.bolusai.mfp.MfpUnknown
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest

/**
 * ADR 0032, second delivery: the real web view runs the extraction script on a synthetic page. Every request is
 * answered by the test: nothing reaches MyFitnessPal or any network, and the app's own session is not touched.
 */
@RunWith(AndroidJUnit4::class)
class MfpWebSessionDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val date = requireNotNull(MfpDate.parse(SyntheticMfpDiary.DATE))
    private val interpreter = MfpDiaryInterpreter(MfpSha256 { text ->
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    })
    private var session: MfpWebSession? = null

    private fun session(answers: SyntheticMfpDiary.Answers): MfpWebSession {
        instrumentation.runOnMainSync { session = MfpWebSession(context, answers) }
        return requireNotNull(session)
    }

    @After fun destroy() {
        instrumentation.runOnMainSync { session?.destroy() }
    }

    @Test fun readsTheDiaryTableAsTheSharedModuleExpectsIt() {
        val answers = SyntheticMfpDiary.Answers()

        val loaded = session(answers).read(date) as MfpPageLoad.Loaded

        assertEquals(SyntheticMfpDiary.URL, loaded.page.finalUrl)
        assertEquals("Synthetic diary", loaded.page.title)
        assertFalse(loaded.page.challengeMarker || loaded.page.lockedDiaryMarker)
        assertEquals(listOf(SyntheticMfpDiary.DATE), loaded.page.declaredDates)
        assertEquals(listOf("Breakfast", "Calories", "Carbs", "Fat", "Protein", "Fiber"),
            loaded.page.meals[0].header.map { it.trim() })
        val diary = interpreter.interpret(date, loaded.page) as MfpDiaryReading.Diary
        val breakfast = diary.meals.single()
        assertEquals("mfp:2026-01-15:breakfast", breakfast.id.text)
        assertEquals(listOf("Synthetic oats, 40 g", "Ración sintética, 1 ración"), breakfast.foods.map { it.name })
        assertEquals("ración", breakfast.foods[1].unit)
        assertEquals(MfpAmount.Known(36_600), breakfast.totals.carbohydrates)
        assertEquals(MfpAmount.Known(5_500), breakfast.totals.fat)
        assertEquals(MfpAmount.Known(11_200), breakfast.totals.protein)
        assertEquals(MfpAmount.Known(1_384_000), breakfast.totals.calories)
        assertEquals(MfpAmount.Unknown(MfpUnknown.FOOD_UNKNOWN), breakfast.totals.fiber)
    }

    /**
     * The fixture has the structure of the real diary page, read on 2026-11-29 from the page Next's own view had
     * loaded, with synthetic content (ADR 0032, "Página real saneada"). The view runs the real extraction script on it.
     */
    @Test fun readsThePageWithTheStructureOfTheRealDiary() {
        val day = requireNotNull(MfpDate.parse("2015-11-29"))
        val fixture = instrumentation.context.assets.open("mfp/diary-real-structure-2026-11-29.html")
            .use { it.readBytes().toString(Charsets.UTF_8) }
        val answers = SyntheticMfpDiary.Answers(body = fixture,
            address = "https://www.myfitnesspal.com/food/diary?date=2015-11-29")

        val loaded = session(answers).read(day) as MfpPageLoad.Loaded

        assertFalse(loaded.page.challengeMarker || loaded.page.lockedDiaryMarker)
        assertEquals(listOf("2015-11-29"), loaded.page.declaredDates)
        // Only the first meal header names the columns; the others carry the meal name alone.
        assertEquals(listOf(
            listOf("Breakfast", "Calories", "Carbs", "Fat", "Protein", "Fiber", "Sugar"),
            listOf("Lunch"), listOf("Dinner"), listOf("Snacks")), loaded.page.meals.map { meal -> meal.header.map { it.trim() } })
        // Six nutrient cells and the empty text of the delete cell; the meal's own totals row ends the meal.
        assertEquals(listOf(4, 0, 0, 1), loaded.page.meals.map { it.foods.size })
        assertEquals(listOf("250", "2", "16", "24", "4", "1", ""), loaded.page.meals[0].foods[0].cells)

        val diary = interpreter.interpret(day, loaded.page) as MfpDiaryReading.Diary
        assertEquals(listOf("calories", "carbohydrates", "fat", "protein", "fiber", "sugar"), diary.columns)
        assertEquals(listOf("mfp:2015-11-29:breakfast", "mfp:2015-11-29:snacks"), diary.meals.map { it.id.text })
        val breakfast = diary.meals[0]
        assertEquals(MfpAmount.Known(600_000), breakfast.totals.calories)
        assertEquals(MfpAmount.Known(11_000), breakfast.totals.carbohydrates)
        assertEquals(MfpAmount.Known(44_000), breakfast.totals.fat)
        assertEquals(MfpAmount.Known(42_000), breakfast.totals.protein)
        assertEquals(MfpAmount.Known(12_000), breakfast.totals.fiber)
        assertEquals(listOf("2" to "rebanadas", "30" to "ml", "50" to "grams", "60" to "gr"),
            breakfast.foods.map { it.quantity to it.unit })
        assertEquals("Prueba Marca - Bebida con sintético sin azúcares demos, 30 ml,", breakfast.foods[1].name)
        assertEquals(MfpAmount.Known(2_000), diary.meals[1].totals.fiber)
    }

    @Test fun aThirdPartyRequestNeverLeavesAndIsListed() {
        val answers = SyntheticMfpDiary.Answers()
        val session = session(answers)

        session.read(date)

        assertTrue(session.blockedHosts.toString(), "tracker.example.org" in session.blockedHosts)
        assertTrue(answers.asked.toString(), answers.asked.none { "example.org" in it })
        assertTrue(answers.asked.toString(), answers.asked.all { MfpHosts.resourceAllowed(it) })
    }

    @Test fun aPageThatIsNotTheDiaryHasNoMeals() {
        val answers = SyntheticMfpDiary.Answers(body = "<html><head><title>Log In</title></head><body><form></form></body></html>")

        val loaded = session(answers).read(date) as MfpPageLoad.Loaded

        assertTrue(loaded.page.meals.isEmpty())
        assertEquals(MfpDiaryReading.Failed(MfpFailure.UNEXPECTED_PAGE), interpreter.interpret(date, loaded.page))
    }

    @Test fun aRejectedSessionIsReportedAsSuchNotAsOffline() {
        val answers = SyntheticMfpDiary.Answers(status = 403, body = "<html><head><title>Denied</title></head><body></body></html>")

        val loaded = session(answers).read(date) as MfpPageLoad.Loaded

        assertEquals(403, loaded.page.httpStatus)
        assertEquals(MfpDiaryReading.Failed(MfpFailure.SESSION_REJECTED), interpreter.interpret(date, loaded.page))
    }

    @Test fun aSecondReadIsANewLoad() {
        val answers = SyntheticMfpDiary.Answers()
        val session = session(answers)

        session.read(date)
        session.read(date)

        assertEquals(2, answers.asked.count { it == SyntheticMfpDiary.URL })
    }

    @Test fun anAddressOutsideMyFitnessPalIsNotOpened() {
        val answers = SyntheticMfpDiary.Answers()
        val session = session(answers)

        instrumentation.runOnMainSync { session.open("https://example.org/") }
        instrumentation.waitForIdleSync()

        assertEquals(listOf("example.org"), session.blockedHosts)
        assertTrue(answers.asked.isEmpty())
    }

    @Test fun instrumentationCannotBuildASessionThatReachesTheNetworkNorSignOut() {
        instrumentation.runOnMainSync {
            assertThrows(IllegalStateException::class.java) { MfpWebSession(context) }
        }
        val session = session(SyntheticMfpDiary.Answers())
        instrumentation.runOnMainSync {
            assertThrows(IllegalStateException::class.java) { session.signOut { } }
        }
    }
}
