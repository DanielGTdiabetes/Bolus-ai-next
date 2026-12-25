package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalTrip
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.basal.BasalTripRead
import org.bolusai.next.basal.BasalTripText
import org.bolusai.next.basal.BasalTrips
import org.bolusai.next.basal.SqliteBasalLog
import org.bolusai.next.basal.SqliteBasalTripStore
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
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

/** ADR 0124 on the device: the form of «Voy a viajar» and its plan in Basal, with synthetic stores. */
@RunWith(AndroidJUnit4::class)
class BasalTripDeviceTest {
    private val name = "synthetic-basal-trip-screen-test.db"
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val madrid = ZoneId.of("Europe/Madrid")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(madrid).toInstant().toEpochMilli()
    private val now = at("2026-12-25T12:00")
    private var log: SqliteBasalLog? = null

    @Before fun isolate() {
        context.deleteDatabase(name)
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { SqliteClinicalProfileRepository(it, null) }
        MainActivity.dexcomPresentationReader = { LatestReadingPresentation.NoReading(NoReadingCause.NO_READING_RECORDED, null) }
        org.bolusai.next.zone.PhoneZones.storeFactory = { org.bolusai.next.zone.SqlitePhoneZoneStore(it, null) }
        MainActivity.basalLogFactory = {
            log ?: SqliteBasalLog(context, null).also {
                it.append(BasalEvent.Dose("d1", at("2026-12-24T22:00"), "test/synthetic", "20", at("2026-12-24T22:00"), "2026-12-24"))
                log = it
            }
        }
        BasalTrips.storeFactory = { SqliteBasalTripStore(it, name) }
        MainActivity.clock = { now }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.dexcomPresentationReader = null
        MainActivity.basalLogFactory = null
        org.bolusai.next.zone.PhoneZones.storeFactory = null
        BasalTrips.storeFactory = null
        MainActivity.clock = { System.currentTimeMillis() }
        context.deleteDatabase(name)
    }

    private fun view(activity: MainActivity, tag: String): View? = activity.findViewById<View>(R.id.app_shell).findViewWithTag(tag)
    private fun text(activity: MainActivity, tag: String): String? = (view(activity, tag) as? TextView)?.text?.toString()

    private fun await(scenario: ActivityScenario<MainActivity>, tag: String) {
        val until = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < until) {
            var found = false
            scenario.onActivity { found = view(it, tag) != null }
            if (found) return
            SystemClock.sleep(25)
        }
        fail("Missing $tag")
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag)
        scenario.onActivity { assertTrue(requireNotNull(view(it, tag)).performClick()) }
    }

    private fun type(scenario: ActivityScenario<MainActivity>, tag: String, value: String) {
        await(scenario, tag)
        scenario.onActivity { (requireNotNull(view(it, tag)) as EditText).setText(value) }
    }

    @Test fun theTripIsTypedSavedAndShownWithoutNotingADose() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click(scenario, "tab:/menu")
            click(scenario, "link:/basal")
            click(scenario, "basal:trip:open")
            await(scenario, "basal:trip:units")
            scenario.onActivity {
                assertEquals("20", text(it, "basal:trip:units"))
                assertEquals("", text(it, "basal:trip:departure"))
            }
            type(scenario, "basal:trip:home", "madrid")
            click(scenario, "basal:trip:home:Europe/Madrid")
            type(scenario, "basal:trip:destination", "nueva york")
            type(scenario, "basal:trip:departure", "26/12/2026 10:00")
            type(scenario, "basal:trip:hour", "22:00")
            // A name that was not chosen from the list is no city.
            click(scenario, "basal:trip:save")
            await(scenario, "basal:trip:rejected")
            click(scenario, "basal:trip:destination:America/New_York")
            click(scenario, "basal:trip:save")
            await(scenario, "basal:trip:way:0:2")
            scenario.onActivity {
                assertEquals("Mañana 22:00, hora de Madrid: 10 U", text(it, "basal:trip:way:0:0"))
                assertEquals("16:00 en Nueva York", text(it, "basal:trip:way:0:0:other"))
                assertEquals("Mañana 22:00, hora de Nueva York: 10 U", text(it, "basal:trip:way:0:1"))
                assertEquals(BasalTripText.NOTHING_NOTED, text(it, "basal:trip:nothing_noted"))
                assertNull(view(it, "basal:trip:open"))
                assertEquals(1, (requireNotNull(log).read() as BasalLogRead.Available).state.doses.size)
            }
            assertEquals(BasalTripRead.Available(BasalTrip("Europe/Madrid", "America/New_York", at("2026-12-26T10:00"), null, "20", 1_320)),
                SqliteBasalTripStore(context, name).use { it.read() })
            click(scenario, "basal:trip:change")
            await(scenario, "basal:trip:save")
            scenario.onActivity { assertEquals("26/12/2026 10:00", text(it, "basal:trip:departure")) }
        }
    }
}
