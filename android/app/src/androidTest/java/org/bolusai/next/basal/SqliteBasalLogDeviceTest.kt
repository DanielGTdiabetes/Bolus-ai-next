package org.bolusai.next.basal

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.basal.BasalAppendOutcome
import org.bolusai.basal.BasalDoseLog
import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalLogCodes
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalLogState
import org.bolusai.next.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0046 and ADR 0049 on a synthetic database file. Never opens the app's own basal-doses.db. */
@RunWith(AndroidJUnit4::class)
class SqliteBasalLogDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-basal-doses-test.db"
    private var now = 10_000L

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun store() = SqliteBasalLog(context, name)
    private fun log(store: SqliteBasalLog) = BasalDoseLog(store, { now }, "test/synthetic")
    private fun state(store: SqliteBasalLog) = (store.read() as BasalLogRead.Available).state

    @Test fun aNewFileIsAnEmptyLog() {
        store().use { assertEquals(BasalLogState.EMPTY, state(it)) }
    }

    @Test fun eventsSurviveReopeningInOrder() {
        store().use { s ->
            val log = log(s)
            assertEquals(BasalAppendOutcome.Appended, log.noteDose("b1", "18", 9_000L, "2026-12-03", "cena"))
            now = 20_000
            assertEquals(BasalAppendOutcome.Appended, log.noteDose("b2", "16.5", 19_000L, "2026-12-04", null))
            now = 30_000
            assertEquals(BasalAppendOutcome.Appended, log.voidDose("v1", "b2"))
        }
        store().use { s ->
            val state = state(s)
            assertEquals(listOf(BasalEvent.Dose("b1", 10_000, "test/synthetic", "18", 9_000, "2026-12-03", "cena")),
                state.doses)
            assertEquals(listOf("b2"), state.voided.map { it.eventId })
        }
    }

    @Test fun aRetryIsAReplayAndAnotherContentIsAConflict() {
        store().use { s ->
            val log = log(s)
            log.noteDose("b1", "18", now, "2026-12-04", null)
            now = 99_000
            assertEquals(BasalAppendOutcome.Replayed, log.noteDose("b1", "18", 10_000L, "2026-12-04", null))
            assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.EVENT_ID_CONFLICT),
                log.noteDose("b1", "17", 10_000L, "2026-12-04", null))
            assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.UNKNOWN_DOSE), log.voidDose("v1", "missing"))
            assertEquals(listOf(10_000L), state(s).doses.map { it.atEpochMs })
        }
    }

    @Test fun correctionsSurviveReopeningAndTheOriginalStaysStored() {
        store().use { s ->
            log(s).noteDose("b1", "18", 9_000L, "2026-12-04", null)
            val original = state(s).doses.single()
            now = 20_000
            assertEquals(BasalAppendOutcome.Appended, log(s).correctDose("b2", original, "16", 8_000L, "2026-12-04", "corregida"))
            assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.ALREADY_REPLACED),
                log(s).correctDose("b3", original, "15", 8_000L, "2026-12-04", null))
        }
        store().use { s ->
            val state = state(s)
            assertEquals(listOf("b2"), state.doses.map { it.eventId })
            assertEquals("b1", state.doses.single().replacesEventId)
            assertEquals(listOf("b1"), state.replaced.map { it.eventId })
        }
        // The file itself refuses a second correction of the same dose or one that names no stored dose.
        raw().use { db ->
            for (replaces in listOf("b1", "ghost")) {
                try {
                    db.insertOrThrow("basal_events", null, ContentValues().apply {
                        put("event_id", "x-$replaces"); put("kind", "dose"); put("at_ms", 30_000L); put("writer", "raw")
                        put("units", "1"); put("taken_ms", 30_000L); put("effective_date", "2026-12-04")
                        put("replaces", replaces); put("status", BasalLogCodes.STATUS)
                    })
                    fail(replaces)
                } catch (_: android.database.SQLException) {
                }
            }
        }
    }

    @Test fun rowsCannotBeUpdatedOrDeleted() {
        store().use { log(it).noteDose("b1", "18", now, "2026-12-04", null) }
        raw().use { db ->
            for (sql in listOf("UPDATE basal_events SET units = '9' WHERE event_id = 'b1'", "DELETE FROM basal_events")) {
                try {
                    db.execSQL(sql)
                    fail(sql)
                } catch (expected: android.database.SQLException) {
                    assertTrue(expected.message.orEmpty().contains("basal_log.append_only"))
                }
            }
        }
        store().use { assertEquals("18", state(it).doses.single().unitsText) }
    }

    @Test fun aFutureInstantIsRefusedByTheLogAndByTheFile() {
        store().use { s ->
            assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.OCCURRED_AFTER_NOTE),
                log(s).noteDose("b1", "18", now + 1, "2026-12-04", null))
            assertEquals(BasalLogState.EMPTY, state(s))
        }
        raw().use { db ->
            try {
                db.insertOrThrow("basal_events", null, ContentValues().apply {
                    put("event_id", "f1"); put("kind", "dose"); put("at_ms", 1_000L); put("writer", "raw")
                    put("units", "1"); put("taken_ms", 2_000L); put("effective_date", "2026-12-04")
                    put("status", BasalLogCodes.STATUS)
                })
                fail("future")
            } catch (_: android.database.SQLException) {
            }
        }
    }

    @Test fun aForeignOrAlteredFileIsUnsupportedAndLeftUntouched() {
        raw().use { db ->
            db.execSQL("CREATE TABLE other (x INTEGER)")
            db.version = 1
        }
        store().use { s ->
            assertEquals(BasalLogRead.Failed(BasalLogCodes.UNSUPPORTED_SCHEMA), s.read())
            assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.UNSUPPORTED_SCHEMA),
                log(s).noteDose("b1", "18", now, "2026-12-04", null))
        }
        raw().use { db ->
            db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'other'", null).use {
                assertTrue(it.moveToFirst())
            }
        }
    }

    @Test fun aNewerFileVersionIsUnsupported() {
        store().use { log(it).noteDose("b1", "18", now, "2026-12-04", null) }
        raw().use { it.version = 3 }
        store().use { assertEquals(BasalLogRead.Failed(BasalLogCodes.UNSUPPORTED_SCHEMA), it.read()) }
    }

    /** ADR 0049: a v1 file keeps every row and gains the check-ins; nothing else changes. */
    @Test fun aVersionOneFileIsUpgradedKeepingEveryRow() {
        raw().use { db ->
            BasalLogSchema.V1.forEach(db::execSQL)
            db.insertOrThrow("basal_events", null, ContentValues().apply {
                put("event_id", "b1"); put("kind", "dose"); put("at_ms", 9_000L); put("writer", "v1")
                put("units", "18"); put("taken_ms", 8_000L); put("effective_date", "2026-12-03"); put("note", "cena")
                put("status", BasalLogCodes.STATUS)
            })
            db.version = 1
        }
        store().use { s ->
            assertEquals(listOf(BasalEvent.Dose("b1", 9_000L, "v1", "18", 8_000L, "2026-12-03", "cena")), state(s).doses)
            assertEquals(BasalAppendOutcome.Appended,
                log(s).noteCheckIn("c1", "112", 9_500L, "2026-12-04", BasalEvent.CheckIn.SOURCE_DEXCOM))
        }
        raw().use { db ->
            assertEquals(2, db.version)
            assertTrue(BasalLogSchema.matches(db))
        }
        store().use { assertEquals(listOf("c1"), state(it).checkIns.map { c -> c.eventId }) }
    }

    @Test fun anAlteredVersionOneFileIsNotUpgraded() {
        raw().use { db ->
            BasalLogSchema.V1.forEach(db::execSQL)
            db.execSQL("CREATE TABLE other (x INTEGER)")
            db.version = 1
        }
        store().use { assertEquals(BasalLogRead.Failed(BasalLogCodes.UNSUPPORTED_SCHEMA), it.read()) }
        raw().use { db ->
            assertEquals(1, db.version)
            db.rawQuery("SELECT name FROM sqlite_master WHERE name = 'basal_check_ins'", null).use {
                assertTrue(!it.moveToFirst())
            }
        }
    }

    @Test fun checkInsSurviveReopeningAndTheLastOfADayCounts() {
        store().use { s ->
            val log = log(s)
            assertEquals(BasalAppendOutcome.Appended,
                log.noteCheckIn("c1", "150", 9_000L, "2026-12-04", BasalEvent.CheckIn.SOURCE_DEXCOM))
            now = 20_000
            assertEquals(BasalAppendOutcome.Appended,
                log.noteCheckIn("c2", "112.5", 19_000L, "2026-12-04", BasalEvent.CheckIn.SOURCE_MANUAL))
            assertEquals(BasalAppendOutcome.Replayed,
                log.noteCheckIn("c2", "112.5", 19_000L, "2026-12-04", BasalEvent.CheckIn.SOURCE_MANUAL))
            // One space of ids: a dose cannot take the id of a check-in.
            assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.EVENT_ID_CONFLICT),
                log.noteDose("c1", "18", 9_000L, "2026-12-04", null))
        }
        store().use { s ->
            val state = state(s)
            assertEquals(listOf("c1", "c2"), state.checkIns.map { it.eventId })
            assertEquals("112.5", state.wakeByDate.getValue("2026-12-04").mgDlText)
            assertTrue(state.doses.isEmpty())
        }
        raw().use { db ->
            for (sql in listOf("UPDATE basal_check_ins SET mg_dl = '90'", "DELETE FROM basal_check_ins")) {
                try {
                    db.execSQL(sql)
                    fail(sql)
                } catch (expected: android.database.SQLException) {
                    assertTrue(expected.message.orEmpty().contains("basal_log.append_only"))
                }
            }
            // The file itself refuses a dose with the id of a check-in, a source it does not know and a future time.
            val rows = listOf(
                "basal_events" to ContentValues().apply {
                    put("event_id", "c1"); put("kind", "dose"); put("at_ms", 30_000L); put("writer", "raw")
                    put("units", "1"); put("taken_ms", 30_000L); put("effective_date", "2026-12-04")
                    put("status", BasalLogCodes.STATUS)
                },
                "basal_check_ins" to ContentValues().apply {
                    put("event_id", "c9"); put("at_ms", 30_000L); put("writer", "raw"); put("mg_dl", "100")
                    put("measured_ms", 30_000L); put("check_in_date", "2026-12-04"); put("source", "nightscout")
                    put("status", BasalLogCodes.STATUS)
                },
                "basal_check_ins" to ContentValues().apply {
                    put("event_id", "c8"); put("at_ms", 30_000L); put("writer", "raw"); put("mg_dl", "100")
                    put("measured_ms", 31_000L); put("check_in_date", "2026-12-04"); put("source", "manual")
                    put("status", BasalLogCodes.STATUS)
                },
            )
            for ((table, values) in rows) {
                try {
                    db.insertOrThrow(table, null, values)
                    fail(values.toString())
                } catch (_: android.database.SQLException) {
                }
            }
        }
    }

    @Test fun aCorruptRowIsReportedNotRepaired() {
        store().use { log(it).noteDose("b1", "18", now, "2026-12-04", null) }
        raw().use { db ->
            // A row that passes the file's checks but not the module's rules: an invalid calendar day.
            db.insertOrThrow("basal_events", null, ContentValues().apply {
                put("event_id", "b2"); put("kind", "dose"); put("at_ms", now); put("writer", "raw")
                put("units", "1"); put("taken_ms", now); put("effective_date", "2026-02-30")
                put("status", BasalLogCodes.STATUS)
            })
        }
        store().use { s ->
            assertEquals(BasalLogRead.Failed(BasalLogCodes.CORRUPT_ROW), s.read())
            assertEquals(BasalAppendOutcome.Rejected(BasalLogCodes.CORRUPT_ROW),
                log(s).noteDose("b3", "18", now, "2026-12-04", null))
        }
    }

    @Test fun theAppDatabaseIsDeniedDuringInstrumentation() {
        try {
            SqliteBasalLog(context)
            fail("the app's own basal log must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(BasalStorageGuard.REAL_DATABASE_DENIED, expected.message)
        }
        val previous = MainActivity.basalLogFactory
        MainActivity.basalLogFactory = null
        try {
            assertSame(UnavailableBasalLog, MainActivity.basalLog(context))
            assertEquals(BasalLogRead.Failed(BasalLogCodes.UNAVAILABLE_IN_INSTRUMENTATION), UnavailableBasalLog.read())
        } finally {
            MainActivity.basalLogFactory = previous
        }
    }

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null).apply {
            setForeignKeyConstraintsEnabled(true)
        }
}
