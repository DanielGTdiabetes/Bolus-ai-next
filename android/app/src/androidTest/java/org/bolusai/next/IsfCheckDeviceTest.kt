package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseOrigin
import org.bolusai.meallog.MealEvent
import org.bolusai.next.application.IsfCheckInputs
import org.bolusai.next.doses.SqliteDoseLedger
import org.bolusai.next.meallog.SqliteMealLog
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.suggestions.InMemoryIsfSuggestionStore
import org.bolusai.next.suggestions.IsfSuggestionRead
import org.bolusai.next.suggestions.IsfSuggestionStatus
import org.bolusai.next.ui.VolatileIsfRuns
import org.bolusai.profile.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/**
 * ADR 0059 on the device: «Comprobar ISF» in Ajustes → Análisis, with a synthetic in-memory profile, dose ledger and
 * meal log and injected readings. The app's own files and its Dexcom log are never opened.
 * ADR 0073: «Sugerencias de ISF» below it, on an in-memory suggestion store.
 */
@RunWith(AndroidJUnit4::class)
class IsfCheckDeviceTest {
    private val hour = 3_600_000L
    private val madrid = ZoneId.of("Europe/Madrid")
    private val writer = "test/synthetic"

    /** 2026-12-04 21:30 in Madrid, the zone of the synthetic profile. */
    private val at = LocalDateTime.of(2026, 12, 4, 20, 30).toInstant(ZoneOffset.UTC).toEpochMilli()
    @Volatile private var events: List<DoseEvent> = emptyList()
    @Volatile private var meals: List<MealEvent> = emptyList()
    private val asked = mutableListOf<Pair<Long, Long>>()
    private val suggestions = InMemoryIsfSuggestionStore()

