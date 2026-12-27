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
 * ADR 0069 on SQLite: the pre-bolus wait settings of content schema 8 are three more rows of `profile_limits`, so
 * `clinical-profile.db` stays at v6. A version saved before schema 8 keeps them absent forever; a forged row on such a
 * version is corruption and the read fails closed. Synthetic isolated files only.
 */
@RunWith(AndroidJUnit4::class)
class ClinicalProfilePreBolusDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val writer = "test/synthetic"

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private fun schemaSeven() = ProfileContent(1, Setting.Declared(GlucoseUnit.MG_DL),
        Setting.Declared(ProfileTimeZone("Europe/Madrid")), listOf(
            ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
            ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
            ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))))
        .withWarsawStrategy(Setting.Declared(WarsawStrategyCode.AUTO))

    private fun withDatabase(run: (String) -> Unit) {
        val name = "synthetic-profile-pre-bolus-${UUID.randomUUID()}.db"
        try { run(name) } finally { context.deleteDatabase(name) }
    }

    private fun raw(name: String, run: (SQLiteDatabase) -> Unit) = SQLiteDatabase.openDatabase(
        context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use(run)

    private fun preBolusRows(name: String): List<String> = buildList {
        raw(name) { db ->
            db.rawQuery("SELECT version, limit_code, value FROM profile_limits WHERE limit_code LIKE 'pre_bolus_%' " +
                "ORDER BY version, limit_code", null).use { c ->
                while (c.moveToNext()) add("${c.getLong(0)}:${c.getString(1)}:${if (c.isNull(2)) "NULL" else c.getString(2)}")
            }
        }
    }

    @Test fun aSchemaSevenVersionKeepsTheSettingsAbsentAndSchemaEightStoresThemExactly() = withDatabase { name ->
        val seven = SqliteClinicalProfileRepository(context, name).use { repository ->
            (repository.save(ProfileWrite(0, schemaSeven(), ProfileOrigin.MANUAL, null), 1, writer) as ProfileSave.Saved).version
        }
        assertEquals(7, seven.content.schemaVersion)
        assertEquals(emptyList<String>(), preBolusRows(name))
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val latest = (repository.readVersions() as ProfileRead.Loaded).versions.last()
            ProfileLimit.of(ProfileFieldGroup.PRE_BOLUS_WAIT).forEach { assertNull(latest.content.limit(it)) }
        }
        val next = schemaSeven().withLimit(ProfileLimit.PRE_BOLUS_WAIT, entered("15"))
            .withLimit(ProfileLimit.PRE_BOLUS_LOW_GLUCOSE, entered("90"))
        val eight = SqliteClinicalProfileRepository(context, name).use { repository ->
            (repository.save(ProfileWrite(1, next, ProfileOrigin.MANUAL, null), 2, writer) as ProfileSave.Saved).version
        }
        assertEquals(8, eight.content.schemaVersion)
        assertEquals(listOf("2:pre_bolus_low_glucose:90", "2:pre_bolus_max_reading_age:NULL", "2:pre_bolus_wait:15"),
            preBolusRows(name).filter { it.startsWith("2:") })
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val read = (repository.readVersions() as ProfileRead.Loaded).versions.last()
            assertEquals(eight, read)
            assertEquals(ProfileValue.NotConfigured, read.content.limit(ProfileLimit.PRE_BOLUS_MAX_READING_AGE))
            assertEquals(Setting.Declared(WarsawStrategyCode.AUTO), read.content.warsawStrategy)
        }
        raw(name) { ClinicalProfileSchema.verify(it, ClinicalProfileSchema.V6) }
    }

    @Test fun aPreBolusRowOnASchemaSevenVersionIsCorruption() = withDatabase { name ->
        SqliteClinicalProfileRepository(context, name).use { repository ->
            repository.save(ProfileWrite(0, schemaSeven(), ProfileOrigin.MANUAL, null), 1, writer) as ProfileSave.Saved
        }
        raw(name) { it.execSQL("INSERT INTO profile_limits(version, limit_code, value) VALUES (1, 'pre_bolus_wait', '15')") }
        SqliteClinicalProfileRepository(context, name).use { repository ->
            assertFalse(repository.readVersions() is ProfileRead.Loaded)
        }
    }

    /** ADR 0129: the wait with NovoRapid is one more row of schema 14; the wait saved before stays as it was. */
    @Test fun schemaFourteenStoresTheWaitWithNovoRapidNextToTheOneWithFiasp() = withDatabase { name ->
        val eight = schemaSeven().withLimit(ProfileLimit.PRE_BOLUS_WAIT, entered("5"))
        SqliteClinicalProfileRepository(context, name).use { repository ->
            repository.save(ProfileWrite(0, eight, ProfileOrigin.MANUAL, null), 1, writer) as ProfileSave.Saved
            val both = eight.withLimit(ProfileLimit.PRE_BOLUS_WAIT_NOVORAPID, entered("15"))
            val saved = (repository.save(ProfileWrite(1, both, ProfileOrigin.MANUAL, null), 2, writer) as ProfileSave.Saved).version
            assertEquals(14, saved.content.schemaVersion)
        }
        assertEquals(listOf("2:pre_bolus_wait:5", "2:pre_bolus_wait_novorapid:15"),
            preBolusRows(name).filter { it.startsWith("2:pre_bolus_wait") })
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val latest = (repository.readVersions() as ProfileRead.Loaded).versions.last()
            assertEquals(entered("5"), latest.content.limit(ProfileLimit.PRE_BOLUS_WAIT))
            assertEquals(entered("15"), latest.content.limit(ProfileLimit.PRE_BOLUS_WAIT_NOVORAPID))
        }
        raw(name) { ClinicalProfileSchema.verify(it, ClinicalProfileSchema.V6) }
    }

    /** ADR 0130: the peak of NovoRapid is one more row of schema 15 and comes back as it was saved. */
    @Test fun schemaFifteenStoresThePeakOfNovoRapid() = withDatabase { name ->
        val content = schemaSeven().withLimit(ProfileLimit.INSULIN_PEAK_NOVORAPID, entered("75"))
        SqliteClinicalProfileRepository(context, name).use { repository ->
            repository.save(ProfileWrite(0, content, ProfileOrigin.MANUAL, null), 1, writer) as ProfileSave.Saved
        }
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val latest = (repository.readVersions() as ProfileRead.Loaded).versions.last()
            assertEquals(15, latest.content.schemaVersion)
            assertEquals(entered("75"), latest.content.limit(ProfileLimit.INSULIN_PEAK_NOVORAPID))
        }
    }
}
