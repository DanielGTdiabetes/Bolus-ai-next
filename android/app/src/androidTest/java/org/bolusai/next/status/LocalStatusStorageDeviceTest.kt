package org.bolusai.next.status

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.bolusai.status.ClearTechnicalLog
import org.bolusai.status.DiagnosticEvent
import org.bolusai.status.DiagnosticLogCodes
import org.bolusai.status.DiagnosticLogRead
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.StoreFacts
import org.bolusai.status.StoreKind
import org.bolusai.status.StoreSpec
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/**
 * ADR 0065 on SQLite: the technical log keeps its bound, clearing it empties that file only, and the read-only look at
 * a store reports absence, version and failures without creating or changing anything. Synthetic files only; the
 * app's own files stay closed by the instrumentation barrier.
 */
@RunWith(AndroidJUnit4::class)
class LocalStatusStorageDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dir = File(context.cacheDir, "status-device-test").apply { mkdirs() }
    private val logName = "status-test-diagnostic-log.db"

    @After fun cleanUp() {
        context.deleteDatabase(logName)
        dir.deleteRecursively()
    }

    private fun sha(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes())

    @Test fun theAppsOwnLogIsDeniedDuringInstrumentation() {
        assertTrue(LocalStatusGuard.active)
        val denied = runCatching { SqliteDiagnosticLog(context) }.exceptionOrNull()
        assertEquals(LocalStatusGuard.REAL_DATABASE_DENIED, denied?.message)
        assertTrue(TechnicalLog.open(context) === UnavailableDiagnosticLog)
    }

    @Test fun theInstalledStatisticsLimitsAreNotReadDuringInstrumentation() {
        assertEquals(org.bolusai.status.StatsLimitsFacts.Unavailable(AndroidStatusProviders.STATS_UNAVAILABLE_IN_INSTRUMENTATION),
            AndroidStatusProviders.statsLimits(context))
    }

    @Test fun appendKeepsTheNewestOfEachSourceAndReadsInOrder() {
        SqliteDiagnosticLog(context, logName).use { log ->
            repeat(DiagnosticLogCodes.MAX_EVENTS + 5) {
                assertEquals(null, log.append(DiagnosticEvent(it.toLong(), "glucose_alerts", DiagnosticOutcome.OK, "glucose_alerts.evaluated")))
            }
            log.append(DiagnosticEvent(10_000, "mfp_link", DiagnosticOutcome.FAILED, "mfp.page.challenge"))
            val events = (log.read() as DiagnosticLogRead.Available).events
            assertEquals(DiagnosticLogCodes.MAX_EVENTS + 1, events.size)
            assertEquals(5L, events.first().atEpochMs)
            assertEquals("mfp.page.challenge", events.last().code)
        }
    }

    @Test fun clearingEmptiesTheLogAndLeavesAnotherStoreByteForByte() {
        val clinical = File(dir, "synthetic-clinical.db")
        SQLiteDatabase.openOrCreateDatabase(clinical, null).use {
            it.execSQL("CREATE TABLE doses (id TEXT PRIMARY KEY, units TEXT)")
            it.execSQL("INSERT INTO doses VALUES ('d1', 'synthetic')")
        }
        val before = sha(clinical)
        SqliteDiagnosticLog(context, logName).use { log ->
            log.append(DiagnosticEvent(1, "basal_reminder", DiagnosticOutcome.OK, "basal_reminder.notified"))
            assertEquals(null, ClearTechnicalLog(log) { 2 }.run())
            assertEquals(listOf(DiagnosticLogCodes.CLEARED), (log.read() as DiagnosticLogRead.Available).events.map { it.code })
        }
        assertArrayEquals(before, sha(clinical))
        SQLiteDatabase.openDatabase(clinical.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM doses", null).use { it.moveToFirst(); assertEquals(1, it.getInt(0)) }
        }
    }

    @Test fun theProbeLooksWithoutCreatingOrChanging() {
        val probe = StoreProbe({ File(dir, it) }, { false })
        val spec = StoreSpec("synthetic.db", "Sintético", 2, StoreKind.CLINICAL)
        assertEquals(StoreFacts.Absent, probe.look(spec))
        assertFalse(File(dir, "synthetic.db").exists())
        SQLiteDatabase.openOrCreateDatabase(File(dir, "synthetic.db"), null).use { it.version = 1 }
        val before = sha(File(dir, "synthetic.db"))
        val facts = probe.look(spec) as StoreFacts.Present
        assertEquals(1, facts.version)
        assertTrue(facts.sizeBytes > 0)
        assertArrayEquals(before, sha(File(dir, "synthetic.db")))
        File(dir, "garbage.db").writeText("not a database")
        assertTrue(probe.look(spec.copy(file = "garbage.db")) is StoreFacts.Unreadable)
        assertTrue(StoreProbe({ File(dir, it) }).look(spec) is StoreFacts.Unavailable)
    }
}
