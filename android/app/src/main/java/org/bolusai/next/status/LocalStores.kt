package org.bolusai.next.status

import android.content.Context
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import org.bolusai.next.alerts.GlucoseAlertSchema
import org.bolusai.next.alerts.SqliteGlucoseAlertStore
import org.bolusai.next.basal.BasalLogSchema
import org.bolusai.next.basal.BasalReminderSchema
import org.bolusai.next.basal.SqliteBasalLog
import org.bolusai.next.basal.SqliteBasalReminderStore
import org.bolusai.next.doses.DoseLedgerSchema
import org.bolusai.next.doses.DualPlanSchema
import org.bolusai.next.doses.SqliteDoseLedger
import org.bolusai.next.doses.SqliteDualPlans
import org.bolusai.next.forecast.OutcomeSeedSchema
import org.bolusai.next.forecast.SqliteOutcomeSeedStore
import org.bolusai.next.injection.InjectionSiteSchema
import org.bolusai.next.injection.SqliteInjectionSiteLog
import org.bolusai.next.meallog.MealLogSchema
import org.bolusai.next.meallog.SqliteMealLog
import org.bolusai.next.meals.SqliteMealRepository
import org.bolusai.next.morning.MorningSummarySchema
import org.bolusai.next.morning.SqliteMorningSummaryStore
import org.bolusai.next.profile.SqliteClinicalProfileRepository
import org.bolusai.next.supplies.SqliteSupplyStore
import org.bolusai.next.supplies.SupplySchema
import org.bolusai.status.StoreFacts
import org.bolusai.status.StoreKind
import org.bolusai.status.StoreSpec
import java.io.File

/**
 * The local stores of Next as «Estado» lists them (ADR 0065): file, title, the schema version this build uses and kind.
 * The Dexcom log is listed by [DexcomStatusSource], the only status file that may name it (ADR 0021).
 */
