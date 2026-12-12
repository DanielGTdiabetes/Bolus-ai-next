package org.bolusai.next

import org.bolusai.insulin.CalculationRecord
import org.bolusai.insulin.DoseHistoryLog
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.InMemoryDoseLedger
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.InMemoryMealLog
import org.bolusai.meallog.MealHistoryLog
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealNote
import org.bolusai.next.application.MealActivity
import org.bolusai.next.application.TestCalculation
import org.bolusai.engine.forecast.CandidateActivityLane
import org.bolusai.next.ui.ActivityLaneBlock
import org.bolusai.next.ui.ActivityLaneData
import org.bolusai.next.ui.ChartDot
import org.bolusai.next.ui.ChartTick
import org.bolusai.next.ui.HistoryText
import org.bolusai.next.ui.HistoryView
import org.bolusai.next.ui.HomeSummary
import org.bolusai.next.ui.HomeSummaryText
import org.bolusai.profile.CanonicalDecimal
import org.bolusai.profile.ConfirmationContract
import org.bolusai.profile.ConfirmationEvent
import org.bolusai.profile.ConfirmationEventKind
import org.bolusai.profile.GlucoseUnit
import org.bolusai.profile.InsulinCurveCode
import org.bolusai.injection.InsulinKind
import org.bolusai.injection.SiteEvent
import org.bolusai.injection.SiteLogRead
import org.bolusai.injection.SiteLogState
import org.bolusai.profile.OperationId
import org.bolusai.profile.ParameterSchedule
import org.bolusai.profile.ProfileCodec
import org.bolusai.profile.ProfileContent
import org.bolusai.profile.ProfileGateState
import org.bolusai.profile.ProfileLimit
import org.bolusai.profile.ProfileOrigin
import org.bolusai.profile.ProfileParameter
import org.bolusai.profile.ProfileRecord
import org.bolusai.profile.ProfileRecordRead
import org.bolusai.profile.ProfileTimeZone
import org.bolusai.profile.ProfileValue
import org.bolusai.profile.ProfileVersion
import org.bolusai.profile.Setting
import org.bolusai.profile.TimeZoneRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * ADR 0036: Inicio and Historial read the local dose ledger. Synthetic profile and doses only: linear curve with DIA
 * 4 h, so a 2 U dose two hours ago leaves exactly 1 U. An unknown ledger is never shown as zero or as "no doses".
 */
class ActivitySummaryTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    /** 2026-10-12T08:30:00Z, 10:30 in Madrid. */
    private val at = 1_791_793_800_000L
    private val zone = ZoneId.of("Europe/Madrid")
    private var now = at - 5 * hour
    private val ledger = InMemoryDoseLedger()
    private val log = DoseHistoryLog(ledger, { now }, "test/synthetic")
    private val mealStore = InMemoryMealLog()
    private val mealLog = MealHistoryLog(mealStore, { now }, "test/synthetic")
    private val mealsNotStarted = "COB: registro de comidas sin empezar; se empieza en Historial"

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private fun profile(action: Boolean = true): ProfileGateState {
        var content = ProfileContent(2, Setting.Declared(GlucoseUnit.MG_DL), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
                ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))),
            mapOf(ProfileLimit.ROUND_STEP to entered("0.1"), ProfileLimit.MAX_BOLUS to entered("15"),
                ProfileLimit.MAX_CORRECTION to entered("5")))
        content = content.withLimit(ProfileLimit.MAX_IOB, entered("0")).withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, entered("0"))
        if (action) {
            content = content.withLimit(ProfileLimit.INSULIN_DIA, entered("4"))
                .withInsulinCurve(Setting.Declared(InsulinCurveCode.LINEAR))
        }
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = listOf(ConfirmationEvent(1, OperationId("00000000-0000-4000-8000-000000000001"),
            ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT, 1, version.contentSha256, null, 0, 2L,
            "test/synthetic"))
        return ProfileGateState.of((ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record,
            TimeZoneRules { true })
    }

    private fun home(doses: LedgerRead? = log.read(), profile: ProfileGateState? = profile(), atMs: Long = at,
                     meals: MealLogRead? = mealStore.read(), sites: SiteLogRead? = null): HomeSummary =
        HomeSummaryText.compose(atMs, TestCalculation.iob(atMs, profile, doses), TestCalculation.lastBolus(atMs, doses), doses,
            MealActivity.cob(atMs, meals), meals, zone, sites)

    private fun sites(vararg events: SiteEvent): SiteLogRead = SiteLogRead.Available(SiteLogState.fold(events.toList())!!)

    private fun site(id: String, siteId: String, dose: String?) =
        SiteEvent(id, at, "test/synthetic", InsulinKind.RAPID, siteId, at, dose)

    /** Owner report 2026-12-12: after the dose is noted, Inicio says where it went. */
    @Test fun theSiteOfTheLastBolusIsShownAndNeverTheSiteOfAnotherDose() {
        log.startTracking("t1")
        now = at - 3 * hour
        log.noteDose("d1", "1.5", DoseOrigin.USER_NOTE, null)
        now = at - 2 * hour
        log.noteDose("d2", "2", DoseOrigin.USER_NOTE, null)
        assertEquals("Punto del último bolo: Abdomen Izquierdo (Medio) - Punto 2",
            home(sites = sites(site("s1", "abd_r_top:1", "d1"), site("s2", "abd_l_mid:2", "d2"))).lastSite)
        // The last bolus has no site: the site of an older dose, or one marked on the body map, is not shown as its own.
        assertNull(home(sites = sites(site("s1", "abd_r_top:1", "d1"), site("s3", "abd_l_bot:1", null))).lastSite)
        // A site log that is unread or failed says nothing.
        assertNull(home(sites = null).lastSite)
        assertNull(home(sites = SiteLogRead.Failed("injection_sites.read_failed")).lastSite)
    }

    @Test fun aCorrectedLastBolusKeepsTheSiteNotedWithIt() {
        log.startTracking("t1")
        now = at - 2 * hour
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        now = at - hour
        val original = (log.read() as LedgerRead.Available).state.doses.single()
        log.correctDose("d2", original, "2.5", at - 2 * hour, null)
        val summary = home(sites = sites(site("s1", "abd_r_top:3", "d1")))
        assertEquals("2,5 U", summary.lastBolus.value)
        assertEquals("Punto del último bolo: Abdomen Derecho (Arriba) - Punto 3", summary.lastSite)
    }

    @Test fun withoutABolusThereIsNoSite() {
        log.startTracking("t1")
        assertNull(home(sites = sites(site("s3", "abd_l_bot:1", null))).lastSite)
    }

    @Test fun anUnknownLedgerIsNeverShownAsZeroOrAsNoDoses() {
        for (doses in listOf(null, LedgerRead.Failed("dose_ledger.read_failed"), log.read())) {
            val summary = home(doses)
            assertEquals(HomeSummaryText.NO_DATA, summary.iob.value)
            assertEquals(HomeSummaryText.NO_DATA, summary.lastBolus.value)
            assertEquals(HomeSummaryText.NO_DATA, summary.cob.value)
            assertTrue(summary.recent.isEmpty())
            assertFalse(summary.recentEmpty == HomeSummaryText.NO_RECENT)
            assertFalse((summary.notes + summary.recentEmpty).any { "0 U" in it })
        }
        assertEquals(listOf("IOB y Último bolo: leyendo los datos", mealsNotStarted), home(null).notes)
        val failed = home(LedgerRead.Failed("dose_ledger.read_failed"))
        assertEquals("IOB y Último bolo: registro de dosis no disponible (dose_ledger.read_failed)", failed.notes.first())
        assertEquals("Registro de dosis no disponible (dose_ledger.read_failed)", failed.recentEmpty)
        assertEquals("IOB y Último bolo: registro de dosis sin empezar; se empieza en Historial", home().notes.first())
    }

    @Test fun theIobIsTheEngineValueAndTheLastBolusTheNewestActiveDose() {
        log.startTracking("t1")
        now = at - 3 * hour
        log.noteDose("d1", "1.5", DoseOrigin.USER_NOTE, null)
        now = at - 2 * hour
        log.noteDose("d2", "2", DoseOrigin.USER_NOTE, null)
        val summary = home()
        // Linear, DIA 4 h: 1.5 U three hours ago leaves 0.375 U and 2 U two hours ago leaves 1 U.
        assertEquals("1,375 U", summary.iob.value)
        assertNull(summary.iob.detail)
        assertEquals("2 U", summary.lastBolus.value)
        assertEquals("hace 2 h 0 min", summary.lastBolus.detail)
        // Only the COB has no value: its own log is not started.
        assertEquals(listOf(mealsNotStarted), summary.notes)
        assertEquals(listOf("12/10 08:30 · 2 U · anotada a mano", "12/10 07:30 · 1,5 U · anotada a mano"), summary.recent)
        // A voided dose is neither on board nor the last bolus.
        now = at - hour
        log.voidDose("v1", "d2")
        val afterVoid = home()
        assertEquals("0,375 U", afterVoid.iob.value)
        assertEquals("1,5 U", afterVoid.lastBolus.value)
        assertEquals("hace 3 h 0 min", afterVoid.lastBolus.detail)
        assertEquals(1, afterVoid.recent.size)
    }

    @Test fun aLedgerThatCoversTheActionWithoutDosesSaysZeroAndNone() {
        log.startTracking("t1")
        val summary = home()
        assertEquals("0 U", summary.iob.value)
        assertEquals(HomeSummaryText.NO_BOLUS, summary.lastBolus.value)
        assertEquals("desde 12/10 05:30", summary.lastBolus.detail)
        assertEquals(HomeSummaryText.NO_RECENT, summary.recentEmpty)
    }

    @Test fun everyBlockedIobNamesItsCause() {
        now = at - hour
        log.startTracking("t1")
        // ADR 0055: a ledger started an hour ago gives its IOB, without a note about the IOB.
        assertEquals("0 U", home().iob.value)
        assertTrue(home().notes.none { it.startsWith("IOB") })
        assertEquals(HomeSummaryText.NO_BOLUS, home().lastBolus.value)
        val covering = InMemoryDoseLedger().also { DoseHistoryLog(it, { at - 5 * hour }, "test/synthetic").startTracking("t1") }
        assertEquals("IOB: revisa la acción de la insulina en Ajustes → Cálculo (profile.insulin_curve.not_configured)",
            home(covering.read(), profile(action = false)).notes.first())
        assertEquals("IOB: leyendo los datos", home(covering.read(), ProfileGateState.ReadPending).notes.first())
        assertEquals("IOB: faltan los ajustes de cálculo",
            HomeSummaryText.cause("profile.missing", covering.read()).let { "IOB: $it" })
        // A dose after the instant shown: neither value is given.
        now = at + 60_000
        log.noteDose("d1", "1", DoseOrigin.USER_NOTE, null)
        val future = home()
        assertEquals(HomeSummaryText.NO_DATA, future.iob.value)
        assertEquals(HomeSummaryText.NO_DATA, future.lastBolus.value)
        assertTrue(future.notes.any { "last_bolus.dose_in_the_future" in it })
    }

    @Test fun elapsedTimeIsWholeMinutesAndAnOldBolusShowsItsDate() {
        assertEquals("hace 0 min", HomeSummaryText.elapsed(0))
        assertEquals("hace 59 min", HomeSummaryText.elapsed(59))
        assertEquals("hace 1 h 5 min", HomeSummaryText.elapsed(65))
        log.startTracking("t1")
        now = at - 2 * hour
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        assertEquals("12/10 08:30", home(atMs = at + 2 * day).lastBolus.detail)
    }

    private fun loaded(limit: Int = HistoryText.PAGE, atMs: Long = at) =
        HistoryText.view(log.read(), mealStore.read(), zone, atMs, limit) as HistoryView.Loaded

    @Test fun anUnknownHistoryIsNotAnEmptyHistory() {
        assertEquals(HistoryView.Unavailable("Historial no disponible (dose_ledger.read_pending)"),
            HistoryText.view(null, mealStore.read(), zone, at, HistoryText.PAGE))
        assertEquals(HistoryView.Unavailable("Historial no disponible (dose_ledger.read_failed)"),
            HistoryText.view(LedgerRead.Failed("dose_ledger.read_failed"), mealStore.read(), zone, at, HistoryText.PAGE))
        assertEquals(HistoryView.NotStarted, HistoryText.view(log.read(), mealStore.read(), zone, at, HistoryText.PAGE))
        // An unknown meal log is not a log that was never started.
        val unknownMeals = HistoryText.view(log.read(), null, zone, at, HistoryText.PAGE) as HistoryView.Loaded
        assertEquals(HistoryText.DOSES_NOT_STARTED, unknownMeals.since)
        assertEquals("Comidas no disponibles (meal_log.read_pending)", unknownMeals.meals)
        log.startTracking("t1")
        val empty = loaded()
        assertEquals(0, empty.total)
        assertTrue(empty.days.isEmpty())
        assertEquals("Registro completo declarado desde 12/10 05:30", empty.since)
        // Five hours of ledger are not seven days.
        assertEquals("Desde el inicio del registro: 0 U en 0 dosis", empty.period)
        assertEquals(HistoryText.MEALS_NOT_STARTED, empty.meals)
    }

    @Test fun dosesAreListedByDayNewestFirstAndVoidedOnesNeverCount() {
        now = at - 10 * day
        log.startTracking("t1")
        now = at - 9 * day
        log.noteDose("d1", "1.5", DoseOrigin.USER_NOTE, null)
        now = at - 26 * hour
        val record = CalculationRecord("a".repeat(64), "request", "total=1.0\nusable_for_treatment=false\n")
        log.noteDose("d2", "1", DoseOrigin.TEST_CALCULATION, record)
        now = at - 2 * hour
        log.noteDose("d3", "2", DoseOrigin.USER_NOTE, null)
        now = at - hour
        log.noteDose("d4", "0.25", DoseOrigin.USER_NOTE, null)
        now = at - 30 * 60_000
        log.voidDose("v1", "d4")

        val view = loaded()
        assertEquals("Últimos 7 días: 3 U en 2 dosis", view.period)
        assertEquals(listOf("Hoy · 1 dosis · 2 U", "Ayer · 1 dosis · 1 U", "03/10/2026 · 1 dosis · 1,5 U"), view.days.map { it.header })
        assertEquals(listOf("09:30 · 0,25 U · anotada a mano · anulada", "08:30 · 2 U · anotada a mano"),
            view.days[0].entries.map { it.line })
        assertEquals(listOf(true, false), view.days[0].entries.map { it.voided })
        val calculated = view.days[1].entries.single()
        assertEquals("08:30 · 1 U · calculada", calculated.line)
        // The stored record is shown as it was written; nothing is parsed or recomputed.
        assertEquals(record.resultText, calculated.calculation)
        assertNull(view.days[0].entries[1].calculation)
        assertEquals(4, view.total)
        assertEquals(4, view.shown)

        // A page cuts the list, never the totals of a day.
        val page = loaded(limit = 2)
        assertEquals(listOf("Hoy · 1 dosis · 2 U"), page.days.map { it.header })
        assertEquals(2, page.shown)
        assertEquals(4, page.total)
        assertEquals("Se muestran las 2 anotaciones más recientes de 4.", HistoryText.page(page.shown, page.total))

        // Totals are exact decimal sums.
        assertEquals("3,75", HistoryText.total((log.read() as LedgerRead.Available).state.doses.takeLast(1) +
            (log.read() as LedgerRead.Available).state.doses.take(1) + (log.read() as LedgerRead.Available).state.voided))
    }

    /** ADR 0037: the COB of Inicio is the engine value from the meal log, in whole grams as Legacy shows it. */
    @Test fun theCobIsTheEngineValueAndAnUnknownMealLogIsNeverZero() {
        for (meals in listOf(null, MealLogRead.Failed("meal_log.read_failed"), mealStore.read())) {
            assertEquals(HomeSummaryText.NO_DATA, home(meals = meals).cob.value)
        }
        assertTrue("COB: leyendo los datos" in home(meals = null).notes)
        assertTrue("COB: registro de comidas no disponible (meal_log.read_failed)" in
            home(meals = MealLogRead.Failed("meal_log.read_failed")).notes)
        now = at - hour
        mealLog.startTracking("t1")
        // ADR 0055: a meal log started an hour ago gives its COB, without a note.
        assertEquals("0 g", home().cob.value)
        assertTrue(home().notes.none { it.startsWith("COB") })

        val covering = InMemoryMealLog()
        var clock = at - 5 * hour
        val notes = MealHistoryLog(covering, { clock }, "test/synthetic")
        notes.startTracking("t1")
        assertEquals("0 g", home(meals = covering.read()).cob.value)
        // 60 g ninety minutes ago leave 37.5 g: shown as 38 g (half to even), and a later meal adds to it.
        clock = at - 90 * 60_000
        notes.noteMeal("m1", MealNote("60", name = "Arroz"))
        assertEquals("38 g", home(meals = covering.read()).cob.value)
        // A meal stated without carbohydrates is in the log and adds nothing.
        clock = at - 30 * 60_000
        notes.noteMeal("m2", MealNote("0", proteinText = "30"))
        val summary = home(meals = covering.read())
        assertEquals("38 g", summary.cob.value)
        assertFalse(summary.notes.any { it.startsWith("COB") })
        assertEquals(listOf("12/10 10:00 · 0 g HC · proteína 30 g", "12/10 09:00 · 60 g HC · Arroz"), summary.recent)
        // 10 g three hours ago leave 2.5 g, shown as 2 g.
        val half = InMemoryMealLog()
        clock = at - 5 * hour
        MealHistoryLog(half, { clock }, "test/synthetic").also { it.startTracking("t1"); clock = at - 3 * hour; it.noteMeal("m1", MealNote("10")) }
        assertEquals("2 g", home(meals = half.read()).cob.value)
        // A meal after the instant shown gives no value.
        clock = at + 60_000
        notes.noteMeal("m3", MealNote("15"))
        val future = home(meals = covering.read())
        assertEquals(HomeSummaryText.NO_DATA, future.cob.value)
        assertTrue(future.notes.any { "cob.history.future_entry" in it })
    }

    @Test fun theMealOfACalculationIsNotedOnlyWithKnownCarbohydrates() {
        fun request(carbs: String, fiber: String = "") = TestCalculation.request(at, profile(), null, null,
            org.bolusai.next.application.TestCalculationForm(carbs = carbs, fiber = fiber, fat = "10"), log.read())
        // ADR 0039: an amount left blank in the manual form is none, and it is noted as that.
        assertEquals(MealNote("45.5", "0", "10", "0", "Lentejas"), MealActivity.note(request("45.5"), " Lentejas "))
        assertEquals(MealNote("45", "6", "10", "0", null), MealActivity.note(request("45", "6"), " "))
        // No carbohydrates: there is no meal to note.
        assertNull(MealActivity.note(request(""), "Lentejas"))
        assertNull(MealActivity.note(request("0"), "Lentejas"))
    }

    @Test fun historialListsMealsWithDosesAndNeverShowsAPartialNutrientTotal() {
        now = at - 10 * day
        log.startTracking("t1")
        mealLog.startTracking("t1")
        now = at - 3 * hour
        log.noteDose("d1", "3", DoseOrigin.USER_NOTE, null)
        mealLog.noteMeal("m1", MealNote("45.5", fiberText = "6", name = "Lentejas"), "d1")
        now = at - 90 * 60_000
        mealLog.noteMeal("m2", MealNote("20", "2", "10", "5"))
        now = at - 80 * 60_000
        mealLog.noteMeal("m3", MealNote("99"))
        now = at - 70 * 60_000
        mealLog.voidMeal("v1", "m3")

        val view = loaded()
        assertEquals("Últimos 7 días: 65,5 g HC en 2 comidas · fibra 8 g · grasa sin dato en alguna comida · " +
            "proteína sin dato en alguna comida", view.meals)
        assertEquals(listOf("Hoy · 1 dosis · 3 U · 65,5 g HC"), view.days.map { it.header })
        assertEquals(listOf("09:10 · Comida · 99 g HC · anulada",
            "09:00 · Comida · 20 g HC · fibra 2 g · grasa 10 g · proteína 5 g",
            "07:30 · 3 U · anotada a mano", "07:30 · Comida · 45,5 g HC · fibra 6 g · Lentejas"),
            view.days.single().entries.map { it.line })
        assertEquals(listOf(true, false, false, false), view.days.single().entries.map { it.voided })
        assertEquals(4, view.total)
        // The same log gives the COB of Inicio: 45.5 g at 180 min leave 11.375 g and 20 g at 90 min leave 12.5 g.
        assertEquals("24 g", home().cob.value)
    }

    /** Regression: a day before the dose log started showed "0 dosis · 0 U", claiming no doses were taken. */
    @Test fun aDayTheDoseLogDidNotCoverHasNoDoseTotal() {
        now = at - 3 * day
        mealLog.startTracking("t1")
        now = at - 2 * day
        mealLog.noteMeal("m1", MealNote("40"))
        now = at - 150 * 60_000
        log.startTracking("t2")
        now = at - hour
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        mealLog.noteMeal("m2", MealNote("30"))

        assertEquals(listOf("Hoy · 1 dosis · 2 U desde las 08:00 · 30 g HC",
            "10/10/2026 · dosis sin registrar ese día · 40 g HC"), loaded().days.map { it.header })
    }

    private fun lane(doses: LedgerRead? = log.read(), meals: MealLogRead? = mealStore.read()): ActivityLaneData =
        ActivityLaneBlock.view(CandidateActivityLane.calculate(TestCalculation.iobRequest(at, profile(), doses),
            MealActivity.cobRequest(at, meals)), doses, meals, zone)

    /** ADR 0040: the lane is the IOB and COB of Inicio carried forward by the engine; times in the device zone. */
    @Test fun theLaneStartsAtTheValuesOfInicioAndSaysWhenEachRunsOut() {
        log.startTracking("t1")
        mealLog.startTracking("t1")
        now = at - 2 * hour
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        now = at - 90 * 60_000
        mealLog.noteMeal("m1", MealNote("60"))
        val view = lane()
        // Linear, DIA 4 h: 1 U left now (10:30), none at 12:30. 37.5 g now, none four hours after 09:00.
        assertEquals(listOf("Insulina activa: 1 U ahora, se acaba hacia las 12:30",
            "Hidratos por absorber: 38 g ahora, se acaban hacia las 13:00", ActivityLaneBlock.ASSUMPTION), view.lines)
        val plot = requireNotNull(view.plot)
        // Time from now to the later end (2.5 h); each curve on its own scale, from its top to zero.
        assertEquals(listOf(ChartTick(0f, "Ahora"), ChartTick(0.2f, "11:00"), ChartTick(0.6f, "12:00"), ChartTick(1f, "13:00")),
            plot.timeTicks)
        val insulin = requireNotNull(plot.insulin)
        assertEquals(ChartDot(0f, 1f), insulin.first())
        assertEquals(ChartDot(0.8f, 0f), insulin.last())
        val carbs = requireNotNull(plot.carbs)
        assertEquals(ChartDot(0f, 1f), carbs.first())
        assertEquals(ChartDot(1f, 0f), carbs.last())
        assertEquals(home().iob.value, "1 U")
    }

    @Test fun anUnknownSeriesIsNotDrawnAndSaysItsCauseNeverZero() {
        val view = lane(doses = null)
        assertEquals(listOf("Insulina activa: Sin dato — leyendo los datos",
            "Hidratos por absorber: Sin dato — registro de comidas sin empezar; se empieza en Historial"), view.lines)
        assertNull(view.plot)
        assertFalse(view.lines.any { "0 U" in it || "0 g" in it })
    }

    @Test fun aCoveredHistoryWithNothingToActSaysNothingAndDrawsNothing() {
        log.startTracking("t1")
        mealLog.startTracking("t1")
        val view = lane()
        assertEquals(listOf("Insulina activa: nada", "Hidratos por absorber: nada"), view.lines)
        assertNull(view.plot)
    }
}
