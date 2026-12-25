package org.bolusai.next.backup

import org.bolusai.backup.BackupCodes
import org.bolusai.backup.BackupFormat
import org.bolusai.backup.BackupHeader
import org.bolusai.backup.BackupInspection
import org.bolusai.backup.BackupValue
import org.bolusai.backup.ByteSource
import org.bolusai.backup.RestoreOutcome
import org.bolusai.backup.SqlStores
import org.bolusai.next.alerts.GlucoseAlertSchema
import org.bolusai.next.basal.BasalLogSchema
import org.bolusai.next.basal.BasalReminderSchema
import org.bolusai.next.doses.DoseLedgerSchema
import org.bolusai.next.doses.DualPlanSchema
import org.bolusai.next.forecast.OutcomeSeedSchema
import org.bolusai.next.glucose.dexcom.storage.DexcomObservationSchema
import org.bolusai.next.injection.InjectionSiteSchema
import org.bolusai.next.meallog.MealLogSchema
import org.bolusai.next.morning.MorningSummarySchema
import org.bolusai.next.profile.ClinicalProfileSchema
import org.bolusai.next.supplies.SupplySchema
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * The backup over real SQLite files with the real schema statements of the stores (ADR 0070), all data synthetic.
 * Each store is opened as its own code does on the phone (create, migrate an earlier version, refuse a later one,
 * read every table: [JvmStore]); the device test runs the same flows with the stores' own Android code.
 */
class LocalBackupStoresTest {
    private lateinit var root: File

    @Before fun setUp() {
        root = Files.createTempDirectory("local-backup-test").toFile()
    }

    @After fun tearDown() {
        root.deleteRecursively()
    }

    private val status = "'local_note_not_treatment_authority'"

    /** The stores with their real statements. meal-drafts builds its schema inline and is covered on the device. */
    private val stores: Map<String, Pair<String, JvmStore>> = mapOf(
        "clinical-profile" to ("clinical-profile.db" to JvmStore((1..5).associateWith { emptyList<String>() } +
            (6 to ClinicalProfileSchema.SCHEMA_V6), listOf(ClinicalProfileSchema.INITIAL_RETENTION))),
        "insulin-doses" to ("insulin-doses.db" to JvmStore(mapOf(1 to DoseLedgerSchema.V1, 2 to DoseLedgerSchema.V2))),
        "dual-plans" to ("dual-plans.db" to JvmStore(mapOf(1 to DualPlanSchema.V1))),
        "meal-log" to ("meal-log.db" to JvmStore(mapOf(1 to MealLogSchema.V1, 2 to MealLogSchema.V2,
            3 to MealLogSchema.V3, 4 to MealLogSchema.V4))),
        "basal-doses" to ("basal-doses.db" to JvmStore(mapOf(1 to BasalLogSchema.V1, 2 to BasalLogSchema.V2_ADDED))),
        "basal-reminder" to ("basal-reminder.db" to JvmStore(mapOf(1 to BasalReminderSchema.V1))),
        "temporary-modes" to ("temporary-modes.db" to
            JvmStore(mapOf(1 to org.bolusai.next.modes.TemporaryModeSchema.V1))),
        "injection-sites" to ("injection-sites.db" to JvmStore(mapOf(1 to InjectionSiteSchema.V1))),
        "plate" to ("plate.db" to JvmStore(mapOf(1 to org.bolusai.next.plate.PlateSchema.V1))),
        "saved-products" to ("saved-products.db" to JvmStore(mapOf(1 to org.bolusai.next.products.ProductSchema.V1))),
        "supplies" to ("supplies.db" to JvmStore(mapOf(1 to SupplySchema.V1, 2 to SupplySchema.V2_ADDED))),
        "glucose-alerts" to ("glucose-alerts.db" to JvmStore(mapOf(1 to GlucoseAlertSchema.V1,
            2 to GlucoseAlertSchema.V2_ADDED))),
        "forecast-seed" to ("forecast-seed.db" to JvmStore(mapOf(1 to OutcomeSeedSchema.V1))),
        "meal-path-seed" to ("meal-path-seed.db" to JvmStore(mapOf(1 to org.bolusai.next.forecast.MealPathSeedSchema.V1))),
        "dexcom-observations" to ("dexcom-observations.db" to JvmStore(mapOf(1 to emptyList<String>(),
            2 to DexcomObservationSchema.SCHEMA_V2))),
        "morning-summary" to ("morning-summary.db" to JvmStore(mapOf(1 to MorningSummarySchema.V1))),
        "isf-suggestions" to ("isf-suggestions.db" to
            JvmStore(mapOf(1 to org.bolusai.next.suggestions.IsfSuggestionSchema.V1))),
        "missed-bolus" to ("missed-bolus.db" to JvmStore(mapOf(1 to org.bolusai.next.missedbolus.MissedBolusSchema.V1))),
        "hypo-rescue" to ("hypo-rescue.db" to JvmStore(mapOf(1 to org.bolusai.next.rescue.HypoRescueSchema.V1))),
        "external-sync" to ("external-sync.db" to JvmStore(mapOf(1 to org.bolusai.next.externalsync.ExternalSyncSchema.V1))),
        "exercise-log" to ("exercise-log.db" to JvmStore(mapOf(1 to org.bolusai.next.exercise.ExerciseLogSchema.V1))),
        "phone-zones" to ("phone-zones.db" to JvmStore(mapOf(1 to org.bolusai.next.zone.PhoneZoneSchema.V1))),
        "basal-trip" to ("basal-trip.db" to JvmStore(mapOf(1 to org.bolusai.next.basal.BasalTripSchema.V1))),
    )

