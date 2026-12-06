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
 * ADR 0090 on SQLite: the switch and the maximum change of the rounding by the arrow of content schema 11 are two more
 * rows of `profile_limits`, so `clinical-profile.db` stays at v6 and needs no SQLite migration. A version saved before
 * schema 11 keeps them absent forever and reads as the ordinary rounding, never as the form's 0,5 U; a forged row on
 * such a version is corruption and the read fails closed. Synthetic isolated files only.
 */
@RunWith(AndroidJUnit4::class)
class ClinicalProfileTrendRoundingDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val writer = "test/synthetic"

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    /** Settings as saved before ADR 0090: content schema 10, with an amount of the automatic dual bolus. */
    private fun schemaTen() = ProfileContent(1, Setting.Declared(GlucoseUnit.MG_DL),
        Setting.Declared(ProfileTimeZone("Europe/Madrid")), listOf(
            ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
            ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
            ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))))
        .withLimit(ProfileLimit.ROUND_STEP, entered("0.5"))
        .withLimit(ProfileLimit.DUAL_AUTO_FAT, entered("15"))

    private fun withDatabase(run: (String) -> Unit) {
        val name = "synthetic-profile-trend-rounding-${UUID.randomUUID()}.db"
        try { run(name) } finally { context.deleteDatabase(name) }
    }

    private fun raw(name: String, run: (SQLiteDatabase) -> Unit) = SQLiteDatabase.openDatabase(
        context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use(run)

    private fun trendRows(name: String): List<String> = buildList {
        raw(name) { db ->
            db.rawQuery("SELECT version, limit_code, value FROM profile_limits WHERE limit_code IN " +
                "('trend_rounding_enabled', 'trend_rounding_max_change') ORDER BY version, limit_code", null).use { c ->
                while (c.moveToNext()) add("${c.getLong(0)}:${c.getString(1)}:${if (c.isNull(2)) "NULL" else c.getString(2)}")
            }
        }
    }

    @Test fun aSchemaTenVersionKeepsTheRoundingOffAndSchemaElevenStoresItExactly() = withDatabase { name ->
        val ten = SqliteClinicalProfileRepository(context, name).use { repository ->
            (repository.save(ProfileWrite(0, schemaTen(), ProfileOrigin.MANUAL, null), 1, writer) as ProfileSave.Saved).version
        }
        assertEquals(10, ten.content.schemaVersion)
        assertEquals(emptyList<String>(), trendRows(name))
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val latest = (repository.readVersions() as ProfileRead.Loaded).versions.last()
            TrendRoundingSettings.FIELDS.forEach { assertNull(latest.content.limit(it)) }
            assertEquals(TrendRoundingProfile.Off, TrendRoundingSettings.read(latest.content))
            assertEquals(ProfileCompleteness.Complete, latest.content.completeness { it == "Europe/Madrid" })
        }
        val start = ProfileEditor(1, schemaTen(), schemaTen(), null)
            .withLimit(ProfileLimit.TREND_ROUNDING_ENABLED, entered("1")).withTrendRoundingStartingValues()
        val eleven = SqliteClinicalProfileRepository(context, name).use { repository ->
            (repository.save(start.toWrite(), 2, writer) as ProfileSave.Saved).version
        }
        assertEquals(11, eleven.content.schemaVersion)
        assertEquals(listOf("2:trend_rounding_enabled:1", "2:trend_rounding_max_change:0.5"),
            trendRows(name).filter { it.startsWith("2:") })
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val read = (repository.readVersions() as ProfileRead.Loaded).versions.last()
            assertEquals(eleven, read)
            assertEquals(entered("15"), read.content.limit(ProfileLimit.DUAL_AUTO_FAT))
            assertEquals(TrendRoundingProfile.On(CanonicalDecimal("0.5")), TrendRoundingSettings.read(read.content))
        }
        raw(name) { ClinicalProfileSchema.verify(it, ClinicalProfileSchema.V6) }
    }

    @Test fun aTrendRoundingRowOnASchemaTenVersionIsCorruption() = withDatabase { name ->
        SqliteClinicalProfileRepository(context, name).use { repository ->
            repository.save(ProfileWrite(0, schemaTen(), ProfileOrigin.MANUAL, null), 1, writer) as ProfileSave.Saved
        }
        raw(name) { it.execSQL("INSERT INTO profile_limits(version, limit_code, value) VALUES (1, 'trend_rounding_enabled', '1')") }
        SqliteClinicalProfileRepository(context, name).use { repository ->
            assertFalse(repository.readVersions() is ProfileRead.Loaded)
        }
    }
}
