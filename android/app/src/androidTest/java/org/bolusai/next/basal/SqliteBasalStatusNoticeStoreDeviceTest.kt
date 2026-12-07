package org.bolusai.next.basal

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.basal.BasalStatusFinding
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0096 on a synthetic database file. Never opens the app's own basal-status-notice.db nor runs the real notice. */
@RunWith(AndroidJUnit4::class)
class SqliteBasalStatusNoticeStoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-basal-status-notice-test.db"

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun <T> withStore(block: (SqliteBasalStatusNoticeStore) -> T): T {
        val store = SqliteBasalStatusNoticeStore(context, name)
        try { return block(store) } finally { store.close() }
    }

    @Test fun aNewStoreHasNoEpisode() {
        withStore { assertEquals(BasalStatusNoticeRead.Available(null), it.read()) }
    }

    @Test fun theEpisodeSurvivesReopeningAndClosesBackToNone() {
        withStore { assertNull(it.save(BasalStatusFinding.ONE_NIGHT_HYPO, 1_000L)) }
        withStore { assertEquals(BasalStatusNoticeRead.Available(BasalStatusFinding.ONE_NIGHT_HYPO), it.read()) }
        withStore { s ->
            assertNull(s.save(BasalStatusFinding.WAKE_MEAN_HIGH, 2_000L))
            assertEquals(BasalStatusNoticeRead.Available(BasalStatusFinding.WAKE_MEAN_HIGH), s.read())
            assertNull(s.save(null, 3_000L))
        }
        withStore { assertEquals(BasalStatusNoticeRead.Available(null), it.read()) }
    }

    @Test fun theSchemaRefusesAnUnknownFindingOkASecondRowOrANegativeInstant() {
        withStore { it.save(null, 1_000L) }
        raw().use { db ->
            for (sql in listOf(
                "INSERT INTO notice_episode (id, open_finding, at_ms) VALUES (2, NULL, 1)",
                "UPDATE notice_episode SET open_finding = 'ok' WHERE id = 1",
                "UPDATE notice_episode SET open_finding = 'tired' WHERE id = 1",
                "UPDATE notice_episode SET at_ms = -1 WHERE id = 1",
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
            assertEquals(BasalStatusNoticeRead.Failed(BasalStatusNoticeCodes.UNSUPPORTED_SCHEMA), s.read())
            assertEquals(BasalStatusNoticeCodes.UNSUPPORTED_SCHEMA, s.save(null, 1L))
        }
        raw().use { db -> db.rawQuery("SELECT COUNT(*) FROM other", null).use { it.moveToFirst(); assertEquals(0, it.getInt(0)) } }
        context.deleteDatabase(name)
        withStore { it.save(null, 1L) }
        raw().use { it.version = 2 }
        withStore { assertEquals(BasalStatusNoticeRead.Failed(BasalStatusNoticeCodes.UNSUPPORTED_SCHEMA), it.read()) }
    }

    @Test fun theAppDatabaseIsDeniedDuringInstrumentation() {
        try {
            SqliteBasalStatusNoticeStore(context)
            fail("the app's own record must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(BasalStatusNoticeGuard.REAL_DATABASE_DENIED, expected.message)
        }
        assertSame(UnavailableBasalStatusNoticeStore, BasalStatusNotices.store(context))
    }

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)
}