    /** Synthetic rows that satisfy every check and trigger of their store; ids out of order where order matters. */
    private val rows: Map<String, List<String>> = mapOf(
        "insulin-doses" to listOf(
            "INSERT INTO dose_events (seq, event_id, kind, at_ms, writer, status) VALUES (1, 'e-start', 'tracking_started', 1000, 'w', $status)",
            "INSERT INTO dose_events (seq, event_id, kind, at_ms, writer, units, origin, status) VALUES (2, 'e-dose', 'dose', 2000, 'w', '1.5', 'user_note', $status)",
            "INSERT INTO dose_events (seq, event_id, kind, at_ms, writer, void_of, status) VALUES (3, 'e-void', 'void', 3000, 'w', 'e-dose', $status)",
            "INSERT INTO dose_events (seq, event_id, kind, at_ms, writer, units, origin, occurred_ms, note, replaces, status) " +
                "VALUES (4, 'e-fix', 'dose', 4000, 'w', '2', 'user_note', 3500, 'nota «sintética»\nsegunda línea', 'e-dose', $status)",
            "INSERT INTO dose_events (seq, event_id, kind, at_ms, writer, units, origin, calculation_sha256, calculation_request, " +
                "calculation_result, status) VALUES (5, 'e-calc', 'dose', 5000, 'w', '3', 'test_calculation', '${"a".repeat(64)}', " +
                "'{\"carbs\":\"45\"}', '{\"total\":\"3\",\"usableForTreatment\":false}', $status)",
        ),
        "meal-log" to listOf(
            "INSERT INTO meal_events (seq, event_id, kind, at_ms, writer, status) VALUES (1, 'c-start', 'tracking_started', 1000, 'w', $status)",
            "INSERT INTO meal_events (seq, event_id, kind, at_ms, writer, carbs, dose_event_id, status) VALUES (2, 'c-meal', 'meal', 2000, 'w', '45', 'e-dose', $status)",
            "INSERT INTO meal_events (seq, event_id, kind, at_ms, writer, carbs, occurred_ms, rescue, status) VALUES (3, 'c-rescue', 'meal', 3000, 'w', '15', 2900, 1, $status)",
        ),
        "dual-plans" to listOf(
            "INSERT INTO dual_plan_events (seq, event_id, kind, at_ms, writer, first_dose_event_id, upfront_units, later_units, " +
                "after_minutes, total_units, status) VALUES (1, 'p1', 'opened', 1000, 'w', 'e-dose', '1', '1', 30, '2', $status)",
            "INSERT INTO dual_plan_events (seq, event_id, kind, at_ms, writer, plan_id, outcome, second_dose_event_id, status) " +
                "VALUES (2, 'p2', 'closed', 2000, 'w', 'p1', 'given', 'e-fix', $status)",
        ),
        "injection-sites" to listOf(
            "INSERT INTO site_events (seq, event_id, at_ms, writer, kind, site, used_ms, dose_event_id, status) " +
                "VALUES (7, 'i1', 2000, 'w', 'rapid', 'abdomen-left', 1900, 'e-dose', $status)",
        ),
        "plate" to listOf(
            "INSERT INTO plate_events (seq, kind, at_ms, subject, origin, food, amount, unit, status) " +
                "VALUES (1, 'added', 1000, 'f1', 'catalog', '[]', '120', 'g', $status)",
            "INSERT INTO plate_events (seq, kind, at_ms, subject, plate_id, entry_ids, status) " +
                "VALUES (2, 'dosing', 2000, 'e-dose', 'f1', 'f1', $status)",
        ),
        "saved-products" to listOf(
            "INSERT INTO product_uses (seq, at_ms, code, name, basis, carbs, fat, source, status) " +
                "VALUES (1, 1000, '3017620422003', 'Crema', '100g', '57.5', '30.9', 'open_food_facts', 'label_values_not_clinical')",
        ),
        "supplies" to listOf(
            "INSERT INTO supply_events (seq, event_id, at_ms, writer, item, kind, quantity, status) " +
                "VALUES (1, 's1', 1000, 'w', 'supplies_needles', 'count', 10, 'local_inventory_not_clinical')",
            "INSERT INTO supply_events (seq, event_id, at_ms, writer, item, kind, dose_event_id, status) " +
                "VALUES (2, 's2', 2000, 'w', 'supplies_needles', 'use', 'e-dose', 'local_inventory_not_clinical')",
            "INSERT INTO supply_events (seq, event_id, at_ms, writer, item, kind, quantity, day, status) " +
                "VALUES (3, 's3', 3000, 'w', 'supplies_sensors', 'notice', 1, '2026-12-05', 'local_inventory_not_clinical')",
            "INSERT INTO supply_expiry_events (seq, event_id, at_ms, writer, item, kind, label, opened_day, lasts_days, notice_days, " +
                "status) VALUES (4, 'x2', 5000, 'w', 'supplies_rapid_pen_1', 'declared', 'Pluma «azul»', '2026-12-01', 28, 2, " +
                "'local_inventory_not_clinical')",
            "INSERT INTO supply_expiry_events (seq, event_id, at_ms, writer, item, kind, expires_day, quantity, status) " +
                "VALUES (7, 'x1', 4000, 'w', 'supplies_glucagon', 'declared', '2028-02-29', 1, 'local_inventory_not_clinical')",
            "INSERT INTO supply_expiry_events (seq, event_id, at_ms, writer, item, kind, day, status) " +
                "VALUES (8, 'x3', 6000, 'w', 'supplies_rapid_pen_1', 'notice', '2026-12-29', 'local_inventory_not_clinical')",
        ),
        "external-sync" to listOf(
            "INSERT INTO deliveries (delivery_key, kind, source_event_id, occurred_at_ms, state, code, detail, payload, " +
                "sent_payload, remote_id, attempts, next_attempt_at_ms, manual, created_at_ms, updated_at_ms) VALUES " +
                "('nightscout:d-b:treatment', 'treatment', 'd-b', 3000, 'sent', NULL, NULL, '{}', '{}', 'r1', 1, NULL, 0, 3000, 3100)",
            "INSERT INTO deliveries (delivery_key, kind, source_event_id, occurred_at_ms, state, code, detail, payload, " +
                "sent_payload, remote_id, attempts, next_attempt_at_ms, manual, created_at_ms, updated_at_ms) VALUES " +
                "('dexcom:d-a:rapid', 'rapid', 'd-a', 2000, 'sent', NULL, NULL, 'n', 'n', NULL, 1, NULL, 1, 2000, 2100)",
            "INSERT INTO glucose_uploads (measured_at_ms, mg_dl, uploaded_at_ms) VALUES (1000, 120, 1100)",
            "INSERT INTO glucose_pass (id, at_ms, code, pending, oldest_pending_ms) VALUES (1, 1100, NULL, 0, NULL)",
        ),
        "exercise-log" to listOf(
            "INSERT INTO exercise_events (seq, event_id, kind, at_ms, writer, started_ms, intensity, status) " +
                "VALUES (1, 'x-run', 'session', 2000, 'w', 1500, 'high', $status)",
            "INSERT INTO exercise_events (seq, event_id, kind, at_ms, writer, started_ms, minutes, intensity, note, replaces, " +
                "status) VALUES (2, 'x-end', 'session', 9000, 'w', 1500, 45, 'high', 'bici', 'x-run', $status)",
            "INSERT INTO exercise_events (seq, event_id, kind, at_ms, writer, void_of, status) " +
                "VALUES (3, 'x-void', 'void', 9500, 'w', 'x-end', $status)",
        ),
        "phone-zones" to listOf(
            "INSERT INTO zone_stays (seq, zone_id, first_seen_ms, previous_last_seen_ms) VALUES (1, 'Europe/Madrid', 1000, NULL)",
            "INSERT INTO zone_stays (seq, zone_id, first_seen_ms, previous_last_seen_ms) VALUES (2, 'America/New_York', 5000, 4000)",
            "INSERT INTO zone_last_check (id, at_ms) VALUES (1, 6000)",
        ),
        "basal-trip" to listOf(
            "INSERT INTO basal_trip (id, saved_at_ms, home_zone, destination_zone, departure_ms, return_ms, usual_units, usual_minute, " +
                "outbound_direction, return_direction, status) VALUES (1, 1000, 'Europe/Madrid', 'Pacific/Auckland', 5000, 900000000, " +
                "'20', 1320, 'east', NULL, 'candidate_rule_not_treatment_authority')",
        ),
        "missed-bolus" to listOf(
            "INSERT INTO reminder_start (id, started_at_ms) VALUES (1, 1000)",
            "INSERT INTO reminder_meals (meal_id, status, at_ms) VALUES ('m-b', 'notified', 3000)",
            "INSERT INTO reminder_meals (meal_id, status, at_ms) VALUES ('m-a', 'dismissed', 2000)",
        ),
        "hypo-rescue" to listOf(
            "INSERT INTO rescue_notices (rescue_id, shown_at_ms) VALUES ('c-b', 3000)",
            "INSERT INTO rescue_notices (rescue_id, shown_at_ms) VALUES ('c-a', 2000)",
        ),
        "temporary-modes" to listOf(
            "INSERT INTO temporary_modes (id, sick_since_ms, alcohol_since_ms) VALUES (1, 1000, NULL)",
        ),
        "basal-reminder" to listOf(
            "INSERT INTO reminder_settings (id, minute_of_day) VALUES (1, 1290)",
            "INSERT INTO reminder_days (day, status, at_ms) VALUES ('2026-12-05', 'asked', 1000)",
            "INSERT INTO reminder_days (day, status, at_ms) VALUES ('2026-12-04', 'dismissed', NULL)",
        ),
        "morning-summary" to listOf(
            "INSERT INTO summary_settings (id, minute_of_day, hypo_mg_dl, hypo_readings, hyper_mg_dl, hyper_readings) " +
                "VALUES (1, 480, 70, 3, NULL, NULL)",
            "INSERT INTO summary_days (day, shown_at_ms) VALUES ('2026-12-05', 1000)",
        ),
        "glucose-alerts" to listOf(
            "INSERT INTO alert_preferences VALUES (1, 1, 'balanced', 1380, 420, 15, 60)",
            "INSERT INTO alert_episodes (id, fingerprint, kind, severity, status, variant, route, opened_at_ms, updated_at_ms, rule_set) " +
                "VALUES ('ep-b', 'fp-b', 'low', 'critical', 'open', 'v', 'r', 1000, 1000, 'rules-1')",
            "INSERT INTO alert_episodes (id, fingerprint, kind, severity, status, variant, route, detail, opened_at_ms, updated_at_ms, " +
                "resolved_at_ms, rule_set) VALUES ('ep-a', 'fp-a', 'high', 'high', 'resolved', 'v', 'r', 'x', 2000, 3000, 3000, 'rules-1')",
            "INSERT INTO alert_low_event VALUES (1, 900, 66, NULL, NULL, 'snooze', 1000, 'low', 900, 66, 1000, 66, 0, NULL, 'rules-2')",
            "INSERT INTO alert_high_event VALUES (1, 900, 'dismiss', 800, 700, NULL, 'rules-2')",
        ),
    )

