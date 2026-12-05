package org.bolusai.next.forecast

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.engine.forecast.OutcomeContext
import org.bolusai.engine.forecast.OutcomeSeed
import org.bolusai.engine.forecast.SeedBucket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** ADR 0057 on a synthetic database file. Never opens the app's own forecast-seed.db nor a seed file waiting in the app. */
@RunWith(AndroidJUnit4::class)
class SqliteOutcomeSeedStoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-forecast-seed-test.db"
    private val pending = File(context.cacheDir, "synthetic-forecast-seed-test.txt")

    private val seed = OutcomeSeed("bolus_ai", "0123456789ab", 1_000, 2_000, listOf(
        SeedBucket(OutcomeContext.EVENT_WITHIN_3H, 60, -12, 3), SeedBucket(OutcomeContext.EVENT_WITHIN_3H, 60, 7, 1),
        SeedBucket(OutcomeContext.QUIET, 30, 0, 4), SeedBucket(OutcomeContext.QUIET, 120, 15, 2)))

    @Before fun clean() { context.deleteDatabase(name); pending.delete() }
    @After fun cleanUp() { context.deleteDatabase(name); pending.delete() }

    private fun <T> withStore(block: (SqliteOutcomeSeedStore) -> T): T = SqliteOutcomeSeedStore(context, name).use(block)

    private fun raw(block: (SQLiteDatabase) -> Unit) =
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use(block)

    @Test fun aNewFileHoldsNoSeed() {
        withStore { assertEquals(SeedRead.None, it.read()) }
    }

    @Test fun theSeedSurvivesReopeningAndASecondOneIsRejected() {
        withStore { assertEquals(SeedImport.Imported, it.import(seed, 5_000)) }
        withStore { store ->
            assertEquals(SeedRead.Loaded(seed, 5_000), store.read())
            val other = seed.copy(sourceId = "ba9876543210", periodToEpochMs = 3_000)
            assertEquals(SeedImport.Rejected(OutcomeSeedCodes.ALREADY_SEEDED), store.import(other, 6_000))
            assertEquals(SeedRead.Loaded(seed, 5_000), store.read())
        }
    }

    @Test fun theStoredSeedCannotBeChangedRemovedOrGrown() {
        withStore { assertEquals(SeedImport.Imported, it.import(seed, 5_000)) }
        listOf("UPDATE seed SET origin = 'next'", "DELETE FROM seed", "UPDATE seed_cases SET cases = cases + 1",
            "DELETE FROM seed_cases", "INSERT INTO seed_cases VALUES ('quiet', 90, 1, 1)",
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
        withStore { assertEquals(SeedRead.Loaded(seed, 5_000), it.read()) }
    }

    @Test fun aFileThatIsNotThisSchemaIsReportedAndLeftUntouched() {
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null).use {
            it.execSQL("CREATE TABLE something_else (id INTEGER)")
        }
        withStore { store ->
            assertEquals(SeedRead.Failed(OutcomeSeedCodes.UNSUPPORTED_SCHEMA), store.read())
            assertEquals(SeedImport.Rejected(OutcomeSeedCodes.UNSUPPORTED_SCHEMA), store.import(seed, 5_000))
        }
        raw { db ->
            db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'something_else'", null).use {
                assertTrue(it.moveToFirst())
            }
        }
    }

    @Test fun aWaitingFileGetsInOnceThroughTheStoreAndIsRemoved() {
        pending.writeText(listOf(OutcomeSeedFile.HEADER, "origin bolus_ai", "source 0123456789ab", "period 1000 2000",
            "cases event_within_3h 60 4 -29 -12:3,7:1", "cases quiet 30 4 0 0:4", "cases quiet 120 2 30 15:2", "").joinToString("\n"))
        withStore { store ->
            assertEquals(SeedIntake(SeedRead.Loaded(seed, 5_000), importedNow = true), OutcomeSeeds.intake(store, pending, 5_000))
            assertFalse(pending.exists())
            assertEquals(SeedIntake(SeedRead.Loaded(seed, 5_000)), OutcomeSeeds.intake(store, pending, 6_000))
        }
    }

    @Test fun duringInstrumentationTheAppsOwnSeedIsNeverOpened() {
        assertTrue(OutcomeSeedGuard.active)
        assertEquals(SeedIntake(SeedRead.Failed(OutcomeSeedCodes.UNAVAILABLE_IN_INSTRUMENTATION)), OutcomeSeeds.intake(context, 5_000))
        try {
            SqliteOutcomeSeedStore(context)
            fail("Opened the app's own seed store")
        } catch (e: IllegalStateException) {
            assertEquals(OutcomeSeedGuard.REAL_DATABASE_DENIED, e.message)
        }
    }
}
