package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.scale.ScaleRadio
import org.bolusai.next.ui.ScaleText
import org.bolusai.scale.ScaleCodes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR 0075: «Báscula» with a radio that is only a recorder, on isolated in-memory databases. No Bluetooth is used and
 * no permission is asked; the real scale is checked by hand (docs/validation).
 */
@RunWith(AndroidJUnit4::class)
class ScaleDeviceTest {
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

    @Before fun isolate() {
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { org.bolusai.next.profile.SqliteClinicalProfileRepository(it, null) }
        MainActivity.scaleRadioFactory = { radio }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.scaleRadioFactory = null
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

    private fun connect(scenario: ActivityScenario<MainActivity>) {
        click(scenario, "tab:/")
        click(scenario, "link:/scale")
        await(scenario, "scale:status", "Desconectada")
        scenario.onActivity {
            listOf("scale:tare", "scale:use", "scale:permissions", "scale:detail", "scale:notice")
                .forEach { tag -> assertEquals(tag, View.GONE, requireNotNull(find(it, tag)).visibility) }
        }
        click(scenario, "scale:connect")
        await(scenario, "scale:status", "Buscando la báscula…")
        scale(scenario) { found("PROZIS Bit Scale") }
        await(scenario, "scale:status", "Conectando con PROZIS Bit Scale…")
        scale(scenario) { ready() }
        await(scenario, "scale:status", "Conectada · PROZIS Bit Scale")
        // bolus_ai tares on connecting and then starts the stream.
        assertEquals(listOf("st", "gwc"), radio.sent)
        await(scenario, "scale:weight", "-- g")
        scale(scenario) { commandAccepted("st") }
        await(scenario, "scale:weight", "0 g")
        scenario.onActivity { assertTrue(!requireNotNull(find(it, "scale:use")).isEnabled) }
    }

    @Test fun aWeighedFoodBecomesItsCarbohydratesInAlimentos() {
        launch().use { scenario ->
            connect(scenario)
            scale(scenario) { payload(weight(162)) }
            await(scenario, "scale:weight", "162 g")
            await(scenario, "scale:battery", "Batería de la báscula: 0 %")
            click(scenario, "scale:tare")
            assertEquals(listOf("st", "gwc", "st"), radio.sent)
            click(scenario, "scale:use")
            scenario.onActivity { assertEquals("/food-db", it.findViewById<TextView>(R.id.screen_title).tag) }
            await(scenario, "foods:scale_weight", context.getString(R.string.foods_scale_weight, "162"))
            type(scenario, "foods:search", "cerveza sin")
            click(scenario, "foods:item:Cerveza sin alcohol")
            // 4.0 g HC per 100 g (bolus_ai's catalog): 162 g -> 6.5 g and 0.6 raciones.
            await(scenario, "foods:grams", "162")
            await(scenario, "foods:portion", context.getString(R.string.foods_portion, "6.5", "0.6"))
            // The next ingredient is weighed without leaving Alimentos.
            scale(scenario) { payload(weight(200)) }
            click(scenario, "foods:use_scale")
            await(scenario, "foods:grams", "200")
            click(scenario, "foods:add")
            await(scenario, "foods:plate:total", context.getString(R.string.foods_plate_total, "8"))
            scenario.onActivity { assertNull(find(it, "foods:scale_weight")) }
        }
    }

    // Owner's decision of 2026-12-05: a weight is never offered as Bolo's carbohydrates.
    @Test fun aWeightIsNotOfferedAsCarbohydrates() {
        launch().use { scenario ->
            connect(scenario)
            scale(scenario) { payload(weight(35)) }
            await(scenario, "scale:weight", "35 g")
            scenario.onActivity { assertNull(find(it, "scale:use_as_carbs")) }
        }
    }

    @Test fun aSearchThatCannotStartAndALostScaleShowTheirCause() {
        launch().use { scenario ->
            radio.refusal = ScaleCodes.BLUETOOTH_OFF
            click(scenario, "tab:/")
            click(scenario, "link:/scale")
            click(scenario, "scale:connect")
            await(scenario, "scale:notice", ScaleText.cause(ScaleCodes.BLUETOOTH_OFF))
            await(scenario, "scale:status", "Desconectada")
            radio.refusal = null
            click(scenario, "scale:connect")
            scale(scenario) { found("PROZIS"); ready(); payload(weight(162)) }
            await(scenario, "scale:weight", "162 g")
            scale(scenario) { stopped(ScaleCodes.DISCONNECTED) }
            await(scenario, "scale:notice", ScaleText.cause(ScaleCodes.DISCONNECTED))
            await(scenario, "scale:weight", "-- g")
            scenario.onActivity { assertEquals(View.GONE, requireNotNull(find(it, "scale:use")).visibility) }
        }
    }

    @Test fun escanearCarriesTheScale() {
        launch().use { scenario ->
            click(scenario, "tab:/scan")
            await(scenario, "scale:status", "Desconectada")
            click(scenario, "scale:connect")
            scale(scenario) { found("PROZIS"); ready(); payload(weight(162)) }
            await(scenario, "scale:weight", "162 g")
        }
    }
}