    private class MemoryPreferences(val values: MutableMap<String, Any> = LinkedHashMap(), var failWrite: Boolean = false) : PreferenceFile {
        override fun read(): Map<String, Any?> = values.toMap()
        override fun write(values: Map<String, Any>): Boolean {
            if (failWrite) return false
            this.values.clear(); this.values.putAll(values); return true
        }
        override fun clear(): Boolean { values.clear(); return true }
    }

    private class FailingOps(private val failAtRename: Int, private val fatal: Boolean = false) : FileOps {
        var renames = 0
        override fun rename(from: File, to: File) {
            if (++renames == failAtRename) {
                if (fatal) throw ProcessDied() else throw IOException("synthetic rename failure")
            }
            FileOps.Default.rename(from, to)
        }
        override fun delete(file: File) = FileOps.Default.delete(file)
    }

    /** Not an Exception: the commit cannot catch it, as with a process killed in the middle of the swap. */
    private class ProcessDied : Error()

    private fun phone(
        name: String,
        preferences: MemoryPreferences = MemoryPreferences(),
        ops: FileOps = FileOps.Default,
        versions: Map<String, Int> = emptyMap(),
        refuse: (String) -> Boolean = { false },
    ): Pair<File, BackupStores> {
        val dir = File(root, name).apply { mkdirs() }
        val specs = stores.map { (id, store) ->
            BackupRegistry.DatabaseSpec(id, store.first, versions[id] ?: store.second.current,
                BackupRegistry.databases.firstOrNull { it.id == id }?.selfWritten == true) { _, _ -> error("android") }
        }
        val backup = BackupStores(dir, specs,
            listOf(BackupRegistry.PreferencesSpec("appearance", "appearance", mapOf("theme" to "string"))),
            JdbcDriver,
            openWithStore = { spec, fileName ->
                check(!refuse(fileName)) { "store.refused" }
                val store = stores.getValue(spec.id).second
                val limited = versions[spec.id]?.let { v -> JvmStore(store.versions.filterKeys { it <= v }, store.baseline) } ?: store
                limited.open(dir, fileName)
            },
            preferenceFile = { preferences },
            ops = ops)
        return dir to backup
    }

