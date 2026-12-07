package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.mealphoto.EstimateFailure
import org.bolusai.mealphoto.EstimateProvider
import org.bolusai.mealphoto.KeyRead
import org.bolusai.mealphoto.PhotoExchange
import org.bolusai.mealphoto.PhotoSettingsRead
import org.bolusai.mealphoto.PhotoTransport
import org.bolusai.mealphoto.VolatilePhotoSettingsStore
import org.bolusai.next.mealphoto.AndroidPhotoTransport
import org.bolusai.next.mealphoto.MealPhotoGuard
import org.bolusai.next.ui.PhotoEstimateText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR 0062: Escanear and Ajustes → IA / Visión on the device, with a synthetic settings store and a transport that
 * records instead of sending. No provider, no network and no key of the installed app is reached.
 */
@RunWith(AndroidJUnit4::class)
class MealPhotoDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = VolatilePhotoSettingsStore()
    private val sent = mutableListOf<String>()

    @Before fun isolate() {
        MainActivity.profileRepositoryFactory = { org.bolusai.next.profile.SqliteClinicalProfileRepository(it, null) }
        MainActivity.photoSettingsStoreFactory = { store }
        MainActivity.photoTransportFactory = { PhotoTransport { request -> sent += request.url.text; PhotoExchange.TimedOut } }
    }

    @After fun clear() {
        MainActivity.profileRepositoryFactory = null
        MainActivity.photoSettingsStoreFactory = null
        MainActivity.photoTransportFactory = null
    }

    private companion object {
        const val KEY_A = "sk-synthetic-device-AAAA"
        const val KEY_B = "sk-synthetic-device-BBBB"
        const val MODEL = "synthetic-vision-model"
    }

    private fun launch(): ActivityScenario<MainActivity> = ActivityScenario.launch(MainActivity::class.java)

    /** The screen first; the tabs live in the navigation bar, outside the screen content. */
    private fun viewOrNull(activity: MainActivity, tag: String): View? =
        activity.findViewById<View>(R.id.screen_content).findViewWithTag(tag)
            ?: activity.findViewById<View>(R.id.bottom_navigation).findViewWithTag(tag)
    private fun view(activity: MainActivity, tag: String): View = requireNotNull(viewOrNull(activity, tag)) { tag }
    private fun text(activity: MainActivity, tag: String) = (view(activity, tag) as TextView).text.toString()

    private fun await(scenario: ActivityScenario<MainActivity>, tag: String, timeoutMs: Long = 5_000) {
        val limit = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < limit) {
            var found = false
            scenario.onActivity { found = viewOrNull(it, tag) != null }
            if (found) return
            SystemClock.sleep(50)
        }
        fail("Missing synthetic UI state: $tag")
    }

    private fun click(scenario: ActivityScenario<MainActivity>, tag: String) {
        await(scenario, tag)
        scenario.onActivity { activity ->
            (activity.findViewById<View>(R.id.bottom_navigation).findViewWithTag<View>(tag) ?: view(activity, tag)).performClick()
        }
    }

    @Test fun theGuardKeepsTheRealTransportAndTheInstalledSettingsOutOfReach() {
        assertTrue(MealPhotoGuard.active)
        MainActivity.photoSettingsStoreFactory = null
        assertTrue(MainActivity.photoSettingsStore(context) is VolatilePhotoSettingsStore)
        val refused = AndroidPhotoTransport().send(org.bolusai.mealphoto.PhotoRequest(
            org.bolusai.mealphoto.ProviderEndpoints.ANTHROPIC_MESSAGES, emptyList(), "{}"))
        assertEquals(PhotoExchange.Refused(EstimateFailure.UNREACHABLE), refused)
    }

    @Test fun scanSaysWhyNothingCanBeSentUntilAKeyIsWritten() {
        launch().use { scenario ->
            click(scenario, "tab:/scan")
            await(scenario, "photo:setup")
            scenario.onActivity { activity ->
                val setup = text(activity, "photo:setup")
                assertTrue(setup, setup.contains(EstimateFailure.NO_KEY.code) && setup.contains("Anthropic"))
                assertTrue(viewOrNull(activity, "photo:pick")!!.isEnabled)
                // ADR 0094: the camera and the note are on the screen; the camera opens only on «Hacer foto».
                assertTrue(viewOrNull(activity, "photo:take")!!.isEnabled)
                assertTrue(viewOrNull(activity, "photo:note") is EditText)
                assertTrue(viewOrNull(activity, "photo:camera:preview") == null)
                assertTrue(viewOrNull(activity, "photo:about") == null)
                assertTrue(viewOrNull(activity, "photo:send") == null)
                assertEquals(PhotoEstimateText.PEN_HINT, text(activity, "photo:pen_hint"))
            }
        }
        assertTrue(sent.isEmpty())
    }

    @Test fun keysAreSavedPerProviderNeverShownAndSurviveSwitchingProviders() {
        launch().use { scenario ->
            click(scenario, "tab:/menu")
            click(scenario, "link:/settings")
            click(scenario, "settings:VISION")
            await(scenario, "photo:settings:model")
            scenario.onActivity { activity ->
                assertEquals("claude-opus-5-5", (view(activity, "photo:settings:model") as EditText).text.toString())
                (view(activity, "photo:settings:key") as EditText).setText(KEY_A)
                view(activity, "photo:settings:save").performClick()
            }
            await(scenario, "photo:settings:saved")
            scenario.onActivity { activity ->
                assertTrue(text(activity, "photo:settings:key_state").contains("…AAAA"))
                assertEquals("", (view(activity, "photo:settings:key") as EditText).text.toString())
                view(activity, "photo:settings:provider:openai").performClick()
            }
            await(scenario, "photo:settings:key_state")
            scenario.onActivity { activity ->
                assertEquals("", (view(activity, "photo:settings:model") as EditText).text.toString())
                (view(activity, "photo:settings:model") as EditText).setText(MODEL)
                (view(activity, "photo:settings:key") as EditText).setText(KEY_B)
                view(activity, "photo:settings:save").performClick()
            }
            await(scenario, "photo:settings:saved")
            scenario.onActivity { activity ->
                view(activity, "photo:settings:provider:anthropic").performClick()
            }
            await(scenario, "photo:settings:remove_key")
            scenario.onActivity { activity ->
                assertTrue(text(activity, "photo:settings:key_state").contains("…AAAA"))
                view(activity, "photo:settings:remove_key").performClick()
            }
            await(scenario, "photo:settings:save")
            scenario.onActivity { view(it, "photo:settings:save").performClick() }
            await(scenario, "photo:settings:saved")
        }
        assertEquals(KeyRead.Absent, store.key(EstimateProvider.ANTHROPIC))
        assertEquals(KEY_B, (store.key(EstimateProvider.OPENAI) as KeyRead.Present).key.value)
        val settings = (store.read() as PhotoSettingsRead.Loaded).settings
        assertEquals(EstimateProvider.ANTHROPIC, settings.selected)
        assertEquals(MODEL, settings.entry(EstimateProvider.OPENAI).model)
        assertFalse(settings.toString().contains("sk-synthetic"))
        assertTrue(sent.isEmpty())
    }
}
