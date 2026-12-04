package org.bolusai.next.alerts

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.engine.alerts.AlertGlucose
import org.bolusai.engine.alerts.AlertInput
import org.bolusai.engine.alerts.AlertIob
import org.bolusai.engine.alerts.AlertMeals
import org.bolusai.engine.alerts.AlertMode
import org.bolusai.engine.alerts.AlertPreferences
import org.bolusai.engine.alerts.AlertReading
import org.bolusai.engine.alerts.CandidateGlucoseAlerts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0049 on a synthetic database file. Never opens the app's own glucose-alerts.db, sets an alarm or shows a notice. */
@RunWith(AndroidJUnit4::class)
class SqliteGlucoseAlertStoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "synthetic-glucose-alerts-test.db"
    private val now = 1_791_799_200_000L
    private val preferences = AlertPreferences(true, AlertMode.ACTIVE, 22 * 60 + 30, 6 * 60 + 45, 15, 60)

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun store() = SqliteGlucoseAlertStore(context, name)
    private fun data(store: GlucoseAlertStore) = (store.read() as GlucoseAlertRead.Available).data

    private fun raw(): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)

    private fun cycleOnce(): GlucoseAlertData {
        var ids = 0
        val input = AlertInput(now, AlertGlucose.Readings(listOf(AlertReading(now - 60_000, 70))), AlertIob.Unknown("x"),
            AlertMeals.Known(emptyList()))
        return store().use { s ->
            (s.update { d -> d.copy(episodes = CandidateGlucoseAlerts.cycle(d.episodes, d.preferences!!, input, 43_200) {
                "e${++ids}"
            }.episodes) } as GlucoseAlertRead.Available).data
        }
    }

    @Test fun nothingIsChosenUntilSavedAndEverythingSurvivesReopening() {
        store().use { s -> assertEquals(GlucoseAlertData(null, emptyList()), data(s)) }
        store().use { s -> s.update { it.copy(preferences = preferences) } }
        val after = cycleOnce()
        assertEquals("hypo_risk:active", after.episodes.single().fingerprint)
        store().use { s -> assertEquals(after, data(s)) }
        // A change that writes nothing leaves the store as it was.
        store().use { s -> assertEquals(after, (s.update { null } as GlucoseAlertRead.Available).data) }
    }

    @Test fun aChangeThatDropsAnEpisodeIsRefusedAndNothingIsWritten() {
        store().use { s -> s.update { it.copy(preferences = preferences) } }
        val after = cycleOnce()
        store().use { s ->
            assertEquals(GlucoseAlertRead.Failed(GlucoseAlertCodes.CORRUPT_ROW), s.update { it.copy(episodes = emptyList()) })
            assertEquals(after, data(s))
        }
    }

    @Test fun aRowOfAnotherRuleSetOrSchemaMakesTheStoreUnreadable() {
        store().use { s -> s.update { it.copy(preferences = preferences) } }
        cycleOnce()
        raw().use { it.execSQL("UPDATE alert_episodes SET rule_set = 'other'") }
        store().use { s -> assertEquals(GlucoseAlertRead.Failed(GlucoseAlertCodes.CORRUPT_ROW), s.read()) }
        raw().use { db ->
            try {
                db.execSQL("UPDATE alert_preferences SET quiet_end_minute = quiet_start_minute")
                fail("equal quiet hours were stored")
            } catch (expected: android.database.SQLException) {
                assertTrue(expected.message.orEmpty().contains("CHECK"))
            }
            db.execSQL("CREATE TABLE extra (x)")
        }
        store().use { s -> assertEquals(GlucoseAlertRead.Failed(GlucoseAlertCodes.UNSUPPORTED_SCHEMA), s.read()) }
    }

    @Test fun theAppsOwnFileIsDeniedDuringInstrumentation() {
        assertTrue(GlucoseAlertStorageGuard.active)
        try {
            SqliteGlucoseAlertStore(context)
            fail("the app's own glucose-alerts.db was opened")
        } catch (expected: IllegalStateException) {
            assertEquals(GlucoseAlertStorageGuard.REAL_DATABASE_DENIED, expected.message)
        }
        assertNull(GlucoseAlerts.storeFactory)
        assertEquals(GlucoseAlertRead.Failed(GlucoseAlertCodes.UNAVAILABLE_IN_INSTRUMENTATION), GlucoseAlerts.store(context).read())
    }
}