    private fun fill(dir: File) {
        stores.forEach { (id, store) ->
            store.second.open(dir, store.first)
            JdbcDriver.open(File(dir, store.first), OpenMode.READ).use { c -> rows[id].orEmpty().forEach(c::execute) }
        }
    }

    private fun export(backup: BackupStores): ByteArray {
        val out = ByteArrayOutputStream()
        backup.export(out.asSink(), BackupHeader(BackupFormat.VERSION, "0.0.0-test", 1_765_000_000_000))
        return out.toByteArray()
    }

    private fun source(bytes: ByteArray): () -> ByteSource = { ByteArrayInputStream(bytes).asSource() }

    /** Every row of every table with its rowid, and the schema version: what a restore must reproduce exactly. */
    private fun dump(file: File): Pair<Int, Map<String, List<List<BackupValue>>>> = JdbcDriver.open(file, OpenMode.READ).use { c ->
        c.userVersion() to SqlStores.objects(c).filter { it.type == "table" }.associate { t ->
            val out = ArrayList<List<BackupValue>>()
            c.query("SELECT rowid, * FROM \"${t.name}\" ORDER BY rowid") { out += it }
            t.name to out
        }
    }

    private fun dumpAll(dir: File) = stores.values.associate { it.first to File(dir, it.first).takeIf(File::exists)?.let(::dump) }

