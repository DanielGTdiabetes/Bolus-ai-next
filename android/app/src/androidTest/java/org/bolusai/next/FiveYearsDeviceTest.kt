package org.bolusai.next

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.core.database.sqlite.transaction
import org.bolusai.dexcomg7.ObservationIds
import org.bolusai.dexcomg7.ObservationLatestRead
import org.bolusai.dexcomg7.ObservationWindowRead
import org.bolusai.insulin.AppendOutcome
import org.bolusai.insulin.CalculationRecord
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealLogRead
import org.bolusai.next.doses.SqliteDoseLedger
import org.bolusai.next.glucose.dexcom.storage.AndroidTransmitterHasher
import org.bolusai.next.glucose.dexcom.storage.SqliteDexcomObservationStore
import org.bolusai.next.meallog.SqliteMealLog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR 0131: the logs that are never pruned, with five years of invented data: a reading every five minutes and five
 * calculated doses and meals a day. What each screen and each Dexcom reading asks of them is timed and reported.
 */
@RunWith(AndroidJUnit4::class)
class FiveYearsDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val names = listOf("synthetic-five-years-dexcom.db", "synthetic-five-years-doses.db", "synthetic-five-years-meals.db")
    private val start = 1_600_000_000L

    @Before fun clean() = names.forEach { context.deleteDatabase(it) }
    @After fun cleanUp() = names.forEach { context.deleteDatabase(it) }

    private fun fill(name: String, vararg sql: String) =
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.transaction {
                sql.forEach(db::execSQL)
            }
        }

    private fun numbers(count: Int) = "WITH RECURSIVE n(i) AS (SELECT 0 UNION ALL SELECT i + 1 FROM n WHERE i < ${count - 1}) "

    /** The median of five runs, reported to the console of the run. */
    private fun time(what: String, block: () -> Unit): Long {
        val runs = List(5) { val at = SystemClock.elapsedRealtimeNanos(); block(); (SystemClock.elapsedRealtimeNanos() - at) / 1_000_000 }
        val median = runs.sorted()[2]
        instrumentation.sendStatus(0, Bundle().apply { putString("five_years", "$what: $median ms $runs") })
        return median
    }

    private fun size(name: String) = instrumentation.sendStatus(0, Bundle().apply {
        putString("five_years", "$name: ${context.getDatabasePath(name).length() / 1_000_000} MB")
    })

    @Test fun fiveYearsOfReadings() {
        val count = 5 * 365 * 288
        fun store() = SqliteDexcomObservationStore(context, names[0], ObservationIds { error("read_only") }, AndroidTransmitterHasher)
        store().use { it.latest() }
        fill(names[0], numbers(count) + "INSERT INTO dexcom_messages(message_id, received_at_ms, provenance, policy_version, " +
            "holder_set_sha256, outcome, contract, new_readings, duplicate_readings, conflicting_readings, collapsed_in_message, " +
            "unknown_top_level, unknown_reading, unreportable_unknown) SELECT 'message-0000-0000-0000-' || i, ($start + i * 300) * 1000, " +
            "'approved_permission_set', 'synthetic', '${"b".repeat(64)}', 'observed', 'modified-dexcom-g7-broadcast-observed-v1', " +
            "1, 0, 0, 0, '', '', 0 FROM n",
            numbers(count) + "INSERT INTO dexcom_readings(observation_id, message_id, idx, transmitter_sha256, producer_timestamp, " +
                "producer_value, producer_trend, egv_tx_time, status) SELECT 'reading-0000-0000-0000-' || i, 'message-0000-0000-0000-' || i, 0, " +
                "'${"a".repeat(62)}' || (10 + (i / 2880) % 80), $start + i * 300, 100 + i % 90, 'Flat', $start + i * 300, " +
                "'not_approved_for_use' FROM n")
        size(names[0])
        val last = start + (count - 1) * 300L
        time("dexcom latest") { store().use {
            assertEquals(last, (it.latestOfExisting() as ObservationLatestRead.Loaded).latest.readings.single().producerTimestamp)
        } }
        for ((what, hours) in listOf("1 h" to 1, "24 h" to 24, "14 d" to 336, "90 d" to 2160)) time("dexcom window $what") {
            store().use {
                assertEquals(hours * 12 + 1, (it.windowOfExisting(last - hours * 3600L, last) as ObservationWindowRead.Loaded).window.readings.size)
            }
        }
        time("dexcom summary") { store().use { it.summaryOfExisting() } }
    }

    private val notes = 5 * 365 * 5

    private fun fillNotes(count: Int = notes) {
        SqliteDoseLedger(context, names[1]).use { it.append(DoseEvent.TrackingStarted("t", start * 1000, "test")) }
        val texts = "'codec=synthetic' || char(10) || replace(hex(zeroblob(700)), '0', 'q') || i, 'total=' || i || char(10) || replace(hex(zeroblob(2600)), '0', 'r')"
        fill(names[1], numbers(count) + "INSERT INTO dose_events(event_id, kind, at_ms, writer, units, origin, calculation_sha256, " +
            "calculation_request, calculation_result, status) SELECT 'dose-' || i, 'dose', ($start + i * 17280) * 1000, 'test', '4.5', " +
            "'test_calculation', '${"c".repeat(64)}', $texts, 'local_note_not_treatment_authority' FROM n")
        SqliteMealLog(context, names[2]).use { it.read() }
        fill(names[2], "INSERT INTO meal_events(event_id, kind, at_ms, writer, status) VALUES('t', 'tracking_started', ${start * 1000}, 'test', " +
            "'local_note_not_treatment_authority')",
            numbers(count) + "INSERT INTO meal_events(event_id, kind, at_ms, writer, carbs, fiber, fat, protein, name, dose_event_id, status) " +
                "SELECT 'meal-' || i, 'meal', ($start + i * 17280) * 1000, 'test', '48', '6', '12', '20', 'Comida inventada', 'dose-' || i, " +
                "'local_note_not_treatment_authority' FROM n")
    }

    /** The longest stops of the screen while it opens each tab with five years of notes. */
    @Test fun theScreensWithFiveYearsOfNotes() = screens(notes)

    /** The same screens with a week of notes: what they cost whatever the length of the logs. */
    @Test fun theScreensWithAWeekOfNotes() = screens(35)

    private fun screens(count: Int) {
        fillNotes(count)
        MainActivity.profileRepositoryFactory = { org.bolusai.next.profile.SqliteClinicalProfileRepository(it, null) }
        MainActivity.doseLedgerFactory = { SqliteDoseLedger(it, names[1]) }
        MainActivity.mealLogFactory = { SqliteMealLog(it, names[2]) }
        MainActivity.clock = { (start + count * 17280L) * 1000 }
        try {
            androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                for (tag in listOf("tab:/bolus", "tab:/", "link:/history", "tab:/bolus", "tab:/", "link:/history")) {
                    instrumentation.waitForIdleSync()
                    var at = 0L
                    var there = false
                    scenario.onActivity { activity ->
                        val shell = activity.findViewById<android.view.View>(R.id.app_shell)
                        at = SystemClock.elapsedRealtime()
                        there = shell.findViewWithTag<android.view.View>(tag)?.performClick() == true
                        at = SystemClock.elapsedRealtime() - at
                    }
                    instrumentation.sendStatus(0, Bundle().apply { putString("five_years", "$count notes, $tag $there: $at ms") })
                }
            }
        } finally {
            MainActivity.profileRepositoryFactory = null
            MainActivity.doseLedgerFactory = null
            MainActivity.mealLogFactory = null
            MainActivity.clock = { System.currentTimeMillis() }
        }
    }

    /** «Espacio en el teléfono» measures this phone: only the sizes are looked at. */
    @Test fun theSpaceOfThisPhoneCanBeMeasured() {
        val use = requireNotNull(org.bolusai.next.status.StorageUse.read(context))
        org.junit.Assert.assertTrue(use.totalBytes > 0 && use.freeBytes > 0)
    }

    @Test fun fiveYearsOfDosesAndMeals() {
        val count = notes
        fillNotes()
        size(names[1]); size(names[2])
        time("doses read") { SqliteDoseLedger(context, names[1]).use {
            assertEquals(count, (it.read() as LedgerRead.Available).state.doses.size)
        } }
        var id = 0
        time("dose append") { SqliteDoseLedger(context, names[1]).use {
            id += 1
            assertEquals(AppendOutcome.Appended, it.append(DoseEvent.Dose("new-$id", (start + 200_000_000L) * 1000, "test", "4",
                DoseOrigin.TEST_CALCULATION, CalculationRecord("d".repeat(64), "codec=x\n", "total=4\n"))))
        } }
        time("meals read") { SqliteMealLog(context, names[2]).use {
            assertEquals(count, (it.read() as MealLogRead.Available).state.meals.size)
        } }
    }
}