internal object LocalStores {
    val MEAL_DRAFTS = StoreSpec("meal-drafts.db", "Platos y borradores", SqliteMealRepository.SCHEMA_VERSION, StoreKind.CLINICAL)
    val PROFILE = StoreSpec(SqliteClinicalProfileRepository.DATABASE_NAME, "Ajustes de cálculo",
        SqliteClinicalProfileRepository.SCHEMA_VERSION, StoreKind.CLINICAL)
    val DOSES = StoreSpec(SqliteDoseLedger.DATABASE_NAME, "Registro de dosis", DoseLedgerSchema.VERSION, StoreKind.CLINICAL)
    val MEAL_LOG = StoreSpec(SqliteMealLog.DATABASE_NAME, "Registro de comidas", MealLogSchema.VERSION, StoreKind.CLINICAL)
    val BASAL = StoreSpec(SqliteBasalLog.DATABASE_NAME, "Registro de basal", BasalLogSchema.VERSION, StoreKind.CLINICAL)
    val DUAL_PLANS = StoreSpec(SqliteDualPlans.DATABASE_NAME, "Planes de segunda dosis", DualPlanSchema.VERSION, StoreKind.CLINICAL)
    val SITES = StoreSpec(SqliteInjectionSiteLog.DATABASE_NAME, "Zonas de inyección", InjectionSiteSchema.VERSION, StoreKind.CLINICAL)
    /** ADR 0121: the plate in progress. */
    val PLATE = StoreSpec(org.bolusai.next.plate.SqlitePlateStore.DATABASE_NAME, "Mi plato",
        org.bolusai.next.plate.PlateSchema.VERSION, StoreKind.CLINICAL)
    /** ADR 0117: the packaged foods already used, by barcode. */
    val PRODUCTS = StoreSpec(org.bolusai.next.products.SqliteProductStore.DATABASE_NAME, "Productos por código de barras",
        org.bolusai.next.products.ProductSchema.VERSION, StoreKind.CLINICAL)
    val SUPPLIES = StoreSpec(SqliteSupplyStore.DATABASE_NAME, "Suministros", SupplySchema.VERSION, StoreKind.SETTINGS)
    val REMINDER = StoreSpec(SqliteBasalReminderStore.DATABASE_NAME, "Recordatorio de basal", BasalReminderSchema.VERSION,
        StoreKind.SETTINGS)
    val ALERTS = StoreSpec(SqliteGlucoseAlertStore.DATABASE_NAME, "Alertas de glucosa", GlucoseAlertSchema.VERSION, StoreKind.SETTINGS)
    val MORNING = StoreSpec(SqliteMorningSummaryStore.DATABASE_NAME, "Resumen de la noche", MorningSummarySchema.VERSION,
        StoreKind.SETTINGS)
    val FORECAST_SEED = StoreSpec(SqliteOutcomeSeedStore.DATABASE_NAME, "Semilla de la predicción", OutcomeSeedSchema.VERSION,
        StoreKind.CLINICAL)
    /** ADR 0093: the imported path of the meals on the trend line. */
    val MEAL_PATH_SEED = StoreSpec(org.bolusai.next.forecast.SqliteMealPathSeedStore.DATABASE_NAME,
        "Recorrido de las comidas importado", org.bolusai.next.forecast.MealPathSeedSchema.VERSION, StoreKind.CLINICAL)
    /** ADR 0079: the sick and alcohol modes switched on. */
    val MODES = StoreSpec(org.bolusai.next.modes.SqliteTemporaryModeStore.DATABASE_NAME, "Modo enfermo y alcohol",
        org.bolusai.next.modes.TemporaryModeSchema.VERSION, StoreKind.SETTINGS)
    /** ADR 0086: the meals the reminder of a meal without a dose already reminded or that were dismissed. */
    val MISSED_BOLUS = StoreSpec(org.bolusai.next.missedbolus.SqliteMissedBolusStore.DATABASE_NAME,
        "Avisos de comida sin dosis", org.bolusai.next.missedbolus.MissedBolusSchema.VERSION, StoreKind.SETTINGS)
    /** ADR 0113: the rescues whose reminder to look at the glucose again was already shown. */
    val HYPO_RESCUE = StoreSpec(org.bolusai.next.rescue.SqliteHypoRescueStore.DATABASE_NAME,
        "Avisos tras un rescate", org.bolusai.next.rescue.HypoRescueSchema.VERSION, StoreKind.SETTINGS)
    /** ADR 0096: the finding of «Estado basal» already notified. */
    val BASAL_STATUS_NOTICE = StoreSpec(org.bolusai.next.basal.SqliteBasalStatusNoticeStore.DATABASE_NAME,
        "Aviso del estado de la basal", org.bolusai.next.basal.BasalStatusNoticeSchema.VERSION, StoreKind.SETTINGS)
    /** ADR 0123: the zones the phone has been in, for the nights of the basal. */
    val PHONE_ZONES = StoreSpec(org.bolusai.next.zone.SqlitePhoneZoneStore.DATABASE_NAME, "Cambios de zona horaria",
        org.bolusai.next.zone.PhoneZoneSchema.VERSION, StoreKind.SETTINGS)
    /** ADR 0124: the trip of «Voy a viajar», as the person typed it. */
    val BASAL_TRIP = StoreSpec(org.bolusai.next.basal.SqliteBasalTripStore.DATABASE_NAME, "Viaje de la basal",
        org.bolusai.next.basal.BasalTripSchema.VERSION, StoreKind.SETTINGS)
    /** ADR 0092: the outbox of the external writes, what was sent to Dexcom and Nightscout and what waits. */
    val EXTERNAL_SYNC = StoreSpec(org.bolusai.next.externalsync.SqliteExternalSyncStore.DATABASE_NAME,
        "Envíos a Dexcom y Nightscout", org.bolusai.next.externalsync.ExternalSyncSchema.VERSION, StoreKind.SETTINGS)
    /** ADR 0115: the exercise noted by the user. */
    val EXERCISE = StoreSpec(org.bolusai.next.exercise.SqliteExerciseLog.DATABASE_NAME, "Registro de ejercicio",
        org.bolusai.next.exercise.ExerciseLogSchema.VERSION, StoreKind.CLINICAL)
    val TECHNICAL_LOG = StoreSpec(SqliteDiagnosticLog.DATABASE_NAME, "Registro técnico", DiagnosticLogSchema.VERSION,
        StoreKind.TECHNICAL)

