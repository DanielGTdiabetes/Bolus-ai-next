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
 * ADR 0089 on SQLite: the amounts of the automatic dual bolus of content schema 10 are two more rows of
 * `profile_limits`, so `clinical-profile.db` stays at v6 and needs no SQLite migration. A version saved before schema 10
 * keeps them absent forever and reads as not configured, never as the form's 15 g and 20 g; a forged row on such a
 * version is corruption and the read fails closed. Synthetic isolated files only.
 */
@RunWith(AndroidJUnit4::class)
class ClinicalProfileDualAutoDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val writer = "test/synthetic"

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    /** Settings as saved before ADR 0089: content schema 9, with the dual settings declared. */
    private fun schemaNine() = ProfileContent(1, Setting.Declared(GlucoseUnit.MG_DL),
        Setting.Declared(ProfileTimeZone("Europe/Madrid")), listOf(
            ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
            ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
            ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))))
        .withLimit(ProfileLimit.DUAL_DEFAULT, entered("0"))
        .withLimit(ProfileLimit.TDD_TYPICAL, entered("40"))

    private fun withDatabase(run: (String) -> Unit) {
        val name = "synthetic-profile-dual-auto-${UUID.randomUUID()}.db"
        try { run(name) } finally { context.deleteDatabase(name) }
    }

    private fun raw(name: String, run: (SQLiteDatabase) -> Unit) = SQLiteDatabase.openDatabase(
        context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use(run)

    private fun dualAutoRows(name: String): List<String> = buildList {
        raw(name) { db ->
            db.rawQuery("SELECT version, limit_code, value FROM profile_limits WHERE limit_code IN " +
                "('dual_auto_fat', 'dual_auto_protein') ORDER BY version, limit_code", null).use { c ->
                while (c.moveToNext()) add("${c.getLong(0)}:${c.getString(1)}:${if (c.isNull(2)) "NULL" else c.getString(2)}")
            }
        }
    }

    @Test fun aSchemaNineVersionKeepsTheAmountsAbsentAndSchemaTenStoresThemExactly() = withDatabase { name ->
        val nine = SqliteClinicalProfileRepository(context, name).use { repository ->
            (repository.save(ProfileWrite(0, schemaNine(), ProfileOrigin.MANUAL, null), 1, writer) as ProfileSave.Saved).version
        }
        assertEquals(9, nine.content.schemaVersion)
        assertEquals(emptyList<String>(), dualAutoRows(name))
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val latest = (repository.readVersions() as ProfileRead.Loaded).versions.last()
            DualAutoSettings.FIELDS.forEach { assertNull(latest.content.limit(it)) }
            assertEquals(SettingRead.Unavailable("profile.dual_auto_fat.not_in_schema"), DualAutoSettings.fatGrams(latest.content))
            assertEquals(SettingRead.Unavailable("profile.dual_auto_protein.not_in_schema"), DualAutoSettings.proteinGrams(latest.content))
            assertEquals(ProfileCompleteness.Complete, latest.content.completeness { it == "Europe/Madrid" })
        }
        val start = ProfileEditor(1, schemaNine(), schemaNine(), null).withDualAutoStartingValues()
            .withLimit(ProfileLimit.DUAL_AUTO_FAT, entered("30"))
        val ten = SqliteClinicalProfileRepository(context, name).use { repository ->
            (repository.save(start.toWrite(), 2, writer) as ProfileSave.Saved).version
        }
        assertEquals(10, ten.content.schemaVersion)
        assertEquals(listOf("2:dual_auto_fat:30", "2:dual_auto_protein:20"), dualAutoRows(name).filter { it.startsWith("2:") })
        SqliteClinicalProfileRepository(context, name).use { repository ->
            val read = (repository.readVersions() as ProfileRead.Loaded).versions.last()
            assertEquals(ten, read)
            assertEquals(entered("0"), read.content.limit(ProfileLimit.DUAL_DEFAULT))
            assertEquals(entered("40"), read.content.limit(ProfileLimit.TDD_TYPICAL))
            assertEquals(SettingRead.Provided(CanonicalDecimal("30")), DualAutoSettings.fatGrams(read.content))
            assertEquals(SettingRead.Provided(CanonicalDecimal("20")), DualAutoSettings.proteinGrams(read.content))
        }
        raw(name) { ClinicalProfileSchema.verify(it, ClinicalProfileSchema.V6) }
    }

    @Test fun aDualAutoRowOnASchemaNineVersionIsCorruption() = withDatabase { name ->
        SqliteClinicalProfileRepository(context, name).use { repository ->
            repository.save(ProfileWrite(0, schemaNine(), ProfileOrigin.MANUAL, null), 1, writer) as ProfileSave.Saved
        }
        raw(name) { it.execSQL("INSERT INTO profile_limits(version, limit_code, value) VALUES (1, 'dual_auto_fat', '15')") }
        SqliteClinicalProfileRepository(context, name).use { repository ->
            assertFalse(repository.readVersions() is ProfileRead.Loaded)
        }
    }
}
