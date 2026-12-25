package org.bolusai.next.zone

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.basal.PhoneZoneStay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0123 on a synthetic database file. Never opens the app's own phone-zones.db. */
@RunWith(AndroidJUnit4::class)
class SqlitePhoneZoneStoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-phone-zones-test.db"

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() {
        PhoneZones.storeFactory = null
        context.deleteDatabase(name)
    }

    private fun <T> withStore(block: (SqlitePhoneZoneStore) -> T): T {
        val store = SqlitePhoneZoneStore(context, name)
        try { return block(store) } finally { store.close() }
    }

    @Test fun aChangeKeepsTheLastCheckBeforeItAcrossRestarts() {
        withStore { assertEquals(PhoneZoneRead.Available(emptyList()), it.read()) }
        withStore { assertNull(it.observe("Europe/Madrid", 1_000L)) }
        withStore { assertNull(it.observe("Europe/Madrid", 4_000L)) }
        // The clock moved back: the last check stays where it was.
        withStore { assertNull(it.observe("Europe/Madrid", 3_000L)) }
        withStore { assertNull(it.observe("America/New_York", 9_000L)) }
        withStore { assertNull(it.observe("Europe/Madrid", 12_000L)) }
        withStore {
            assertEquals(PhoneZoneRead.Available(listOf(PhoneZoneStay("Europe/Madrid", 1_000L, null),
                PhoneZoneStay("America/New_York", 9_000L, 4_000L), PhoneZoneStay("Europe/Madrid", 12_000L, 9_000L))), it.read())
        }
    }

    @Test fun whatWasObservedIsNeverRewritten() {
        withStore { it.observe("Europe/Madrid", 1_000L); it.observe("America/New_York", 9_000L) }
        raw().use { db ->
            for (sql in listOf(
                "UPDATE zone_stays SET zone_id = 'Asia/Tokyo' WHERE seq = 1",
                "DELETE FROM zone_stays",
                "UPDATE zone_last_check SET at_ms = 1",
                "DELETE FROM zone_last_check",
                "INSERT INTO zone_last_check (id, at_ms) VALUES (2, 1)",
                "INSERT INTO zone_stays (zone_id, first_seen_ms) VALUES ('Asia/Tokyo', 1)",
                "INSERT INTO zone_stays (zone_id, first_seen_ms, previous_last_seen_ms) VALUES ('', 1, 1)",
            )) {
                try {
                    db.execSQL(sql)
                    fail("must be refused: $sql")
                } catch (_: SQLiteConstraintException) {
                }
            }
        }
    }

    @Test fun aMissingRowOrAForeignOrNewerFileIsNeverNoChange() {
        withStore { it.observe("Europe/Madrid", 1_000L) }
        raw().use { it.execSQL("INSERT INTO zone_stays (seq, zone_id, first_seen_ms, previous_last_seen_ms) VALUES (3, 'Asia/Tokyo', 5, 4)") }
        withStore {
            assertEquals(PhoneZoneRead.Failed(PhoneZoneCodes.CORRUPT_ROW), it.read())
            assertEquals(PhoneZoneCodes.CORRUPT_ROW, it.observe("Europe/Madrid", 9_000L))
        }
        raw().use { it.version = 2 }
        withStore { assertEquals(PhoneZoneRead.Failed(PhoneZoneCodes.UNSUPPORTED_SCHEMA), it.read()) }
        context.deleteDatabase(name)
        raw().use { db -> db.execSQL("CREATE TABLE other (x INTEGER)"); db.version = 1 }
        withStore {
            assertEquals(PhoneZoneRead.Failed(PhoneZoneCodes.UNSUPPORTED_SCHEMA), it.read())
            assertEquals(PhoneZoneCodes.UNSUPPORTED_SCHEMA, it.observe("Europe/Madrid", 9_000L))
        }
        raw().use { db -> db.rawQuery("SELECT COUNT(*) FROM other", null).use { it.moveToFirst(); assertEquals(0, it.getInt(0)) } }
    }

    @Test fun observingNotesTheZoneOfNowBeforeReading() {
        PhoneZones.storeFactory = { SqlitePhoneZoneStore(it, name) }
        PhoneZones.observe(context, 1_000L, "Europe/Madrid")
        assertEquals(PhoneZoneRead.Available(listOf(PhoneZoneStay("Europe/Madrid", 1_000L, null),
            PhoneZoneStay("America/New_York", 9_000L, 1_000L))), PhoneZones.observe(context, 9_000L, "America/New_York"))
    }

    @Test fun theAppDatabaseIsDeniedDuringInstrumentation() {
        try {
            SqlitePhoneZoneStore(context)
            fail("the app's own record must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(PhoneZoneGuard.REAL_DATABASE_DENIED, expected.message)
        }
        assertSame(UnavailablePhoneZoneStore, PhoneZones.store(context))
        assertEquals(PhoneZoneRead.Failed(PhoneZoneCodes.UNAVAILABLE_IN_INSTRUMENTATION),
            PhoneZones.observe(context, 1L, "Europe/Madrid"))
    }

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)
}