    private fun snapshot(dir: File): Map<String, String> =
        dir.listFiles().orEmpty().sortedBy { it.name }.associate { it.name to it.readBytes().contentHashCode().toString() }

    @Test fun everyStoreRoundTripsWithIdsOrderAndVersions() {
        val (source, sourceBackup) = phone("source", MemoryPreferences(mutableMapOf("theme" to "DARK")))
        fill(source)
        val bytes = export(sourceBackup)
        val prefs = MemoryPreferences()
        val (target, targetBackup) = phone("target", prefs)
        val summary = (targetBackup.inspect(source(bytes)()) as BackupInspection.Valid).summary
        assertEquals(stores.keys + "appearance", summary.stores.map { it.id }.toSet())
        assertEquals(5L, summary.stores.single { it.id == "insulin-doses" }.rows)

        val outcome = targetBackup.restore(source(bytes))
        assertTrue(outcome.toString(), outcome is RestoreOutcome.Restored)
        assertEquals(dumpAll(source), dumpAll(target))
        assertEquals(mapOf<String, Any>("theme" to "DARK"), prefs.values)
        assertEquals(listOf("ep-b", "ep-a"), dump(File(target, "glucose-alerts.db")).second.getValue("alert_episodes")
            .map { (it[1] as BackupValue.Text).value })
        // Only the stores and nothing of the restore itself is left in the directory.
        assertEquals(stores.values.map { it.first }.toSet(), target.list()!!.filter { it.endsWith(".db") }.toSet())
        assertFalse(target.list()!!.any { it.startsWith("backup-") })
        // The restored phone is not empty any more: a second restore is refused.
        assertEquals(BackupCodes.NOT_EMPTY, (targetBackup.restore(source(bytes)) as RestoreOutcome.Rejected).code)
    }

    @Test fun aStoreThatOnlyHoldsWhatItWritesOnCreationIsEmpty() {
        val (source, sourceBackup) = phone("source")
        fill(source)
        val bytes = export(sourceBackup)
        val (target, targetBackup) = phone("target")
        // Opening Next creates every file: the profile with its initial retention mark, the others with no rows.
        stores.values.forEach { it.second.open(target, it.first) }
        assertEquals(emptyList<String>(), targetBackup.occupied())
        assertTrue(targetBackup.restore(source(bytes)) is RestoreOutcome.Restored)
        assertEquals(dumpAll(source), dumpAll(target))
    }

