package org.bolusai.next.doses

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.insulin.AppendOutcome
import org.bolusai.insulin.CalculationRecord
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseHistoryLog
import org.bolusai.insulin.DoseLedgerCodes
import org.bolusai.insulin.DoseMode
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.LedgerRead
import org.bolusai.insulin.LedgerState
import org.bolusai.insulin.MealLink
import org.bolusai.insulin.RapidInsulin
import org.bolusai.next.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0028 on a synthetic database file. Never opens the app's own insulin-doses.db. */
@RunWith(AndroidJUnit4::class)
class SqliteDoseLedgerDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-insulin-doses-test.db"
    private var now = 1_000L
    private val sha = CalculationRecord("a".repeat(64), "codec=synthetic\ncarbs=60:manual_entry\n", "total=7.0\n")

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun ledger() = SqliteDoseLedger(context, name)
    private fun log(ledger: SqliteDoseLedger) = DoseHistoryLog(ledger, { now }, "test/synthetic")
    private fun state(ledger: SqliteDoseLedger) = (ledger.read() as LedgerRead.Available).state

    @Test fun aNewFileIsAnUnstartedLedger() {
        ledger().use { assertEquals(LedgerState(null, emptyList(), emptyList()), state(it)) }
    }

    @Test fun eventsSurviveReopeningInOrder() {
        ledger().use { l ->
            val log = log(l)
            assertEquals(AppendOutcome.Appended, log.startTracking("t1"))
            now = 2_000
            assertEquals(AppendOutcome.Appended, log.noteDose("d1", "2.5", DoseOrigin.TEST_CALCULATION, sha))
            now = 3_000
            assertEquals(AppendOutcome.Appended, log.noteDose("d2", "1", DoseOrigin.USER_NOTE, null))
            now = 4_000
            assertEquals(AppendOutcome.Appended, log.voidDose("v1", "d2"))
        }
        ledger().use { l ->
            val state = state(l)
            assertEquals(1_000L, state.trackingSinceEpochMs)
            // ADR 0131: the read keeps the fingerprint alone; the whole record is read on its own.
            assertEquals(sha, l.calculation("d1"))
            assertEquals(null, l.calculation("d2"))
            assertEquals(null, l.calculation("none"))
            assertTrue(l.textsWithinBounds())
            assertEquals(listOf(DoseEvent.Dose("d1", 2_000, "test/synthetic", "2.5", DoseOrigin.TEST_CALCULATION, CalculationRecord.unread(sha.inputSha256))),
                state.doses)
            assertEquals(listOf("d2"), state.voided.map { it.eventId })
        }
    }

    @Test fun aRetryIsAReplayAndAnotherContentIsAConflict() {
        ledger().use { l ->
            val log = log(l)
            log.startTracking("t1")
            log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
            now = 9_000
            assertEquals(AppendOutcome.Replayed, log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null))
            assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.EVENT_ID_CONFLICT),
                log.noteDose("d1", "3", DoseOrigin.USER_NOTE, null))
            assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.TRACKING_ALREADY_STARTED), log.startTracking("t2"))
            assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.UNKNOWN_DOSE), log.voidDose("v1", "missing"))
            assertEquals(listOf(1_000L), state(l).doses.map { it.atEpochMs })
        }
    }

    @Test fun rejectedAppendsStoreNothing() {
        ledger().use { l ->
            val log = log(l)
            assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.TRACKING_NOT_STARTED),
                log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null))
            log.startTracking("t1")
            assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.UNITS_NOT_POSITIVE),
                log.noteDose("d1", "0", DoseOrigin.USER_NOTE, null))
        }
        raw().use { db ->
            db.rawQuery("SELECT COUNT(*) FROM dose_events", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1L, c.getLong(0))
            }
        }
    }

    @Test fun rowsCannotBeUpdatedOrDeleted() {
        ledger().use { l -> log(l).startTracking("t1"); log(l).noteDose("d1", "2", DoseOrigin.USER_NOTE, null) }
        raw().use { db ->
            for (sql in listOf("UPDATE dose_events SET units = '9' WHERE event_id = 'd1'", "DELETE FROM dose_events")) {
                try {
                    db.execSQL(sql)
                    fail(sql)
                } catch (expected: android.database.SQLException) {
                    assertTrue(expected.message.orEmpty().contains("dose_ledger.append_only"))
                }
            }
        }
        ledger().use { assertEquals("2", state(it).doses.single().unitsText) }
    }

    @Test fun aForeignOrAlteredFileIsUnsupportedAndLeftUntouched() {
        raw().use { db ->
            db.execSQL("CREATE TABLE other (x INTEGER)")
            db.version = 1
        }
        ledger().use { l ->
            assertEquals(LedgerRead.Failed(DoseLedgerCodes.UNSUPPORTED_SCHEMA), l.read())
            assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.UNSUPPORTED_SCHEMA), log(l).startTracking("t1"))
        }
        raw().use { db ->
            db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'other'", null).use {
                assertTrue(it.moveToFirst())
            }
        }
    }

    @Test fun aNewerFileVersionIsUnsupported() {
        ledger().use { log(it).startTracking("t1") }
        raw().use { it.version = DoseLedgerSchema.VERSION + 1 }
        ledger().use { assertEquals(LedgerRead.Failed(DoseLedgerCodes.UNSUPPORTED_SCHEMA), it.read()) }
    }

    /** ADR 0045: a v1 file gains the v2 columns in place; its rows are read as they were and can be corrected. */
    @Test fun aVersionOneFileIsUpgradedInPlaceWithoutRewritingRows() {
        raw().use { db ->
            DoseLedgerSchema.V1.forEach(db::execSQL)
            db.execSQL("INSERT INTO dose_events (event_id, kind, at_ms, writer, status) VALUES " +
                "('t1', 'tracking_started', 1000, 'test/synthetic', '${DoseLedgerCodes.STATUS}')")
            db.execSQL("INSERT INTO dose_events (event_id, kind, at_ms, writer, units, origin, status) VALUES " +
                "('d1', 'dose', 2000, 'test/synthetic', '2.5', 'user_note', '${DoseLedgerCodes.STATUS}')")
            db.version = 1
        }
        ledger().use { l ->
            assertEquals(listOf(DoseEvent.Dose("d1", 2_000, "test/synthetic", "2.5", DoseOrigin.USER_NOTE, null)), state(l).doses)
            now = 5_000
            val original = state(l).doses.single()
            assertEquals(AppendOutcome.Appended, log(l).correctDose("c1", original, "3", 1_500, "corregida a mano"))
        }
        ledger().use { l ->
            val state = state(l)
            assertEquals(listOf(DoseEvent.Dose("c1", 5_000, "test/synthetic", "3", DoseOrigin.USER_NOTE, null, 1_500,
                "corregida a mano", "d1")), state.doses)
            assertEquals(listOf("d1"), state.replaced.map { it.eventId })
        }
        raw().use { db ->
            assertEquals(DoseLedgerSchema.VERSION, db.version)
            db.rawQuery("SELECT COUNT(*) FROM dose_events", null).use { assertTrue(it.moveToFirst()); assertEquals(3L, it.getLong(0)) }
        }
    }

    /** ADR 0064: a v2 file gains the v3 columns in place; its rows read as before and a new dose keeps both amounts. */
    @Test fun aVersionTwoFileIsUpgradedInPlaceWithoutRewritingRows() {
        raw().use { db ->
            (DoseLedgerSchema.V1 + DoseLedgerSchema.V2).forEach(db::execSQL)
            db.execSQL("INSERT INTO dose_events (event_id, kind, at_ms, writer, status) VALUES " +
                "('t1', 'tracking_started', 1000, 'test/synthetic', '${DoseLedgerCodes.STATUS}')")
            db.execSQL("INSERT INTO dose_events (event_id, kind, at_ms, writer, units, origin, occurred_ms, note, status) " +
                "VALUES ('d1', 'dose', 2000, 'test/synthetic', '2.5', 'user_note', 1500, 'nota', '${DoseLedgerCodes.STATUS}')")
            db.version = 2
        }
        val meal = MealLink("mfp:2026-12-05:Cena", 2, "meal-coverage-v1;synthetic")
        ledger().use { l ->
            assertEquals(listOf(DoseEvent.Dose("d1", 2_000, "test/synthetic", "2.5", DoseOrigin.USER_NOTE, null, 1_500,
                "nota")), state(l).doses)
            now = 5_000
            assertEquals(AppendOutcome.Appended, log(l).noteDose("d2", "3", DoseOrigin.TEST_CALCULATION, sha, "4.5", meal))
        }
        ledger().use { l ->
            val noted = state(l).doses.last()
            assertEquals("3", noted.unitsText)
            assertEquals("4.5", noted.calculatedUnitsText)
            assertEquals(meal, noted.meal)
        }
        raw().use { db ->
            assertEquals(DoseLedgerSchema.VERSION, db.version)
            // The meal columns go together and only a dose row may carry them.
            for (sql in listOf(
                "INSERT INTO dose_events (event_id, kind, at_ms, writer, units, origin, meal_id, status) VALUES " +
                    "('d8', 'dose', 6000, 'w', '1', 'user_note', 'mfp:x', '${DoseLedgerCodes.STATUS}')",
                "INSERT INTO dose_events (event_id, kind, at_ms, writer, calculated_units, status) VALUES " +
                    "('t9', 'tracking_started', 6000, 'w', '1', '${DoseLedgerCodes.STATUS}')",
            )) {
                try {
                    db.execSQL(sql)
                    fail(sql)
                } catch (_: android.database.SQLException) {
                }
            }
        }
    }

    /** ADR 0079: a v3 file gains the mode columns in place; its rows read without modes and a new dose keeps them. */
    @Test fun aVersionThreeFileIsUpgradedInPlaceWithoutRewritingRows() {
        raw().use { db ->
            (DoseLedgerSchema.V1 + DoseLedgerSchema.V2 + DoseLedgerSchema.V3).forEach(db::execSQL)
            db.execSQL("INSERT INTO dose_events (event_id, kind, at_ms, writer, status) VALUES " +
                "('t1', 'tracking_started', 1000, 'test/synthetic', '${DoseLedgerCodes.STATUS}')")
            db.execSQL("INSERT INTO dose_events (event_id, kind, at_ms, writer, units, origin, calculated_units, status) " +
                "VALUES ('d1', 'dose', 2000, 'test/synthetic', '2.5', 'user_note', '3', '${DoseLedgerCodes.STATUS}')")
            db.version = 3
        }
        ledger().use { l ->
            assertEquals(listOf(DoseEvent.Dose("d1", 2_000, "test/synthetic", "2.5", DoseOrigin.USER_NOTE, null,
                calculatedUnitsText = "3")), state(l).doses)
            now = 5_000
            assertEquals(AppendOutcome.Appended, log(l).noteDose("d2", "8", DoseOrigin.TEST_CALCULATION, sha, "8",
                modes = setOf(DoseMode.SICK, DoseMode.ALCOHOL), sickSupplementUnitsText = "3.8"))
        }
        ledger().use { l ->
            val noted = state(l).doses.last()
            assertEquals(setOf(DoseMode.SICK, DoseMode.ALCOHOL), noted.modes)
            assertEquals("3.8", noted.sickSupplementUnitsText)
            assertEquals(emptySet<DoseMode>(), state(l).doses.first().modes)
        }
        raw().use { db ->
            assertEquals(DoseLedgerSchema.VERSION, db.version)
            // Only a dose row carries modes, with known codes; a supplement only on a calculation in sick mode.
            for (sql in listOf(
                "INSERT INTO dose_events (event_id, kind, at_ms, writer, units, origin, modes, status) VALUES " +
                    "('d8', 'dose', 6000, 'w', '1', 'user_note', 'sport', '${DoseLedgerCodes.STATUS}')",
                "INSERT INTO dose_events (event_id, kind, at_ms, writer, units, origin, modes, sick_supplement, status) " +
                    "VALUES ('d9', 'dose', 6000, 'w', '1', 'user_note', 'sick', '1', '${DoseLedgerCodes.STATUS}')",
                "INSERT INTO dose_events (event_id, kind, at_ms, writer, modes, status) VALUES " +
                    "('t9', 'tracking_started', 6000, 'w', 'sick', '${DoseLedgerCodes.STATUS}')",
            )) {
                try {
                    db.execSQL(sql)
                    fail(sql)
                } catch (_: android.database.SQLException) {
                }
            }
        }
    }

    /** ADR 0129: a v4 file gains the insulin in place; its doses stay unstated, read as Fiasp, and a new one keeps its own. */
    @Test fun aVersionFourFileIsUpgradedInPlaceWithoutRewritingRows() {
        raw().use { db ->
            (DoseLedgerSchema.V1 + DoseLedgerSchema.V2 + DoseLedgerSchema.V3 + DoseLedgerSchema.V4).forEach(db::execSQL)
            db.execSQL("INSERT INTO dose_events (event_id, kind, at_ms, writer, status) VALUES " +
                "('t1', 'tracking_started', 1000, 'test/synthetic', '${DoseLedgerCodes.STATUS}')")
            db.execSQL("INSERT INTO dose_events (event_id, kind, at_ms, writer, units, origin, status) " +
                "VALUES ('d1', 'dose', 2000, 'test/synthetic', '2.5', 'user_note', '${DoseLedgerCodes.STATUS}')")
            db.version = 4
        }
        ledger().use { l ->
            assertEquals(listOf(DoseEvent.Dose("d1", 2_000, "test/synthetic", "2.5", DoseOrigin.USER_NOTE, null)), state(l).doses)
            assertEquals(RapidInsulin.FIASP, state(l).doses.single().insulinUsed)
            now = 5_000
            assertEquals(AppendOutcome.Appended, log(l).noteDose("d2", "3", DoseOrigin.USER_NOTE, null,
                insulin = RapidInsulin.NOVORAPID))
        }
        ledger().use { l -> assertEquals(listOf(null, RapidInsulin.NOVORAPID), state(l).doses.map { it.insulin }) }
        raw().use { db ->
            assertEquals(DoseLedgerSchema.VERSION, db.version)
            for (sql in listOf(
                "INSERT INTO dose_events (event_id, kind, at_ms, writer, units, origin, insulin, status) VALUES " +
                    "('d8', 'dose', 6000, 'w', '1', 'user_note', 'other', '${DoseLedgerCodes.STATUS}')",
                "INSERT INTO dose_events (event_id, kind, at_ms, writer, insulin, status) VALUES " +
                    "('t9', 'tracking_started', 6000, 'w', 'fiasp', '${DoseLedgerCodes.STATUS}')",
            )) {
                try {
                    db.execSQL(sql)
                    fail(sql)
                } catch (_: android.database.SQLException) {
                }
            }
        }
    }

    @Test fun correctionsSurviveReopeningAndTheFileRejectsInconsistentOnes() {
        ledger().use { l ->
            val log = log(l)
            log.startTracking("t1")
            now = 2_000
            log.noteDose("d1", "2", DoseOrigin.TEST_CALCULATION, sha)
            now = 3_000
            assertEquals(AppendOutcome.Appended, log.correctDose("c1", state(l).doses.single(), "2", 1_200, null))
            assertEquals(AppendOutcome.Rejected(DoseLedgerCodes.ALREADY_REPLACED), log.voidDose("v1", "d1"))
        }
        ledger().use { l ->
            val corrected = state(l).doses.single()
            assertEquals(1_200L, corrected.takenAtEpochMs)
            // The correction was noted from the dose as read, without its texts, and keeps them (ADR 0131).
            assertEquals(CalculationRecord.unread(sha.inputSha256), corrected.calculation)
            assertEquals(sha, l.calculation(corrected.eventId))
            assertEquals(DoseOrigin.TEST_CALCULATION, corrected.origin)
        }
        raw().use { db ->
            val status = DoseLedgerCodes.STATUS
            for (sql in listOf(
                // A second replacement of the same dose, a target that is not a dose and an instant after the row's own.
                "INSERT INTO dose_events (event_id, kind, at_ms, writer, units, origin, replaces, status) VALUES " +
                    "('c2', 'dose', 4000, 'w', '1', 'user_note', 'd1', '$status')",
                "INSERT INTO dose_events (event_id, kind, at_ms, writer, units, origin, replaces, status) VALUES " +
                    "('c3', 'dose', 4000, 'w', '1', 'user_note', 't1', '$status')",
                "INSERT INTO dose_events (event_id, kind, at_ms, writer, units, origin, occurred_ms, status) VALUES " +
                    "('d9', 'dose', 4000, 'w', '1', 'user_note', 4001, '$status')",
            )) {
                try {
                    db.execSQL(sql)
                    fail(sql)
                } catch (_: android.database.SQLException) {
                }
            }
        }
    }

    @Test fun theAppDatabaseIsDeniedDuringInstrumentation() {
        try {
            SqliteDoseLedger(context)
            fail("the app's own ledger must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(DoseStorageGuard.REAL_DATABASE_DENIED, expected.message)
        }
        val previous = MainActivity.doseLedgerFactory
        MainActivity.doseLedgerFactory = null
        try {
            assertSame(UnavailableDoseLedger, MainActivity.doseLedger(context))
            assertEquals(LedgerRead.Failed(DoseLedgerCodes.UNAVAILABLE_IN_INSTRUMENTATION), UnavailableDoseLedger.read())
        } finally {
            MainActivity.doseLedgerFactory = previous
        }
    }

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)
}
