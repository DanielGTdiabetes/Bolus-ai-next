package org.bolusai.next

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalReminderTime
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.injection.InsulinKind
import org.bolusai.injection.SiteLogRead
import org.bolusai.next.basal.ReminderRead
import org.bolusai.next.basal.SqliteBasalLog
import org.bolusai.next.basal.SqliteBasalReminderStore
import org.bolusai.next.injection.SqliteInjectionSiteLog
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.supplies.SqliteSupplyStore
import org.bolusai.next.ui.BodyMapGeometry
import org.bolusai.next.ui.BodyMapView
import org.bolusai.supplies.SupplyItem
import org.bolusai.supplies.SupplyRead
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * ADR 0050, 0051 and 0052 on the device: the body map with bolus_ai's pictures, Suministros as a form, and Basal noting
 * the site and one needle with its dose, with the reminder time saved by its own «Guardar». In-memory synthetic
 * databases only; no real alarm or notice.
 */
@RunWith(AndroidJUnit4::class)
class RotationSuppliesDeviceTest {
    /** 2026-10-12 08:30 UTC. */
    private val at = 1_791_793_800_000L
    private var sites: SqliteInjectionSiteLog? = null
    private var supplies: SqliteSupplyStore? = null
    private var reminder: SqliteBasalReminderStore? = null
    private var basal: SqliteBasalLog? = null

