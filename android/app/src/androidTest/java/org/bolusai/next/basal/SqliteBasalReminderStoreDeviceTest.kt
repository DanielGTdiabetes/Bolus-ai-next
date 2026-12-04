package org.bolusai.next.basal

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.basal.BasalReminderStatus
import org.bolusai.basal.BasalReminderTime
import org.bolusai.next.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0051 on a synthetic database file. Never opens the app's own basal-reminder.db nor sets a real alarm. */
@RunWith(AndroidJUnit4::class)
class SqliteBasalReminderStoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-basal-reminder-test.db"

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun <T> withStore(block: (SqliteBasalReminderStore) -> T): T {
        val store = SqliteBasalReminderStore(context, name)
        try { return block(store) } finally { store.close() }
    }

    @Test fun noTimeUntilTheUserDeclaresOne() {
        withStore { assertEquals(ReminderRead.Available(null), it.read()) }
    }

    @Test fun theTimeAndTheDayStatusSurviveReopening() {
        withStore { s ->
            assertNull(s.save(BasalReminderTime(18 * 60 + 5)))
            assertNull(s.setStatus("2026-12-04", BasalReminderStatus.Snoozed(1_000L)))
            assertNull(s.setStatus("2026-12-04", BasalReminderStatus.Dismissed))
        }
        withStore { s ->
            assertEquals(ReminderRead.Available(BasalReminderTime(18 * 60 + 5)), s.read())
            assertEquals(BasalReminderStatus.Dismissed, s.status("2026-12-04"))
            assertNull(s.status("2026-12-05"))
            assertNull(s.save(null))
            assertEquals(ReminderRead.Available(null), s.read())
        }
    }

    @Test fun aForeignOrNewerFileIsUnsupported() {
        raw().use { db ->
            db.execSQL("CREATE TABLE other (x INTEGER)")
            db.version = 1
        }
        withStore { s ->
            assertEquals(ReminderRead.Failed(BasalReminderCodes.UNSUPPORTED_SCHEMA), s.read())
            assertEquals(BasalReminderCodes.UNSUPPORTED_SCHEMA, s.save(BasalReminderTime(60)))
        }
        context.deleteDatabase(name)
        withStore { it.save(BasalReminderTime(60)) }
        raw().use { it.version = 2 }
        withStore { assertEquals(ReminderRead.Failed(BasalReminderCodes.UNSUPPORTED_SCHEMA), it.read()) }
    }

    @Test fun theAppDatabaseIsDeniedDuringInstrumentation() {
        try {
            SqliteBasalReminderStore(context)
            fail("the app's own reminder settings must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(BasalReminderGuard.REAL_DATABASE_DENIED, expected.message)
        }
        val previous = MainActivity.reminderStoreFactory
        MainActivity.reminderStoreFactory = null
        try {
            assertSame(UnavailableBasalReminderStore, MainActivity.reminderStore(context))
        } finally {
            MainActivity.reminderStoreFactory = previous
        }
    }

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)
}
