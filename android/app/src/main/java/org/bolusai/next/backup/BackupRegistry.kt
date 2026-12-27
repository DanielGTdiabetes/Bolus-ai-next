package org.bolusai.next.backup

import android.content.Context
import org.bolusai.basal.BasalLogRead
import org.bolusai.dexcomg7.ObservationIds
import org.bolusai.dexcomg7.ObservationSummaryRead
import org.bolusai.injection.SiteLogRead
import org.bolusai.insulin.DualPlanRead
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealLogRead
import org.bolusai.meals.MealKind
import org.bolusai.meals.MealRead
import org.bolusai.meals.MealSelection
import org.bolusai.next.alerts.GlucoseAlertSchema
import org.bolusai.next.basal.BasalLogSchema
import org.bolusai.next.basal.BasalReminderSchema
import org.bolusai.next.doses.DoseLedgerSchema
import org.bolusai.next.doses.DualPlanSchema
import org.bolusai.next.forecast.OutcomeSeedFile
import org.bolusai.next.forecast.OutcomeSeedSchema
import org.bolusai.next.glucose.dexcom.storage.DexcomObservationSchema
import org.bolusai.next.injection.InjectionSiteSchema
import org.bolusai.next.meallog.MealLogSchema
import org.bolusai.next.supplies.SupplySchema
import org.bolusai.next.alerts.GlucoseAlertRead
import org.bolusai.next.alerts.SqliteGlucoseAlertStore
import org.bolusai.next.basal.ReminderRead
import org.bolusai.next.basal.SqliteBasalLog
import org.bolusai.next.basal.SqliteBasalReminderStore
import org.bolusai.next.doses.SqliteDoseLedger
import org.bolusai.next.doses.SqliteDualPlans
import org.bolusai.next.forecast.SeedRead
import org.bolusai.next.forecast.SqliteOutcomeSeedStore
import org.bolusai.next.glucose.dexcom.storage.AndroidTransmitterHasher
import org.bolusai.next.glucose.dexcom.storage.SqliteDexcomObservationStore
import org.bolusai.next.injection.SqliteInjectionSiteLog
import org.bolusai.next.meallog.SqliteMealLog
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.morning.MorningSummaryRead
import org.bolusai.next.morning.MorningSummarySchema
import org.bolusai.next.morning.SqliteMorningSummaryStore
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.stats.StoredStatsRange
import org.bolusai.next.supplies.SqliteSupplyStore
import org.bolusai.next.ui.ThemePreference
import org.bolusai.profile.ProfileRecordRead
import org.bolusai.supplies.SupplyRead

/**
 * Every local store of the app and what the backup does with it (ADR 0070). A new store is one line here: in
 * [databases] or [preferences] with the store's own code to open a file, or in [excluded] with the reason. The JVM test
 * `BackupRegistryCoverageTest` fails while a database or preferences file of the app is in neither list.
 */
internal object BackupRegistry {
    /**
     * A SQLite store: its id in the file, file name, the newest schema this version knows and how its code opens it.
     * [selfWritten]: Next fills it on its own just by being opened, so its rows do not make a new phone «with data».
     */
    class DatabaseSpec(val id: String, val fileName: String, val schemaVersion: Int, val selfWritten: Boolean = false,
                       val open: (Context, String) -> Unit)

    class PreferencesSpec(val id: String, val fileName: String, val keys: Map<String, String>)

    /** The meal store has no constant for its file name; this is the default it opens. */
    const val MEAL_DRAFTS = "meal-drafts.db"

    private fun refuse(store: String): Nothing = throw IllegalStateException("backup.store_refused.$store")

