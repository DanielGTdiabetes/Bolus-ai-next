package org.bolusai.next.morning

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.basal.BasalReminderTime
import org.bolusai.basal.MorningEventRule
import org.bolusai.basal.MorningThresholds
import org.bolusai.next.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0061 on a synthetic database file. Never opens the app's own morning-summary.db nor sets a real alarm. */
@RunWith(AndroidJUnit4::class)
class SqliteMorningSummaryStoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-morning-summary-test.db"

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    /** Synthetic declared rules; Next has no default for them. */
    private val declared = MorningThresholds(MorningEventRule(70, 2), MorningEventRule(250, 4))

    private fun <T> withStore(block: (SqliteMorningSummaryStore) -> T): T {
        val store = SqliteMorningSummaryStore(context, name)
        try { return block(store) } finally { store.close() }
    }

    @Test fun noTimeUntilTheUserDeclaresOne() {
        withStore {
            assertEquals(MorningSummaryRead.Available(null), it.read())
            assertEquals(false, it.shownOn("2026-12-05"))
        }
    }

    @Test fun theTimeAndTheDaysShownSurviveReopeningAsAfterARestart() {
        withStore { s ->
            assertNull(s.save(BasalReminderTime(8 * 60 + 15), declared))
            assertNull(s.markShown("2026-12-05", 1_000L))
        }
        withStore { s ->
            assertEquals(MorningSummaryRead.Available(BasalReminderTime(8 * 60 + 15), declared), s.read())
            assertEquals(true, s.shownOn("2026-12-05"))
            assertEquals(false, s.shownOn("2026-12-06"))
            assertNull(s.save(null, MorningThresholds.NONE))
            assertEquals(MorningSummaryRead.Available(null), s.read())
        }
    }

    @Test fun aTimeBeforeTheEndOfTheNightIsNotStored() {
        withStore { s ->
            assertEquals(MorningSummaryCodes.TIME_BEFORE_NIGHT_END, s.save(BasalReminderTime(5 * 60 + 59), declared))
            assertEquals(MorningSummaryRead.Available(null), s.read())
        }
        // The schema refuses it too, whoever writes it.
        withStore { it.read() }
        raw().use { db ->
            try {
                db.execSQL("INSERT INTO summary_settings (id, minute_of_day) VALUES (1, 300)")
                fail("a time before 06:00 must not be stored")
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
            }
        }
    }

    @Test fun eachRuleIsStoredAsAPairOfWholeNumbersAboveZero() {
        withStore { s ->
            val onlyHyper = MorningThresholds(null, MorningEventRule(180, 3))
            assertNull(s.save(null, onlyHyper))
            assertEquals(MorningSummaryRead.Available(null, onlyHyper), s.read())
        }
        raw().use { db ->
            for (sql in listOf(
                "UPDATE summary_settings SET hypo_mg_dl = 70 WHERE id = 1",
                "UPDATE summary_settings SET hypo_mg_dl = 0, hypo_readings = 2 WHERE id = 1",
                "UPDATE summary_settings SET hyper_readings = 0 WHERE id = 1",
                "UPDATE summary_settings SET hyper_mg_dl = NULL WHERE id = 1",
            )) {
                try {
                    db.execSQL(sql)
                    fail("must be refused: $sql")
                } catch (_: android.database.sqlite.SQLiteConstraintException) {
                }
            }
        }
    }

    @Test fun aForeignOrNewerFileIsUnsupported() {
        raw().use { db ->
            db.execSQL("CREATE TABLE other (x INTEGER)")
            db.version = 1
        }
        withStore { s ->
            assertEquals(MorningSummaryRead.Failed(MorningSummaryCodes.UNSUPPORTED_SCHEMA), s.read())
            assertEquals(MorningSummaryCodes.UNSUPPORTED_SCHEMA, s.save(BasalReminderTime(8 * 60), MorningThresholds.NONE))
            assertNull(s.shownOn("2026-12-05"))
        }
        context.deleteDatabase(name)
        withStore { it.save(BasalReminderTime(8 * 60), MorningThresholds.NONE) }
        raw().use { it.version = 2 }
        withStore { assertEquals(MorningSummaryRead.Failed(MorningSummaryCodes.UNSUPPORTED_SCHEMA), it.read()) }
    }

    @Test fun theAppDatabaseIsDeniedDuringInstrumentation() {
        try {
            SqliteMorningSummaryStore(context)
            fail("the app's own summary settings must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(MorningSummaryGuard.REAL_DATABASE_DENIED, expected.message)
        }
        val previous = MainActivity.morningStoreFactory
        MainActivity.morningStoreFactory = null
        try {
            assertSame(UnavailableMorningSummaryStore, MainActivity.morningStore(context))
        } finally {
            MainActivity.morningStoreFactory = previous
        }
    }

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)
}
