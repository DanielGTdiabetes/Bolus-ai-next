package org.bolusai.next.supplies

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.next.MainActivity
import org.bolusai.supplies.ExpiryDeclaration
import org.bolusai.supplies.ExpiryItem
import org.bolusai.supplies.SupplyAppendOutcome
import org.bolusai.supplies.SupplyClock
import org.bolusai.supplies.SupplyCodes
import org.bolusai.supplies.SupplyEntry
import org.bolusai.supplies.SupplyItem
import org.bolusai.supplies.SupplyLog
import org.bolusai.supplies.SupplyRead
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0052 and ADR 0118 on a synthetic database file. Never opens the app's own supplies.db and posts no notice. */
@RunWith(AndroidJUnit4::class)
class SqliteSupplyStoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-supplies-test.db"
    private var now = 10_000L
    private var ids = 0

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun <T> withStore(block: (SqliteSupplyStore) -> T): T {
        val store = SqliteSupplyStore(context, name)
        try { return block(store) } finally { store.close() }
    }

    private fun log(store: SqliteSupplyStore) = SupplyLog(store, SupplyClock { now }, "test/synthetic")
    private fun state(store: SqliteSupplyStore) = (store.read() as SupplyRead.Available).state

    private fun count(store: SqliteSupplyStore, quantity: Int?, threshold: Int?) =
        log(store).save(state(store), listOf(SupplyEntry(SupplyItem.NEEDLES, quantity, threshold),
            SupplyEntry(SupplyItem.SENSORS, null, null))) { "c${ids++}" }

    @Test fun aNewFileKnowsNothing() {
        withStore { s ->
            val stock = state(s).stock(SupplyItem.NEEDLES)
            assertNull(stock.quantity)
            assertNull(stock.threshold)
            assertFalse(stock.low)
        }
    }

    @Test fun countsUsesAndNoticesSurviveReopening() {
        withStore { s ->
            assertEquals(SupplyAppendOutcome.Appended, count(s, 3, 3))
            now = 20_000
            assertEquals(SupplyAppendOutcome.Appended, log(s).use(SupplyItem.NEEDLES, "dose-1"))
            assertTrue(state(s).noticeDue(SupplyItem.NEEDLES, "2026-12-04"))
            assertEquals(SupplyAppendOutcome.Appended, log(s).noticed(SupplyItem.NEEDLES, "2026-12-04", 2))
        }
        withStore { s ->
            val state = state(s)
            assertEquals(2, state.stock(SupplyItem.NEEDLES).quantity)
            assertTrue(state.stock(SupplyItem.NEEDLES).low)
            assertFalse(state.noticeDue(SupplyItem.NEEDLES, "2026-12-04"))
            assertTrue(state.noticeDue(SupplyItem.NEEDLES, "2026-12-05"))
        }
    }

    @Test fun aDoseUsesOneNeedleOnceAndNeverBelowZero() {
        withStore { s ->
            count(s, 1, null)
            assertEquals(SupplyAppendOutcome.Appended, log(s).use(SupplyItem.NEEDLES, "dose-1"))
            assertEquals(SupplyAppendOutcome.Replayed, log(s).use(SupplyItem.NEEDLES, "dose-1"))
            assertEquals(SupplyAppendOutcome.Appended, log(s).use(SupplyItem.NEEDLES, "dose-2"))
            assertEquals(0, state(s).stock(SupplyItem.NEEDLES).quantity)
        }
    }

    @Test fun rowsCannotBeUpdatedOrDeleted() {
        withStore { count(it, 5, 2) }
        raw().use { db ->
            for (sql in listOf("UPDATE supply_events SET quantity = 9", "DELETE FROM supply_events")) {
                try {
                    db.execSQL(sql)
                    fail(sql)
                } catch (expected: android.database.SQLException) {
                    assertTrue(expected.message.orEmpty().contains("supplies.append_only"))
                }
            }
        }
        withStore { assertEquals(5, state(it).stock(SupplyItem.NEEDLES).quantity) }
    }

    @Test fun aForeignOrNewerFileIsUnsupported() {
        raw().use { db ->
            db.execSQL("CREATE TABLE other (x INTEGER)")
            db.version = 1
        }
        withStore { s ->
            assertEquals(SupplyRead.Failed(SupplyCodes.UNSUPPORTED_SCHEMA), s.read())
            assertEquals(SupplyAppendOutcome.Rejected(SupplyCodes.UNSUPPORTED_SCHEMA), log(s).use(SupplyItem.NEEDLES, "d"))
        }
        context.deleteDatabase(name)
        withStore { count(it, 5, null) }
        raw().use { it.version = SupplySchema.VERSION + 1 }
        withStore { assertEquals(SupplyRead.Failed(SupplyCodes.UNSUPPORTED_SCHEMA), it.read()) }
    }

    @Test fun aVersionOneFileIsUpgradedKeepingEveryCount() {
        raw().use { db ->
            SupplySchema.V1.forEach(db::execSQL)
            db.execSQL("INSERT INTO supply_events (seq, event_id, at_ms, writer, item, kind, quantity, status) " +
                "VALUES (1, 's1', 1000, 'w', 'supplies_needles', 'count', 10, 'local_inventory_not_clinical')")
            db.execSQL("INSERT INTO supply_events (seq, event_id, at_ms, writer, item, kind, dose_event_id, status) " +
                "VALUES (2, 's2', 2000, 'w', 'supplies_needles', 'use', 'dose-1', 'local_inventory_not_clinical')")
            db.version = 1
        }
        // The notices and the screen can open the file at once.
        val other = SqliteSupplyStore(context, name)
        try {
            withStore { s ->
                val state = state(s)
                assertEquals(9, state.stock(SupplyItem.NEEDLES).quantity)
                assertEquals(setOf("dose-1"), state.stock(SupplyItem.NEEDLES).uses)
                assertEquals(2, state.events.size)
                assertTrue(state.expiry.events.isEmpty())
                assertEquals(state, state(other))
                assertEquals(SupplyAppendOutcome.Appended, log(s).use(SupplyItem.NEEDLES, "dose-2"))
            }
        } finally {
            other.close()
        }
        raw().use { assertEquals(2, it.version) }
        withStore { assertEquals(8, state(it).stock(SupplyItem.NEEDLES).quantity) }
    }

    @Test fun aChangedVersionOneFileIsNotUpgraded() {
        raw().use { db ->
            SupplySchema.V1.forEach(db::execSQL)
            db.execSQL("CREATE TABLE other (x INTEGER)")
            db.version = 1
        }
        withStore { assertEquals(SupplyRead.Failed(SupplyCodes.UNSUPPORTED_SCHEMA), it.read()) }
        raw().use { assertEquals(1, it.version) }
    }

    @Test fun datesAndTheirNoticesSurviveReopeningAndAreAppendOnly() {
        val pen = ExpiryDeclaration("Azul", "2026-12-01", 28, noticeDays = 2)
        val glucagon = ExpiryDeclaration(expiresDay = "2028-02-29", quantity = 1)
        withStore { s ->
            assertEquals(SupplyAppendOutcome.Appended, log(s).save(state(s), listOf(SupplyEntry(SupplyItem.NEEDLES, 5, null)),
                mapOf(ExpiryItem.RAPID_PEN_1 to pen, ExpiryItem.GLUCAGON to glucagon)) { "c${ids++}" })
            assertEquals(SupplyAppendOutcome.Appended, log(s).expiryNoticed(ExpiryItem.RAPID_PEN_1, "2026-12-27"))
        }
        withStore { s ->
            assertEquals(pen, state(s).expiry.of(ExpiryItem.RAPID_PEN_1))
            assertEquals(glucagon, state(s).expiry.of(ExpiryItem.GLUCAGON))
            assertEquals(ExpiryDeclaration.NONE, state(s).expiry.of(ExpiryItem.BASAL_PEN))
            assertTrue(state(s).expiry.noticedOn(ExpiryItem.RAPID_PEN_1, "2026-12-27"))
            assertEquals(SupplyAppendOutcome.Replayed, log(s).expiryNoticed(ExpiryItem.RAPID_PEN_1, "2026-12-27"))
            assertEquals(5, state(s).stock(SupplyItem.NEEDLES).quantity)
        }
        raw().use { db ->
            for (sql in listOf("UPDATE supply_expiry_events SET lasts_days = 90", "DELETE FROM supply_expiry_events")) {
                try {
                    db.execSQL(sql)
                    fail(sql)
                } catch (expected: android.database.SQLException) {
                    assertTrue(expected.message.orEmpty().contains("supplies.append_only"))
                }
            }
        }
    }

    @Test fun theAppDatabaseIsDeniedDuringInstrumentation() {
        try {
            SqliteSupplyStore(context)
            fail("the app's own supplies must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(SupplyStorageGuard.REAL_DATABASE_DENIED, expected.message)
        }
        val previous = MainActivity.supplyStoreFactory
        MainActivity.supplyStoreFactory = null
        try {
            assertSame(UnavailableSupplyStore, MainActivity.supplyStore(context))
        } finally {
            MainActivity.supplyStoreFactory = previous
        }
    }

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)
}