    val databases: List<DatabaseSpec> = listOf(
        DatabaseSpec("clinical-profile", SqliteClinicalProfileRepository.DATABASE_NAME,
            SqliteClinicalProfileRepository.SCHEMA_VERSION) { context, name ->
            SqliteClinicalProfileRepository(context, name).use {
                if (it.readRecord() is ProfileRecordRead.Failed) refuse("clinical-profile")
            }
        },
        DatabaseSpec("insulin-doses", SqliteDoseLedger.DATABASE_NAME, DoseLedgerSchema.VERSION) { context, name ->
            SqliteDoseLedger(context, name).use { if (it.read() is LedgerRead.Failed || !it.textsWithinBounds()) refuse("insulin-doses") }
        },
        DatabaseSpec("dual-plans", SqliteDualPlans.DATABASE_NAME, DualPlanSchema.VERSION) { context, name ->
            SqliteDualPlans(context, name).use { if (it.read() is DualPlanRead.Failed) refuse("dual-plans") }
        },
        DatabaseSpec("meal-log", SqliteMealLog.DATABASE_NAME, MealLogSchema.VERSION) { context, name ->
            SqliteMealLog(context, name).use { if (it.read() is MealLogRead.Failed) refuse("meal-log") }
        },
        DatabaseSpec("meal-drafts", MEAL_DRAFTS, SqliteMealRepository.SCHEMA_VERSION) { context, name ->
            SqliteMealRepository(context, name).use { store ->
                if (MealKind.entries.any { store.read(it) is MealRead.Failed } || store.readSelection() is MealSelection.Failed) {
                    refuse("meal-drafts")
                }
            }
        },
        DatabaseSpec("basal-doses", SqliteBasalLog.DATABASE_NAME, BasalLogSchema.VERSION) { context, name ->
            SqliteBasalLog(context, name).use { if (it.read() is BasalLogRead.Failed) refuse("basal-doses") }
        },
        DatabaseSpec("basal-reminder", SqliteBasalReminderStore.DATABASE_NAME, BasalReminderSchema.VERSION) { context, name ->
            SqliteBasalReminderStore(context, name).use { if (it.read() is ReminderRead.Failed) refuse("basal-reminder") }
        },
        DatabaseSpec("injection-sites", SqliteInjectionSiteLog.DATABASE_NAME, InjectionSiteSchema.VERSION) { context, name ->
            SqliteInjectionSiteLog(context, name).use { if (it.read() is SiteLogRead.Failed) refuse("injection-sites") }
        },
        // ADR 0121: «Mi plato», with what already has its dose, so a restored plate never offers it again.
        DatabaseSpec("plate", org.bolusai.next.plate.SqlitePlateStore.DATABASE_NAME, org.bolusai.next.plate.PlateSchema.VERSION) { context, name ->
            org.bolusai.next.plate.SqlitePlateStore(context, name).use {
                if (it.read() is org.bolusai.plate.PlateRead.Failed) refuse("plate")
            }
        },
        // ADR 0117: the packaged foods already used, with what was corrected from the label.
        DatabaseSpec("saved-products", org.bolusai.next.products.SqliteProductStore.DATABASE_NAME,
            org.bolusai.next.products.ProductSchema.VERSION) { context, name ->
            org.bolusai.next.products.SqliteProductStore(context, name).use { if (it.check() != null) refuse("saved-products") }
        },
        DatabaseSpec("supplies", SqliteSupplyStore.DATABASE_NAME, SupplySchema.VERSION) { context, name ->
            SqliteSupplyStore(context, name).use { if (it.read() is SupplyRead.Failed) refuse("supplies") }
        },
        DatabaseSpec("glucose-alerts", SqliteGlucoseAlertStore.DATABASE_NAME, GlucoseAlertSchema.VERSION) { context, name ->
            SqliteGlucoseAlertStore(context, name).use { if (it.read() is GlucoseAlertRead.Failed) refuse("glucose-alerts") }
        },
        DatabaseSpec("forecast-seed", SqliteOutcomeSeedStore.DATABASE_NAME, OutcomeSeedSchema.VERSION) { context, name ->
            SqliteOutcomeSeedStore(context, name).use { if (it.read() is SeedRead.Failed) refuse("forecast-seed") }
        },
        // ADR 0093: the imported path of the meals, so a restored phone keeps drawing it without the file.
        DatabaseSpec("meal-path-seed", org.bolusai.next.forecast.SqliteMealPathSeedStore.DATABASE_NAME,
            org.bolusai.next.forecast.MealPathSeedSchema.VERSION) { context, name ->
            org.bolusai.next.forecast.SqliteMealPathSeedStore(context, name).use {
                if (it.read() is org.bolusai.next.forecast.MealPathSeedRead.Failed) refuse("meal-path-seed")
            }
        },
        DatabaseSpec("dexcom-observations", SqliteDexcomObservationStore.DATABASE_NAME,
            DexcomObservationSchema.V2) { context, name ->
            SqliteDexcomObservationStore(context, name, ObservationIds { error("backup.read_only") }, AndroidTransmitterHasher)
                .use { if (it.summary() is ObservationSummaryRead.Failed) refuse("dexcom-observations") }
        },
        // ADR 0061: the time and the event rules of «Resumen de la noche» declared by the user, and the days shown.
        DatabaseSpec("morning-summary", SqliteMorningSummaryStore.DATABASE_NAME, MorningSummarySchema.VERSION) { context, name ->
            SqliteMorningSummaryStore(context, name).use { if (it.read() is MorningSummaryRead.Failed) refuse("morning-summary") }
        },
        // ADR 0079: the sick and alcohol modes switched on, so a restored phone keeps them and their reminder.
        DatabaseSpec("temporary-modes", org.bolusai.next.modes.SqliteTemporaryModeStore.DATABASE_NAME,
            org.bolusai.next.modes.TemporaryModeSchema.VERSION) { context, name ->
            org.bolusai.next.modes.SqliteTemporaryModeStore(context, name).use {
                if (it.read() is org.bolusai.next.application.TemporaryModeRead.Failed) refuse("temporary-modes")
            }
        },
        // ADR 0073 and ADR 0074: the ISF suggestions of «Comprobar ISF» and of the Autosens advisor, with what the user
        // accepted or discarded; a restored phone does not offer again a suggestion already decided.
        DatabaseSpec("isf-suggestions", org.bolusai.next.suggestions.SqliteIsfSuggestionStore.DATABASE_NAME,
            org.bolusai.next.suggestions.IsfSuggestionSchema.VERSION) { context, name ->
            org.bolusai.next.suggestions.SqliteIsfSuggestionStore(context, name).use {
                if (it.read() is org.bolusai.next.suggestions.IsfSuggestionRead.Failed) refuse("isf-suggestions")
            }
        },
        // ADR 0086: the meals already reminded or dismissed; a restored phone does not remind them again.
        // Opening Next notes since when the reminder watches (`reminder_start`). Its other rows are about noted meals, and
        // a phone with meals is refused by the meal log itself.
        DatabaseSpec("missed-bolus", org.bolusai.next.missedbolus.SqliteMissedBolusStore.DATABASE_NAME,
            org.bolusai.next.missedbolus.MissedBolusSchema.VERSION, selfWritten = true) { context, name ->
            org.bolusai.next.missedbolus.SqliteMissedBolusStore(context, name).use {
                if (it.read() is org.bolusai.next.missedbolus.MissedBolusRead.Failed) refuse("missed-bolus")
            }
        },
        // ADR 0113: the rescues already reminded; a restored phone does not remind them again.
        DatabaseSpec("hypo-rescue", org.bolusai.next.rescue.SqliteHypoRescueStore.DATABASE_NAME,
            org.bolusai.next.rescue.HypoRescueSchema.VERSION) { context, name ->
            org.bolusai.next.rescue.SqliteHypoRescueStore(context, name).use {
                if (it.read() is org.bolusai.next.rescue.HypoRescueRead.Failed) refuse("hypo-rescue")
            }
        },
        // ADR 0092: what was already sent to Dexcom and Nightscout, so a restored phone never sends it again.
        DatabaseSpec("external-sync", org.bolusai.next.externalsync.SqliteExternalSyncStore.DATABASE_NAME,
            org.bolusai.next.externalsync.ExternalSyncSchema.VERSION) { context, name ->
            org.bolusai.next.externalsync.SqliteExternalSyncStore(context, name).use {
                if (it.read() is org.bolusai.next.externalsync.ExternalSyncRead.Failed) refuse("external-sync")
            }
        },
        // ADR 0115: the exercise noted by the user.
        DatabaseSpec("exercise-log", org.bolusai.next.exercise.SqliteExerciseLog.DATABASE_NAME,
            org.bolusai.next.exercise.ExerciseLogSchema.VERSION) { context, name ->
            org.bolusai.next.exercise.SqliteExerciseLog(context, name).use {
                if (it.read() is org.bolusai.exercise.ExerciseLogRead.Failed) refuse("exercise-log")
            }
        },
        // ADR 0123: the zones the phone has been in, so the nights restored with the readings keep the zone they were
        // spent in. The restored phone compares it with its own zone at once; its own record, written just by opening
        // Next, gives way to the one of the copy.
        DatabaseSpec("phone-zones", org.bolusai.next.zone.SqlitePhoneZoneStore.DATABASE_NAME,
            org.bolusai.next.zone.PhoneZoneSchema.VERSION, selfWritten = true) { context, name ->
            org.bolusai.next.zone.SqlitePhoneZoneStore(context, name).use {
                if (it.read() is org.bolusai.next.zone.PhoneZoneRead.Failed) refuse("phone-zones")
            }
        },
        // ADR 0124: the trip of «Voy a viajar», so a restored phone keeps showing its plan and the reminder its text.
        DatabaseSpec("basal-trip", org.bolusai.next.basal.SqliteBasalTripStore.DATABASE_NAME,
            org.bolusai.next.basal.BasalTripSchema.VERSION) { context, name ->
            org.bolusai.next.basal.SqliteBasalTripStore(context, name).use {
                if (it.read() is org.bolusai.next.basal.BasalTripRead.Failed) refuse("basal-trip")
            }
        },
    )