    /** ADR 0123: opening Next notes the zone of the phone; that alone never keeps a copy from being restored. */
    @Test fun theZoneANewPhoneNotesOnItsOwnGivesWayToTheOneOfTheCopy() {
        val (source, sourceBackup) = phone("source")
        fill(source)
        val bytes = export(sourceBackup)
        val (target, targetBackup) = phone("target")
        stores.getValue("phone-zones").second.open(target, "phone-zones.db")
        JdbcDriver.open(File(target, "phone-zones.db"), OpenMode.READ).use { c ->
            c.execute("INSERT INTO zone_stays (zone_id, first_seen_ms) VALUES ('Asia/Tokyo', 9000)")
            c.execute("INSERT INTO zone_last_check (id, at_ms) VALUES (1, 9000)")
        }
        assertEquals(emptyList<String>(), targetBackup.occupied())
        assertTrue(targetBackup.restore(source(bytes)) is RestoreOutcome.Restored)
        assertEquals(dumpAll(source), dumpAll(target))
        assertEquals(listOf("missed-bolus", "phone-zones"), BackupRegistry.databases.filter { it.selfWritten }.map { it.id })
    }

    /** Regression 2026-12-25: opening Next on a new phone notes `reminder_start`, which refused every copy. */
    @Test fun theStartOfTheMissedBolusReminderOfANewPhoneNeverKeepsACopyFromBeingRestored() {
        val (source, sourceBackup) = phone("source")
        fill(source)
        val bytes = export(sourceBackup)
        val (target, targetBackup) = phone("target")
        stores.getValue("missed-bolus").second.open(target, "missed-bolus.db")
        JdbcDriver.open(File(target, "missed-bolus.db"), OpenMode.READ).use { c ->
            c.execute("INSERT INTO reminder_start (id, started_at_ms) VALUES (1, 9000)")
        }
        assertEquals(emptyList<String>(), targetBackup.occupied())
        assertTrue(targetBackup.restore(source(bytes)) is RestoreOutcome.Restored)
        assertEquals(dumpAll(source), dumpAll(target))
    }

    @Test fun aTruncatedFileTouchesNothing() {
        val (source, sourceBackup) = phone("source")
        fill(source)
        val bytes = export(sourceBackup)
        val (target, targetBackup) = phone("target")
        for (cut in listOf(0, 1, bytes.size / 3, bytes.size / 2, bytes.size - 3)) {
            val outcome = targetBackup.restore(source(bytes.copyOf(cut)))
            assertEquals("cut at $cut", RestoreOutcome.Rejected(BackupCodes.TRUNCATED, emptyList()), outcome)
            assertEquals(emptyList<String>(), target.list()!!.toList())
        }
    }

    @Test fun alteredContentFailsItsHashAndTouchesNothing() {
        val (source, sourceBackup) = phone("source")
        fill(source)
        val text = export(sourceBackup).decodeToString()
        val altered = text.replaceFirst("\"1.5\"", "\"9.5\"").encodeToByteArray()
        val (target, targetBackup) = phone("target")
        assertEquals(RestoreOutcome.Rejected(BackupCodes.HASH_MISMATCH, listOf("insulin-doses")), targetBackup.restore(source(altered)))
        assertEquals(emptyList<String>(), target.list()!!.toList())
    }

    @Test fun aStoreFromALaterVersionIsRefused() {
        val (source, sourceBackup) = phone("source")
        fill(source)
        val bytes = export(sourceBackup)
        val (target, targetBackup) = phone("target", versions = mapOf("insulin-doses" to 1))
        assertEquals(RestoreOutcome.Rejected(BackupCodes.FUTURE_SCHEMA, listOf("insulin-doses")), targetBackup.restore(source(bytes)))
        assertEquals(emptyList<String>(), target.list()!!.toList())
    }

    @Test fun aStoreFromAnEarlierVersionIsMigratedByTheStore() {
        // An older Next: the dose ledger still at v1, with v1 rows.
        val (source, sourceBackup) = phone("source", versions = mapOf("insulin-doses" to 1))
        JvmStore(mapOf(1 to DoseLedgerSchema.V1)).open(source, "insulin-doses.db")
        JdbcDriver.open(File(source, "insulin-doses.db"), OpenMode.READ).use { c -> rows.getValue("insulin-doses").take(3).forEach(c::execute) }
        val bytes = export(sourceBackup)
        val (target, targetBackup) = phone("target")
        assertTrue(targetBackup.restore(source(bytes)) is RestoreOutcome.Restored)
        val (version, tables) = dump(File(target, "insulin-doses.db"))
        assertEquals(2, version)
        val events = tables.getValue("dose_events")
        assertEquals(listOf(1L, 2L, 3L), events.map { (it[0] as BackupValue.Integer).value })
        assertEquals(dump(File(source, "insulin-doses.db")).second.getValue("dose_events"), events.map { it.take(13) })
        // v2 columns are added, empty, by the store's own migration; every v1 value is kept.
        assertTrue(events.all { row -> row.drop(13).all { it == BackupValue.Null } })
    }

