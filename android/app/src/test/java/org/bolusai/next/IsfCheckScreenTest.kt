package org.bolusai.next

import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.isfcheck.IsfBucketStatus
import org.bolusai.engine.isfcheck.IsfCheckOutcome
import org.bolusai.insulin.DoseHistoryLog
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.InMemoryDoseLedger
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.InMemoryMealLog
import org.bolusai.meallog.MealHistoryLog
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealNote
import org.bolusai.next.application.IsfCheckInputs
import org.bolusai.next.ui.IsfCheckText
import org.bolusai.next.ui.IsfCheckView
import org.bolusai.next.ui.IsfRun
import org.bolusai.next.ui.IsfRunStore
import org.bolusai.next.ui.VolatileIsfRuns
import org.bolusai.profile.CanonicalDecimal
import org.bolusai.profile.ConfirmationContract
import org.bolusai.profile.ConfirmationEvent
import org.bolusai.profile.ConfirmationEventKind
import org.bolusai.profile.GlucoseUnit
import org.bolusai.profile.InsulinCurveCode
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
import org.bolusai.profile.TimeSegment
import org.bolusai.profile.TimeZoneRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** ADR 0059: «Comprobar ISF» from the local registers, and its text. Synthetic profile, doses, meals and readings. */
class IsfCheckScreenTest {
    private val madrid = ZoneId.of("Europe/Madrid")
    private val hour = 3_600_000L

