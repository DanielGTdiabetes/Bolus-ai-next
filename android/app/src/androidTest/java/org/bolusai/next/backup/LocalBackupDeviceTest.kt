package org.bolusai.next.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.backup.BackupCodes
import org.bolusai.backup.BackupInspection
import org.bolusai.backup.RestoreOutcome
import org.bolusai.insulin.LedgerRead
import org.bolusai.next.doses.DoseLedgerSchema
import org.bolusai.next.doses.SqliteDoseLedger
import org.bolusai.next.stats.StoredStatsRange
import org.bolusai.next.supplies.SqliteSupplyStore
import org.bolusai.supplies.SupplyAppendOutcome
import org.bolusai.supplies.SupplyClock
import org.bolusai.supplies.SupplyEntry
import org.bolusai.supplies.SupplyItem
import org.bolusai.supplies.SupplyLog
import org.bolusai.supplies.SupplyRead
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * ADR 0070 with the stores' own Android code, over prefixed synthetic files only: the app's real stores are never
 * opened (LocalBackupGuard and every store guard are active). Written for the device; not run by the JVM build.
 */
@RunWith(AndroidJUnit4::class)
class LocalBackupDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val source = "synthetic-backup-source-"
    private val target = "synthetic-backup-target-"

    private fun clean() {
        for (prefix in listOf(source, target)) {
            BackupRegistry.databases.forEach { spec ->
                for (name in listOf(spec.fileName, DatabaseParticipant.STAGING + spec.fileName,
                        DatabaseParticipant.BASELINE + spec.fileName, DatabaseParticipant.ASIDE + spec.fileName)) {
                    context.deleteDatabase(prefix + name)
                }
            }
            BackupRegistry.preferences.forEach { context.deleteSharedPreferences(prefix + it.fileName) }
            context.deleteSharedPreferences(prefix + LocalBackups.PREFERENCES)
            context.getDatabasePath(prefix + FileSwapCommit.JOURNAL).delete()
        }
    }

    @Before fun setUp() = clean()
    @After fun tearDown() = clean()

    private fun export(backups: LocalBackups): ByteArray =
        ByteArrayOutputStream().also { backups.export(it, 1_765_000_000_000) }.toByteArray()

    private fun supplies(prefix: String) = SqliteSupplyStore(context, prefix + SqliteSupplyStore.DATABASE_NAME)

    @Test fun theRealStoresAreNeverTheTargetUnderInstrumentation() {
        try {
            LocalBackups(context)
            fail("the backup of the real stores was built under instrumentation")
        } catch (e: IllegalStateException) {
            assertEquals(LocalBackupGuard.REAL_STORES_DENIED, e.message)
        }
        assertTrue(LocalBackups.forApp(context) === UnavailableLocalBackups)
    }

    @Test fun storesRoundTripThroughTheirOwnCode() {
        supplies(source).use { store ->
            val state = (store.read() as SupplyRead.Available).state
            // One id per event: the count and the threshold of the needles are two events.
            var next = 0
            val outcome = SupplyLog(store, SupplyClock { 5_000L }, "test/synthetic").save(state,
                listOf(SupplyEntry(SupplyItem.NEEDLES, 12, 3), SupplyEntry(SupplyItem.SENSORS, null, null))) { "s${++next}" }
            assertEquals(SupplyAppendOutcome.Appended, outcome)
        }
        SharedPreferencesFile(context, source + "appearance").write(mapOf("theme" to "DARK"))
        val limits = mapOf(StoredStatsRange.LOW to 70, StoredStatsRange.HIGH to 180)
        SharedPreferencesFile(context, source + StoredStatsRange.FILE).write(limits)
        val bytes = export(LocalBackups(context, source))

        val restoring = LocalBackups(context, target)
        // A new install: Next opens every store once, which creates their files with only what each writes on creation.
        BackupRegistry.databases.forEach { it.open(context, target + it.fileName) }
        assertEquals(emptyList<String>(), restoring.occupied())
        val summary = (restoring.inspect { ByteArrayInputStream(bytes) } as BackupInspection.Valid).summary
        assertEquals(setOf("supplies", "appearance", "glucose-stats"), summary.stores.map { it.id }.toSet())
        assertTrue(restoring.restore { ByteArrayInputStream(bytes) } is RestoreOutcome.Restored)

        supplies(target).use { store ->
            val stock = (store.read() as SupplyRead.Available).state.stock(SupplyItem.NEEDLES)
            assertEquals(12, stock.quantity)
            assertEquals(3, stock.threshold)
        }
        assertEquals(mapOf("theme" to "DARK"), SharedPreferencesFile(context, target + "appearance").read())
        assertEquals(limits, SharedPreferencesFile(context, target + StoredStatsRange.FILE).read())
        assertEquals(1_765_000_000_000, restoring.restoredFromEpochMs())
        assertTrue(restoring.takeReschedule())
        assertEquals(listOf("supplies", "appearance", "glucose-stats"), restoring.occupied())
        assertEquals(BackupCodes.NOT_EMPTY, (restoring.restore { ByteArrayInputStream(bytes) } as RestoreOutcome.Rejected).code)
    }

    @Test fun aDoseLedgerOfVersionOneIsUpgradedByTheLedgerItself() {
        val file = context.getDatabasePath(source + SqliteDoseLedger.DATABASE_NAME).apply { parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            DoseLedgerSchema.V1.forEach(db::execSQL)
            db.execSQL("INSERT INTO dose_events (seq, event_id, kind, at_ms, writer, status) VALUES " +
                "(1, 'e-start', 'tracking_started', 1000, 'test/synthetic', 'local_note_not_treatment_authority')")
            db.execSQL("INSERT INTO dose_events (seq, event_id, kind, at_ms, writer, units, origin, status) VALUES " +
                "(2, 'e-dose', 'dose', 2000, 'test/synthetic', '1.5', 'user_note', 'local_note_not_treatment_authority')")
            db.version = 1
        }
        val bytes = export(LocalBackups(context, source))
        assertTrue(LocalBackups(context, target).restore { ByteArrayInputStream(bytes) } is RestoreOutcome.Restored)
        SqliteDoseLedger(context, target + SqliteDoseLedger.DATABASE_NAME).use { ledger ->
            assertTrue(ledger.read() is LedgerRead.Available)
        }
        SQLiteDatabase.openDatabase(context.getDatabasePath(target + SqliteDoseLedger.DATABASE_NAME).path, null,
            SQLiteDatabase.OPEN_READONLY).use { db -> assertEquals(DoseLedgerSchema.VERSION, db.version) }
    }

    /** ADR 0092 (review S1): the external writes are told before any file is replaced and after, through LocalBackups. */
    @Test fun theExternalWritesSurroundTheRestoreAndCanRefuseIt() {
        supplies(source).use { store ->
            SupplyLog(store, SupplyClock { 5_000L }, "test/synthetic").save((store.read() as SupplyRead.Available).state,
                listOf(SupplyEntry(SupplyItem.NEEDLES, 12, null), SupplyEntry(SupplyItem.SENSORS, null, null))) { "s1" }
        }
        val bytes = export(LocalBackups(context, source))
        val calls = mutableListOf<String>()
        val refusing = object : RestoreParticipant {
            override fun begin(): String = "external_sync.restore_mark_failed".also { calls += "begin" }
            override fun end(restored: Boolean?) { calls += "end:$restored" }
        }
        assertEquals(RestoreOutcome.Rejected("external_sync.restore_mark_failed", listOf(RestoreParticipant.EXTERNAL_WRITES)),
            LocalBackups(context, target, refusing).restore { ByteArrayInputStream(bytes) })
        assertEquals(listOf("begin"), calls)
        assertEquals(emptyList<String>(), LocalBackups(context, target).occupied())
        calls.clear()
        val recording = object : RestoreParticipant {
            override fun begin(): String? = null.also { calls += "begin" }
            override fun end(restored: Boolean?) { calls += "end:$restored" }
        }
        assertTrue(LocalBackups(context, target, recording).restore { ByteArrayInputStream(bytes) } is RestoreOutcome.Restored)
        assertEquals(listOf("begin", "end:true"), calls)
    }

    @Test fun aPhoneWithDataKeepsItsData() {
        supplies(source).use { store ->
            SupplyLog(store, SupplyClock { 5_000L }, "test/synthetic").save((store.read() as SupplyRead.Available).state,
                listOf(SupplyEntry(SupplyItem.NEEDLES, 12, null), SupplyEntry(SupplyItem.SENSORS, null, null))) { "s1" }
        }
        val bytes = export(LocalBackups(context, source))
        supplies(target).use { store ->
            SupplyLog(store, SupplyClock { 6_000L }, "test/synthetic").save((store.read() as SupplyRead.Available).state,
                listOf(SupplyEntry(SupplyItem.NEEDLES, 4, null), SupplyEntry(SupplyItem.SENSORS, null, null))) { "t1" }
        }
        val outcome = LocalBackups(context, target).restore { ByteArrayInputStream(bytes) }
        assertEquals(RestoreOutcome.Rejected(BackupCodes.NOT_EMPTY, listOf("supplies")), outcome)
        supplies(target).use { store ->
            assertEquals(4, (store.read() as SupplyRead.Available).state.stock(SupplyItem.NEEDLES).quantity)
        }
    }
}
