package org.bolusai.next.rescue

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0113 on a synthetic database file. Never opens the app's own hypo-rescue.db nor runs the real reminder. */
@RunWith(AndroidJUnit4::class)
class SqliteHypoRescueStoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-hypo-rescue-test.db"

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun <T> withStore(block: (SqliteHypoRescueStore) -> T): T {
        val store = SqliteHypoRescueStore(context, name)
        try { return block(store) } finally { store.close() }
    }

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)

    @Test fun theNoticesShownSurviveReopeningAndAreRecordedOnce() {
        withStore { s ->
            assertEquals(HypoRescueRead.Available(emptySet()), s.read())
            assertNull(s.markShown("r-b", 2_000L))
            assertNull(s.markShown("r-a", 3_000L))
            assertNull(s.markShown("r-b", 9_000L))
        }
        withStore { assertEquals(HypoRescueRead.Available(setOf("r-a", "r-b")), it.read()) }
        raw().use { db ->
            db.rawQuery("SELECT shown_at_ms FROM rescue_notices WHERE rescue_id = 'r-b'", null).use {
                it.moveToFirst()
                assertEquals(2_000L, it.getLong(0))
            }
        }
    }

    @Test fun theSchemaRefusesAnEmptyIdOrAnInstantBeforeTheEpoch() {
        withStore { s -> assertEquals(HypoRescueStoreCodes.WRITE_FAILED, s.markShown("", 1L)) }
        raw().use { db ->
            for (sql in listOf("INSERT INTO rescue_notices (rescue_id, shown_at_ms) VALUES ('', 1)",
                "INSERT INTO rescue_notices (rescue_id, shown_at_ms) VALUES ('r', -1)")) {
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
            assertEquals(HypoRescueRead.Failed(HypoRescueStoreCodes.UNSUPPORTED_SCHEMA), s.read())
            assertEquals(HypoRescueStoreCodes.UNSUPPORTED_SCHEMA, s.markShown("r", 1L))
        }
        context.deleteDatabase(name)
        withStore { it.markShown("r", 1L) }
        raw().use { it.version = 2 }
        withStore { assertEquals(HypoRescueRead.Failed(HypoRescueStoreCodes.UNSUPPORTED_SCHEMA), it.read()) }
    }

    @Test fun theAppDatabaseIsDeniedDuringInstrumentation() {
        try {
            SqliteHypoRescueStore(context)
            fail("the app's own record must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(HypoRescueGuard.REAL_DATABASE_DENIED, expected.message)
        }
        assertSame(UnavailableHypoRescueStore, HypoRescueNotices.store(context))
    }
}
