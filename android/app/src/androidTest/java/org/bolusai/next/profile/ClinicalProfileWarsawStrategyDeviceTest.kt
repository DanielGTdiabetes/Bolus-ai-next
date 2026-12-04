package org.bolusai.next.profile

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.profile.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * ADR 0048 on SQLite: `clinical-profile.db` v6 stores the Warsaw strategy of content schema 7 in its own table. The
 * migration from v5 (and, through the retention tests, from every earlier version) keeps the latest version with its
 * rows, fingerprint and confirmation and fills in no strategy. Synthetic isolated files only.
 */
@RunWith(AndroidJUnit4::class)
class ClinicalProfileWarsawStrategyDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val mgdl: Setting<GlucoseUnit> = Setting.Declared(GlucoseUnit.MG_DL)
    private val madrid: Setting<ProfileTimeZone> = Setting.Declared(ProfileTimeZone("Europe/Madrid"))
    private val writer = "test/synthetic"

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    /** A content schema 6 body, as v5 builds saved the settings before ADR 0048. */
    private fun schemaSix(ratio: String = "10") = ProfileContent(1, mgdl, madrid, listOf(
        ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered(ratio)),
        ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
        ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))))
        .withLimit(ProfileLimit.WARSAW_FACTOR_SIMPLE, entered("0.1"))
        .withLimit(ProfileLimit.DUAL_PERCENT_NOW, entered("70"))

    private fun withStrategy(strategy: WarsawStrategyCode, ratio: String = "10") =
        schemaSix(ratio).withWarsawStrategy(Setting.Declared(strategy))

    private fun withDatabase(run: (String) -> Unit) {
        val name = "synthetic-profile-warsaw-${UUID.randomUUID()}.db"
        try { run(name) } finally { context.deleteDatabase(name) }
    }

    private fun path(name: String) = context.getDatabasePath(name).also { it.parentFile?.mkdirs() }

    private fun raw(name: String, run: (SQLiteDatabase) -> Unit) =
        SQLiteDatabase.openDatabase(path(name).path, null, SQLiteDatabase.OPEN_READWRITE).use(run)

    private fun userVersion(name: String): Int =
        SQLiteDatabase.openDatabase(path(name).path, null, SQLiteDatabase.OPEN_READONLY).use { it.version }

    private fun strategyRows(name: String): List<String> = buildList {
        raw(name) { db ->
            db.rawQuery("SELECT version, strategy FROM profile_warsaw_strategy ORDER BY version", null).use { c ->
                while (c.moveToNext()) add("${c.getLong(0)}:${if (c.isNull(1)) "NULL" else c.getString(1)}")
            }
        }
    }

    /** A v5 file as a v5 build wrote it: frozen statements, retention mark, policy-approved rows and a confirmation. */
    private fun v5File(name: String, bodies: List<ProfileContent>): List<ProfileVersion> {
        val versions = mutableListOf<ProfileVersion>()
        SQLiteDatabase.openOrCreateDatabase(path(name), null).use { db ->
            ClinicalProfileSchema.SCHEMA_V5.forEach(db::execSQL)
            db.execSQL(ClinicalProfileSchema.INITIAL_RETENTION)
            bodies.forEachIndexed { index, body ->
                val decision = ProfileWritePolicy.evaluate(ProfileWrite(index.toLong(), body, ProfileOrigin.MANUAL, null),
                    1_000L + index, "android/0.1.0-dev(1)", versions.lastOrNull(), null, null)
                val version = (decision as ProfileWriteDecision.Insert).version
                ClinicalProfileRows.insertVersion(db, version)
                versions.add(version)
            }
            val record = (ProfileRecord.validate(versions, emptyList()) as ProfileRecordRead.Loaded).record
            val latest = versions.last()
            val decision = ConfirmationPolicy.evaluate(ConfirmationRequest.Confirm(
                OperationId("00000000-0000-4000-8000-000000000001"), latest.version, latest.contentSha256, 0),
                2_000, writer, record, AndroidTimeZoneRules)
            ClinicalProfileRows.insertEvent(db, (decision as ConfirmationDecision.Insert).event)
            db.version = ClinicalProfileSchema.V5
        }
        return versions
    }

    @Test fun migrationFromV5KeepsTheSettingsInUseAndFillsInNoStrategy() = withDatabase { name ->
        val versions = v5File(name, listOf(schemaSix(), schemaSix("12")))
        assertEquals(6, versions.last().content.schemaVersion)
        SqliteClinicalProfileRepository(context, name).use { repository ->
            assertEquals(ProfileRead.Loaded(listOf(versions.last())), repository.readVersions())
            val state = ProfileGateState.of(repository.readRecord(), AndroidTimeZoneRules) as ProfileGateState.Evaluated
            assertTrue(state.confirmation is VersionConfirmation.Active)
            assertNull(state.latest.content.warsawStrategy)
            assertEquals(versions.last().contentSha256, ProfileCodec.sha256(state.latest.content))
        }
        assertEquals(ClinicalProfileSchema.V6, userVersion(name))
        assertEquals(emptyList<String>(), strategyRows(name))
        raw(name) { ClinicalProfileSchema.verify(it, ClinicalProfileSchema.V6) }
    }

    @Test fun aFailedMigrationFromV5LeavesTheFileAtV5() = withDatabase { name ->
        v5File(name, listOf(schemaSix(), schemaSix("12")))
        SqliteClinicalProfileRepository(context, name).use { repository ->
            repository.pruneHook = { error("synthetic") }
            assertTrue(repository.readRecord() is ProfileRecordRead.Failed)
        }
        assertEquals(ClinicalProfileSchema.V5, userVersion(name))
        raw(name) { ClinicalProfileSchema.verify(it, ClinicalProfileSchema.V5) }
        SqliteClinicalProfileRepository(context, name).use { repository ->
            assertEquals(listOf(2L), (repository.readVersions() as ProfileRead.Loaded).versions.map { it.version })
        }
        assertEquals(ClinicalProfileSchema.V6, userVersion(name))
    }

    @Test fun theStrategyPersistsExactlyAcrossRestartAndIsCarriedByLaterEdits() = withDatabase { name ->
        val saved = SqliteClinicalProfileRepository(context, name).use { repository ->
            (repository.save(ProfileWrite(0, schemaSix(), ProfileOrigin.MANUAL, null), 1, writer) as ProfileSave.Saved)
            (repository.save(ProfileWrite(1, withStrategy(WarsawStrategyCode.NORMAL), ProfileOrigin.MANUAL, null), 2, writer)
                as ProfileSave.Saved).version
        }
        assertEquals(7, saved.content.schemaVersion)
        assertEquals(listOf("2:normal"), strategyRows(name))
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val read = (repository.readVersions() as ProfileRead.Loaded).versions
            assertEquals(listOf(saved), read)
            val next = (read.last().content.edited(SegmentOperation.SetValue(ProfileParameter.CARB_RATIO,
                SegmentRef(0, ProfileCatalog.MINUTES_PER_DAY), entered("11"))) as ProfileEdit.Changed).content
            val v3 = (repository.save(ProfileWrite(2, next, ProfileOrigin.MANUAL, null), 3, writer) as ProfileSave.Saved).version
            assertEquals(saved.content.warsawStrategy, v3.content.warsawStrategy)
            // A manual save cannot drop schema 7, which would lose the declared strategy.
            assertEquals(ProfileSave.Failed(ProfileFailure.SCHEMA_DOWNGRADE),
                repository.save(ProfileWrite(3, schemaSix("13"), ProfileOrigin.MANUAL, null), 4, writer))
            // Not chosen is stored as such and is distinct from a declared strategy.
            val cleared = v3.content.withWarsawStrategy(Setting.NotConfigured)
            val v4 = (repository.save(ProfileWrite(3, cleared, ProfileOrigin.MANUAL, null), 5, writer) as ProfileSave.Saved).version
            assertEquals(Setting.NotConfigured, v4.content.warsawStrategy)
        }
        assertEquals(listOf("4:NULL"), strategyRows(name))
    }

    @Test fun strategyRowsAreNeverRewrittenAndOnlyForTheLatestVersion() = withDatabase { name ->
        SqliteClinicalProfileRepository(context, name).use {
            it.save(ProfileWrite(0, withStrategy(WarsawStrategyCode.AUTO), ProfileOrigin.MANUAL, null), 1, writer)
            it.save(ProfileWrite(1, withStrategy(WarsawStrategyCode.NORMAL), ProfileOrigin.MANUAL, null), 2, writer)
        }
        raw(name) { db ->
            listOf(
                "UPDATE profile_warsaw_strategy SET strategy = 'auto' WHERE version = 2",
                "DELETE FROM profile_warsaw_strategy WHERE version = 2",
                "INSERT INTO profile_warsaw_strategy(version, strategy) VALUES (1, 'auto')",
                "INSERT INTO profile_warsaw_strategy(version, strategy) VALUES (2, 'auto')",
                "INSERT INTO profile_warsaw_strategy(version, strategy) VALUES (3, 'auto')",
            ).forEach { sql -> assertThrows(sql, SQLiteConstraintException::class.java) { db.execSQL(sql) } }
        }
        assertEquals(listOf("2:normal"), strategyRows(name))
    }

    @Test fun tamperedStrategyRowsFailClosedOnRead() {
        fun tampered(change: (SQLiteDatabase) -> Unit) = withDatabase { name ->
            SqliteClinicalProfileRepository(context, name).use {
                it.save(ProfileWrite(0, schemaSix(), ProfileOrigin.MANUAL, null), 1, writer)
                it.save(ProfileWrite(1, withStrategy(WarsawStrategyCode.AUTO), ProfileOrigin.MANUAL, null), 2, writer)
            }
            raw(name) { db ->
                val triggers = ClinicalProfileSchema.SCHEMA_V6.filter {
                    it.startsWith("CREATE TRIGGER ") && it.contains(" ON profile_warsaw_strategy ")
                }
                triggers.forEach { db.execSQL("DROP TRIGGER ${it.removePrefix("CREATE TRIGGER ").substringBefore(' ')}") }
                change(db)
                triggers.forEach(db::execSQL)
            }
            SqliteClinicalProfileRepository(context, name).use {
                assertEquals(ProfileRecordRead.Failed(ProfileFailure.INVALID_RECORD), it.readRecord())
                assertEquals(ProfileSave.Failed(ProfileFailure.INVALID_RECORD),
                    it.save(ProfileWrite(2, withStrategy(WarsawStrategyCode.NORMAL), ProfileOrigin.MANUAL, null), 3, writer))
            }
        }
        // A changed strategy no longer matches the stored fingerprint.
        tampered { it.execSQL("UPDATE profile_warsaw_strategy SET strategy = 'normal' WHERE version = 2") }
        tampered { it.execSQL("UPDATE profile_warsaw_strategy SET strategy = NULL WHERE version = 2") }
        // A schema 7 version without its row, an orphan row and an unknown code.
        tampered { it.execSQL("DELETE FROM profile_warsaw_strategy WHERE version = 2") }
        tampered { it.execSQL("INSERT INTO profile_warsaw_strategy(version, strategy) VALUES (1, 'auto')") }
        tampered { it.execSQL("UPDATE profile_warsaw_strategy SET strategy = 'dual' WHERE version = 2") }
    }

    @Test fun aRowForAnEarlierSchemaIsCorruption() = withDatabase { name ->
        SqliteClinicalProfileRepository(context, name).use {
            it.save(ProfileWrite(0, schemaSix(), ProfileOrigin.MANUAL, null), 1, writer)
        }
        raw(name) { it.execSQL("INSERT INTO profile_warsaw_strategy(version, strategy) VALUES (1, 'auto')") }
        SqliteClinicalProfileRepository(context, name).use {
            assertEquals(ProfileRecordRead.Failed(ProfileFailure.INVALID_RECORD), it.readRecord())
        }
    }
}
