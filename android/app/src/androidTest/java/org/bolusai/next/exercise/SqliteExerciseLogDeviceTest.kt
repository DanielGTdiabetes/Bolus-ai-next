package org.bolusai.next.exercise

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.exercise.ExerciseAppendOutcome
import org.bolusai.exercise.ExerciseEvent
import org.bolusai.exercise.ExerciseHistory
import org.bolusai.exercise.ExerciseIntensity
import org.bolusai.exercise.ExerciseLogCodes
import org.bolusai.exercise.ExerciseLogRead
import org.bolusai.exercise.ExerciseLogState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0115 on a synthetic database file. Never opens the app's own exercise-log.db. */
@RunWith(AndroidJUnit4::class)
class SqliteExerciseLogDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-exercise-log-test.db"
    private val minute = 60_000L
    private var now = 100 * minute

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun store() = SqliteExerciseLog(context, name)
    private fun log(store: SqliteExerciseLog) = ExerciseHistory(store, { now }, "test/synthetic")
    private fun state(store: SqliteExerciseLog) = (store.read() as ExerciseLogRead.Available).state

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)

    @Test fun aNewFileHasNoSessions() {
        store().use { assertEquals(ExerciseLogState(emptyList()), state(it)) }
    }

    @Test fun sessionsTheirEndTheirCorrectionAndTheirVoidSurviveReopening() {
        store().use { s ->
            val log = log(s)
            assertEquals(ExerciseAppendOutcome.Appended, log.note("s1", 10 * minute, 45, ExerciseIntensity.HIGH, "Bici"))
            assertEquals(ExerciseAppendOutcome.Appended, log.start("s2", ExerciseIntensity.LOW))
        }
        store().use { s ->
            val running = requireNotNull(state(s).running)
            assertEquals(ExerciseEvent.Session("s2", 100 * minute, "test/synthetic", 100 * minute, null, ExerciseIntensity.LOW), running)
            now = 130 * minute
            assertEquals(ExerciseAppendOutcome.Appended, log(s).finish("s3", running))
            assertEquals(ExerciseAppendOutcome.Appended, log(s).void("v1", "s1"))
        }
        store().use { s ->
            val state = state(s)
            assertEquals(listOf(ExerciseEvent.Session("s3", 130 * minute, "test/synthetic", 100 * minute, 30,
                ExerciseIntensity.LOW, null, "s2")), state.sessions)
            assertEquals(listOf(ExerciseEvent.Session("s1", 100 * minute, "test/synthetic", 10 * minute, 45,
                ExerciseIntensity.HIGH, "Bici")), state.voided)
            assertEquals(listOf("s2"), state.replaced.map { it.eventId })
        }
    }

    @Test fun aRetryIsAReplayAndRejectedAppendsStoreNothing() {
        store().use { s ->
            val log = log(s)
            assertEquals(ExerciseAppendOutcome.Appended, log.note("s1", 10 * minute, 45, ExerciseIntensity.LOW))
            now += minute
            assertEquals(ExerciseAppendOutcome.Replayed, log.note("s1", 10 * minute, 45, ExerciseIntensity.LOW))
            assertEquals(ExerciseAppendOutcome.Rejected(ExerciseLogCodes.EVENT_ID_CONFLICT),
                log.note("s1", 10 * minute, 46, ExerciseIntensity.LOW))
            assertEquals(ExerciseAppendOutcome.Rejected(ExerciseLogCodes.STARTED_AFTER_NOTE),
                log.note("s2", now + minute, 45, ExerciseIntensity.LOW))
            assertEquals(ExerciseAppendOutcome.Rejected(ExerciseLogCodes.UNKNOWN_SESSION), log.void("v1", "missing"))
        }
        raw().use { db ->
            db.rawQuery("SELECT COUNT(*) FROM exercise_events", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1L, c.getLong(0))
            }
        }
    }

    @Test fun rowsCannotBeUpdatedOrDeleted() {
        store().use { log(it).note("s1", 10 * minute, 45, ExerciseIntensity.LOW) }
        raw().use { db ->
            for (sql in listOf("UPDATE exercise_events SET minutes = 1 WHERE event_id = 's1'", "DELETE FROM exercise_events")) {
                try {
                    db.execSQL(sql)
                    fail(sql)
                } catch (expected: android.database.SQLException) {
                    assertTrue(expected.message.orEmpty().contains("exercise_log.append_only"))
                }
            }
        }
        store().use { assertEquals(45, state(it).sessions.single().durationMinutes) }
    }

    @Test fun aForeignOrNewerFileIsUnsupportedAndLeftUntouched() {
        raw().use { db ->
            db.execSQL("CREATE TABLE other (x INTEGER)")
            db.version = 1
        }
        store().use { s ->
            assertEquals(ExerciseLogRead.Failed(ExerciseLogCodes.UNSUPPORTED_SCHEMA), s.read())
            assertEquals(ExerciseAppendOutcome.Rejected(ExerciseLogCodes.UNSUPPORTED_SCHEMA), log(s).start("s1", ExerciseIntensity.LOW))
        }
        raw().use { db ->
            db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'other'", null).use {
                assertTrue(it.moveToFirst())
            }
        }
        context.deleteDatabase(name)
        store().use { log(it).start("s1", ExerciseIntensity.LOW) }
        raw().use { it.version = 2 }
        store().use { assertEquals(ExerciseLogRead.Failed(ExerciseLogCodes.UNSUPPORTED_SCHEMA), it.read()) }
    }

    @Test fun instrumentationNeverOpensTheAppsOwnLogNorItsSwitch() {
        assertTrue(ExerciseStorageGuard.active)
        assertSame(UnavailableExerciseLog, ExerciseLogs.open(context))
        assertTrue(ExerciseLowAlert.switch(context) is VolatileExerciseLowAlertSwitch)
        assertFalse(ExerciseLowAlert.switch(context).enabled)
        try {
            SqliteExerciseLog(context).close()
            fail("The app's own exercise log must stay closed")
        } catch (expected: IllegalStateException) {
            assertEquals(ExerciseStorageGuard.REAL_DATABASE_DENIED, expected.message)
        }
    }
}
