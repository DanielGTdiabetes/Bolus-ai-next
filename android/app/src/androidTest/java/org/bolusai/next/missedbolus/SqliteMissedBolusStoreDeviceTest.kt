package org.bolusai.next.missedbolus

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.missedbolus.MissedBolusMark
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0086 on a synthetic database file. Never opens the app's own missed-bolus.db nor runs the real reminder. */
@RunWith(AndroidJUnit4::class)
class SqliteMissedBolusStoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-missed-bolus-test.db"

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun <T> withStore(block: (SqliteMissedBolusStore) -> T): T {
        val store = SqliteMissedBolusStore(context, name)
        try { return block(store) } finally { store.close() }
    }

    @Test fun aNewStoreHasNotStartedAndHandledNothing() {
        withStore { assertEquals(MissedBolusRead.Available(null, emptyMap()), it.read()) }
    }

    @Test fun theStartAndTheMarksSurviveReopeningAsAfterARestart() {
        withStore { s ->
            assertNull(s.start(1_000L))
            // The first start is kept: a later run never moves it.
            assertNull(s.start(9_000L))
            assertNull(s.mark("m-a", MissedBolusMark.NOTIFIED, 2_000L))
            assertNull(s.mark("m-b", MissedBolusMark.NOTIFIED, 3_000L))
            assertNull(s.mark("m-b", MissedBolusMark.DISMISSED, 4_000L))
            // A notice is recorded once: a second «notified» never overwrites a dismissal.
            assertNull(s.mark("m-b", MissedBolusMark.NOTIFIED, 5_000L))
        }
        withStore {
            assertEquals(MissedBolusRead.Available(1_000L,
                mapOf("m-a" to MissedBolusMark.NOTIFIED, "m-b" to MissedBolusMark.DISMISSED)), it.read())
        }
    }

    @Test fun theSchemaRefusesAnUnknownStatusASecondStartOrAnEmptyId() {
        withStore { it.start(1_000L) }
        raw().use { db ->
            for (sql in listOf(
                "INSERT INTO reminder_start (id, started_at_ms) VALUES (2, 1)",
                "INSERT INTO reminder_meals (meal_id, status, at_ms) VALUES ('m', 'shown', 1)",
                "INSERT INTO reminder_meals (meal_id, status, at_ms) VALUES ('', 'notified', 1)",
                "INSERT INTO reminder_meals (meal_id, status, at_ms) VALUES ('m', 'notified', -1)",
            )) {
                try {
                    db.execSQL(sql)
                    fail("must be refused: $sql")
                } catch (_: SQLiteConstraintException) {
                }
            }
        }
    }

    @Test fun aForeignOrNewerFileIsUnsupportedAndLeftUntouched() {
        raw().use { db ->
            db.execSQL("CREATE TABLE other (x INTEGER)")
            db.version = 1
        }
        withStore { s ->
            assertEquals(MissedBolusRead.Failed(MissedBolusStoreCodes.UNSUPPORTED_SCHEMA), s.read())
            assertEquals(MissedBolusStoreCodes.UNSUPPORTED_SCHEMA, s.start(1L))
        }
        raw().use { db -> db.rawQuery("SELECT COUNT(*) FROM other", null).use { it.moveToFirst(); assertEquals(0, it.getInt(0)) } }
        context.deleteDatabase(name)
        withStore { it.start(1L) }
        raw().use { it.version = 2 }
        withStore { assertEquals(MissedBolusRead.Failed(MissedBolusStoreCodes.UNSUPPORTED_SCHEMA), it.read()) }
    }

    @Test fun theAppDatabaseIsDeniedDuringInstrumentation() {
        try {
            SqliteMissedBolusStore(context)
            fail("the app's own record must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(MissedBolusGuard.REAL_DATABASE_DENIED, expected.message)
        }
        assertSame(UnavailableMissedBolusStore, MissedBolusNotices.store(context))
    }

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)
}
