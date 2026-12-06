package org.bolusai.next.modes

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.next.MainActivity
import org.bolusai.next.application.TemporaryModeRead
import org.bolusai.next.application.TemporaryModeState
import org.bolusai.next.application.TemporaryModeStoreCodes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0079 on a synthetic database file. Never opens the app's own temporary-modes.db nor sets the real reminder. */
@RunWith(AndroidJUnit4::class)
class SqliteTemporaryModeStoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-temporary-modes-test.db"

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun <T> withStore(block: (SqliteTemporaryModeStore) -> T): T {
        val store = SqliteTemporaryModeStore(context, name)
        try { return block(store) } finally { store.close() }
    }

    @Test fun bothModesAreOffUntilSwitchedOn() {
        withStore { assertEquals(TemporaryModeRead.Available(TemporaryModeState.OFF), it.read()) }
    }

    @Test fun theModesSurviveReopeningAsAfterARestart() {
        withStore { assertNull(it.save(TemporaryModeState(1_000L, 2_000L))) }
        withStore { s ->
            assertEquals(TemporaryModeRead.Available(TemporaryModeState(1_000L, 2_000L)), s.read())
            assertNull(s.save(TemporaryModeState(null, 2_000L)))
            assertEquals(TemporaryModeRead.Available(TemporaryModeState(null, 2_000L)), s.read())
        }
        raw().use { db -> db.rawQuery("SELECT COUNT(*) FROM temporary_modes", null).use { it.moveToFirst(); assertEquals(1, it.getInt(0)) } }
    }

    @Test fun theSchemaRefusesASecondRowOrANegativeInstant() {
        withStore { it.save(TemporaryModeState(1_000L, null)) }
        raw().use { db ->
            for (sql in listOf(
                "INSERT INTO temporary_modes (id, sick_since_ms) VALUES (2, 1)",
                "UPDATE temporary_modes SET sick_since_ms = -1 WHERE id = 1",
                "UPDATE temporary_modes SET alcohol_since_ms = -5 WHERE id = 1",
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
            assertEquals(TemporaryModeRead.Failed(TemporaryModeStoreCodes.UNSUPPORTED_SCHEMA), s.read())
            assertEquals(TemporaryModeStoreCodes.UNSUPPORTED_SCHEMA, s.save(TemporaryModeState(1L, null)))
        }
        raw().use { db -> db.rawQuery("SELECT COUNT(*) FROM other", null).use { it.moveToFirst(); assertEquals(0, it.getInt(0)) } }
        context.deleteDatabase(name)
        withStore { it.save(TemporaryModeState(1L, null)) }
        raw().use { it.version = 2 }
        withStore { assertEquals(TemporaryModeRead.Failed(TemporaryModeStoreCodes.UNSUPPORTED_SCHEMA), it.read()) }
    }

    @Test fun theAppDatabaseIsDeniedDuringInstrumentation() {
        try {
            SqliteTemporaryModeStore(context)
            fail("the app's own modes must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(TemporaryModeGuard.REAL_DATABASE_DENIED, expected.message)
        }
        val previous = MainActivity.temporaryModeStoreFactory
        MainActivity.temporaryModeStoreFactory = null
        try {
            assertSame(UnavailableTemporaryModeStore, MainActivity.temporaryModeStore(context))
        } finally {
            MainActivity.temporaryModeStoreFactory = previous
        }
    }

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)
}