    val preferences: List<PreferencesSpec> = listOf(
        PreferencesSpec("appearance", ThemePreference.FILE, mapOf(ThemePreference.KEY to "string")),
        // ADR 0132: what the wallpaper of the lock screen shows; the wallpaper itself is put again by the user.
        PreferencesSpec("lock-screen", org.bolusai.next.lockscreen.StoredLockScreenChoice.FILE,
            org.bolusai.next.lockscreen.StoredLockScreenChoice.run { mapOf(HIDE_NUMBER to "boolean", SHOW_INSULIN to "boolean") }),
        // ADR 0060: the limits of «Estadísticas» declared by the user, as typed in mg/dL.
        PreferencesSpec("glucose-stats", StoredStatsRange.FILE, mapOf(StoredStatsRange.LOW to "int",
            StoredStatsRange.HIGH to "int", StoredStatsRange.VERY_HIGH to "int")),
        // ADR 0128: the limits of «Cómo fue» saved by the user.
        PreferencesSpec("meal-review", org.bolusai.next.mealreview.StoredReviewLimits.FILE,
            org.bolusai.next.mealreview.StoredReviewLimits.run {
                mapOf(LOW to "int", END to "int", EARLY to "int", LATE to "int", PEAK to "int") }),
        // ADR 0129: the rapid insulin new doses are noted with.
        PreferencesSpec("rapid-insulin", org.bolusai.next.doses.StoredRapidInsulin.FILE,
            mapOf(org.bolusai.next.doses.StoredRapidInsulin.KEY to "string")),
        // ADR 0059: «Últimos análisis» of «Comprobar ISF», the last runs kept on this phone as text.
        PreferencesSpec("isf-check", org.bolusai.next.ui.StoredIsfRuns.FILE, mapOf(org.bolusai.next.ui.StoredIsfRuns.KEY to "string")),
        // ADR 0115: the earlier low warning with exercise, so a restored phone warns as the old one did.
        PreferencesSpec("exercise-low-alert", org.bolusai.next.exercise.StoredExerciseLowAlertSwitch.FILE,
            mapOf(org.bolusai.next.exercise.StoredExerciseLowAlertSwitch.KEY to "boolean")),
    )