    val all: List<StoreSpec> get() = listOf(MEAL_DRAFTS, PROFILE, DexcomStatusSource.STORE, DOSES, MEAL_LOG, BASAL, DUAL_PLANS,
        SITES, PLATE, PRODUCTS, EXERCISE, SUPPLIES, REMINDER, ALERTS, MORNING, MODES, MISSED_BOLUS, HYPO_RESCUE, BASAL_STATUS_NOTICE, PHONE_ZONES, BASAL_TRIP, EXTERNAL_SYNC, FORECAST_SEED, MEAL_PATH_SEED,
        TECHNICAL_LOG)

    /** The only store «Borrar registro técnico» may touch. */
    val clearable: Set<String> get() = all.filter { it.kind == StoreKind.TECHNICAL }.map { it.file }.toSet()
}

/** Stable codes of a store that could not be looked at. */
internal object StoreProbeCodes {
    const val UNAVAILABLE_IN_INSTRUMENTATION = "status.store.unavailable_in_instrumentation"
    const val CORRUPT = "status.store.corrupt"
    const val CANNOT_OPEN = "status.store.cannot_open"
    const val OPEN_FAILED = "status.store.open_failed"
    const val NOT_ALLOWED = "status.store.not_allowed"
}

/**
 * A read-only look at a store (ADR 0065): whether the file exists, its size with its journal files and its schema
 * version (`PRAGMA user_version`), opened with `OPEN_READONLY`. It never creates, migrates, repairs or rewrites a file,
 * and during instrumentation it looks at nothing.
 */
internal class StoreProbe(
    private val databasePath: (String) -> File,
    /** Test seam: a device test looks at synthetic files in its own directory. */
    private val guarded: () -> Boolean = { LocalStatusGuard.active },
) {
    fun look(spec: StoreSpec): StoreFacts {
        if (guarded()) return StoreFacts.Unavailable(StoreProbeCodes.UNAVAILABLE_IN_INSTRUMENTATION)
        val file = databasePath(spec.file)
        return try {
            if (!file.exists()) return StoreFacts.Absent
            val size = SUFFIXES.sumOf { File(file.path + it).takeIf(File::exists)?.length() ?: 0L }
            try {
                val version = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { it.version }
                StoreFacts.Present(size, version)
            } catch (_: SQLiteDatabaseCorruptException) {
                StoreFacts.Unreadable(size, StoreProbeCodes.CORRUPT)
            } catch (_: SQLiteCantOpenDatabaseException) {
                StoreFacts.Unreadable(size, StoreProbeCodes.CANNOT_OPEN)
            } catch (_: SQLiteException) {
                StoreFacts.Unreadable(size, StoreProbeCodes.OPEN_FAILED)
            }
        } catch (_: SecurityException) {
            StoreFacts.Unreadable(null, StoreProbeCodes.NOT_ALLOWED)
        }
    }

    /** Whether the store can be read by its own class without being created or migrated: it is at its version. */
    fun current(spec: StoreSpec): Boolean = (look(spec) as? StoreFacts.Present)?.version == spec.expectedVersion

    companion object {
        private val SUFFIXES = listOf("", "-wal", "-journal", "-shm")

        fun of(context: Context) = StoreProbe({ context.applicationContext.getDatabasePath(it) })
    }
}
