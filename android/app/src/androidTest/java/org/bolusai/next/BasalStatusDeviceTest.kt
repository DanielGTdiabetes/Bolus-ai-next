package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalLogRead
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.basal.SqliteBasalLog
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.BasalStatusText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * ADR 0054 on the device: «Estado basal», the 14-day history and the late-dose calculation of Basal, with a synthetic
 * basal log and injected nights. The app's own basal log and Dexcom log are never opened.
 */
@RunWith(AndroidJUnit4::class)
class BasalStatusDeviceTest {
    private val zone = java.time.ZoneId.systemDefault()
    private val today = java.time.LocalDate.of(2026, 10, 12)
    /** 2026-10-12 12:00 in the zone of the device. */
    private val at = today.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    private val writer = "test/synthetic"
    @Volatile private var seeded: List<BasalEvent> = emptyList()
    private var store: SqliteBasalLog? = null

    @Before fun isolate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { SqliteClinicalProfileRepository(it, null) }
        MainActivity.dexcomPresentationReader = { LatestReadingPresentation.NoReading(NoReadingCause.NO_READING_RECORDED, null) }
        // ADR 0123: a record of zones that starts now, so no night is left out.
        org.bolusai.next.zone.PhoneZones.storeFactory = { org.bolusai.next.zone.SqlitePhoneZoneStore(it, null) }
        MainActivity.basalLogFactory = {
            store ?: SqliteBasalLog(context, null).also { log -> seeded.forEach { log.append(it) }; store = log }
        }
        MainActivity.clock = { at }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.dexcomPresentationReader = null
        MainActivity.basalLogFactory = null
        MainActivity.basalNightsReader = null
        org.bolusai.next.zone.PhoneZones.storeFactory = null
        MainActivity.basalEventIds = { UUID.randomUUID().toString() }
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
        fail("Missing basal state: $what")
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { assertTrue(requireNotNull(view(it, tag)).performClick()) }
    }

    private fun type(scenario: ActivityScenario<MainActivity>, tag: String, value: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { (requireNotNull(view(it, tag)) as EditText).setText(value) }
    }

    private fun openBasal(scenario: ActivityScenario<MainActivity>) {
        click(scenario, "tab:/menu")
        click(scenario, "link:/basal")
        await(scenario, "Basal") { view(it, "basal:form") != null && view(it, "basal:status") != null }
    }

    private fun instant(offset: Long, hour: Int) = today.plusDays(offset).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun wake(offset: Long, mgDl: String) = BasalEvent.CheckIn("w$offset", instant(offset, 7), writer, mgDl,
        instant(offset, 7), today.plusDays(offset).toString(), BasalEvent.CheckIn.SOURCE_MANUAL)

    @Test fun theStatusTheNoticeAndTheHistoryShowWhatTheLogAndTheNightsHold() {
        seeded = listOf(
            BasalEvent.Dose("d1", instant(-1, 22), writer, "18.5", instant(-1, 22), today.plusDays(-1).toString()),
            wake(-2, "140"), wake(-1, "150"), wake(0, "135"))
        val asked = mutableListOf<Pair<Long, Long>>()
        MainActivity.basalNightsReader = { now, window ->
            asked += now to window
            GlucoseChartPresentation.Series(now - window, now, listOf(GlucoseChartPoint(instant(0, 3), 92),
                GlucoseChartPoint(instant(-1, 2), 88), GlucoseChartPoint(instant(-5, 4), 61)), emptyList(), 0)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openBasal(scenario)
            scenario.onActivity { activity ->
                assertEquals("Revisa tu basal: glucosa al levantarte alta (media por encima de 130 mg/dL).",
                    text(activity, "basal:status:line:0"))
                assertEquals("Confianza: alta · 3 despertares y 2 noches de los últimos 3 días",
                    text(activity, "basal:status:line:1"))
                assertEquals(BasalStatusText.SIGNAL, text(activity, "basal:status:signal"))
                assertEquals("Días con dato: basal 1 · despertar 3 · noche 3", text(activity, "basal:timeline:counters"))
                assertTrue(text(activity, "basal:timeline:row:0").orEmpty()
                    .endsWith("sin basal · despertar 135 mg/dL · noche OK (mín. 92)"))
                assertTrue(text(activity, "basal:timeline:row:1").orEmpty()
                    .endsWith("18,5 U · despertar 150 mg/dL · noche OK (mín. 88)"))
                assertTrue(text(activity, "basal:timeline:row:5").orEmpty()
                    .endsWith("sin basal · sin despertar · noche con hipo: 1 lectura < 70 (mín. 61)"))
                assertTrue(text(activity, "basal:timeline:row:13").orEmpty().endsWith("noche sin lecturas"))
                assertNull(view(activity, "basal:timeline:row:14"))
                // As in bolus_ai: the form, the status, the chart's place, «Impacto cambios» and the 14 days.
                val content = activity.findViewById<LinearLayout>(R.id.screen_content)
                val order = listOf("basal:form", "basal:late:open", "basal:wake", "basal:status", "basal:impact",
                    "basal:timeline", "basal:history").map { content.indexOfChild(requireNotNull(view(activity, it)) { it }) }
                assertEquals(order.sorted(), order)
            }
        }
        // One read of the nights per visit, from 00:00 of the first of the 14 days.
        assertEquals(listOf(at to at - today.minusDays(13).atStartOfDay(zone).toInstant().toEpochMilli()), asked.distinct())
        assertEquals(1, asked.size)
    }

    /** ADR 0123: the phone has just changed zone; the history still shows what Dexcom holds. */
    @Test fun afterAChangeOfZoneTheStatusSaysItIsNotCalculated() {
        val other = listOf("Pacific/Kiritimati", "Pacific/Pago_Pago").first {
            java.time.ZoneId.of(it).rules.getOffset(java.time.Instant.ofEpochMilli(at)) != zone.rules.getOffset(java.time.Instant.ofEpochMilli(at))
        }
        org.bolusai.next.zone.PhoneZones.storeFactory = {
            org.bolusai.next.zone.SqlitePhoneZoneStore(it, null).apply { observe(other, instant(-10, 12)); observe(other, instant(0, 11)) }
        }
        MainActivity.basalNightsReader = { now, window -> GlucoseChartPresentation.Series(now - window, now,
            listOf(GlucoseChartPoint(instant(0, 3), 55)), emptyList(), 0) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openBasal(scenario)
            scenario.onActivity { activity ->
                assertEquals("Sin calcular por cambio de zona", text(activity, "basal:status:line:0"))
                assertEquals("Las noches pasadas en otra zona horaria y la del viaje no cuentan.", text(activity, "basal:status:line:1"))
            }
        }
    }

    @Test fun theLateDoseIsCalculatedAndFillsTheFormOnlyWhenAsked() {
        MainActivity.basalNightsReader = { now, window -> GlucoseChartPresentation.Series(now - window, now, emptyList(), emptyList(), 0) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openBasal(scenario)
            scenario.onActivity { activity ->
                assertEquals("Sin datos", text(activity, "basal:status:line:0"))
                assertNull(view(activity, "basal:late"))
            }
            click(scenario, "basal:late:open")
            await(scenario, "late form") { view(it, "basal:late") != null }
            scenario.onActivity { activity ->
                // No default time or dose.
                assertEquals("", (view(activity, "basal:late:time") as EditText).text.toString())
                assertEquals("", (view(activity, "basal:late:dose") as EditText).text.toString())
            }
            click(scenario, "basal:late:calculate")
            await(scenario, "rejected time") { text(it, "basal:late:line:0").orEmpty().startsWith("Escribe la hora habitual") }
            scenario.onActivity { assertNull(view(it, "basal:late:use")) }
            // 12:00 with a usual time of 06:00: six hours late.
            type(scenario, "basal:late:time", "06:00")
            type(scenario, "basal:late:dose", "16")
            click(scenario, "basal:late:calculate")
            await(scenario, "late dose") { text(it, "basal:late:line:0") == "13 U" }
            scenario.onActivity { activity ->
                assertTrue(text(activity, "basal:late:line:1").orEmpty().startsWith("Retraso de 6 h 0 min: 16 U menos el 18,8 %"))
                // Nothing reaches the form or the log until «Usar esta dosis».
                assertEquals("", (view(activity, "basal:form:units") as EditText).text.toString())
            }
            click(scenario, "basal:late:use")
            await(scenario, "filled form") { (view(it, "basal:form:units") as? EditText)?.text?.toString() == "13" }
            scenario.onActivity { assertNull(view(it, "basal:late")) }
            assertTrue((requireNotNull(store).read() as BasalLogRead.Available).state.doses.isEmpty())
            // Before the usual time of today nothing is calculated.
            click(scenario, "basal:late:open")
            type(scenario, "basal:late:time", "22:00")
            type(scenario, "basal:late:dose", "16")
            click(scenario, "basal:late:calculate")
            await(scenario, "no delay") { text(it, "basal:late:line:0") == "Sin ajuste que calcular" }
            scenario.onActivity { assertNull(view(it, "basal:late:use")) }
        }
    }

    /** Without the local Dexcom log the nights are unknown: no status is given and no night shows as OK. */
    @Test fun withoutTheDexcomLogTheStatusSaysWhy() {
        seeded = listOf(wake(-1, "110"), wake(0, "112"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openBasal(scenario)
            scenario.onActivity { activity ->
                assertTrue(text(activity, "basal:status:line:0").orEmpty().startsWith("No se pueden leer las noches de Dexcom"))
                assertNull(view(activity, "basal:status:line:1"))
                assertEquals("Días con dato: basal 0 · despertar 2 · noche sin leer", text(activity, "basal:timeline:counters"))
                assertTrue(view(activity, "basal:timeline:nights") != null)
                assertTrue(text(activity, "basal:timeline:row:0").orEmpty().endsWith("despertar 112 mg/dL · noche no leída"))
            }
        }
    }
}
