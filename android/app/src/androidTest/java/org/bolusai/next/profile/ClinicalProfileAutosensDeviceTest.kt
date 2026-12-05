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
 * ADR 0072 on SQLite: the Autosens settings of content schema 9 are five more rows of `profile_limits`, so
 * `clinical-profile.db` stays at v6. A version saved before schema 9 keeps them absent forever and reads as not
 * configured, never as the form's starting values; a forged row on such a version is corruption and the read fails
 * closed. Synthetic isolated files only.
 */
@RunWith(AndroidJUnit4::class)
class ClinicalProfileAutosensDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val writer = "test/synthetic"

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private fun schemaEight() = ProfileContent(1, Setting.Declared(GlucoseUnit.MG_DL),
        Setting.Declared(ProfileTimeZone("Europe/Madrid")), listOf(
            ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
            ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
            ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))))
        .withLimit(ProfileLimit.PRE_BOLUS_WAIT, entered("15"))

    private fun withDatabase(run: (String) -> Unit) {
        val name = "synthetic-profile-autosens-${UUID.randomUUID()}.db"
        try { run(name) } finally { context.deleteDatabase(name) }
    }

    private fun raw(name: String, run: (SQLiteDatabase) -> Unit) = SQLiteDatabase.openDatabase(
        context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use(run)

    private fun autosensRows(name: String): List<String> = buildList {
        raw(name) { db ->
            db.rawQuery("SELECT version, limit_code, value FROM profile_limits WHERE limit_code IN " +
                "('autosens_enabled', 'autosens_min_ratio', 'autosens_max_ratio', 'tdd_typical', 'carb_absorption') " +
                "ORDER BY version, limit_code", null).use { c ->
                while (c.moveToNext()) add("${c.getLong(0)}:${c.getString(1)}:${if (c.isNull(2)) "NULL" else c.getString(2)}")
            }
        }
    }

    @Test fun aSchemaEightVersionKeepsTheSettingsAbsentAndSchemaNineStoresThemExactly() = withDatabase { name ->
        val eight = SqliteClinicalProfileRepository(context, name).use { repository ->
            (repository.save(ProfileWrite(0, schemaEight(), ProfileOrigin.MANUAL, null), 1, writer) as ProfileSave.Saved).version
        }
        assertEquals(8, eight.content.schemaVersion)
        assertEquals(emptyList<String>(), autosensRows(name))
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val latest = (repository.readVersions() as ProfileRead.Loaded).versions.last()
            AutosensSettings.FIELDS.forEach { assertNull(latest.content.limit(it)) }
            assertEquals(AutosensProfile.Unavailable("profile.autosens_enabled.not_in_schema"), AutosensSettings.read(latest.content))
            assertEquals(ProfileCompleteness.Complete, latest.content.completeness { it == "Europe/Madrid" })
        }
        val start = ProfileEditor(1, schemaEight(), schemaEight(), null)
            .withLimit(ProfileLimit.AUTOSENS_ENABLED, entered("1")).withAutosensStartingValues()
        val nine = SqliteClinicalProfileRepository(context, name).use { repository ->
            (repository.save(start.toWrite(), 2, writer) as ProfileSave.Saved).version
        }
        assertEquals(9, nine.content.schemaVersion)
        assertEquals(listOf("2:autosens_enabled:1", "2:autosens_max_ratio:1.2", "2:autosens_min_ratio:0.7",
            "2:carb_absorption:180", "2:tdd_typical:NULL"), autosensRows(name).filter { it.startsWith("2:") })
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val read = (repository.readVersions() as ProfileRead.Loaded).versions.last()
            assertEquals(nine, read)
            assertEquals(entered("15"), read.content.limit(ProfileLimit.PRE_BOLUS_WAIT))
            assertEquals(AutosensProfile.On(CanonicalDecimal("0.7"), CanonicalDecimal("1.2"),
                SettingRead.Unavailable("profile.tdd_typical.not_configured"), 180), AutosensSettings.read(read.content))
        }
        raw(name) { ClinicalProfileSchema.verify(it, ClinicalProfileSchema.V6) }
    }

    @Test fun anAutosensRowOnASchemaEightVersionIsCorruption() = withDatabase { name ->
        SqliteClinicalProfileRepository(context, name).use { repository ->
            repository.save(ProfileWrite(0, schemaEight(), ProfileOrigin.MANUAL, null), 1, writer) as ProfileSave.Saved
        }
        raw(name) { it.execSQL("INSERT INTO profile_limits(version, limit_code, value) VALUES (1, 'autosens_enabled', '1')") }
        SqliteClinicalProfileRepository(context, name).use { repository ->
            assertFalse(repository.readVersions() is ProfileRead.Loaded)
        }
    }
}