    @Test fun suppliesFromAVersionWithoutExpiryKeepEveryCount() {
        // ADR 0118: an older Next, with supplies.db at v1.
        val (source, sourceBackup) = phone("source", versions = mapOf("supplies" to 1))
        JvmStore(mapOf(1 to SupplySchema.V1)).open(source, "supplies.db")
        JdbcDriver.open(File(source, "supplies.db"), OpenMode.READ).use { c -> rows.getValue("supplies").take(3).forEach(c::execute) }
        val before = dump(File(source, "supplies.db"))
        assertEquals(1, before.first)
        val bytes = export(sourceBackup)
        val (target, targetBackup) = phone("target")
        assertTrue(targetBackup.restore(source(bytes)) is RestoreOutcome.Restored)
        // The same file updated in place on the phone ends as the restored one.
        stores.getValue("supplies").second.open(source, "supplies.db")
        for (dir in listOf(source, target)) {
            val file = File(dir, "supplies.db")
            val (version, tables) = dump(file)
            assertEquals(2, version)
            assertEquals(before.second.getValue("supply_events"), tables.getValue("supply_events"))
            assertEquals(emptyList<List<BackupValue>>(), tables.getValue("supply_expiry_events"))
            JdbcDriver.open(file, OpenMode.READ).use { c ->
                val insert = rows.getValue("supplies")[3]
                fun refused(sql: String, why: String) {
                    val message = try { c.execute(sql); null } catch (e: IllegalStateException) { e.message.orEmpty() }
                    assertTrue("$sql: $message", message != null && message.contains(why))
                }
                // The id of a count is never the id of a date.
                refused(insert.replace("'x2'", "'s1'"), "supplies.event_id_conflict")
                c.execute(insert)
                refused("UPDATE supply_expiry_events SET lasts_days = 90", "supplies.append_only")
                refused("DELETE FROM supply_expiry_events", "supplies.append_only")
                refused("DELETE FROM supply_events", "supplies.append_only")
                c.execute(rows.getValue("supplies")[5])
                refused(rows.getValue("supplies")[5].replace("(8, 'x3'", "(9, 'x9'"), "UNIQUE")
                // An open insulin has no printed date, and what is stored has no opening.
                refused(insert.replace("(4, 'x2'", "(10, 'x4'").replace("'supplies_rapid_pen_1'", "'supplies_glucagon'"), "CHECK")
            }
        }
    }

    /** ADR 0113: every meal of an earlier Next is a meal, never a rescue. ADR 0114: its alerts gain an empty table. */
    @Test fun mealsAndAlertsFromAnEarlierVersionAreMigratedWithoutARescueNorAFollowUp() {
        val (source, sourceBackup) = phone("source", versions = mapOf("meal-log" to 3, "glucose-alerts" to 1))
        JvmStore(mapOf(1 to MealLogSchema.V1, 2 to MealLogSchema.V2, 3 to MealLogSchema.V3)).open(source, "meal-log.db")
        JvmStore(mapOf(1 to GlucoseAlertSchema.V1)).open(source, "glucose-alerts.db")
        JdbcDriver.open(File(source, "meal-log.db"), OpenMode.READ).use { c -> rows.getValue("meal-log").take(2).forEach(c::execute) }
        JdbcDriver.open(File(source, "glucose-alerts.db"), OpenMode.READ).use { c ->
            rows.getValue("glucose-alerts").take(3).forEach(c::execute)
        }
        val (target, targetBackup) = phone("target")
        assertTrue(targetBackup.restore(source(export(sourceBackup))) is RestoreOutcome.Restored)
        val (version, meals) = dump(File(target, "meal-log.db"))
        assertEquals(4, version)
        val before = dump(File(source, "meal-log.db")).second.getValue("meal_events")
        val after = meals.getValue("meal_events")
        assertEquals(before, after.map { it.dropLast(1) })
        assertEquals(listOf<BackupValue>(BackupValue.Integer(0), BackupValue.Integer(0)), after.map { it.last() })
        val (alertsVersion, alerts) = dump(File(target, "glucose-alerts.db"))
        assertEquals(2, alertsVersion)
        // ADR 0122: nothing answered is remembered, so a low still there sounds.
        assertEquals(emptyList<List<BackupValue>>(), alerts.getValue("alert_low_event"))
        assertEquals(emptyList<List<BackupValue>>(), alerts.getValue("alert_high_event"))
        assertEquals(dump(File(source, "glucose-alerts.db")).second.getValue("alert_episodes"), alerts.getValue("alert_episodes"))
    }