    @Before fun isolate() {
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { context ->
            SqliteClinicalProfileRepository(context, null).also { repository ->
                fun value(text: String) = ProfileValue.Entered(CanonicalDecimal(text))
                val content = ProfileContent(ProfileCatalog.CURRENT_SCHEMA, Setting.Declared(GlucoseUnit.MG_DL),
                    Setting.Declared(ProfileTimeZone("Europe/Madrid")), listOf(
                        ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, value("10")),
                        ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, value("50")),
                        ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, value("110"))))
                    .withLimit(ProfileLimit.ROUND_STEP, value("0.1"))
                    .withLimit(ProfileLimit.MAX_BOLUS, value("15"))
                    .withLimit(ProfileLimit.MAX_CORRECTION, value("5"))
                    .withLimit(ProfileLimit.MAX_IOB, value("0"))
                    .withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, value("0"))
                    .withLimit(ProfileLimit.INSULIN_DIA, value("4"))
                    .withInsulinCurve(Setting.Declared(InsulinCurveCode.LINEAR))
                assertTrue(repository.save(ProfileWrite(0, content, ProfileOrigin.MANUAL, null), at - 1_000, writer)
                    is ProfileSave.Saved)
                val profiles = ClinicalProfiles(repository, ProfileClock { at }, writer, TimeZoneRules { true })
                val state = profiles.readState() as ProfileGateState.Evaluated
                assertTrue(profiles.record(profiles.confirmRequest(state, OperationId(UUID.randomUUID().toString())))
                    is ConfirmationOutcome.Recorded)
            }
        }
        MainActivity.doseLedgerFactory = { context ->
            SqliteDoseLedger(context, null).also { ledger -> events.forEach { ledger.append(it) } }
        }
        MainActivity.mealLogFactory = { context ->
            SqliteMealLog(context, null).also { log -> meals.forEach { log.append(it) } }
        }
        val runs = VolatileIsfRuns()
        MainActivity.isfRunStoreFactory = { runs }
        MainActivity.isfSuggestionStoreFactory = { suggestions }
        MainActivity.clock = { at }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.doseLedgerFactory = null
        MainActivity.mealLogFactory = null
        MainActivity.isfCheckReader = null
        MainActivity.isfRunStoreFactory = null
        MainActivity.isfSuggestionStoreFactory = null
        MainActivity.clock = { System.currentTimeMillis() }
    }

    private fun view(activity: MainActivity, tag: String): View? =
        activity.findViewById<View>(R.id.app_shell).findViewWithTag(tag)

    private fun text(activity: MainActivity, tag: String): String? = (view(activity, tag) as? TextView)?.text?.toString()

    private fun await(scenario: ActivityScenario<MainActivity>, what: String, check: (MainActivity) -> Boolean) {
        val until = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < until) {
            var done = false
            scenario.onActivity { done = check(it) }
            if (done) return
            SystemClock.sleep(25)
        }
        fail("Missing «Comprobar ISF» state: $what")
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { assertTrue(requireNotNull(view(it, tag)).performClick()) }
    }

    private fun openAnalysis(scenario: ActivityScenario<MainActivity>) {
        click(scenario, "tab:/menu")
        click(scenario, "link:/settings")
        click(scenario, "settings:ANALYSIS")
        await(scenario, "Comprobar ISF") { view(it, "isf_check:run") != null }
    }

    /**
     * «Ejecutar análisis». The profile read is asynchronous: while it has not answered the check says so and keeps no
     * run, and the button is pressed again.
     */
    private fun run(scenario: ActivityScenario<MainActivity>) {
        val pending = org.bolusai.next.ui.IsfCheckText.cause("profile.read.pending")
        val until = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < until) {
            click(scenario, "isf_check:run")
            var answered = false
            scenario.onActivity { activity -> answered = (0..5).none { text(activity, "isf_check:cause:$it") == pending } }
            if (answered) return
            SystemClock.sleep(50)
        }
        fail("The synthetic profile was never read")
    }

    /** The instant of [day] days before the clock's day at [hourOfDay]:00 in Madrid. */
    private fun at(day: Long, hourOfDay: Int): Long =
        LocalDateTime.of(2026, 12, 4, hourOfDay, 0).minusDays(day).atZone(madrid).toInstant().toEpochMilli()

    @Test fun fiveCleanCorrectionsShowTheStretchTheEventsAndTheRun() {
        val starts = (5L downTo 1L).map { at(it, 8) }
        events = listOf<DoseEvent>(DoseEvent.TrackingStarted("t1", at - 20 * 24 * hour, writer)) +
            starts.mapIndexed { index, start -> DoseEvent.Dose("c$index", start, writer, "2", DoseOrigin.USER_NOTE, null) }
        meals = listOf(MealEvent.TrackingStarted("t1", at - 20 * 24 * hour, writer))
        // Each correction falls from 220 to 100 in four hours: 60 mg/dL per unit against a configured 50.
        MainActivity.isfCheckReader = { now, window ->
            asked += now to window
            GlucoseChartPresentation.Series(now - window, now, starts.flatMap { start ->
                (0..48).map { GlucoseChartPoint(start + it * 300_000L, 220 - 120 * it / 48) }
            }, emptyList(), 0)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openAnalysis(scenario)
            scenario.onActivity { activity ->
                assertTrue(requireNotNull(view(activity, "isf_check:days:14")).isSelected)
                assertNull(view(activity, "isf_check:result"))
                assertNull(view(activity, "isf_check:runs"))
            }
            run(scenario)
            await(scenario, "result") { view(it, "isf_check:result") != null }
            scenario.onActivity { activity ->
                assertEquals(listOf(at to IsfCheckInputs.glucoseWindowMs(14)), asked.distinct())
                assertEquals("Se han usado 5 correcciones limpias y descartado 0 anotaciones. Es una comprobación: no cambia tus ajustes.",
                    text(activity, "isf_check:summary"))
                assertNull(view(activity, "isf_check:hypo"))
                assertEquals("Excesivo (baja mucho)", text(activity, "isf_check:bucket:morn_360_720:status"))
                assertEquals("Faltan datos", text(activity, "isf_check:bucket:night_1080_1440:status"))
                assertEquals("04/12/2026 · 14 días · 5 limpias · subir el ISF (+20 %)", text(activity, "isf_check:run:0"))
                assertNull(view(activity, "isf_check:run_not_stored"))
            }
            // Another span reads again with its own window; closing the result keeps the list of runs.
            click(scenario, "isf_check:days:30")
            run(scenario)
            await(scenario, "second run") { text(it, "isf_check:run:1") != null }
            scenario.onActivity { activity ->
                assertEquals(at to IsfCheckInputs.glucoseWindowMs(30), asked.last())
                assertEquals("04/12/2026 · 30 días · 5 limpias · subir el ISF (+20 %)", text(activity, "isf_check:run:0"))
            }
            click(scenario, "isf_check:close")
            await(scenario, "closed") { view(it, "isf_check:result") == null }
            scenario.onActivity { assertEquals(2, (0..4).count { index -> view(it, "isf_check:run:$index") != null }) }
        }
    }

    @Test fun aRegisterThatIsNotStartedIsACauseAndNoRunIsKept() {
        MainActivity.isfCheckReader = { now, window -> GlucoseChartPresentation.Series(now - window, now, emptyList(), emptyList(), 0) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openAnalysis(scenario)
            run(scenario)
            await(scenario, "cause") { view(it, "isf_check:cause:0") != null }
            scenario.onActivity { activity ->
                assertEquals("El registro de dosis no está empezado (Historial).", text(activity, "isf_check:cause:0"))
                assertNull(view(activity, "isf_check:result"))
                assertNull(view(activity, "isf_check:runs"))
            }
        }
    }

    /** Ten clean corrections of the morning, each falling 60 mg/dL per unit against a configured 50: «high» confidence. */
    private fun tenMorningCorrections() {
        val starts = (10L downTo 1L).map { at(it, 8) }
        events = listOf<DoseEvent>(DoseEvent.TrackingStarted("t1", at - 20 * 24 * hour, writer)) +
            starts.mapIndexed { index, start -> DoseEvent.Dose("c$index", start, writer, "2", DoseOrigin.USER_NOTE, null) }
        meals = listOf(MealEvent.TrackingStarted("t1", at - 20 * 24 * hour, writer))
        MainActivity.isfCheckReader = { now, window ->
            GlucoseChartPresentation.Series(now - window, now, starts.flatMap { start ->
                (0..48).map { GlucoseChartPoint(start + it * 300_000L, 220 - 120 * it / 48) }
            }, emptyList(), 0)
        }
    }

    private fun pending() = (suggestions.read() as IsfSuggestionRead.Available).pending

    @Test fun aRunStoresItsSuggestionAndAcceptingItWritesTheSettings() {
        tenMorningCorrections()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openAnalysis(scenario)
            scenario.onActivity { activity ->
                assertEquals("No hay sugerencias pendientes.", text(activity, "isf_suggestions:none"))
            }
            run(scenario)
            await(scenario, "suggestion card") { activity -> pending().any { view(activity, "isf_suggestions:pending:${it.id}") != null } }
            val suggestion = pending().single()
            assertEquals(360 to 720, suggestion.fromMinute to suggestion.toMinute)
            scenario.onActivity { activity ->
                val accept = requireNotNull(view(activity, "isf_suggestions:pending:${suggestion.id}:accept") as? TextView)
                assertTrue(accept.text.toString().startsWith("Aceptar ("))
                assertTrue(requireNotNull(text(activity, "isf_check:bucket:morn_360_720:status")).isNotEmpty())
            }
            // The same run again stores nothing new.
            run(scenario)
            await(scenario, "second run") { text(it, "isf_check:run:1") != null }
            assertEquals(listOf(suggestion.id), pending().map { it.id })

            click(scenario, "isf_suggestions:pending:${suggestion.id}:accept")
            await(scenario, "outcome") { text(it, "isf_suggestions:outcome") != null }
            scenario.onActivity { activity ->
                assertTrue(requireNotNull(text(activity, "isf_suggestions:outcome")).startsWith("Ajustes actualizados: el ISF de "))
                assertNull(view(activity, "isf_suggestions:pending:${suggestion.id}"))
            }
            val decided = (suggestions.read() as IsfSuggestionRead.Available).suggestions.single()
            assertEquals(IsfSuggestionStatus.ACCEPTED, decided.status)
            assertEquals(decided.evidence.newIsf, decided.appliedIsf)
            assertTrue(requireNotNull(decided.appliedProfileVersion) > 1)
        }
    }

    @Test fun discardingASuggestionWritesNoSettings() {
        tenMorningCorrections()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openAnalysis(scenario)
            run(scenario)
            await(scenario, "suggestion card") { activity -> pending().any { view(activity, "isf_suggestions:pending:${it.id}") != null } }
            val id = pending().single().id
            click(scenario, "isf_suggestions:pending:$id:discard")
            await(scenario, "discarded") { view(it, "isf_suggestions:pending:$id") == null }
            scenario.onActivity { activity ->
                assertEquals("Sugerencia descartada.", text(activity, "isf_suggestions:outcome"))
                assertEquals("No hay sugerencias pendientes.", text(activity, "isf_suggestions:none"))
            }
            val decided = (suggestions.read() as IsfSuggestionRead.Available).suggestions.single()
            assertEquals(IsfSuggestionStatus.REJECTED, decided.status)
            assertNull(decided.appliedProfileVersion)
        }
    }
}