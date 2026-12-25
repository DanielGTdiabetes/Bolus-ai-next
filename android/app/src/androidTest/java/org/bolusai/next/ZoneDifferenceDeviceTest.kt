package org.bolusai.next

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.ui.ClinicalProfileModel
import org.bolusai.next.zone.ZoneNotices
import org.bolusai.profile.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.TimeZone
import java.util.UUID

/**
 * ADR 0120 on the Pixel: the line of Bolo and of Ajustes → Cálculo with the phone in another zone, the button that fills
 * the field in and the usual «Guardar». The zone is changed only inside the test process; the settings are synthetic and
 * in memory. The notice is closed to instrumentation, so none is shown.
 */
@RunWith(AndroidJUnit4::class)
class ZoneDifferenceDeviceTest {
    /** 2026-10-12T08:30:00Z: 10:30 in Europe/Madrid, 09:30 in Atlantic/Canary. */
    private val at = 1_791_793_800_000L
    private val line = "El móvil está en Atlantic/Canary, 09:30. Los tramos siguen la hora de Europe/Madrid, 10:30."
    private val phoneZone: TimeZone = TimeZone.getDefault()

    @Before fun isolate() {
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { context ->
            SqliteClinicalProfileRepository(context, null).also { repository ->
                fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))
                val content = ProfileContent(ProfileCatalog.CURRENT_SCHEMA, Setting.Declared(GlucoseUnit.MG_DL),
                    Setting.Declared(ProfileTimeZone("Europe/Madrid")), listOf(
                        ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
                        ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
                        ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))))
                assertTrue(repository.save(ProfileWrite(0, content, ProfileOrigin.MANUAL, null), at - 1_000,
                    "test/synthetic") is ProfileSave.Saved)
                val profiles = ClinicalProfiles(repository, ProfileClock { at }, "test/synthetic", TimeZoneRules { true })
                val state = profiles.readState() as ProfileGateState.Evaluated
                assertTrue(profiles.record(profiles.confirmRequest(state, OperationId(UUID.randomUUID().toString())))
                    is ConfirmationOutcome.Recorded)
            }
        }
        MainActivity.clock = { at }
    }

    @After fun clear() {
        TimeZone.setDefault(phoneZone)
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.clock = { System.currentTimeMillis() }
    }

    private fun view(activity: MainActivity, tag: String): View? =
        activity.findViewById<View>(R.id.app_shell).findViewWithTag(tag)

    private fun await(scenario: ActivityScenario<MainActivity>, what: String, check: (MainActivity) -> Boolean) {
        val until = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < until) {
            var done = false
            scenario.onActivity { done = check(it) }
            if (done) return
            SystemClock.sleep(25)
        }
        fail("Missing time zone UI state: $what")
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag) { view(it, tag) != null }
        scenario.onActivity { assertTrue(requireNotNull(view(it, tag)).performClick()) }
    }

    private fun savedZone(activity: MainActivity): Setting<ProfileTimeZone>? =
        (ViewModelProvider(activity)[ClinicalProfileModel::class.java].gate as? ProfileGateState.Evaluated)
            ?.latest?.content?.timeZone

    private fun openBolus(scenario: ActivityScenario<MainActivity>) {
        click(scenario, "tab:/bolus")
        await(scenario, "synthetic settings read") { savedZone(it) != null && view(it, "test_calc:run") != null }
    }

    @Test fun theLineOfBoloOpensTheZoneAndSavingThePhonesOneRemovesIt() {
        TimeZone.setDefault(TimeZone.getTimeZone("Atlantic/Canary"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openBolus(scenario)
            await(scenario, "line of Bolo") { (view(it, "test_calc:zone_difference") as? TextView)?.text?.toString() == line }
            // It is in view with the row of the hour folded, and says what a typed hour does.
            click(scenario, "test_calc:meal_time:other")
            await(scenario, "line with a typed hour") {
                (view(it, "test_calc:zone_difference") as? TextView)?.text?.startsWith("$line La hora de la comida") == true
            }
            click(scenario, "test_calc:zone_difference")
            await(scenario, "zone field of Ajustes in view") {
                val field = view(it, "profile:time_zone")
                field != null && field.getGlobalVisibleRect(android.graphics.Rect())
            }
            scenario.onActivity {
                assertEquals(line, (view(it, "profile:zone_difference") as TextView).text.toString())
                assertTrue(requireNotNull(view(it, "profile:zone_difference")).isVisible)
                // Nothing changes by itself: the field keeps the saved zone.
                assertEquals("Europe/Madrid", (view(it, "profile:time_zone") as EditText).text.toString())
                assertEquals(it.getString(R.string.profile_device_zone, "Atlantic/Canary"),
                    (view(it, "profile:device_zone") as TextView).text.toString())
            }
            click(scenario, "profile:device_zone")
            scenario.onActivity {
                assertEquals("Atlantic/Canary", (view(it, "profile:time_zone") as EditText).text.toString())
                assertFalse(requireNotNull(view(it, "profile:device_zone")).isVisible)
                // Until «Guardar» the segments still follow the saved zone, and the line says so.
                assertEquals(Setting.Declared(ProfileTimeZone("Europe/Madrid")), savedZone(it))
                assertTrue(requireNotNull(view(it, "profile:zone_difference")).isVisible)
            }
            click(scenario, "profile:save")
            await(scenario, "zone saved") {
                savedZone(it) == Setting.Declared(ProfileTimeZone("Atlantic/Canary")) &&
                    view(it, "profile:zone_difference")?.isVisible == false
            }
            click(scenario, "tab:/bolus")
            await(scenario, "Bolo without the line") {
                view(it, "test_calc:run") != null && view(it, "test_calc:zone_difference") == null
            }
        }
    }

    @Test fun aZoneWithTheSameHourSaysNothing() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Paris"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openBolus(scenario)
            scenario.onActivity { assertNull(view(it, "test_calc:zone_difference")) }
        }
    }

    @Test fun theNoticeOpensTheZoneOfAjustes() {
        TimeZone.setDefault(TimeZone.getTimeZone("Atlantic/Canary"))
        val intent = Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java)
            .setAction(ZoneNotices.ACTION_OPEN)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            await(scenario, "zone field of Ajustes in view, once the settings are read") {
                val field = view(it, "profile:time_zone")
                field != null && field.getGlobalVisibleRect(android.graphics.Rect()) &&
                    view(it, "profile:zone_difference")?.isVisible == true
            }
        }
    }
}
