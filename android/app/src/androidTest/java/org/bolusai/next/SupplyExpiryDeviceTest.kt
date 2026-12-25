package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.supplies.SqliteSupplyStore
import org.bolusai.supplies.ExpiryDeclaration
import org.bolusai.supplies.ExpiryItem
import org.bolusai.supplies.SupplyItem
import org.bolusai.supplies.SupplyRead
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/** ADR 0118 on the device: what expires, inside the form of Suministros. In-memory synthetic data; no alarm, no notice. */
@RunWith(AndroidJUnit4::class)
class SupplyExpiryDeviceTest {
    /** 2026-10-12 08:30 UTC. */
    private val at = 1_791_793_800_000L
    private val today: LocalDate = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
    private val day = DateTimeFormatter.ofPattern("dd/MM/uuuu")
    private var supplies: SqliteSupplyStore? = null

    @Before fun isolate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { SqliteClinicalProfileRepository(it, null) }
        MainActivity.supplyStoreFactory = { supplies ?: SqliteSupplyStore(context, null).also { supplies = it } }
        MainActivity.clock = { at }
    }

    @After fun clear() {
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.supplyStoreFactory = null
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

    private fun state() = (requireNotNull(supplies).read() as SupplyRead.Available).state

    @Test fun oneGuardarStoresTheDatesAndANewPenTakesOnePress() {
        val rapid = "supplies:supplies_rapid_pen_1"
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click(scenario, "tab:/menu")
            click(scenario, "link:/supplies")
            await(scenario, "expiry") { view(it, "supplies:expiry:opened") != null }
            scenario.onActivity { activity ->
                for (item in ExpiryItem.entries) assertEquals("Sin anotar", text(activity, "supplies:${item.key}:status"))
                // Nothing is filled by itself.
                assertEquals("", text(activity, "$rapid:lasts"))
                assertNull(view(activity, "supplies:supplies_glucagon:lasts:offer"))
            }
            type(scenario, "supplies:supplies_needles:quantity", "7")
            click(scenario, "$rapid:toggle")
            type(scenario, "$rapid:label", "Azul")
            type(scenario, "$rapid:opened", day.format(today.minusDays(30)))
            // The leaflet fills the field and stores nothing.
            click(scenario, "$rapid:lasts:offer")
            scenario.onActivity { assertEquals("28", text(it, "$rapid:lasts")) }
            assertTrue(state().expiry.events.isEmpty())
            type(scenario, "supplies:supplies_glucagon:expires", "31/02/2027")
            click(scenario, "supplies:save")
            await(scenario, "rejected") { text(it, "supplies:rejected").orEmpty().startsWith("Glucagón: ") }
            assertTrue(state().expiry.events.isEmpty() && state().events.isEmpty())

            type(scenario, "supplies:supplies_glucagon:expires", day.format(today.plusDays(10)))
            click(scenario, "supplies:save")
            await(scenario, "saved") { view(it, "supplies:saved") != null }
            val expired = today.minusDays(2)
            scenario.onActivity {
                assertEquals("Caducó el ${DateTimeFormatter.ofPattern("dd/MM").format(expired)}", text(it, "$rapid:status"))
                assertEquals("Quedan 10 días", text(it, "supplies:supplies_glucagon:status"))
                assertEquals("Sin anotar", text(it, "supplies:supplies_rapid_pen_2:status"))
            }
            assertEquals(7, state().stock(SupplyItem.NEEDLES).quantity)

            click(scenario, "$rapid:new")
            await(scenario, "new pen") { view(it, "$rapid:new:saved") != null }
            scenario.onActivity { assertTrue(text(it, "$rapid:status").orEmpty().startsWith("Quedan 28 días")) }
            assertEquals(ExpiryDeclaration("Azul", today.toString(), 28), state().expiry.of(ExpiryItem.RAPID_PEN_1))
            assertEquals(3, state().expiry.events.size)
        }
    }
}
