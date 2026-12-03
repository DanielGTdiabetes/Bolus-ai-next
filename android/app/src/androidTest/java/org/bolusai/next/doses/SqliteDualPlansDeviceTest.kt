package org.bolusai.next.doses

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.insulin.AppendOutcome
import org.bolusai.insulin.DualPlanCodes
import org.bolusai.insulin.DualPlanEvent
import org.bolusai.insulin.DualPlanOutcome
import org.bolusai.insulin.DualPlanRead
import org.bolusai.next.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0038 on a synthetic database file. Never opens the app's own dual-plans.db and never sets an alarm. */
@RunWith(AndroidJUnit4::class)
class SqliteDualPlansDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-dual-plans-test.db"
    private val writer = "test/synthetic"
    private val hour = 3_600_000L

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun store() = SqliteDualPlans(context, name)
    private fun state(store: SqliteDualPlans) = (store.read() as DualPlanRead.Available).state
    private val opened = DualPlanEvent.Opened("p1", 1_000, writer, "d1", "5.6", "2.4", 120, "8")

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)

    @Test fun aPlanSurvivesReopeningAndClosesOnce() {
        store().use { s ->
            assertTrue(state(s).plans.isEmpty())
            assertEquals(AppendOutcome.Appended, s.append(opened))
            assertEquals(AppendOutcome.Replayed, s.append(opened.copy(atEpochMs = 5_000)))
            assertEquals(AppendOutcome.Rejected(DualPlanCodes.EVENT_ID_CONFLICT), s.append(opened.copy(laterUnitsText = "3")))
        }
        store().use { s ->
            val plan = state(s).pending(2_000, 6 * hour)!!
            assertEquals(opened, plan.opened)
            assertEquals(1_000 + 120 * 60_000L, plan.dueAtEpochMs)
            assertEquals(AppendOutcome.Rejected(DualPlanCodes.CLOSE_WITHOUT_DOSE),
                s.append(DualPlanEvent.Closed("c1", 3_000, writer, "p1", DualPlanOutcome.GIVEN, null)))
            val given = DualPlanEvent.Closed("c1", 3_000, writer, "p1", DualPlanOutcome.GIVEN, "d2")
            assertEquals(AppendOutcome.Appended, s.append(given))
            assertEquals(AppendOutcome.Rejected(DualPlanCodes.ALREADY_CLOSED),
                s.append(DualPlanEvent.Closed("c2", 4_000, writer, "p1", DualPlanOutcome.CANCELLED, null)))
        }
        store().use { s ->
            assertNull(state(s).pending(5_000, 6 * hour))
            assertEquals(DualPlanOutcome.GIVEN, state(s).plans.single().closed?.outcome)
            assertEquals("d2", state(s).plans.single().closed?.secondDoseEventId)
        }
    }

    @Test fun rowsCannotBeUpdatedOrDeletedAndAForeignFileIsLeftUntouched() {
        store().use { it.append(opened) }
        raw().use { db ->
            for (sql in listOf("UPDATE dual_plan_events SET later_units = '9'", "DELETE FROM dual_plan_events")) {
                try {
                    db.execSQL(sql)
                    fail(sql)
                } catch (expected: android.database.SQLException) {
                    assertTrue(expected.message.orEmpty().contains("dual_plan.append_only"))
                }
            }
            db.version = 2
        }
        store().use { s ->
            assertEquals(DualPlanRead.Failed(DualPlanCodes.UNSUPPORTED_SCHEMA), s.read())
            assertEquals(AppendOutcome.Rejected(DualPlanCodes.UNSUPPORTED_SCHEMA), s.append(opened.copy(eventId = "p2")))
        }
    }

    @Test fun theAppDatabaseIsDeniedDuringInstrumentation() {
        try {
            SqliteDualPlans(context)
            fail("the app's own dual plans must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(DualPlanStorageGuard.REAL_DATABASE_DENIED, expected.message)
        }
        val previous = MainActivity.dualPlanFactory
        MainActivity.dualPlanFactory = null
        try {
            assertSame(UnavailableDualPlans, MainActivity.dualPlanStore(context))
            assertEquals(DualPlanRead.Failed(DualPlanCodes.UNAVAILABLE_IN_INSTRUMENTATION), UnavailableDualPlans.read())
        } finally {
            MainActivity.dualPlanFactory = previous
        }
    }
}
