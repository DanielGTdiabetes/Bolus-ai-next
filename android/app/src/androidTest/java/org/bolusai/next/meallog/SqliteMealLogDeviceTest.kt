package org.bolusai.next.meallog

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.meallog.MealAppendOutcome
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealHistoryLog
import org.bolusai.meallog.MealLogCodes
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealLogState
import org.bolusai.meallog.MealMode
import org.bolusai.meallog.MealNote
import org.bolusai.next.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0037 on a synthetic database file. Never opens the app's own meal-log.db. */
@RunWith(AndroidJUnit4::class)
class SqliteMealLogDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-meal-log-test.db"
    private var now = 1_000L

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun store() = SqliteMealLog(context, name)
    private fun log(store: SqliteMealLog) = MealHistoryLog(store, { now }, "test/synthetic")
    private fun state(store: SqliteMealLog) = (store.read() as MealLogRead.Available).state

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)

    @Test fun aNewFileIsAnUnstartedLog() {
        store().use { assertEquals(MealLogState(null, emptyList(), emptyList()), state(it)) }
    }

    @Test fun eventsSurviveReopeningInOrderWithUnknownNutrientsStillUnknown() {
        store().use { s ->
            val log = log(s)
            assertEquals(MealAppendOutcome.Appended, log.startTracking("t1"))
            now = 2_000
            assertEquals(MealAppendOutcome.Appended,
                log.noteMeal("m1", MealNote("45.5", fiberText = "6", name = "Comida sintética"), "d1"))
            now = 3_000
            assertEquals(MealAppendOutcome.Appended, log.noteMeal("m2", MealNote("0", "0", "12", "30")))
            now = 4_000
            assertEquals(MealAppendOutcome.Appended, log.voidMeal("v1", "m2"))
        }
        store().use { s ->
            val state = state(s)
            assertEquals(1_000L, state.trackingSinceEpochMs)
            assertEquals(listOf(MealEvent.Meal("m1", 2_000, "test/synthetic", "45.5", "6", null, null, "Comida sintética", "d1")),
                state.meals)
            assertEquals(listOf(MealEvent.Meal("m2", 3_000, "test/synthetic", "0", "0", "12", "30", null, null)), state.voided)
        }
    }

    @Test fun aRetryIsAReplayAndRejectedAppendsStoreNothing() {
        store().use { s ->
            val log = log(s)
            assertEquals(MealAppendOutcome.Rejected(MealLogCodes.TRACKING_NOT_STARTED), log.noteMeal("m1", MealNote("10")))
            log.startTracking("t1")
            log.noteMeal("m1", MealNote("10"))
            now = 9_000
            assertEquals(MealAppendOutcome.Replayed, log.noteMeal("m1", MealNote("10")))
            assertEquals(MealAppendOutcome.Rejected(MealLogCodes.EVENT_ID_CONFLICT), log.noteMeal("m1", MealNote("11")))
            assertEquals(MealAppendOutcome.Rejected(MealLogCodes.QUANTITY_NOT_CANONICAL), log.noteMeal("m2", MealNote("1,5")))
            assertEquals(MealAppendOutcome.Rejected(MealLogCodes.UNKNOWN_MEAL), log.voidMeal("v1", "missing"))
            assertEquals(listOf(1_000L), state(s).meals.map { it.atEpochMs })
        }
        raw().use { db ->
            db.rawQuery("SELECT COUNT(*) FROM meal_events", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(2L, c.getLong(0))
            }
        }
    }

    @Test fun rowsCannotBeUpdatedOrDeleted() {
        store().use { s -> log(s).startTracking("t1"); log(s).noteMeal("m1", MealNote("10")) }
        raw().use { db ->
            for (sql in listOf("UPDATE meal_events SET carbs = '99' WHERE event_id = 'm1'", "DELETE FROM meal_events")) {
                try {
                    db.execSQL(sql)
                    fail(sql)
                } catch (expected: android.database.SQLException) {
                    assertTrue(expected.message.orEmpty().contains("meal_log.append_only"))
                }
            }
        }
        store().use { assertEquals("10", state(it).meals.single().carbsText) }
    }

    @Test fun aForeignAlteredOrNewerFileIsUnsupportedAndLeftUntouched() {
        raw().use { db ->
            db.execSQL("CREATE TABLE other (x INTEGER)")
            db.version = 1
        }
        store().use { s ->
            assertEquals(MealLogRead.Failed(MealLogCodes.UNSUPPORTED_SCHEMA), s.read())
            assertEquals(MealAppendOutcome.Rejected(MealLogCodes.UNSUPPORTED_SCHEMA), log(s).startTracking("t1"))
        }
        raw().use { db ->
            db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'other'", null).use {
                assertTrue(it.moveToFirst())
            }
        }
        context.deleteDatabase(name)
        store().use { log(it).startTracking("t1") }
        raw().use { it.version = 5 }
        store().use { assertEquals(MealLogRead.Failed(MealLogCodes.UNSUPPORTED_SCHEMA), it.read()) }
    }

    /** ADR 0045: a v1 file gains the v2 columns in place; its rows are read as they were and can be corrected. */
    @Test fun aVersionOneFileIsUpgradedInPlaceAndCorrectionsSurviveReopening() {
        raw().use { db ->
            MealLogSchema.V1.forEach(db::execSQL)
            db.execSQL("INSERT INTO meal_events (event_id, kind, at_ms, writer, status) VALUES " +
                "('t1', 'tracking_started', 1000, 'test/synthetic', '${MealLogCodes.STATUS}')")
            db.execSQL("INSERT INTO meal_events (event_id, kind, at_ms, writer, carbs, name, dose_event_id, status) VALUES " +
                "('m1', 'meal', 2000, 'test/synthetic', '40', 'Arroz', 'd1', '${MealLogCodes.STATUS}')")
            db.version = 1
        }
        store().use { s ->
            val original = state(s).meals.single()
            assertEquals(MealEvent.Meal("m1", 2_000, "test/synthetic", "40", null, null, null, "Arroz", "d1"), original)
            now = 5_000
            assertEquals(MealAppendOutcome.Appended,
                log(s).correctMeal("c1", original, MealNote("45", null, "8", null, "Arroz con pollo"), 1_500, "media ración"))
            assertEquals(MealAppendOutcome.Rejected(MealLogCodes.ALREADY_REPLACED), log(s).voidMeal("v1", "m1"))
        }
        store().use { s ->
            val state = state(s)
            assertEquals(listOf(MealEvent.Meal("c1", 5_000, "test/synthetic", "45", null, "8", null, "Arroz con pollo", "d1",
                1_500, "media ración", "m1")), state.meals)
            assertEquals(listOf("m1"), state.replaced.map { it.eventId })
        }
        raw().use { db ->
            assertEquals(4, db.version)
            try {
                db.execSQL("INSERT INTO meal_events (event_id, kind, at_ms, writer, carbs, replaces, status) VALUES " +
                    "('c2', 'meal', 6000, 'w', '1', 'm1', '${MealLogCodes.STATUS}')")
                fail("a meal is replaced at most once")
            } catch (_: android.database.SQLException) {
            }
        }
    }

    /** ADR 0079: a v2 file gains the modes column in place; its rows read without modes and a new meal keeps them. */
    @Test fun aVersionTwoFileIsUpgradedInPlaceAndANewMealKeepsItsModes() {
        raw().use { db ->
            (MealLogSchema.V1 + MealLogSchema.V2).forEach(db::execSQL)
            db.execSQL("INSERT INTO meal_events (event_id, kind, at_ms, writer, status) VALUES " +
                "('t1', 'tracking_started', 1000, 'test/synthetic', '${MealLogCodes.STATUS}')")
            db.execSQL("INSERT INTO meal_events (event_id, kind, at_ms, writer, carbs, note, status) VALUES " +
                "('m1', 'meal', 2000, 'test/synthetic', '40', 'nota', '${MealLogCodes.STATUS}')")
            db.version = 2
        }
        store().use { s ->
            assertEquals(MealEvent.Meal("m1", 2_000, "test/synthetic", "40", null, null, null, null, null, note = "nota"),
                state(s).meals.single())
            now = 5_000
            assertEquals(MealAppendOutcome.Appended, log(s).noteMeal("m2", MealNote("30"), modes = setOf(MealMode.SICK)))
        }
        store().use { s -> assertEquals(listOf(emptySet<MealMode>(), setOf(MealMode.SICK)), state(s).meals.map { it.modes }) }
        raw().use { db ->
            assertEquals(4, db.version)
            for (sql in listOf(
                "INSERT INTO meal_events (event_id, kind, at_ms, writer, carbs, modes, status) VALUES " +
                    "('m8', 'meal', 6000, 'w', '1', 'sport', '${MealLogCodes.STATUS}')",
                "INSERT INTO meal_events (event_id, kind, at_ms, writer, modes, status) VALUES " +
                    "('t9', 'tracking_started', 6000, 'w', 'sick', '${MealLogCodes.STATUS}')",
            )) {
                try {
                    db.execSQL(sql)
                    fail(sql)
                } catch (_: android.database.SQLException) {
                }
            }
        }
    }

    /** ADR 0113: a v3 file gains the rescue column in place; its rows are meals and a new rescue keeps its mark. */
    @Test fun aVersionThreeFileIsUpgradedInPlaceAndItsMealsAreNotRescues() {
        raw().use { db ->
            (MealLogSchema.V1 + MealLogSchema.V2 + MealLogSchema.V3).forEach(db::execSQL)
            db.execSQL("INSERT INTO meal_events (event_id, kind, at_ms, writer, status) VALUES " +
                "('t1', 'tracking_started', 1000, 'test/synthetic', '${MealLogCodes.STATUS}')")
            db.execSQL("INSERT INTO meal_events (event_id, kind, at_ms, writer, carbs, name, modes, status) VALUES " +
                "('m1', 'meal', 2000, 'test/synthetic', '15', 'Rescate', 'sick', '${MealLogCodes.STATUS}')")
            db.version = 3
        }
        store().use { s ->
            assertEquals(MealEvent.Meal("m1", 2_000, "test/synthetic", "15", null, null, null, "Rescate", null,
                modes = setOf(MealMode.SICK)), state(s).meals.single())
            now = 5_000
            assertEquals(MealAppendOutcome.Appended, log(s).noteRescue("r1", "15", 4_000))
            assertEquals(MealAppendOutcome.Replayed, log(s).noteRescue("r1", "15", 4_000))
            assertEquals(MealAppendOutcome.Appended,
                log(s).correctMeal("r2", state(s).meals.single { it.eventId == "r1" }, MealNote("20"), 3_000, null))
        }
        store().use { s ->
            assertEquals(listOf("m1" to false, "r2" to true),
                state(s).meals.map { it.eventId to it.rescue }.sortedBy { it.first })
        }
        raw().use { db ->
            assertEquals(4, db.version)
            for (sql in listOf(
                "INSERT INTO meal_events (event_id, kind, at_ms, writer, carbs, rescue, status) VALUES " +
                    "('m8', 'meal', 6000, 'w', '1', 2, '${MealLogCodes.STATUS}')",
                "INSERT INTO meal_events (event_id, kind, at_ms, writer, carbs, dose_event_id, rescue, status) VALUES " +
                    "('m9', 'meal', 6000, 'w', '1', 'd1', 1, '${MealLogCodes.STATUS}')",
                "INSERT INTO meal_events (event_id, kind, at_ms, writer, void_of, rescue, status) VALUES " +
                    "('v9', 'void', 6000, 'w', 'm1', 1, '${MealLogCodes.STATUS}')",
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
            SqliteMealLog(context)
            fail("the app's own meal log must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(MealLogStorageGuard.REAL_DATABASE_DENIED, expected.message)
        }
        val previous = MainActivity.mealLogFactory
        MainActivity.mealLogFactory = null
        try {
            assertSame(UnavailableMealLog, MainActivity.mealLogStore(context))
            assertEquals(MealLogRead.Failed(MealLogCodes.UNAVAILABLE_IN_INSTRUMENTATION), UnavailableMealLog.read())
        } finally {
            MainActivity.mealLogFactory = previous
        }
    }
}
