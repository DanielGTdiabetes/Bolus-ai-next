package org.bolusai.next.externalsync

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.externalsync.Delivery
import org.bolusai.externalsync.DeliveryKind
import org.bolusai.externalsync.DeliveryState
import org.bolusai.externalsync.ExternalSyncCodes
import org.bolusai.externalsync.GlucoseReading
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0092 on a synthetic database file. Never opens the app's own external-sync.db and sends nothing. */
@RunWith(AndroidJUnit4::class)
class SqliteExternalSyncStoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-external-sync-test.db"
    private val t0 = 1_782_388_800_000L

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun <T> withStore(block: (SqliteExternalSyncStore) -> T): T = SqliteExternalSyncStore(context, name).use(block)

    private fun delivery(id: String, state: DeliveryState = DeliveryState.PENDING, attempts: Int = 0,
                         updatedAt: Long = t0 + 1) = Delivery(Delivery.key(DeliveryKind.NIGHTSCOUT_TREATMENT, id),
        DeliveryKind.NIGHTSCOUT_TREATMENT, id, t0, state, code = "c", detail = "d", payload = "[{}]", sentPayload = null,
        remoteId = null, attempts = attempts, nextAttemptAtEpochMs = t0 + 60_000, manual = true, createdAtEpochMs = t0,
        updatedAtEpochMs = updatedAt)

    private fun snapshot(store: ExternalSyncStore) = (store.read() as ExternalSyncRead.Available).snapshot

    @Test fun aNewFileHoldsNothing() {
        withStore { assertEquals(ExternalSyncSnapshot(emptyMap(), emptySet(), null), snapshot(it)) }
    }

    @Test fun everyFieldSurvivesReopening() {
        val stored = delivery("a")
        withStore { store ->
            assertNull(store.put(listOf(stored)))
            assertNull(store.uploaded(listOf(GlucoseReading(t0, 120)), t0, 0))
            assertNull(store.glucosePass(GlucosePassRecord(t0, null, 2, t0 - 1)))
        }
        withStore { store ->
            val read = snapshot(store)
            assertEquals(mapOf(stored.key to stored), read.deliveries)
            assertEquals(setOf(t0), read.uploaded)
            assertEquals(GlucosePassRecord(t0, null, 2, t0 - 1), read.glucose)
        }
    }

    @Test fun aRowTheChecksRefuseRollsBackTheWholeWrite() {
        withStore { store ->
            assertEquals(ExternalSyncCodes.STORE_WRITE_FAILED, store.put(listOf(delivery("ok"), delivery("bad", attempts = -1))))
            assertTrue(snapshot(store).deliveries.isEmpty())
        }
    }

    /** Review M5: a wall clock that stepped back never makes a write fail; the update instant is the creation one. */
    @Test fun aClockThatSteppedBackIsStoredAtTheCreationInstant() {
        withStore { store ->
            assertNull(store.put(listOf(delivery("back", updatedAt = t0 - 3_600_000L))))
            assertEquals(t0, snapshot(store).deliveries.values.single().updatedAtEpochMs)
        }
    }

    @Test fun aForeignOrLaterFileIsReportedAndLeftUntouched() {
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { db ->
            db.execSQL("CREATE TABLE something_else (x INTEGER)")
            db.version = 1
        }
        withStore { assertEquals(ExternalSyncRead.Failed(ExternalSyncCodes.STORE_UNSUPPORTED_SCHEMA), it.read()) }
        context.deleteDatabase(name)
        withStore { assertNull(it.put(listOf(delivery("a")))) }
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { it.version = 2 }
        withStore { store ->
            assertEquals(ExternalSyncRead.Failed(ExternalSyncCodes.STORE_UNSUPPORTED_SCHEMA), store.read())
            assertEquals(ExternalSyncCodes.STORE_UNSUPPORTED_SCHEMA, store.put(listOf(delivery("b"))))
        }
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT count(*) FROM deliveries", null).use { it.moveToFirst(); assertEquals(1, it.getInt(0)) }
        }
    }
}