    /** 2026-12-04 21:30 in Madrid (UTC+1). */
    private val now = LocalDateTime.of(2026, 12, 4, 20, 30).toInstant(ZoneOffset.UTC).toEpochMilli()
    private var clock = now - 20 * 24 * hour
    private val doses = DoseHistoryLog(InMemoryDoseLedger(), { clock }, "test/synthetic")
    private val meals = MealHistoryLog(InMemoryMealLog(), { clock }, "test/synthetic")

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private fun profile(
        sensitivity: List<TimeSegment> = listOf(TimeSegment(0, 1440, entered("50"))),
        unit: GlucoseUnit = GlucoseUnit.MG_DL, zone: String? = "Europe/Madrid", action: Boolean = true,
    ): ProfileGateState {
        var content = ProfileContent(2, Setting.Declared(unit),
            if (zone == null) Setting.NotConfigured else Setting.Declared(ProfileTimeZone(zone)),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
                ParameterSchedule(ProfileParameter.INSULIN_SENSITIVITY, sensitivity),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))),
            mapOf(ProfileLimit.ROUND_STEP to entered("0.1"), ProfileLimit.MAX_BOLUS to entered("15"),
                ProfileLimit.MAX_CORRECTION to entered("5")))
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

    private fun start() {
        doses.startTracking("start")
        meals.startTracking("start")
    }

    /** The instant of [day] days ago at [hourOfDay]:00 in Madrid. */
    private fun at(day: Int, hourOfDay: Int): Long =
        LocalDateTime.of(2026, 12, 4, hourOfDay, 0).minusDays(day.toLong()).atZone(madrid).toInstant().toEpochMilli()

    private fun dose(id: String, at: Long, units: String) {
        clock = at
        doses.noteDose(id, units, DoseOrigin.USER_NOTE, null)
    }

    private fun fall(from: Long, first: Int, last: Int): List<GlucoseChartPoint> =
        (0..48).map { GlucoseChartPoint(from + it * 300_000L, first + (last - first) * it / 48) }

    private fun series(points: List<GlucoseChartPoint>) = GlucoseChartPresentation.Series(
        now - IsfCheckInputs.glucoseWindowMs(14), now, points.sortedBy { it.measuredAtEpochMs }, emptyList(), 0)

    /** Five corrections of 2 U at 08:00 on the last five days, each falling from 220 to 100: 60 mg/dL per unit. */
    private fun fiveCorrections(): GlucoseChartPresentation {
        start()
        val starts = (5 downTo 1).map { at(it, 8) }
        starts.forEachIndexed { index, at -> dose("c$index", at, "2") }
        return series(starts.flatMap { fall(it, 220, 100) })
    }

    @Test fun theSpanOfReadingsIsTheAnalysedDaysAndFourHours() {
        assertEquals((14 * 24 + 4) * hour, IsfCheckInputs.glucoseWindowMs(14))
        assertEquals((7 * 24 + 4) * hour, IsfCheckInputs.glucoseWindowMs(7))
    }

    @Test fun theStretchesAreLegacysWithTheIsfOfTheProfile() {
        val allDay = (IsfCheckInputs.buckets(profile()) as Input.Provided).value
        assertEquals(listOf("madrugada_0_360", "morn_360_720", "afternoon_720_1080", "night_1080_1440"), allDay.map { it.key })
        assertTrue(allDay.all { it.currentIsf == 50.0 })
        // A profile that changes inside a stretch cuts it there; equal neighbours inside a stretch stay together.
        val cut = (IsfCheckInputs.buckets(profile(listOf(TimeSegment(0, 180, entered("50")), TimeSegment(180, 480, entered("50")),
            TimeSegment(480, 840, entered("40")), TimeSegment(840, 1440, ProfileValue.NotConfigured)))) as Input.Provided).value
        assertEquals(listOf(Triple(0, 360, 50.0), Triple(360, 480, 50.0), Triple(480, 720, 40.0), Triple(720, 840, 40.0),
            Triple(840, 1080, null), Triple(1080, 1440, null)), cut.map { Triple(it.fromMinute, it.toMinute, it.currentIsf) })
        assertEquals("afternoon_840_1080", cut[4].key)
    }

    @Test fun aProfileThatCannotBeComparedSaysWhy() {
        assertEquals(Input.Unavailable("isf_check.glucose_unit.not_mg_dl"), IsfCheckInputs.buckets(profile(unit = GlucoseUnit.MMOL_L)))
        assertEquals(Input.Unavailable("profile.read.pending"), IsfCheckInputs.buckets(null))
        assertEquals(Input.Unavailable("profile.time_zone.not_configured"), IsfCheckInputs.zone(profile(zone = null)))
        assertEquals(Input.Unavailable("profile.read.pending"), IsfCheckInputs.zone(ProfileGateState.ReadPending))
        start()
        val result = IsfCheckInputs.run(now, 14, profile(zone = null, action = false), doses.read(), meals.read(), series(emptyList()))
        val view = IsfCheckText.view(result, madrid) as IsfCheckView.Unavailable
        assertEquals(listOf("Falta o no es válida la acción de la insulina en Ajustes → Cálculo (duración, curva o pico).",
            "Falta la zona horaria en Ajustes → Cálculo."), view.causes)
    }

    @Test fun dosesAndMealsAreReadAsLegacyReadsTreatments() {
        assertEquals(Input.Unavailable("isf_check.doses.read_pending"), IsfCheckInputs.treatments(null, meals.read(), madrid, 75))
        assertEquals(Input.Unavailable("isf_check.meals.read_pending"), IsfCheckInputs.treatments(doses.read(), null, madrid, 75))
        assertEquals(Input.Unavailable("isf_check.doses.unreadable"),
            IsfCheckInputs.treatments(LedgerRead.Failed("dose_ledger.read_failed"), meals.read(), madrid, 75))
        assertEquals(Input.Unavailable("isf_check.meals.unreadable"),
            IsfCheckInputs.treatments(doses.read(), MealLogRead.Failed("meal_log.read_failed"), madrid, 75))
        assertEquals(Input.Unavailable("isf_check.doses.tracking_not_started"), IsfCheckInputs.treatments(doses.read(), meals.read(), madrid, 75))
        doses.startTracking("start")
        assertEquals(Input.Unavailable("isf_check.meals.tracking_not_started"), IsfCheckInputs.treatments(doses.read(), meals.read(), madrid, 75))
        meals.startTracking("start")

        dose("correction", at(3, 8), "2")
        dose("meal_bolus", at(2, 14), "5")
        meals.noteMeal("lunch", MealNote("45.5"), doseEventId = "meal_bolus")
        meals.noteMeal("second_plate", MealNote("10"), doseEventId = "meal_bolus")
        dose("voided", at(2, 20), "3")
        clock = at(1, 17)
        doses.voidDose("void", "voided")
        meals.noteMeal("snack", MealNote("15"))
        meals.noteMeal("to_void", MealNote("99"))
        meals.voidMeal("void", "to_void")

        val treatments = (IsfCheckInputs.treatments(doses.read(), meals.read(), madrid, 75) as Input.Provided).value
        assertEquals(listOf("meal:snack", "meal_bolus", "correction"), treatments.map { it.id })
        assertEquals(listOf(null, 5.0, 2.0), treatments.map { it.insulinU })
        assertEquals(listOf(15.0, 55.5, null), treatments.map { it.carbsG })
        assertEquals(listOf(17 * 60, 14 * 60, 8 * 60), treatments.map { it.localMinuteOfDay })
        assertEquals(at(3, 8), treatments.last().atEpochMs)
    }

    @Test fun aMealMovedAwayFromItsDoseIsAlsoANoteOfItsOwn() {
        start()
        dose("bolus", at(2, 14), "4")
        meals.noteMeal("lunch", MealNote("40"), doseEventId = "bolus")
        val original = (meals.read() as MealLogRead.Available).state.meals.single()
        clock = at(2, 15)
        meals.correctMeal("lunch_moved", original, MealNote("40"), at(2, 12), null)
        val treatments = (IsfCheckInputs.treatments(doses.read(), meals.read(), madrid, 75) as Input.Provided).value
        assertEquals(listOf("bolus" to 40.0, "meal:lunch_moved" to 40.0), treatments.map { it.id to it.carbsG })
        assertEquals(listOf(at(2, 14), at(2, 12)), treatments.map { it.atEpochMs })
    }

    @Test fun fiveCleanCorrectionsGiveTheResultAndItsText() {
        val chart = fiveCorrections()
        val result = IsfCheckInputs.run(now, 14, profile(), doses.read(), meals.read(), chart)
        val outcome = result.outcome as IsfCheckOutcome.Computed
        assertEquals(listOf(IsfBucketStatus.INSUFFICIENT_DATA, IsfBucketStatus.STRONG_DROP, IsfBucketStatus.INSUFFICIENT_DATA,
            IsfBucketStatus.INSUFFICIENT_DATA), outcome.buckets.map { it.status })
        assertEquals(false, result.usableForTreatment)

        val view = IsfCheckText.view(result, madrid) as IsfCheckView.Done
        assertEquals("Resultados (14 días)", view.title)
        assertNull(view.hypoNotice)
        assertEquals("Se han usado 5 correcciones limpias y descartado 0 anotaciones. Es una comprobación: no cambia tus ajustes.",
            view.summary)
        assertEquals(listOf("Madrugada (00:00–06:00)", "Mañana (06:00–12:00)", "Tarde (12:00–18:00)", "Noche (18:00–24:00)"),
            view.buckets.map { it.title })
        val morning = view.buckets[1]
        assertEquals("Excesivo (baja mucho)", morning.status)
        assertEquals(listOf("5 correcciones limpias", "ISF configurado: 50 → ISF observado (mediana): 60 (+20 %)",
            "Rango central observado: 60–60 mg/dL/U · confianza media",
            "El ISF observado es mucho mayor: el actual corrige demasiado fuerte.",
            "Valor orientativo: 52,5. Solo cambia si lo escribes en Ajustes → Cálculo."), morning.lines)
        assertEquals(listOf("0 correcciones limpias", "Hacen falta 5 correcciones limpias."), view.buckets[0].lines)
        assertEquals("Correcciones (5)", view.eventsTitle)
        // Newest first, as the registers are read.
        assertEquals("03/12 08:00 · Mañana · 2 U → Δ120 mg/dL · ISF obs. 60 · inicio 220 → fin 100 · IOB al inicio 0 U",
            view.events.first())
        assertTrue(view.discarded.isEmpty())

        val run = IsfRun.of(result)!!
        assertEquals(IsfRun(now, 14, 5, "increase", 20.0), run)
        assertEquals("04/12/2026 · 14 días · 5 limpias · subir el ISF (+20 %)", IsfCheckText.run(run, madrid))
    }

    @Test fun mealsNearbyAndARecentHypoShowInTheText() {
        val chart = fiveCorrections() as GlucoseChartPresentation.Series
        // Carbohydrates one hour after the newest correction, and a reading of 65 two hours ago.
        clock = at(1, 9)
        meals.noteMeal("snack", MealNote("20"))
        val withHypo = series(chart.points + GlucoseChartPoint(now - 2 * hour, 65))
        val result = IsfCheckInputs.run(now, 14, profile(listOf(TimeSegment(0, 1440, entered("80")))), doses.read(), meals.read(), withHypo)
        val view = IsfCheckText.view(result, madrid) as IsfCheckView.Done
        assertEquals("Ha habido una hipo en las últimas 12 horas: no se sugiere bajar el ISF.", view.hypoNotice)
        assertEquals("Se han usado 4 correcciones limpias y descartado 2 anotaciones. Es una comprobación: no cambia tus ajustes.",
            view.summary)
        assertEquals(listOf("1 sin insulina o de menos de 0,5 U", "1 con comida u otra insulina cerca"), view.discarded)
        assertEquals("Faltan datos", view.buckets[1].status)
        assertEquals("04/12/2026 · 14 días · 4 limpias · sin cambios", IsfCheckText.run(IsfRun.of(result)!!, madrid))
    }

    @Test fun aSensorEventThatDoesNotCountSaysWhy() {
        start()
        dose("c", at(1, 8), "2")
        val result = IsfCheckInputs.run(now, 14, profile(), doses.read(), meals.read(), series(fall(at(1, 8), 200, 60)))
        val view = IsfCheckText.view(result, madrid) as IsfCheckView.Done
        assertEquals("03/12 08:00 · Mañana · 2 U → Δ140 mg/dL · ISF obs. 70 · inicio 200 → fin 60 · IOB al inicio 0 U" +
            " · no cuenta por la calidad del sensor: hipo durante la corrección", view.events.single())
        assertEquals(listOf("1 hipo durante la corrección"), view.discarded)
        assertEquals(0, (result.outcome as IsfCheckOutcome.Computed).cleanEvents)
    }

    @Test fun anUnreadableDexcomLogOrRegisterIsACauseNeverAnEmptyResult() {
        start()
        val closed = GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "x")
        val result = IsfCheckInputs.run(now, 14, profile(), doses.read(), meals.read(), closed)
        assertEquals(IsfCheckView.Unavailable(listOf("No se puede leer el registro de Dexcom (log_unreadable).")),
            IsfCheckText.view(result, madrid))
        assertNull(IsfRun.of(result))
        val unread = IsfCheckInputs.run(now, 14, profile(), null, meals.read(), series(emptyList()))
        assertEquals(IsfCheckView.Unavailable(listOf("No se puede leer el registro de dosis.")), IsfCheckText.view(unread, madrid))
        assertEquals(IsfCheckView.Idle, IsfCheckText.view(null, madrid))
        assertEquals("El registro de comidas no está empezado (Historial).", IsfCheckText.cause("isf_check.meals.tracking_not_started"))
        assertEquals("No se puede comprobar (isf_check.days.not_positive).", IsfCheckText.cause("isf_check.days.not_positive"))
    }

    @Test fun onlyTheLastFiveRunsAreKeptNewestFirst() {
        val store = VolatileIsfRuns()
        (1..7).forEach { assertTrue(store.add(IsfRun(it.toLong(), 14, it, "none", null))) }
        assertEquals(IsfRunStore.KEPT, store.read().size)
        assertEquals(listOf(7L, 6L, 5L, 4L, 3L), store.read().map { it.atEpochMs })
        for (run in listOf(IsfRun(now, 30, 12, "decrease", -33.0), IsfRun(now, 7, 0, "none", null),
            IsfRun(now, 14, 6, "blocked_recent_hypo", -20.5))) assertEquals(run, IsfRun.decode(run.encode()))
        for (line in listOf("", "x|14|5|none|", "1|14|5|raise|", "1|14|5|none|abc", "1|14|none|", "1|14|5|none|NaN")) {
            assertNull(line, IsfRun.decode(line))
        }
        assertEquals("04/12/2026 · 30 días · 1 limpia · bajar el ISF (-33 %)",
            IsfCheckText.run(IsfRun(now, 30, 1, "decrease", -33.0), madrid))
        assertEquals("04/12/2026 · 14 días · 6 limpias · limitado por hipo reciente (-20,5 %)",
            IsfCheckText.run(IsfRun(now, 14, 6, "blocked_recent_hypo", -20.5), madrid))
    }
}
