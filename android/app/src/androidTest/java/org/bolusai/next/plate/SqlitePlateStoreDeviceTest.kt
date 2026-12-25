package org.bolusai.next.plate

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.meals.MealFood
import org.bolusai.meals.MealFoodInput
import org.bolusai.meals.MealFoods
import org.bolusai.plate.PlateAmount
import org.bolusai.plate.PlateAppend
import org.bolusai.plate.PlateCodes
import org.bolusai.plate.PlateEntry
import org.bolusai.plate.PlateEvent
import org.bolusai.plate.PlateOrigin
import org.bolusai.plate.PlateRead
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0121 on a synthetic database file. Never opens the app's own plate.db. */
@RunWith(AndroidJUnit4::class)
class SqlitePlateStoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-plate-test.db"

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun <T> withStore(block: (SqlitePlateStore) -> T): T = SqlitePlateStore(context, name).use(block)
    private fun food(name: String): MealFood =
        (MealFoods.read(name, "1 | trozo", "12.5", "", "3", "") as MealFoodInput.Valid).food

    private val events = listOf(
        PlateEvent.Added(PlateEntry("f1", 1_000, PlateOrigin.BARCODE, food("Pan «de molde»"), PlateAmount("62.5"), food("Pan"),
            "Etiqueta", "Primera línea\nsegunda")),
        PlateEvent.Added(PlateEntry("f2", 2_000, PlateOrigin.HAND, food("Zumo"))),
        PlateEvent.Corrected(3_000, "f1", food("Pan"), PlateAmount("50", PlateAmount.MILLILITRES)),
        PlateEvent.Removed(4_000, "f2"),
        PlateEvent.Used(5_000, "f1", 3),
        PlateEvent.Dosing(6_000, "f1", "dose-1", listOf("f1", "f2")),
        PlateEvent.Emptied(7_000, "f1"),
    )

    @Test fun everyEventSurvivesReopening() {
        withStore {
            assertEquals(PlateRead.Available(emptyList()), it.read())
            assertEquals(PlateAppend.Appended, it.append(events))
        }
        withStore { assertEquals(PlateRead.Available(events), it.read()) }
    }

    @Test fun aFoodEntersOnceAndARejectedAppendLeavesNothing() {
        withStore {
            it.append(events.take(1))
            assertEquals(PlateAppend.Rejected(PlateCodes.ALREADY_ADDED), it.append(listOf(events[1], events[0])))
            assertEquals(PlateRead.Available(events.take(1)), it.read())
        }
    }

    @Test fun rowsCannotBeUpdatedOrDeleted() {
        withStore { it.append(events) }
        raw().use { db ->
            for (sql in listOf("UPDATE plate_events SET at_ms = 1", "DELETE FROM plate_events")) {
                try {
                    db.execSQL(sql)
                    fail(sql)
                } catch (expected: android.database.SQLException) {
                    assertTrue(expected.message.orEmpty().contains("plate.append_only"))
                }
            }
        }
    }

    @Test fun aForeignFileAndACorruptRowAreReportedAndNotRepaired() {
        raw().use { it.execSQL("CREATE TABLE other (x INTEGER)"); it.version = 1 }
        withStore { assertEquals(PlateRead.Failed(PlateCodes.UNSUPPORTED_SCHEMA), it.read()) }
        context.deleteDatabase(name)
        withStore { it.append(events) }
        raw().use {
            it.execSQL("INSERT INTO plate_events (kind, at_ms, subject, status) VALUES ('removed', 1, 'unknown', '${PlateCodes.STATUS}')")
        }
        withStore { assertEquals(PlateRead.Failed(PlateCodes.CORRUPT_ROW), it.read()) }
    }

    @Test fun theAppDatabaseIsDeniedDuringInstrumentation() {
        try {
            SqlitePlateStore(context)
            fail("the app's own plate must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(PlateStorageGuard.REAL_DATABASE_DENIED, expected.message)
        }
    }

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)
}