    /**
     * Files of the app the backup leaves out on purpose, by name, with the reason (ADR 0070, «Fuera de la copia»).
     * Nothing here is clinical history: it is a session, a transient input or the backup's own record. The
     * MyFitnessPal browser session (cookies and storage kept by the system for the link screen) is a credential and is
     * never read by the backup; it is not listed because the app's code does not name its files.
     */
    val excluded: Map<String, String> = mapOf(
        org.bolusai.next.basal.StoredBasalWakeChoice.FILE to "Last choice of the box «Anotar también la glucosa al " +
            "levantarme» of the basal form (ADR 0104): a form preference, not history; it starts unticked on the " +
            "restored phone.",
        "mfp-link" to "MyFitnessPal link switch and the text of the last exit read: the session is never exported, so " +
            "the link starts off on the restored phone and the user links again.",
        OutcomeSeedFile.NAME to "Input file of the forecast seed, deleted once imported into forecast-seed.db (which is " +
            "in the copy); a file not imported is an input waiting on the old phone, not stored data.",
        org.bolusai.next.forecast.MealPathSeedFile.NAME to "Input file of the seed of the meal path (ADR 0093), deleted " +
            "once imported into meal-path-seed.db (which is in the copy); a file not imported is an input waiting on the " +
            "old phone, not stored data.",
        org.bolusai.next.mealphoto.KeystorePhotoSettingsStore.FILE to "Plate photo settings (ADR 0062): the API keys are " +
            "encrypted under a key of this phone's Android Keystore that never leaves it, so they could not be read " +
            "elsewhere and are never exported; the user types provider, model and key again.",
        org.bolusai.next.status.SqliteDiagnosticLog.DATABASE_NAME to "Technical log of «Estado» (ADR 0065): when the " +
            "background jobs of this phone ran and how they ended. It describes this installation, not the user's data.",
        org.bolusai.next.externalsync.KeystoreExternalSettingsStore.FILE to "Switches and Nightscout settings of the " +
            "external writes (ADR 0092): the API secret is encrypted under a key of this phone's Android Keystore that never " +
            "leaves it, and a restored phone starts with every write off until the user turns it on again.",
        LocalBackups.PREFERENCES to "The backup's own record (date of the last copy made, note after a restore).",
        AutoBackupFolder.NAME to "Private folder of the automatic copy (ADR 0116): the document chosen, how the last " +
            "copies ended and a copy waiting to be written. The permission on that document belongs to this phone, so a " +
            "restored phone starts with it off until the user chooses a file again.",
        org.bolusai.next.doses.PreferencesDualReminderRecord.FILE to "Id of the last dual plan whose second-dose notice " +
            "was shown (ADR 0091). A plan is pending for six hours at most: on a restored phone a pending plan is " +
            "reminded once more at worst, and the plans themselves are in dual-plans.db.",
        org.bolusai.next.basal.SqliteBasalStatusNoticeStore.DATABASE_NAME to "Finding of «Estado basal» already notified " +
            "(ADR 0096). On a restored phone an episode still open is said once more at worst; the waking glucose and the " +
            "doses it is read from are in basal-doses.db.",
        org.bolusai.next.alerts.StoredFullScreenAlertSwitch.FILE to "Switch of the full-screen notice of the risk of " +
            "hypoglycaemia (ADR 0098): it depends on what the system of this phone allows, so a restored phone starts " +
            "with it off until the user turns it on again.",
        org.bolusai.next.zone.PreferencesZoneNoticeRecord.FILE to "Pairs of time zones already notified and the zone last " +
            "seen in the settings (ADR 0120). The zone itself is in clinical-profile.db; on a restored phone a difference " +
            "still open is said once more at worst.",
    )
}