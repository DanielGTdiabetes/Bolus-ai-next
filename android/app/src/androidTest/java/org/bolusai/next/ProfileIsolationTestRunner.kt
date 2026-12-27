package org.bolusai.next

import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner
import org.bolusai.next.glucose.dexcom.storage.DexcomStorageGuard
import org.bolusai.next.profile.ProfileStorageGuard

/**
 * Instrumentation runner of the app tests. It activates [ProfileStorageGuard] and [DexcomStorageGuard] in `onCreate`,
 * which Android calls after instantiating the `Application` and installing content providers, but before
 * `Application.onCreate` and before any activity or test. The app declares neither its own `Application` nor providers
 * (`verify.ps1` keeps it so), so no app code runs earlier and no test can open the app's own clinical-profile.db
 * (ADR 0017) or dexcom-observations.db (ADR 0021), whatever factory or reader it sets or forgets.
 */
class ProfileIsolationTestRunner : AndroidJUnitRunner() {
    override fun onCreate(arguments: Bundle?) {
        ProfileStorageGuard.activateForInstrumentation()
        DexcomStorageGuard.activateForInstrumentation()
        org.bolusai.next.doses.DoseStorageGuard.activateForInstrumentation()
        // ADR 0037: no test opens the app's own meal-log.db.
        org.bolusai.next.meallog.MealLogStorageGuard.activateForInstrumentation()
        // ADR 0038: no test opens the app's own dual-plans.db or sets a real alarm.
        org.bolusai.next.doses.DualPlanStorageGuard.activateForInstrumentation()
        // ADR 0046: no test opens the app's own basal-doses.db.
        org.bolusai.next.basal.BasalStorageGuard.activateForInstrumentation()
        // ADR 0050: no test opens the app's own injection-sites.db.
        org.bolusai.next.injection.InjectionSiteStorageGuard.activateForInstrumentation()
        // ADR 0121: no test opens the app's own plate.db; without a store of its own, a test has a plate in memory.
        org.bolusai.next.plate.PlateStorageGuard.activateForInstrumentation()
        // ADR 0117: no test asks Open Food Facts nor opens the app's own saved-products.db.
        org.bolusai.next.products.ProductGuard.activateForInstrumentation()
        // ADR 0052: no test opens the app's own supplies.db or posts a low-stock notice.
        org.bolusai.next.supplies.SupplyStorageGuard.activateForInstrumentation()
        // ADR 0051: no test opens the app's own basal-reminder.db or sets a real reminder alarm.
        org.bolusai.next.basal.BasalReminderGuard.activateForInstrumentation()
        // ADR 0053: no test opens the app's own glucose-alerts.db, evaluates in the background, sets the alarm or shows a notice.
        org.bolusai.next.alerts.GlucoseAlertStorageGuard.activateForInstrumentation()
        // ADR 0061: no test opens the app's own morning-summary.db, sets the real alarm or shows the notice.
        org.bolusai.next.morning.MorningSummaryGuard.activateForInstrumentation()
        // ADR 0057: no test opens the app's own forecast-seed.db or imports a seed file waiting in the app's files.
        org.bolusai.next.forecast.OutcomeSeedGuard.activateForInstrumentation()
        // ADR 0093: nor the app's own meal-path-seed.db, nor a seed file of the meal path waiting in the app's files.
        org.bolusai.next.forecast.MealPathSeedGuard.activateForInstrumentation()
        // ADR 0032: no test reaches MyFitnessPal, the app's own cookies or its stored switch.
        org.bolusai.next.mfp.MfpLinkGuard.activateForInstrumentation()
        // ADR 0060: no test reads or changes the limits of «Estadísticas» stored by the installed app.
        org.bolusai.next.stats.StatsRangeGuard.activateForInstrumentation()
        // ADR 0128: nor the limits of «Cómo fue».
        org.bolusai.next.mealreview.ReviewLimitsGuard.activateForInstrumentation()
        // ADR 0059: the last runs of «Comprobar ISF» of the installed app are never read or written by a test.
        org.bolusai.next.ui.IsfRunGuard.activateForInstrumentation()
        // ADR 0073: no test opens the app's own isf-suggestions.db, shows a suggestion notice or acts on one.
        org.bolusai.next.suggestions.IsfSuggestionGuard.activateForInstrumentation()
        // ADR 0062: no test reaches a photo provider or reads the app's own photo settings and keys.
        org.bolusai.next.mealphoto.MealPhotoGuard.activateForInstrumentation()
        // ADR 0079: no test opens the app's own temporary-modes.db, sets the sick-mode alarm or shows its notice.
        org.bolusai.next.modes.TemporaryModeGuard.activateForInstrumentation()
        // Bolo calculates only with the modes read: every activity gets a synthetic in-memory store with both modes off.
        MainActivity.temporaryModeStoreFactory = { org.bolusai.next.application.InMemoryTemporaryModeStore() }
        // ADR 0086: no test opens the app's own missed-bolus.db, runs the reminder, sets its alarm or shows its notice.
        org.bolusai.next.missedbolus.MissedBolusGuard.activateForInstrumentation()
        // ADR 0113: no test opens the app's own hypo-rescue.db, runs the reminder, sets its alarm or shows its notice.
        org.bolusai.next.rescue.HypoRescueGuard.activateForInstrumentation()
        // ADR 0096: no test opens the app's own basal-status-notice.db, evaluates «Estado basal» for it or shows it.
        org.bolusai.next.basal.BasalStatusNoticeGuard.activateForInstrumentation()
        // ADR 0120: no test reads the record of the time zone notice nor shows it.
        org.bolusai.next.zone.ZoneNoticeGuard.activateForInstrumentation()
        // ADR 0065: no test opens the app's own diagnostic-log.db, and «Estado» looks at no file of the app.
        org.bolusai.next.status.LocalStatusGuard.activateForInstrumentation()
        // ADR 0070: the backup is built only over prefixed synthetic files, never over the app's own stores.
        org.bolusai.next.backup.LocalBackupGuard.activateForInstrumentation()
        // ADR 0092: no test opens external-sync.db or the Nightscout secret, sends a Dexcom note or opens a connection.
        org.bolusai.next.externalsync.ExternalSyncGuard.activateForInstrumentation()
        // ADR 0115: no test opens the app's own exercise-log.db or reads or changes the switch of its earlier warning.
        org.bolusai.next.exercise.ExerciseStorageGuard.activateForInstrumentation()
        // ADR 0123: no test opens the app's own phone-zones.db.
        org.bolusai.next.zone.PhoneZoneGuard.activateForInstrumentation()
        // ADR 0124: no test opens the app's own basal-trip.db.
        org.bolusai.next.basal.BasalTripGuard.activateForInstrumentation()
        super.onCreate(arguments)
    }
}
