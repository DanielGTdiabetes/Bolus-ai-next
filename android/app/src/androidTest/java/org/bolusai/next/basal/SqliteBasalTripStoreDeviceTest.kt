package org.bolusai.next.basal

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.basal.BasalTrip
import org.bolusai.basal.BasalTripRules
import org.bolusai.basal.TripDirection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0124 on a synthetic database file, and the names of the zones of the phone. Never opens the app's basal-trip.db. */
@RunWith(AndroidJUnit4::class)
class SqliteBasalTripStoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-basal-trip-test.db"
    private val trip = BasalTrip("Europe/Madrid", "America/New_York", 1_000L, 900_000_000L, "20.5", 1_320)

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun <T> withStore(block: (SqliteBasalTripStore) -> T): T = SqliteBasalTripStore(context, name).use(block)

    @Test fun oneTripIsKeptReplacedAndCancelledAcrossRestarts() {
        withStore { assertEquals(BasalTripRead.Available(null), it.read()) }
        withStore { assertNull(it.save(trip, 5L)) }
        withStore { assertEquals(BasalTripRead.Available(trip), it.read()) }
        val other = BasalTrip("Europe/Madrid", "Pacific/Auckland", 2_000L, null, "20", 0, TripDirection.EAST, TripDirection.WEST)
        withStore { assertNull(it.save(other, 6L)) }
        withStore { assertEquals(BasalTripRead.Available(other), it.read()) }
        raw().use { db -> db.rawQuery("SELECT COUNT(*) FROM basal_trip", null).use { it.moveToFirst(); assertEquals(1, it.getInt(0)) } }
        withStore { assertNull(it.save(null, 7L)) }
        withStore { assertEquals(BasalTripRead.Available(null), it.read()) }
    }

    @Test fun aRowThatIsNoTripIsRefusedByTheFile() {
        withStore { it.save(trip, 5L) }
        val status = BasalTripRules.STATUS
        raw().use { db ->
            for (values in listOf(
                "2, 1, 'A', 'B', 1, 2, '20', 5, NULL, NULL, '$status'",
                "1, 1, 'A', 'A', 1, 2, '20', 5, NULL, NULL, '$status'",
                "1, 1, 'A', 'B', 2, 2, '20', 5, NULL, NULL, '$status'",
                "1, 1, 'A', 'B', 1, 2, '20', 1440, NULL, NULL, '$status'",
                "1, 1, 'A', 'B', 1, 2, '20', 5, 'north', NULL, '$status'",
                "1, 1, 'A', 'B', 1, 2, '20', 5, NULL, NULL, 'approved'",
            )) {
                db.execSQL("DELETE FROM basal_trip")
                try {
                    db.execSQL("INSERT INTO basal_trip (id, saved_at_ms, home_zone, destination_zone, departure_ms, return_ms, " +
                        "usual_units, usual_minute, outbound_direction, return_direction, status) VALUES ($values)")
                    fail("must be refused: $values")
                } catch (_: SQLiteConstraintException) {
                }
            }
        }
    }

    @Test fun aForeignOrNewerFileIsNeverNoTrip() {
        withStore { it.save(trip, 5L) }
        raw().use { it.version = 2 }
        withStore {
            assertEquals(BasalTripRead.Failed(BasalTripStoreCodes.UNSUPPORTED_SCHEMA), it.read())
            assertEquals(BasalTripStoreCodes.UNSUPPORTED_SCHEMA, it.save(null, 6L))
        }
        context.deleteDatabase(name)
        raw().use { db -> db.execSQL("CREATE TABLE other (x INTEGER)"); db.version = 1 }
        withStore { assertEquals(BasalTripRead.Failed(BasalTripStoreCodes.UNSUPPORTED_SCHEMA), it.read()) }
    }

    @Test fun theAppDatabaseIsDeniedDuringInstrumentation() {
        try {
            SqliteBasalTripStore(context)
            fail("the app's own trip must not open during instrumentation")
        } catch (expected: IllegalStateException) {
            assertEquals(BasalTripGuard.REAL_DATABASE_DENIED, expected.message)
        }
        assertSame(UnavailableBasalTripStore, BasalTrips.store(context))
        assertEquals(BasalTripNow.Unknown(BasalTripStoreCodes.UNAVAILABLE_IN_INSTRUMENTATION, false), BasalTrips.now(context, 1L))
    }

    @Test fun theCitiesOfThePhoneHaveTheirSpanishNames() {
        assertEquals("Nueva York (Estados Unidos)", AndroidTripCities.city("America/New_York").label)
        assertEquals("Europe/Madrid", TripCitySearch.find(AndroidTripCities.all, "madrid").first().id)
        assertTrue(TripCitySearch.find(AndroidTripCities.all, "seul").any { it.id == "Asia/Seoul" })
        assertTrue(AndroidTripCities.all.all { it.name.isNotBlank() })
    }

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)
}
