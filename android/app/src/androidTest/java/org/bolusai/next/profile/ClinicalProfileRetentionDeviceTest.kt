package org.bolusai.next.profile

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.profile.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * ADR 0034, «Copias antiguas de los ajustes», on SQLite schema v5 and later: a save keeps only the new settings and their use,
 * the migration from every earlier schema removes the old copies once, the triggers refuse any other deletion, and a
 * failure while removing rolls the whole save or migration back. Synthetic, isolated database files only; the app's
 * clinical-profile.db is never opened.
 */
@RunWith(AndroidJUnit4::class)
class ClinicalProfileRetentionDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val mgdl: Setting<GlucoseUnit> = Setting.Declared(GlucoseUnit.MG_DL)
    private val madrid: Setting<ProfileTimeZone> = Setting.Declared(ProfileTimeZone("Europe/Madrid"))
    private val writer = "test/synthetic"

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))
    private fun content(ratio: String = "10") = ProfileContent(1, mgdl, madrid, listOf(
        ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered(ratio)),
        ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
        ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))))

    private fun withDatabase(run: (String) -> Unit) {
        val name = "synthetic-profile-retention-${UUID.randomUUID()}.db"
        try { run(name) } finally { context.deleteDatabase(name) }
    }

    private fun path(name: String) = context.getDatabasePath(name).also { it.parentFile?.mkdirs() }

    private fun raw(name: String, run: (SQLiteDatabase) -> Unit) =
        SQLiteDatabase.openDatabase(path(name).path, null, SQLiteDatabase.OPEN_READWRITE).use(run)

    private fun userVersion(name: String): Int =
        SQLiteDatabase.openDatabase(path(name).path, null, SQLiteDatabase.OPEN_READONLY).use { it.version }

    private fun rows(name: String): List<String> = buildList {
        raw(name) { db ->
            val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name LIKE 'profile_%' ORDER BY name",
                null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            tables.forEach { table ->
                val columnCount = db.rawQuery("SELECT * FROM $table LIMIT 0", null).use { it.columnCount }
                db.rawQuery("SELECT * FROM $table ORDER BY ${(1..columnCount).joinToString(", ")}", null).use { c ->
                    while (c.moveToNext()) add(table + ":" + (0 until c.columnCount).joinToString("|") {
                        if (c.isNull(it)) "NULL" else "${c.getType(it)}:${c.getString(it)}"
                    })
                }
            }
        }
    }

    private fun profiles(repository: ClinicalProfileRepository) =
        ClinicalProfiles(repository, ProfileClock { 7_000 }, writer, AndroidTimeZoneRules)

    private fun SqliteClinicalProfileRepository.record(): ProfileRecord = (readRecord() as ProfileRecordRead.Loaded).record
    private fun SqliteClinicalProfileRepository.saved(base: Long, body: ProfileContent): ProfileVersion =
        (save(ProfileWrite(base, body, ProfileOrigin.MANUAL, null), 1_000 + base, writer) as ProfileSave.Saved).version
    private fun ClinicalProfiles.evaluated() = readState() as ProfileGateState.Evaluated
    private fun ClinicalProfiles.confirmed(): ConfirmationEvent =
        (record(confirmRequest(evaluated(), AndroidOperationIds.next())) as ConfirmationOutcome.Recorded).event
    private fun ClinicalProfiles.revoked(): ConfirmationEvent =
        (record(revokeRequest(evaluated(), AndroidOperationIds.next())!!) as ConfirmationOutcome.Recorded).event

    /** Writes a file as an older release did: its frozen statements and user_version, rows approved by the policies. */
    private inner class OlderFile(private val db: SQLiteDatabase) {
        val versions = mutableListOf<ProfileVersion>()
        val events = mutableListOf<ConfirmationEvent>()
        private var operations = 0

        private fun record() = (ProfileRecord.validate(versions, events) as ProfileRecordRead.Loaded).record

        fun save(body: ProfileContent, origin: ProfileOrigin = ProfileOrigin.MANUAL, from: Long? = null): ProfileVersion {
            val write = ProfileWrite(versions.size.toLong(), body, origin, from)
            val decision = ProfileWritePolicy.evaluate(write, 1_000L + versions.size, "android/0.1.0-dev(1)",
                versions.lastOrNull(), null, from?.let { n -> versions.first { it.version == n } })
            val version = (decision as ProfileWriteDecision.Insert).version
            ClinicalProfileRows.insertVersion(db, version)
            versions.add(version)
            return version
        }

        private fun append(request: ConfirmationRequest): ConfirmationEvent {
            val decision = ConfirmationPolicy.evaluate(request, 2_000L + events.size, writer, record(), AndroidTimeZoneRules)
            val event = (decision as ConfirmationDecision.Insert).event
            ClinicalProfileRows.insertEvent(db, event)
            events.add(event)
            return event
        }

        private fun nextId() = OperationId("00000000-0000-4000-8000-" + (++operations).toString().padStart(12, '0'))

        fun confirm(): ConfirmationEvent = record().let {
            val latest = requireNotNull(it.latest)
            append(ConfirmationRequest.Confirm(nextId(), latest.version, latest.contentSha256, it.lastEventSeq))
        }

        fun revoke(): ConfirmationEvent = record().let {
            val active = (it.confirmationOf(requireNotNull(it.latest).version) as VersionConfirmation.Active).confirmation
            append(ConfirmationRequest.Revoke(nextId(), active.seq, it.lastEventSeq))
        }
    }

    private fun olderFile(name: String, statements: List<String>, userVersion: Int, build: OlderFile.() -> Unit): OlderFile {
        lateinit var file: OlderFile
        SQLiteDatabase.openOrCreateDatabase(path(name), null).use { db ->
            statements.forEach(db::execSQL)
            file = OlderFile(db).apply(build)
            db.version = userVersion
        }
        return file
    }

    private val schemas = listOf(
        ClinicalProfileSchema.SCHEMA_V1 to ClinicalProfileSchema.V1,
        ClinicalProfileSchema.SCHEMA_V2 to ClinicalProfileSchema.V2,
        ClinicalProfileSchema.SCHEMA_V3 to ClinicalProfileSchema.V3,
        ClinicalProfileSchema.SCHEMA_V4 to ClinicalProfileSchema.V4,
        // ADR 0048: a v5 file starts with its retention mark, as every v5 build created it.
        ClinicalProfileSchema.SCHEMA_V5 + ClinicalProfileSchema.INITIAL_RETENTION to ClinicalProfileSchema.V5,
    )

    @Test fun migrationFromEverySupportedVersionKeepsOnlyTheLatestVersionAndItsEvents() {
        schemas.forEach { (statements, version) ->
            withDatabase { name ->
                val withEvents = version >= ClinicalProfileSchema.V2
                val file = olderFile(name, statements, version) {
                    save(content())
                    if (withEvents) { confirm(); revoke() }
                    save(content("11"))
                    if (withEvents) confirm()
                    save(content("12"))
                    if (withEvents) { confirm(); revoke(); confirm() }
                }
                val before = rows(name)
                val latest = file.versions.last()
                SqliteClinicalProfileRepository(context, name).use { repository ->
                    val record = repository.record()
                    assertEquals("v$version", listOf(latest), (record.history as ProfileHistory.Loaded).versions)
                    // Events 1 to 3 concern versions 1 and 2; 4 to 6 are the uses of version 3 and stay.
                    assertEquals("v$version", if (withEvents) file.events.takeLast(3) else emptyList(), record.events)
                    assertTrue(record.events.all { it.profileVersion == 3L || it.kind == ConfirmationEventKind.REVOKE })
                    assertEquals("v$version", RetentionMark(3, if (withEvents) 3 else 0), record.mark)
                    val state = profiles(repository).evaluated()
                    assertEquals(withEvents, state.confirmation is VersionConfirmation.Active)
                    assertEquals(emptyList<ConfirmationEvent>(), state.superseded)
                    // The next event continues after every number the file ever used.
                    if (withEvents) assertEquals(7L, profiles(repository).revoked().seq)
                }
                assertEquals(ClinicalProfileSchema.V6, userVersion(name))
                raw(name) { ClinicalProfileSchema.verify(it, ClinicalProfileSchema.V6) }
                // The kept rows are byte-for-byte the ones the older release wrote.
                val keptRows = before.filter { it.startsWith("profile_versions:1:3|") || it.startsWith("profile_segments:1:3|") }
                assertEquals(keptRows, rows(name).filter { it.startsWith("profile_versions:") || it.startsWith("profile_segments:") })
            }
        }
    }

    @Test fun aFailedMigrationLeavesTheOlderFileExactlyAsItWasAndTheNextStartRetries() {
        schemas.forEach { (statements, version) ->
            withDatabase { name ->
                olderFile(name, statements, version) { save(content()); save(content("11")) }
                val before = rows(name)
                SqliteClinicalProfileRepository(context, name).use { repository ->
                    repository.pruneHook = { error("synthetic") }
                    assertTrue(repository.readRecord() is ProfileRecordRead.Failed)
                }
                assertEquals(version, userVersion(name))
                assertEquals(before, rows(name))
                SqliteClinicalProfileRepository(context, name).use { repository ->
                    assertEquals(listOf(2L), (repository.record().history as ProfileHistory.Loaded).versions.map { it.version })
                }
                assertEquals(ClinicalProfileSchema.V6, userVersion(name))
            }
        }
    }

    @Test fun aRestoredSourceKeptFromBeforeIsKeptUntilTheNextSave() = withDatabase { name ->
        // A v4 file whose latest version is an exact restoration of version 1, put in use.
        val file = olderFile(name, ClinicalProfileSchema.SCHEMA_V4, ClinicalProfileSchema.V4) {
            save(content())
            save(content("11"))
            save(content(), ProfileOrigin.RESTORED, 1)
            confirm()
        }
        val before = rows(name)
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val record = repository.record()
            // The latest names version 1: nothing can be removed without leaving it pointing at a missing row.
            assertEquals(file.versions.reversed(), (record.history as ProfileHistory.Loaded).versions)
            assertEquals(file.events, record.events)
            assertEquals(RetentionMark.NOTHING_PRUNED, record.mark)
            assertEquals(1L, record.latest!!.restoredFrom)
            assertTrue(profiles(repository).evaluated().confirmation is VersionConfirmation.Active)
        }
        assertEquals((before + "profile_retention:1:1|1:1|1:0").sorted(), rows(name).sorted())
        raw(name) { db ->
            db.setForeignKeyConstraintsEnabled(true)
            // A kept version is never deleted, even when it is not the latest one.
            listOf("DELETE FROM profile_segments WHERE version = 1", "DELETE FROM profile_versions WHERE version = 2")
                .forEach { sql -> assertThrows(sql, android.database.SQLException::class.java) { db.execSQL(sql) } }
        }
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val next = repository.saved(3, content("12"))
            val record = repository.record()
            assertEquals(listOf(next), (record.history as ProfileHistory.Loaded).versions)
            assertEquals(emptyList<ConfirmationEvent>(), record.events)
            assertEquals(RetentionMark(4, 1), record.mark)
        }
    }

    @Test fun aSaveKeepsOnlyTheNewVersionAndNumbersAreNeverReused() = withDatabase { name ->
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val profiles = profiles(repository)
            repository.saved(0, content())
            assertEquals(1L, profiles.confirmed().seq)
            assertEquals(2L, profiles.revoked().seq)
            assertEquals(3L, profiles.confirmed().seq)
            val v2 = repository.saved(1, content("11"))
            val record = repository.record()
            assertEquals(listOf(v2), (record.history as ProfileHistory.Loaded).versions)
            assertEquals(emptyList<ConfirmationEvent>(), record.events)
            assertEquals(RetentionMark(2, 3), record.mark)
            assertEquals(3L, record.lastEventSeq)
            assertEquals(4L, profiles.confirmed().seq)
            assertEquals(3L, repository.saved(2, content("12")).version)
        }
        val stored = rows(name)
        assertEquals(listOf("profile_retention:1:1|1:3|1:4"), stored.filter { it.startsWith("profile_retention:") })
        assertTrue(stored.filter { it.startsWith("profile_segments:") }.all { it.startsWith("profile_segments:1:3|") })
        assertEquals(0, stored.count { it.startsWith("profile_confirmation_events:") })
        raw(name) { db ->
            db.setForeignKeyConstraintsEnabled(true)
            val sha = ProfileCodec.sha256(content("12"))
            // An event number at or below the mark is never written again.
            assertThrows(android.database.SQLException::class.java) {
                db.execSQL("INSERT INTO profile_confirmation_events VALUES (1, '${UUID.randomUUID()}', 'confirm', 1, 3, '$sha', NULL, 0, 1, 'w')")
            }
            db.execSQL("INSERT INTO profile_confirmation_events VALUES (5, '${UUID.randomUUID()}', 'confirm', 1, 3, '$sha', NULL, 4, 1, 'w')")
        }
        SqliteClinicalProfileRepository(context, name).use { assertEquals(listOf(5L), it.record().events.map { e -> e.seq }) }
    }

    @Test fun triggersRefuseToDeleteTheLatestVersionItsRowsItsEventsOrTheMark() = withDatabase { name ->
        val limited = content().withLimit(ProfileLimit.ROUND_STEP, entered("0.5"))
            .withInsulinCurve(Setting.Declared(InsulinCurveCode.FIASP)).withLimit(ProfileLimit.INSULIN_DIA, entered("5"))
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val profiles = profiles(repository)
            repository.saved(0, content())
            profiles.confirmed()
            repository.saved(1, limited)
            profiles.confirmed()
            profiles.revoked()
            profiles.confirmed()
        }
        val before = rows(name)
        raw(name) { db ->
            listOf(
                "DELETE FROM profile_versions WHERE version = 2",
                "DELETE FROM profile_segments WHERE version = 2",
                "DELETE FROM profile_limits WHERE version = 2",
                "DELETE FROM profile_insulin_curve WHERE version = 2",
                // A confirmation of the latest version, its revocation and the current use.
                "DELETE FROM profile_confirmation_events WHERE seq = 2",
                "DELETE FROM profile_confirmation_events WHERE seq = 3",
                "DELETE FROM profile_confirmation_events WHERE seq = 4",
                "DELETE FROM profile_retention",
                // The mark never goes back, never past the latest version and never past the highest event number.
                "UPDATE profile_retention SET oldest_kept_version = 1",
                "UPDATE profile_retention SET events_pruned_through = 0",
                "UPDATE profile_retention SET oldest_kept_version = 3",
                "UPDATE profile_retention SET events_pruned_through = 5",
                "INSERT INTO profile_retention VALUES (2, 1, 0)",
                // Rows are still never rewritten.
                "UPDATE profile_versions SET writer = 'x' WHERE version = 2",
                "UPDATE profile_confirmation_events SET writer = 'x' WHERE seq = 4",
            ).forEach { sql -> assertThrows(sql, android.database.SQLException::class.java) { db.execSQL(sql) } }
            // Even when the mark is raised by hand as far as it may go, the latest version and its events stay.
            db.execSQL("UPDATE profile_retention SET oldest_kept_version = 2, events_pruned_through = 4")
            listOf("DELETE FROM profile_versions WHERE version = 2", "DELETE FROM profile_confirmation_events WHERE seq = 4",
                "DELETE FROM profile_confirmation_events WHERE seq = 3")
                .forEach { sql -> assertThrows(sql, android.database.SQLException::class.java) { db.execSQL(sql) } }
            db.execSQL("DROP TRIGGER profile_retention_forward_only")
            db.execSQL("UPDATE profile_retention SET oldest_kept_version = 2, events_pruned_through = 1")
            db.execSQL(ClinicalProfileSchema.SCHEMA_V6.single { it.startsWith("CREATE TRIGGER profile_retention_forward_only ") })
        }
        assertEquals(before, rows(name))
    }

    @Test fun aFailureWhileRemovingRollsTheSaveBackAndTheSettingsInUseStayInUse() = withDatabase { name ->
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val profiles = profiles(repository)
            val v1 = repository.saved(0, content())
            val confirmation = profiles.confirmed()
            val before = rows(name)
            val next = ProfileWrite(1, content("11"), ProfileOrigin.MANUAL, null)
            // Through the seam, after the new version was inserted and before anything is removed.
            repository.pruneHook = { error("synthetic") }
            assertEquals(ProfileSave.Failed(ProfileFailure.SAVE_FAILED), repository.save(next, 2, writer))
            assertEquals(before, rows(name))
            // Through a trigger that aborts the removal itself, half way.
            repository.pruneHook = null
            raw(name) {
                it.execSQL("CREATE TRIGGER synthetic_failure BEFORE DELETE ON profile_segments " +
                    "BEGIN SELECT RAISE(ABORT, 'synthetic'); END")
            }
            assertEquals(ProfileSave.Failed(ProfileFailure.SAVE_FAILED), repository.save(next, 2, writer))
            assertEquals(before, rows(name))
            val state = profiles.evaluated()
            assertEquals(v1, state.latest)
            assertEquals(VersionConfirmation.Active(confirmation), state.confirmation)
            raw(name) { it.execSQL("DROP TRIGGER synthetic_failure") }
            // The same write succeeds afterwards and keeps only itself.
            val v2 = (repository.save(next, 2, writer) as ProfileSave.Saved).version
            assertEquals(listOf(v2), (repository.record().history as ProfileHistory.Loaded).versions)
            assertEquals(VersionConfirmation.Unconfirmed, profiles.evaluated().confirmation)
        }
    }

    /**
     * An identical retry returns the committed version while it is the latest one; once a later save removed it, the
     * retry is a conflict (ProfileWritePolicy) and writes nothing.
     */
    @Test fun anIdenticalSaveRetryReturnsTheCommittedVersionOrAConflictOnceItWasReplaced() = withDatabase { name ->
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val profiles = profiles(repository)
            repository.saved(0, content())
            val write = ProfileWrite(1, content("11"), ProfileOrigin.MANUAL, null)
            val v2 = (repository.save(write, 2, writer) as ProfileSave.Saved).version
            assertEquals(ProfileSave.Saved(v2), repository.save(write, 9, "otro/escritor"))
            val confirmation = profiles.confirmed()
            val before = rows(name)
            // Retrying once the version is in use changes nothing and keeps it in use.
            assertEquals(ProfileSave.Saved(v2), repository.save(write, 9, writer))
            assertEquals(before, rows(name))
            assertEquals(VersionConfirmation.Active(confirmation), profiles.evaluated().confirmation)
            repository.saved(2, content("12"))
            val replaced = rows(name)
            assertEquals(ProfileSave.Failed(ProfileFailure.CONFLICT), repository.save(write, 9, writer))
            assertEquals(replaced, rows(name))
        }
    }

    @Test fun pendingOperationsResolveByIdentityUntilALaterSaveRemovesThem() = withDatabase { name ->
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val profiles = profiles(repository)
            repository.saved(0, content())
            profiles.confirmed()
            repository.saved(1, content("11"))
            // A use of the current settings committed before recreation resolves by its identity after the prune.
            val pending = profiles.confirmRequest(profiles.evaluated(), AndroidOperationIds.next())
            val committed = (profiles.record(pending) as ConfirmationOutcome.Recorded).event
            assertEquals(2L, committed.seq)
            assertEquals(PendingResolution.Recorded(committed, profiles.readState()), profiles.resolvePending(pending))
            // A later save removes it: neither success nor failure can be proven, so neither is claimed.
            repository.saved(2, content("12"))
            assertEquals(PendingResolution.Superseded(profiles.readState()), profiles.resolvePending(pending))
            // Retrying it records nothing: the state it was decided on is gone.
            assertEquals(ConfirmationOutcome.Rejected(ProfileFailure.CONFIRMATION_STATE_CHANGED), profiles.record(pending))
            assertEquals(emptyList<ConfirmationEvent>(), repository.record().events)
        }
    }
}
