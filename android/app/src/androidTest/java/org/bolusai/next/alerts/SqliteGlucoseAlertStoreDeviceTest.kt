package org.bolusai.next.alerts

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.engine.alerts.AlertAction
import org.bolusai.engine.alerts.AlertEventState
import org.bolusai.engine.alerts.AlertGlucose
import org.bolusai.engine.alerts.AlertInput
import org.bolusai.engine.alerts.AlertIob
import org.bolusai.engine.alerts.AlertMeals
import org.bolusai.engine.alerts.AlertMode
import org.bolusai.engine.alerts.AlertPreferences
import org.bolusai.engine.alerts.AlertReading
import org.bolusai.engine.alerts.CandidateGlucoseAlertRules
import org.bolusai.engine.alerts.CandidateGlucoseAlerts
import org.bolusai.engine.alerts.HighAnswer
import org.bolusai.engine.alerts.HighEvent
import org.bolusai.engine.alerts.LowAnswer
import org.bolusai.engine.alerts.LowEvent
import org.bolusai.engine.alerts.LowLevel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0053 on a synthetic database file. Never opens the app's own glucose-alerts.db, sets an alarm or shows a notice. */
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

    /** ADR 0122: a v1 file gains the two empty tables; its preferences and episodes are read as they were. */
    @Test fun aVersionOneFileIsUpgradedInPlaceAndTheAnswersSurviveReopening() {
        raw().use { db ->
            GlucoseAlertSchema.V1.forEach(db::execSQL)
            db.execSQL("INSERT INTO alert_preferences VALUES (1, 1, 'active', 1350, 405, 15, 60)")
            db.execSQL("INSERT INTO alert_episodes (id, fingerprint, kind, severity, status, variant, route, opened_at_ms, " +
                "updated_at_ms, last_notified_at_ms, acknowledged_at_ms, rule_set) VALUES ('e1', 'hypo_risk:active', 'hypo_risk', " +
                "'critical', 'monitoring', 'hypo_risk', 'forecast', 1000, 2000, 1000, 2000, '${CandidateGlucoseAlertRules.ID}')")
            db.version = 1
        }
        val full = AlertEventState(
            LowEvent(AlertReading(3_000, 61), LowAnswer(AlertAction.DISMISS, 2_000, LowLevel.LOW, AlertReading(1_900, 66),
                2_500, 67, recovered = true, steadySinceEpochMs = 2_900), 2_100, LowLevel.EARLY),
            HighEvent(3_000, HighAnswer(AlertAction.SNOOZE, 2_000), 1_000, 2_900))
        val sparse = AlertEventState(LowEvent(null, LowAnswer(AlertAction.SNOOZE, 2_000, LowLevel.RAPID_DROP, null, 2_000, null)))
        store().use { s ->
            val before = data(s)
            assertEquals(preferences, before.preferences)
            assertEquals(listOf("e1"), before.episodes.map { it.id })
            assertEquals(AlertEventState(), before.events)
            s.update { it.copy(events = full) }
        }
        store().use { s ->
            assertEquals(full, data(s).events)
            s.update { it.copy(events = sparse) }
            assertEquals(sparse, data(s).events)
            s.update { it.copy(events = AlertEventState()) }
            assertEquals(AlertEventState(), data(s).events)
        }
        raw().use { db ->
            assertEquals(2, db.version)
            try {
                db.execSQL("UPDATE alert_low_event SET latest_at_ms = 1")
                fail("a reading without its value was stored")
            } catch (_: android.database.SQLException) {
            }
        }
    }

    /** ADR 0122: a silence that cannot be read is no silence, and the rest of the store is still read. */
    @Test fun anAnswerOfAnotherRuleSetIsForgottenAndTheEpisodesAreStillRead() {
        store().use { s -> s.update { it.copy(preferences = preferences) } }
        val after = cycleOnce()
        store().use { s -> s.update { it.copy(events = AlertEventState(
            LowEvent(answer = LowAnswer(AlertAction.SNOOZE, 2_000, LowLevel.LOW, null, 2_000, null)),
            HighEvent(answer = HighAnswer(AlertAction.SNOOZE, 2_000)))) } }
        raw().use { db ->
            db.execSQL("UPDATE alert_low_event SET rule_set = 'other'")
            db.execSQL("UPDATE alert_high_event SET rule_set = 'other'")
        }
        store().use { s -> assertEquals(after.copy(events = AlertEventState()), data(s)) }
    }

    @Test fun anAlteredVersionOneFileIsNotUpgraded() {
        raw().use { db ->
            GlucoseAlertSchema.V1.forEach(db::execSQL)
            db.execSQL("CREATE TABLE extra (x)")
            db.version = 1
        }
        store().use { s -> assertEquals(GlucoseAlertRead.Failed(GlucoseAlertCodes.UNSUPPORTED_SCHEMA), s.read()) }
        raw().use { assertEquals(1, it.version) }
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
