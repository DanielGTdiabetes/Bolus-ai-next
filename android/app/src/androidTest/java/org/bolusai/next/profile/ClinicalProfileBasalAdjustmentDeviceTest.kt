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
 * ADR 0096 on SQLite: the switch of the basal adjustment suggestion of content schema 13 is one more row of
 * `profile_limits`, so `clinical-profile.db` stays at v6 and needs no SQLite migration. A version saved before schema 13
 * keeps it absent forever and reads as off; a forged row on such a version is corruption and the read fails closed.
 * Synthetic isolated files only.
 */
@RunWith(AndroidJUnit4::class)
class ClinicalProfileBasalAdjustmentDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val writer = "test/synthetic"

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    /** Settings as saved before ADR 0096: content schema 12, with the carb curve off. */
    private fun schemaTwelve() = ProfileContent(1, Setting.Declared(GlucoseUnit.MG_DL),
        Setting.Declared(ProfileTimeZone("Europe/Madrid")), listOf(
            ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
            ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
            ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))))
        .withLimit(ProfileLimit.ROUND_STEP, entered("0.5"))
        .withLimit(ProfileLimit.TREND_ROUNDING_ENABLED, entered("0"))
        .withLimit(ProfileLimit.CARB_CURVE_ENABLED, entered("0"))

    private fun withDatabase(run: (String) -> Unit) {
        val name = "synthetic-profile-basal-adjustment-${UUID.randomUUID()}.db"
        try { run(name) } finally { context.deleteDatabase(name) }
    }

    private fun raw(name: String, run: (SQLiteDatabase) -> Unit) = SQLiteDatabase.openDatabase(
        context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use(run)

    private fun switchRows(name: String): List<String> = buildList {
        raw(name) { db ->
            db.rawQuery("SELECT version, value FROM profile_limits WHERE limit_code = 'basal_adjustment_enabled' ORDER BY version",
                null).use { c -> while (c.moveToNext()) add("${c.getLong(0)}:${if (c.isNull(1)) "NULL" else c.getString(1)}") }
        }
    }

    @Test fun aSchemaTwelveVersionKeepsTheSuggestionOffAndSchemaThirteenStoresTheSwitchExactly() = withDatabase { name ->
        val twelve = SqliteClinicalProfileRepository(context, name).use { repository ->
            (repository.save(ProfileWrite(0, schemaTwelve(), ProfileOrigin.MANUAL, null), 1, writer) as ProfileSave.Saved).version
        }
        assertEquals(12, twelve.content.schemaVersion)
        assertEquals(emptyList<String>(), switchRows(name))
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val latest = (repository.readVersions() as ProfileRead.Loaded).versions.last()
            assertNull(latest.content.limit(ProfileLimit.BASAL_ADJUSTMENT_ENABLED))
            assertEquals(BasalAdjustmentProfile.Off, BasalAdjustmentSettings.read(latest.content))
            assertEquals(ProfileCompleteness.Complete, latest.content.completeness { it == "Europe/Madrid" })
        }
        val start = ProfileEditor(1, schemaTwelve(), schemaTwelve(), null)
            .withLimit(ProfileLimit.BASAL_ADJUSTMENT_ENABLED, entered("1"))
        val thirteen = SqliteClinicalProfileRepository(context, name).use { repository ->
            (repository.save(start.toWrite(), 2, writer) as ProfileSave.Saved).version
        }
        assertEquals(13, thirteen.content.schemaVersion)
        assertEquals(listOf("2:1"), switchRows(name))
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val read = (repository.readVersions() as ProfileRead.Loaded).versions.last()
            assertEquals(thirteen, read)
            assertEquals(entered("0"), read.content.limit(ProfileLimit.CARB_CURVE_ENABLED))
            assertEquals(BasalAdjustmentProfile.On, BasalAdjustmentSettings.read(read.content))
        }
        raw(name) { ClinicalProfileSchema.verify(it, ClinicalProfileSchema.V6) }
    }

    @Test fun aBasalAdjustmentRowOnASchemaTwelveVersionIsCorruption() = withDatabase { name ->
        SqliteClinicalProfileRepository(context, name).use { repository ->
            repository.save(ProfileWrite(0, schemaTwelve(), ProfileOrigin.MANUAL, null), 1, writer) as ProfileSave.Saved
        }
        raw(name) {
            it.execSQL("INSERT INTO profile_limits(version, limit_code, value) VALUES (1, 'basal_adjustment_enabled', '1')")
        }
        SqliteClinicalProfileRepository(context, name).use { repository ->
            assertFalse(repository.readVersions() is ProfileRead.Loaded)
        }
    }
}
