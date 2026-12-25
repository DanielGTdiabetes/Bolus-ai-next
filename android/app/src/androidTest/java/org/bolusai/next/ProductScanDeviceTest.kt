package org.bolusai.next

import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.products.LumaFrame
import org.bolusai.next.products.ProductGuard
import org.bolusai.next.products.ProductHttpTransport
import org.bolusai.next.products.SavedProduct
import org.bolusai.next.products.SavedProductRead
import org.bolusai.next.products.ProductSource
import org.bolusai.next.products.SqliteProductStore
import org.bolusai.next.ui.ProductScanText
import org.bolusai.products.CodeRead
import org.bolusai.products.Nutrient
import org.bolusai.products.ProductBasis
import org.bolusai.products.ProductCauses
import org.bolusai.products.ProductCodes
import org.bolusai.products.ProductExchange
import org.bolusai.products.ProductTransport
import org.bolusai.products.ProductValues
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR 0117: «Código de barras» of Escanear with a synthetic answer and synthetic frames, on isolated databases. Open
 * Food Facts is never asked and the camera is never opened; reading a real package is checked by hand.
 */
@RunWith(AndroidJUnit4::class)
class ProductScanDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val name = "synthetic-products-test.db"
    private val number = "3017620422003"
    private val code = (ProductCodes.typed(number) as CodeRead.Valid).code
    @Volatile private var exchange: ProductExchange = ProductExchange.Answered(200, """{"code":"3017620422003","product":{
        "product_name":"Crema sintética","nutrition_data_per":"100g","nutriments":{"carbohydrates_100g":57.5,
        "carbohydrates_unit":"g","fat_100g":30.9,"fat_unit":"g","proteins_100g":6.3,"proteins_unit":"g"}}}""")

    @Before fun isolate() {
        context.deleteDatabase(name)
        MainActivity.mealRepositoryFactory = { SqliteMealRepository(it, null) }
        MainActivity.profileRepositoryFactory = { org.bolusai.next.profile.SqliteClinicalProfileRepository(it, null) }
        MainActivity.productStoreFactory = { SqliteProductStore(it, null) }
        MainActivity.productTransportFactory = { ProductTransport { exchange } }
    }

    @After fun clear() {
        context.deleteDatabase(name)
        MainActivity.mealRepositoryFactory = null
        MainActivity.profileRepositoryFactory = null
        MainActivity.productStoreFactory = null
        MainActivity.productTransportFactory = null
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

    @Test fun aTypedCodeFillsTheLabelAndItsPortionGoesToThePlateAndToBolo() {
        launch().use { scenario ->
            click(scenario, "tab:/scan")
            type(scenario, "product:number", number)
            click(scenario, "product:search")
            await(scenario, "product:carbs", "57.5")
            await(scenario, "product:fiber", "")
            await(scenario, "product:source", ProductScanText.SOURCE)
            click(scenario, "product:add")
            await(scenario, "product:error", ProductScanText.AMOUNT_MISSING)
            type(scenario, "product:amount", "40")
            click(scenario, "product:add")
            await(scenario, "plate:total", context.getString(R.string.foods_plate_total, "23"))
            // The same code again answers with what was used, without asking.
            exchange = ProductExchange.Failed(ProductCauses.OFFLINE)
            type(scenario, "product:number", number)
            click(scenario, "product:search")
            await(scenario, "product:saved")
            type(scenario, "product:amount", "20")
            click(scenario, "product:use_in_bolus")
            await(scenario, "selection:name")
            scenario.onActivity { assertEquals("/bolus", it.findViewById<TextView>(R.id.screen_title).tag) }
        }
    }

    @Test fun aScannedCodeIsReadFromTheFrames() {
        val bars = MultiFormatWriter().encode(number, BarcodeFormat.EAN_13, 420, 160)
        val frame = LumaFrame(ByteArray(bars.width * bars.height) { if (bars.get(it % bars.width, it / bars.width)) 0x20 else 0x7F },
            bars.width, bars.height)
        launch().use { scenario ->
            click(scenario, "tab:/scan")
            scenario.onActivity { activity ->
                activity.products.openCamera()
                repeat(2) { activity.products.frame(frame) }
            }
            await(scenario, "product:carbs", "57.5")
        }
    }

    @Test fun withoutAConnectionTheCauseIsSaidAndTheLabelCanBeWritten() {
        exchange = ProductExchange.Failed(ProductCauses.OFFLINE)
        launch().use { scenario ->
            click(scenario, "tab:/scan")
            type(scenario, "product:number", number)
            click(scenario, "product:search")
            await(scenario, "product:failure", ProductScanText.cause(ProductCauses.OFFLINE))
            click(scenario, "product:by_hand")
            type(scenario, "product:name", "Pan")
            type(scenario, "product:carbs", "50")
            type(scenario, "product:amount", "30")
            click(scenario, "product:draft")
            await(scenario, "product:notice", ProductScanText.DRAFTED)
        }
    }

    @Test fun theLastValuesUsedSurviveReopeningAndCannotBeRewritten() {
        fun product(carbs: String) = SavedProduct(code, 1_000, "Crema", ProductBasis.GRAMS,
            ProductValues(Nutrient.Known(carbs), Nutrient.Missing, Nutrient.Known("30.9"), Nutrient.Known("6.3")), ProductSource.OPEN_FOOD_FACTS)
        SqliteProductStore(context, name).use {
            assertEquals(SavedProductRead.Available(null), it.find(code))
            assertEquals(null, it.save(product("57.5")))
            assertEquals(null, it.save(product("56")))
        }
        SqliteProductStore(context, name).use {
            assertEquals(SavedProductRead.Available(product("56")), it.find(code))
            assertEquals(null, it.check())
        }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { db ->
            try {
                db.execSQL("DELETE FROM product_uses")
                fail("the products used must be append-only")
            } catch (expected: android.database.SQLException) {
                assertTrue(expected.message.orEmpty().contains("product.append_only"))
            }
        }
    }

    @Test fun theGuardKeepsTheNetworkAndTheInstalledProductsOutOfReach() {
        assertTrue(ProductGuard.active)
        assertEquals(ProductExchange.Failed(ProductCauses.CONNECTION_FAILED), ProductHttpTransport("test").get(code))
        try {
            SqliteProductStore(context)
            fail("the app's own products must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(ProductGuard.REAL_DATABASE_DENIED, expected.message)
        }
    }
}