    @Test fun aPhoneWithDataIsRefusedAndLeftAsItIs() {
        val (source, sourceBackup) = phone("source")
        fill(source)
        val bytes = export(sourceBackup)
        val (target, targetBackup) = phone("target")
        val store = stores.getValue("supplies")
        store.second.open(target, store.first)
        JdbcDriver.open(File(target, store.first), OpenMode.READ).use { c -> c.execute(rows.getValue("supplies").first()) }
        val before = snapshot(target)
        assertEquals(RestoreOutcome.Rejected(BackupCodes.NOT_EMPTY, listOf("supplies")), targetBackup.restore(source(bytes)))
        assertEquals(before, snapshot(target))
    }

    @Test fun aThemeAlreadyChosenCountsAsData() {
        val (_, sourceBackup) = phone("source", MemoryPreferences(mutableMapOf("theme" to "DARK")))
        val bytes = export(sourceBackup)
        val prefs = MemoryPreferences(mutableMapOf("theme" to "LIGHT"))
        val (_, targetBackup) = phone("target", prefs)
        assertEquals(RestoreOutcome.Rejected(BackupCodes.NOT_EMPTY, listOf("appearance")), targetBackup.restore(source(bytes)))
        assertEquals(mapOf<String, Any>("theme" to "LIGHT"), prefs.values)
    }

    @Test fun aStoreThatRefusesTheRestoredFileLeavesEverythingAsBefore() {
        val (source, sourceBackup) = phone("source")
        fill(source)
        val bytes = export(sourceBackup)
        val (target, targetBackup) = phone("target", refuse = { it == DatabaseParticipant.STAGING + "supplies.db" })
        stores.values.forEach { it.second.open(target, it.first) }
        val before = snapshot(target)
        assertEquals(RestoreOutcome.Rejected(BackupCodes.STAGING_FAILED, listOf("supplies")), targetBackup.restore(source(bytes)))
        assertEquals(before, snapshot(target))
    }

    @Test fun aFailureHalfwayThroughTheSwapPutsEveryFileBack() {
        val (source, sourceBackup) = phone("source", MemoryPreferences(mutableMapOf("theme" to "DARK")))
        fill(source)
        val bytes = export(sourceBackup)
        for (failAt in listOf(2, 7, 15)) {
            val prefs = MemoryPreferences()
            val (target, targetBackup) = phone("target-$failAt", prefs, FailingOps(failAt))
            stores.values.forEach { it.second.open(target, it.first) }
            val before = snapshot(target)
            val outcome = targetBackup.restore(source(bytes))
            assertEquals("fail at rename $failAt", BackupCodes.COMMIT_FAILED, (outcome as RestoreOutcome.Rejected).code)
            assertEquals(before, snapshot(target))
            assertEquals(emptyMap<String, Any>(), prefs.values)
        }
    }

    @Test fun preferencesThatCannotBeWrittenUndoTheWholeRestore() {
        val (source, sourceBackup) = phone("source", MemoryPreferences(mutableMapOf("theme" to "DARK")))
        fill(source)
        val bytes = export(sourceBackup)
        val (target, targetBackup) = phone("target", MemoryPreferences(failWrite = true))
        stores.values.forEach { it.second.open(target, it.first) }
        val before = snapshot(target)
        assertEquals(RestoreOutcome.Rejected(BackupCodes.COMMIT_FAILED, listOf("appearance")), targetBackup.restore(source(bytes)))
        assertEquals(before, snapshot(target))
    }

    @Test fun aProcessThatDiesDuringTheSwapIsUndoneOnTheNextStart() {
        val (source, sourceBackup) = phone("source", MemoryPreferences(mutableMapOf("theme" to "DARK")))
        fill(source)
        val bytes = export(sourceBackup)
        val prefs = MemoryPreferences()
        val (target, dying) = phone("target", prefs, FailingOps(9, fatal = true))
        stores.values.forEach { it.second.open(target, it.first) }
        val before = snapshot(target)
        assertTrue(runCatching { dying.restore(source(bytes)) }.exceptionOrNull() is ProcessDied)
        assertTrue(File(target, FileSwapCommit.JOURNAL).exists())
        // The next start of the app, before any store is opened.
        phone("target", prefs).second.recover()
        assertEquals(before, snapshot(target))
        assertEquals(emptyMap<String, Any>(), prefs.values)
    }

    @Test fun anEmptyPhoneExportsAnEmptyCopy() {
        val (_, backup) = phone("source")
        val summary = (backup.inspect(source(export(backup))()) as BackupInspection.Valid).summary
        assertEquals(emptyList<Any>(), summary.stores)
    }
}
