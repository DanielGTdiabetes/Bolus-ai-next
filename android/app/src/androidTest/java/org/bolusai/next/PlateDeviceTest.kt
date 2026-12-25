package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseOrigin
import org.bolusai.meals.MealFoodInput
import org.bolusai.meals.MealFoods
import org.bolusai.next.doses.SqliteDoseLedger
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.plate.SqlitePlateStore
import org.bolusai.next.scale.ScaleRadio
import org.bolusai.plate.PlateEntry
import org.bolusai.plate.PlateEvent
import org.bolusai.plate.PlateOrigin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0121: «Mi plato» on isolated in-memory databases, with a radio that is only a recorder. */
@RunWith(AndroidJUnit4::class)
class PlateDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private class Radio : ScaleRadio {
        var refusal: String? = null
        var events: ScaleRadio.Events? = null
        val sent = mutableListOf<String>()
        override fun start(events: ScaleRadio.Events): String? = refusal.also { if (it == null) this.events = events }
        override fun stop() { events = null }
        override fun send(command: String) { sent += command }
    }

    private val radio = Radio()
    private var seed = emptyList<PlateEvent>()
    private var doses = emptyList<DoseEvent>()

    @Before fun isolate() {
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { org.bolusai.next.profile.SqliteClinicalProfileRepository(it, null) }
        MainActivity.scaleRadioFactory = { radio }
        MainActivity.plateStoreFactory = { context -> SqlitePlateStore(context, null).also { it.append(seed) } }
        MainActivity.doseLedgerFactory = { context -> SqliteDoseLedger(context, null).also { ledger -> doses.forEach { ledger.append(it) } } }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.scaleRadioFactory = null
        MainActivity.plateStoreFactory = null
        MainActivity.doseLedgerFactory = null
    }

    private fun launch(): ActivityScenario<MainActivity> = ActivityScenario.launch(MainActivity::class.java).also { scenario ->
        scenario.onActivity { activity ->
            activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (android.os.Build.VERSION.SDK_INT >= 27) { activity.setShowWhenLocked(true); activity.setTurnScreenOn(true) }
        }
        instrumentation.waitForIdleSync()
    }

    private fun find(activity: MainActivity, tag: String): View? = activity.findViewById<View>(R.id.app_shell).findViewWithTag(tag)

    private fun await(scenario: ActivityScenario<MainActivity>, tag: String, text: String? = null) {
        val limit = SystemClock.uptimeMillis() + 8_000
        var seen: String? = null
        while (SystemClock.uptimeMillis() < limit) {
            instrumentation.waitForIdleSync()
            var found = false
            scenario.onActivity { activity ->
                val view = find(activity, tag)
                seen = (view as? TextView)?.text?.toString()
                found = view != null && view.isVisible && (text == null || seen == text)
            }
            if (found) return
            SystemClock.sleep(25)
        }
        fail("Missing $tag ${text ?: ""}, saw '$seen'")
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag)
        scenario.onActivity { activity ->
            val view = requireNotNull(find(activity, tag))
            assertTrue("Disabled $tag", view.isEnabled)
            assertTrue(view.performClick())
        }
        instrumentation.waitForIdleSync()
    }

    private fun type(scenario: ActivityScenario<MainActivity>, tag: String, text: String) {
        await(scenario, tag)
        scenario.onActivity { (requireNotNull(find(it, tag)) as EditText).setText(text) }
        instrumentation.waitForIdleSync()
    }

    private fun scale(scenario: ActivityScenario<MainActivity>, event: ScaleRadio.Events.() -> Unit) {
        scenario.onActivity { requireNotNull(radio.events).event() }
        instrumentation.waitForIdleSync()
    }

    private fun weight(grams: Int) = byteArrayOf(6, 0, 0, 0, (grams shr 8).toByte(), (grams and 0xFF).toByte())

    private fun total(grams: String) = context.getString(R.string.foods_plate_total, grams)

    private fun hand(id: String, name: String, carbs: String) = PlateEvent.Added(PlateEntry(id, 1_000, PlateOrigin.HAND,
        (MealFoods.read(name, "", carbs, "", "", "") as MealFoodInput.Valid).food))

    private fun addByHand(scenario: ActivityScenario<MainActivity>, prefix: String, name: String, carbs: String) {
        click(scenario, "$prefix:hand")
        type(scenario, "$prefix:hand:name", name)
        type(scenario, "$prefix:hand:carbs", carbs)
        click(scenario, "$prefix:hand:add")
    }

    /** The bowl stays on the scale: choose, see the weight, add; the scale is tared and the search is empty. */
    @Test fun ingredientsAreWeighedOneAfterAnotherWithoutLeavingAlimentos() {
        launch().use { scenario ->
            click(scenario, "tab:/scan")
            click(scenario, "scale:connect")
            scale(scenario) { found("PROZIS"); ready(); commandAccepted("st") }
            click(scenario, "tab:/")
            click(scenario, "link:/food-db")
            type(scenario, "foods:search", "cerveza sin")
            click(scenario, "foods:item:Cerveza sin alcohol")
            scale(scenario) { payload(weight(330)) }
            await(scenario, "foods:grams", "330")
            click(scenario, "foods:add")
            // 4.0 g per 100 g: 13.2 g.
            await(scenario, "foods:plate:total", total("13.2"))
            await(scenario, "foods:search", "")
            assertEquals("st", radio.sent.last())
            scale(scenario) { commandAccepted("st") }
            type(scenario, "foods:search", "cerveza sin")
            click(scenario, "foods:item:Cerveza sin alcohol")
            scale(scenario) { payload(weight(200)) }
            await(scenario, "foods:grams", "200")
            click(scenario, "foods:add")
            await(scenario, "foods:plate:total", total("21.2"))
            // The grams of an entry are corrected in place.
            click(scenario, "foods:plate:edit:1")
            type(scenario, "foods:plate:amount", "100")
            click(scenario, "foods:plate:amount:save")
            await(scenario, "foods:plate:total", total("17.2"))
            click(scenario, "foods:plate:remove:1")
            await(scenario, "foods:plate:total", total("13.2"))
        }
    }

    @Test fun thePlateIsOneMealInBoloAndADessertAddedBeforeTheDoseTakesItOut() {
        seed = listOf(hand("f1", "Pasta", "70"))
        launch().use { scenario ->
            click(scenario, "tab:/scan")
            await(scenario, "plate:total", total("70"))
            click(scenario, "plate:use")
            await(scenario, "selection:name")
            scenario.onActivity { assertEquals("/bolus", it.findViewById<TextView>(R.id.screen_title).tag) }
            click(scenario, "tab:/scan")
            addByHand(scenario, "plate", "Helado", "24")
            await(scenario, "plate:total", total("94"))
            click(scenario, "tab:/bolus")
            await(scenario, "plate:offer:use")
            scenario.onActivity { assertNull(find(it, "selection:name")) }
            click(scenario, "plate:offer:use")
            await(scenario, "selection:name")
        }
    }

    /** The safety rule: food whose dose is noted never comes back; a dessert is a plate with only the dessert. */
    @Test fun aDessertAfterTheDoseIsOnlyTheDessert() {
        seed = listOf(hand("f1", "Pasta", "70"), PlateEvent.Used(2_000, "f1", 1), PlateEvent.Dosing(3_000, "f1", "d1", listOf("f1")))
        doses = listOf(DoseEvent.TrackingStarted("start", 500, "test"),
            DoseEvent.Dose("d1", 3_000, "test", "5", DoseOrigin.USER_NOTE, null))
        launch().use { scenario ->
            click(scenario, "tab:/scan")
            await(scenario, "plate:empty")
            scenario.onActivity { assertNull(find(it, "plate:use")) }
            addByHand(scenario, "plate", "Helado", "24")
            await(scenario, "plate:total", total("24"))
        }
    }
}