    @Before fun isolate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { SqliteClinicalProfileRepository(it, null) }
        MainActivity.dexcomPresentationReader = { LatestReadingPresentation.NoReading(NoReadingCause.NO_READING_RECORDED, null) }
        MainActivity.basalLogFactory = { basal ?: SqliteBasalLog(context, null).also { basal = it } }
        MainActivity.siteLogFactory = { sites ?: SqliteInjectionSiteLog(context, null).also { sites = it } }
        MainActivity.supplyStoreFactory = { supplies ?: SqliteSupplyStore(context, null).also { supplies = it } }
        MainActivity.reminderStoreFactory = { reminder ?: SqliteBasalReminderStore(context, null).also { reminder = it } }
        MainActivity.clock = { at }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.dexcomPresentationReader = null
        MainActivity.basalLogFactory = null
        MainActivity.siteLogFactory = null
        MainActivity.supplyStoreFactory = null
        MainActivity.reminderStoreFactory = null
        MainActivity.siteEventIds = { UUID.randomUUID().toString() }
        MainActivity.supplyEventIds = { UUID.randomUUID().toString() }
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
        fail("Missing state: $what")
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { activity ->
            val target = requireNotNull(view(activity, tag))
            target.parent.requestChildFocus(target, target)
            assertTrue(target.performClick())
        }
    }

    private fun type(scenario: ActivityScenario<MainActivity>, tag: String, value: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { (requireNotNull(view(it, tag)) as EditText).setText(value) }
    }

    /** Touches the drawn point [siteId] of the basal map tagged [tag], where the geometry places it on the picture. */
    private fun touch(scenario: ActivityScenario<MainActivity>, tag: String, siteId: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { activity ->
            val picture = requireNotNull(view(activity, tag)) as BodyMapView
            assertTrue(picture.width > 0 && picture.height > 0)
            val spot = BodyMapGeometry.spots(InsulinKind.BASAL).single { it.siteId == siteId }
            val side = picture.height.toFloat()
            val x = (picture.width - side) / 2f + spot.x * side
            val y = spot.y * side
            val time = SystemClock.uptimeMillis()
            picture.dispatchTouchEvent(MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, y, 0))
            picture.dispatchTouchEvent(MotionEvent.obtain(time, time + 50, MotionEvent.ACTION_UP, x, y, 0))
        }
    }

    private fun open(scenario: ActivityScenario<MainActivity>, tab: String, link: String) {
        click(scenario, "tab:$tab")
        click(scenario, "link:$link")
    }

    @Test fun bodyMapShowsThePicturesAndATouchOnAPointMarksIt() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            open(scenario, "/menu", "/bodymap")
            await(scenario, "map") { view(it, "bodymap:rapid:next") != null && view(it, "bodymap:basal:point:picture") != null }
            scenario.onActivity {
                assertEquals("Siguiente sugerido: Abdomen Izquierdo (Arriba) - Punto 1", text(it, "bodymap:rapid:next"))
                assertEquals("Último: sin punto anotado", text(it, "bodymap:basal:last"))
            }
            // ADR 0103: without a screen reader the points are only on the drawing, and there is no history list.
            scenario.onActivity {
                assertEquals(null, view(it, "bodymap:basal:point:leg_right:1"))
                assertEquals(null, view(it, "bodymap:basal:history"))
            }
            // A touch on the drawn right thigh point chooses it, where the geometry places it on the picture.
            touch(scenario, "bodymap:basal:point:picture", "leg_right:1")
            click(scenario, "bodymap:basal:save")
            await(scenario, "saved") { view(it, "bodymap:basal:saved") != null }
            scenario.onActivity {
                assertTrue(text(it, "bodymap:basal:last").orEmpty().startsWith("Último: Muslo Derecho · "))
                assertEquals("Siguiente sugerido: Glúteo Izquierdo", text(it, "bodymap:basal:next"))
            }
            val state = (requireNotNull(sites).read() as SiteLogRead.Available).state
            assertEquals("leg_right:1", state.last(InsulinKind.BASAL)?.siteId)
            assertEquals(null, state.last(InsulinKind.BASAL)?.doseEventId)
        }
    }

    @Test fun suppliesIsAFormAndBasalTakesItsSiteAndOneNeedle() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            open(scenario, "/menu", "/supplies")
            await(scenario, "supplies") { view(it, "supplies:supplies_needles:quantity") != null }
            scenario.onActivity { assertEquals("Agujas: Sin contar · sin aviso", text(it, "supplies:supplies_needles:status")) }
            type(scenario, "supplies:supplies_needles:quantity", "3")
            type(scenario, "supplies:supplies_needles:threshold", "3")
            click(scenario, "supplies:save")
            await(scenario, "supplies saved") { view(it, "supplies:saved") != null }
            scenario.onActivity {
                assertEquals("Agujas: 3 · aviso con menos de 3", text(it, "supplies:supplies_needles:status"))
            }

            open(scenario, "/menu", "/basal")
            await(scenario, "basal") { view(it, "basal:form") != null && view(it, "basal:site:fold") != null }
            // ADR 0056: the map starts open with the point that is due; the user picks the left glute instead.
            await(scenario, "due point") { view(it, "basal:site:due") != null }
            touch(scenario, "basal:site:picture", "glute_left:1")
            type(scenario, "basal:form:units", "14")
            click(scenario, "basal:form:save")
            await(scenario, "basal saved") { view(it, "basal:form:saved") != null }
            val dose = ((requireNotNull(basal).read() as BasalLogRead.Available).state.doses.single())
            val site = (requireNotNull(sites).read() as SiteLogRead.Available).state.last(InsulinKind.BASAL)
            assertEquals("glute_left:1", site?.siteId)
            assertEquals(dose.eventId, site?.doseEventId)
            val stock = (requireNotNull(supplies).read() as SupplyRead.Available).state.stock(SupplyItem.NEEDLES)
            assertEquals(2, stock.quantity)
            assertTrue(stock.low)

            // The reminder: a time typed and one «Guardar».
            type(scenario, "reminder:time", "21:30")
            click(scenario, "reminder:save")
            await(scenario, "reminder saved") { view(it, "reminder:saved") != null }
            assertEquals(ReminderRead.Available(BasalReminderTime(21 * 60 + 30)), requireNotNull(reminder).read())
            scenario.onActivity { assertEquals("Aviso diario a las 21:30", text(it, "reminder:state")) }
        }
    }
}
