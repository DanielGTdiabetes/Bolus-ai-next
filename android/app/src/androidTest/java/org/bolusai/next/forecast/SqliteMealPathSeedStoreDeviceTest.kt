package org.bolusai.next.forecast

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.engine.forecast.MealPathCell
import org.bolusai.engine.forecast.MealPathSeed
import org.bolusai.engine.forecast.MealSlot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** ADR 0093 on a synthetic database file. Never opens the app's own meal-path-seed.db nor a seed file waiting in the app. */
@RunWith(AndroidJUnit4::class)
class SqliteMealPathSeedStoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-meal-path-seed-test.db"
    private val pending = File(context.cacheDir, "synthetic-meal-path-seed-test.txt")

    private val lunch = MealPathCell(MealSlot.LUNCH, 0, 30, 21, 63, 210.0, 7560.0, 63.0, 126.0, 2520.0, 105840.0, 8820.0, 302400.0,
        2205.0, 4410.0)
    private val dinner = MealPathCell(MealSlot.DINNER, 30, 120, 22, 66, -330.0, 9900.0, 0.0, -66.0, 1980.0, 66000.0, -9900.0,
        297000.0, 0.0, -1980.0)
    private val seed = MealPathSeed("synthetic", "synthetic-0001", 1_000, 2_000, listOf(dinner, lunch))

    @Before fun clean() { context.deleteDatabase(name); pending.delete() }
    @After fun cleanUp() { context.deleteDatabase(name); pending.delete() }

    private fun <T> withStore(block: (SqliteMealPathSeedStore) -> T): T = SqliteMealPathSeedStore(context, name).use(block)

    private fun raw(block: (SQLiteDatabase) -> Unit) =
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use(block)

    @Test fun aNewFileHoldsNoSeed() {
        withStore { assertEquals(MealPathSeedRead.None, it.read()) }
    }

    @Test fun theSeedSurvivesReopeningAndASecondOneIsRejected() {
        withStore { assertEquals(SeedImport.Imported, it.import(seed, 5_000)) }
        withStore { store ->
            assertEquals(MealPathSeedRead.Loaded(seed, 5_000), store.read())
            val other = seed.copy(sourceId = "synthetic-0002", periodToEpochMs = 3_000)
            assertEquals(SeedImport.Rejected(MealPathSeedCodes.ALREADY_SEEDED), store.import(other, 6_000))
            assertEquals(MealPathSeedRead.Loaded(seed, 5_000), store.read())
        }
    }

    @Test fun aSeedWithASumThatIsNotWholeIsNotStored() {
        withStore { store ->
            assertEquals(SeedImport.Rejected(MealPathSeedCodes.WRITE_FAILED),
                store.import(seed.copy(cells = listOf(lunch.copy(sumChange = 210.5))), 5_000))
            assertEquals(MealPathSeedRead.None, store.read())
        }
    }

    @Test fun theStoredSeedCannotBeChangedRemovedOrGrown() {
        withStore { assertEquals(SeedImport.Imported, it.import(seed, 5_000)) }
        listOf("UPDATE seed SET origin = 'other'", "DELETE FROM seed", "UPDATE seed_cells SET meals = meals + 1",
            "DELETE FROM seed_cells",
            "INSERT INTO seed_cells VALUES ('breakfast', 0, 30, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)",
            "INSERT INTO seed VALUES (2, 'x', 'y', 1, 2, 3, 'informative_not_treatment')").forEach { statement ->
            raw { db ->
                try {
                    db.execSQL(statement)
                    fail("Accepted: $statement")
                } catch (_: SQLiteException) {
                    // Expected: the triggers and checks refuse it.
                }
            }
        }
        withStore { assertEquals(MealPathSeedRead.Loaded(seed, 5_000), it.read()) }
    }

    @Test fun aFileThatIsNotThisSchemaIsReportedAndLeftUntouched() {
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null).use {
            it.execSQL("CREATE TABLE something_else (id INTEGER)")
        }
        withStore { store ->
            assertEquals(MealPathSeedRead.Failed(MealPathSeedCodes.UNSUPPORTED_SCHEMA), store.read())
            assertEquals(SeedImport.Rejected(MealPathSeedCodes.UNSUPPORTED_SCHEMA), store.import(seed, 5_000))
        }
        raw { db ->
            db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'something_else'", null).use {
                assertTrue(it.moveToFirst())
            }
        }
    }

    @Test fun aWaitingFileGetsInOnceThroughTheStoreAndIsRemoved() {
        pending.writeText(listOf(MealPathSeedFile.HEADER, "origin synthetic", "source synthetic-0001", "period 1000 2000",
            "path lunch 0 30 21 63 210 7560 63 126 2520 105840 8820 302400 2205 4410",
            "path dinner 30 120 22 66 -330 9900 0 -66 1980 66000 -9900 297000 0 -1980",
            "check 2 129 -120 -1080", "").joinToString("\n"))
        withStore { store ->
            assertEquals(MealPathSeedIntake(MealPathSeedRead.Loaded(seed, 5_000), importedNow = true),
                MealPathSeeds.intake(store, pending, 5_000))
            assertFalse(pending.exists())
            assertEquals(MealPathSeedIntake(MealPathSeedRead.Loaded(seed, 5_000)), MealPathSeeds.intake(store, pending, 6_000))
        }
    }

    @Test fun duringInstrumentationTheAppsOwnSeedIsNeverOpened() {
        assertTrue(MealPathSeedGuard.active)
        assertEquals(MealPathSeedIntake(MealPathSeedRead.Failed(MealPathSeedCodes.UNAVAILABLE_IN_INSTRUMENTATION)),
            MealPathSeeds.intake(context, 5_000))
        try {
            SqliteMealPathSeedStore(context)
            fail("Opened the app's own seed store")
        } catch (e: IllegalStateException) {
            assertEquals(MealPathSeedGuard.REAL_DATABASE_DENIED, e.message)
        }
    }
}