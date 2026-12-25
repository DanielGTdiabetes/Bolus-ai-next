package org.bolusai.next.status

import android.app.ActivityManager
import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import org.bolusai.basal.BasalLogRead
import org.bolusai.engine.candidate.DualSplitRules
import org.bolusai.insulin.DualPlanRead
import org.bolusai.next.MainActivity
import org.bolusai.next.alerts.GlucoseAlertRead
import org.bolusai.next.alerts.GlucoseAlerts
import org.bolusai.next.basal.BasalReminder
import org.bolusai.next.basal.ReminderRead
import org.bolusai.next.doses.DualReminder
import org.bolusai.next.mfp.MfpExitWatchService
import org.bolusai.next.mfp.MfpReviewNotifier
import org.bolusai.next.morning.MorningSummaryDelivery
import org.bolusai.next.morning.MorningSummaryNotices
import org.bolusai.next.morning.MorningSummaryRead
import org.bolusai.next.stats.StatsRangeGuard
import org.bolusai.next.stats.StatsRangeRead
import org.bolusai.next.stats.StoredStatsRange
import org.bolusai.status.StatsLimitsFacts
import org.bolusai.status.StatsLimitsStatus
import org.bolusai.next.supplies.SupplyNotifier
import org.bolusai.status.AppStatus
import org.bolusai.status.DiagnosticLogRead
import org.bolusai.status.DiagnosticOutcome
import org.bolusai.status.DiagnosticSources
import org.bolusai.status.LocalClockText
import org.bolusai.status.MfpReadNote
import org.bolusai.status.MfpStatus
import org.bolusai.status.NextRun
import org.bolusai.status.NoticeFacts
import org.bolusai.status.NoticeStatus
import org.bolusai.status.NoticeSwitch
import org.bolusai.status.StatusGroup
import org.bolusai.status.StatusItem
import org.bolusai.status.StatusProvider
import org.bolusai.status.StatusTimes
import org.bolusai.status.StoreFacts
import org.bolusai.status.StoreSpec
import org.bolusai.status.StoreStatus
import org.bolusai.supplies.SupplyItem
import org.bolusai.supplies.SupplyRead
import java.time.ZoneId

/** A provider from a function: one class per element is not needed when the element is one call. */
internal class FunctionProvider(
    override val id: String,
    override val group: StatusGroup,
    override val title: String,
    private val read: (Long) -> List<StatusItem>,
) : StatusProvider {
    override fun items(nowEpochMs: Long): List<StatusItem> = read(nowEpochMs)
}

/** What Android says about the notices of Next. Read only: nothing is changed or requested here. */
internal object AndroidLimits {
    fun read(context: Context): org.bolusai.status.SystemLimits {
        val notifications = context.getSystemService(NotificationManager::class.java)
        val activity = context.getSystemService(ActivityManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        val background = if (Build.VERSION.SDK_INT >= 28) activity?.isBackgroundRestricted else null
        val standby = if (Build.VERSION.SDK_INT >= 30) {
            context.getSystemService(UsageStatsManager::class.java)?.appStandbyBucket
                ?.let { it >= UsageStatsManager.STANDBY_BUCKET_RESTRICTED }
        } else null
        return org.bolusai.status.SystemLimits(notifications.areNotificationsEnabled(), background, standby,
            power?.let { !it.isIgnoringBatteryOptimizations(context.packageName) })
    }

    /** Null while the channel does not exist yet: it is created with the first notice. */
    fun channelBlocked(context: Context, channel: String): Boolean? =
        context.getSystemService(NotificationManager::class.java).getNotificationChannel(channel)
            ?.let { it.importance == NotificationManager.IMPORTANCE_NONE }
}

/**
 * The elements of «Estado» on Android (ADR 0065), in the order they are shown. Every store is read with its own class
 * only when the read-only look says it exists at its version, so this screen never creates or migrates a file. During
 * instrumentation every store is reported as not checked and the guarded factories of [MainActivity] give unavailable
 * stores.
 */
internal object AndroidStatusProviders {
    fun all(context: Context, clock: LocalClockText, dexcom: StatusProvider): List<StatusProvider> {
        val app = context.applicationContext
        val probe = StoreProbe.of(app)
        val log = { TechnicalLog.open(app).use { it.read() } }
        val limits = { AndroidLimits.read(app) }
        fun times(now: Long) = StatusTimes(now, clock)
        return listOf(
            dexcom,
            FunctionProvider(MfpStatus.LINK_ID, StatusGroup.SOURCES, MfpStatus.LINK_TITLE) { now ->
                val read = log()
                val notes = (read as? DiagnosticLogRead.Available)?.events.orEmpty()
                    .filter { it.source == DiagnosticSources.MFP_LINK || it.source == DiagnosticSources.MFP_EXIT }
                    .filter { it.outcome != DiagnosticOutcome.SKIPPED }
                    .map { MfpReadNote(it.atEpochMs, it.outcome == DiagnosticOutcome.OK, it.code) }
                listOf(MfpStatus.link(MainActivity.mfpSwitch(app).enabled, notes, (read as? DiagnosticLogRead.Failed)?.code, times(now)))
            },
            FunctionProvider(MfpStatus.WATCH_ID, StatusGroup.SOURCES, MfpStatus.WATCH_TITLE) {
                listOf(MfpStatus.watch(MainActivity.mfpSwitch(app).readOnExit, MfpExitWatchService.enabledBySystem(app),
                    MfpExitWatchService.connected))
            },
            // ADR 0092: the external writes, from the stored switches and the outbox; looking never creates the file.
            FunctionProvider(org.bolusai.next.ui.ExternalSyncText.STATUS_ID, StatusGroup.SOURCES,
                org.bolusai.next.ui.ExternalSyncText.STATUS_TITLE) {
                org.bolusai.next.ui.ExternalSyncStatus.items(app, java.time.ZoneId.systemDefault())
            },
            // ADR 0116: the automatic copy, from its own state; looking makes no copy.
            FunctionProvider(org.bolusai.next.ui.AutoBackupText.STATUS_ID, StatusGroup.SOURCES,
                org.bolusai.next.ui.AutoBackupText.TITLE) { now ->
                listOf(org.bolusai.next.ui.AutoBackupText.status(org.bolusai.next.backup.AutoBackups.read(app), now,
                    ZoneId.systemDefault()))
            },
            FunctionProvider(NoticeStatus.SYSTEM_ID, StatusGroup.NOTICES, NoticeStatus.SYSTEM_TITLE) {
                listOf(NoticeStatus.system(limits()))
            },
            notice(app, "notice.glucose_alerts", "Alertas de glucosa", GlucoseAlerts.CHANNEL, DiagnosticSources.GLUCOSE_ALERTS,
                true, clock, log, limits) { now, last ->
                gated(probe, LocalStores.ALERTS, "Sin preferencias guardadas: las alertas están apagadas.") {
                    when (val read = GlucoseAlerts.store(app).use { it.read() }) {
                        is GlucoseAlertRead.Failed -> NoticeSwitch.Unknown(read.code)
                        is GlucoseAlertRead.Available -> if (read.data.preferences?.enabled == true) NoticeSwitch.On()
                            else NoticeSwitch.Off("Apagadas por ti en Ajustes → Avisos.")
                    }
                } to (last?.let { NextRun.Alarm(it.atEpochMs + GlucoseAlerts.CHECK_INTERVAL_MS) }
                    ?: NextRun.OnEvent("con cada lectura de Dexcom y al abrir Next"))
            },
            // ADR 0115: the low limit in use with noted exercise, or why it is the fixed one.
            FunctionProvider(org.bolusai.next.exercise.ExerciseLowStatus.ID, StatusGroup.NOTICES,
                org.bolusai.next.exercise.ExerciseLowStatus.TITLE) { now ->
                listOf(org.bolusai.next.exercise.ExerciseLowStatus.item(app, probe, now, ZoneId.systemDefault()))
            },
            notice(app, "notice.basal_reminder", "Recordatorio de basal", BasalReminder.CHANNEL,
                DiagnosticSources.BASAL_REMINDER, true, clock, log, limits) { now, _ ->
                var next: NextRun = NextRun.Unknown
                val switch = gated(probe, LocalStores.REMINDER, "Sin hora de recordatorio.") {
                    MainActivity.reminderStore(app).use { store ->
                        when (val read = store.read()) {
                            is ReminderRead.Failed -> NoticeSwitch.Unknown(read.code)
                            is ReminderRead.Available -> read.time?.let { time ->
                                if (probe.current(LocalStores.BASAL)) {
                                    val basal: BasalLogRead = MainActivity.basalLog(app).use { it.read() }
                                    BasalReminder.step(now, ZoneId.systemDefault(), store, basal)
                                        ?.let { next = NextRun.Alarm(it.second.nextAlarmMs) }
                                }
                                NoticeSwitch.On("cada día a las ${time.text}")
                            } ?: NoticeSwitch.Off("Sin hora de recordatorio.")
                        }
                    }
                }
                switch to next
            },
            // ADR 0079: the reminder of sick mode, every two hours while it is on.
            notice(app, "notice.sick_reminder", "Modo enfermo", org.bolusai.next.modes.SickReminder.CHANNEL,
                DiagnosticSources.SICK_REMINDER, true, clock, log, limits) { now, _ ->
                var next: NextRun = NextRun.Unknown
                val switch = gated(probe, LocalStores.MODES, "Modo enfermo desactivado.") {
                    MainActivity.temporaryModeStore(app).use { store ->
                        when (val read = store.read()) {
                            is org.bolusai.next.application.TemporaryModeRead.Failed -> NoticeSwitch.Unknown(read.code)
                            is org.bolusai.next.application.TemporaryModeRead.Available -> read.state.sickSinceEpochMs?.let {
                                next = NextRun.Alarm(org.bolusai.next.application.SickReminderRules.nextAfter(it, now))
                                NoticeSwitch.On("cada 2 horas mientras dure el modo enfermo")
                            } ?: NoticeSwitch.Off("Modo enfermo desactivado.")
                        }
                    }
                }
                switch to next
            },
            // ADR 0086: the reminder of a meal noted without a dose has no switch; it is always on.
            notice(app, "notice.missed_bolus", org.bolusai.next.missedbolus.MissedBolusText.TITLE,
                org.bolusai.next.missedbolus.MissedBolusNotices.CHANNEL, DiagnosticSources.MISSED_BOLUS, true, clock, log,
                limits) { _, _ ->
                NoticeSwitch.On(org.bolusai.next.missedbolus.MissedBolusText.STATUS) to
                    NextRun.OnEvent(org.bolusai.next.missedbolus.MissedBolusText.NEXT_RUN)
            },
            // ADR 0113: the reminder after a rescue has no switch; it follows a rescue the person notes.
            notice(app, "notice.hypo_rescue", org.bolusai.next.rescue.RescueText.NOTICE_TITLE,
                org.bolusai.next.rescue.HypoRescueNotices.CHANNEL, DiagnosticSources.HYPO_RESCUE, true, clock, log,
                limits) { _, _ ->
                NoticeSwitch.On(org.bolusai.next.rescue.RescueText.STATUS) to
                    NextRun.OnEvent(org.bolusai.next.rescue.RescueText.NEXT_RUN)
            },
            // ADR 0096: the notice of «Estado basal» has no switch; it is always on.
            notice(app, "notice.basal_status", org.bolusai.next.basal.BasalStatusNoticeText.TITLE,
                org.bolusai.next.basal.BasalStatusNotices.CHANNEL, DiagnosticSources.BASAL_STATUS_NOTICE, true, clock, log,
                limits) { _, _ ->
                NoticeSwitch.On(org.bolusai.next.basal.BasalStatusNoticeText.STATUS) to
                    NextRun.OnEvent(org.bolusai.next.basal.BasalStatusNoticeText.NEXT_RUN)
            },
            // ADR 0120: the notice of another time zone has no switch; it is always on.
            notice(app, "notice.time_zone", org.bolusai.next.zone.ZoneText.STATUS_NAME, org.bolusai.next.zone.ZoneNotices.CHANNEL,
                DiagnosticSources.ZONE_NOTICE, false, clock, log, limits) { _, _ ->
                NoticeSwitch.On(org.bolusai.next.zone.ZoneText.STATUS) to
                    NextRun.OnEvent(org.bolusai.next.zone.ZoneText.NEXT_RUN)
            },
            // ADR 0116: the notice of days without a good automatic copy.
            notice(app, "notice.auto_backup", org.bolusai.next.ui.AutoBackupText.NOTICE_TITLE,
                org.bolusai.next.backup.AutoBackups.CHANNEL, DiagnosticSources.AUTO_BACKUP, true, clock, log, limits) { _, _ ->
                when (val read = org.bolusai.next.backup.AutoBackups.read(app)) {
                    is org.bolusai.backup.AutoBackupStateRead.Failed -> NoticeSwitch.Unknown(read.code)
                    is org.bolusai.backup.AutoBackupStateRead.Loaded ->
                        if (read.state.active) NoticeSwitch.On(org.bolusai.next.ui.AutoBackupText.STATUS_NOTICE)
                        else NoticeSwitch.Off(org.bolusai.next.ui.AutoBackupText.STATUS_NOTICE_OFF)
                } to NextRun.OnEvent(org.bolusai.next.ui.AutoBackupText.NEXT_RUN)
            },
            notice(app, "notice.morning_summary", "Resumen de la noche", MorningSummaryNotices.CHANNEL,
                DiagnosticSources.MORNING_SUMMARY, true, clock, log, limits) { now, _ ->
                var next: NextRun = NextRun.Unknown
                val switch = gated(probe, LocalStores.MORNING, "Sin hora de aviso.") {
                    MainActivity.morningStore(app).use { store ->
                        when (val read = store.read()) {
                            is MorningSummaryRead.Failed -> NoticeSwitch.Unknown(read.code)
                            is MorningSummaryRead.Available -> read.time?.let { time ->
                                MorningSummaryDelivery.step(now, ZoneId.systemDefault(), store)
                                    ?.let { next = NextRun.Alarm(it.second.nextAlarmMs) }
                                NoticeSwitch.On("cada día a las ${time.text}")
                            } ?: NoticeSwitch.Off("Sin hora de aviso.")
                        }
                    }
                }
                switch to next
            },
            notice(app, "notice.second_dose", "Segunda dosis del bolo dual", DualReminder.CHANNEL,
                DiagnosticSources.DUAL_REMINDER, true, clock, log, limits) { now, _ ->
                var next: NextRun = NextRun.Unknown
                val switch = gated(probe, LocalStores.DUAL_PLANS, "No hay ninguna segunda dosis pendiente.") {
                    when (val read = MainActivity.dualPlanStore(app).use { it.read() }) {
                        is DualPlanRead.Failed -> NoticeSwitch.Unknown(read.code)
                        is DualPlanRead.Available -> read.state.pending(now, DualSplitRules.LEGACY_PLAN_EXPIRY_MS)?.let {
                            next = NextRun.Alarm(it.dueAtEpochMs)
                            NoticeSwitch.On("hay una segunda dosis pendiente")
                        } ?: NoticeSwitch.Off("No hay ninguna segunda dosis pendiente.")
                    }
                }
                switch to next
            },
            notice(app, "notice.supplies", "Aviso de suministros", SupplyNotifier.CHANNEL,
                DiagnosticSources.SUPPLIES_NOTICE, false, clock, log, limits) { _, _ ->
                gated(probe, LocalStores.SUPPLIES, "Sin umbral de aviso en ningún artículo.") {
                    when (val read = MainActivity.supplyStore(app).use { it.read() }) {
                        is SupplyRead.Failed -> NoticeSwitch.Unknown(read.code)
                        is SupplyRead.Available -> SupplyItem.entries.filter { read.state.stock(it).threshold != null }
                            .takeIf { it.isNotEmpty() }
                            ?.let { items -> NoticeSwitch.On("con umbral para ${items.joinToString(", ") { org.bolusai.next.ui.SupplyText.name(it).lowercase() }}") }
                            ?: NoticeSwitch.Off("Sin umbral de aviso en ningún artículo.")
                    }
                } to NextRun.OnEvent("al anotar una dosis que gasta una aguja")
            },
            // ADR 0118: what expires in Suministros, on while some item has its day.
            notice(app, "notice.supplies_expiry", org.bolusai.next.ui.SupplyExpiryText.STATUS_TITLE,
                org.bolusai.next.supplies.SupplyExpiryNotices.CHANNEL, DiagnosticSources.SUPPLIES_EXPIRY, true, clock, log,
                limits) { now, _ ->
                var next: NextRun = NextRun.Unknown
                val switch = gated(probe, LocalStores.SUPPLIES, org.bolusai.next.ui.SupplyExpiryText.STATUS_OFF) {
                    when (val read = MainActivity.supplyStore(app).use { it.read() }) {
                        is SupplyRead.Failed -> NoticeSwitch.Unknown(read.code)
                        is SupplyRead.Available -> org.bolusai.next.ui.SupplyExpiryText.watched(read.state.expiry)?.let { items ->
                            org.bolusai.next.supplies.SupplyExpirySchedule.of(now, ZoneId.systemDefault(), read.state.expiry)
                                .nextAlarmMs?.let { next = NextRun.Alarm(it) }
                            NoticeSwitch.On("para $items")
                        } ?: NoticeSwitch.Off(org.bolusai.next.ui.SupplyExpiryText.STATUS_OFF)
                    }
                }
                switch to next
            },
            notice(app, "notice.mfp_meal", "Aviso de comida importada", MfpReviewNotifier.CHANNEL,
                DiagnosticSources.MFP_EXIT, false, clock, log, limits) { _, _ ->
                (if (MainActivity.mfpSwitch(app).readOnExit) NoticeSwitch.On("al leer el diario tras salir de MyFitnessPal")
                else NoticeSwitch.Off("La lectura al salir de MyFitnessPal está desactivada.")) to
                    NextRun.OnEvent("al salir de la app de MyFitnessPal")
            },
            FunctionProvider("stores", StatusGroup.STORES, "Almacenes locales") {
                LocalStores.all.map { StoreStatus.item(it, probe.look(it)) }
            },
            FunctionProvider(StatsLimitsStatus.ID, StatusGroup.STORES, StatsLimitsStatus.TITLE) {
                listOf(StatsLimitsStatus.item(statsLimits(app)))
            },
            FunctionProvider(AppStatus.VERSION_ID, StatusGroup.APP, "Versión de Next") {
                val info = app.packageManager.getPackageInfo(app.packageName, 0)
                listOf(AppStatus.version(info.versionName ?: "desconocida",
                    androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info), "Android API ${Build.VERSION.SDK_INT}"))
            },
            FunctionProvider(AppStatus.LOG_ID, StatusGroup.APP, "Registro técnico") { now ->
                listOf(AppStatus.technicalLog(log(), times(now)))
            },
        )
    }

    const val STATS_UNAVAILABLE_IN_INSTRUMENTATION = "status.stats.unavailable_in_instrumentation"

    /**
     * Whether the limits of «Estadísticas» are declared and coherent, never their values (ADR 0060, 0065). Instrumentation
     * never reads the installed app's limits.
     */
    internal fun statsLimits(context: Context): StatsLimitsFacts {
        if (StatsRangeGuard.active || LocalStatusGuard.active) return StatsLimitsFacts.Unavailable(STATS_UNAVAILABLE_IN_INSTRUMENTATION)
        return statsLimits(StoredStatsRange(context).read())
    }

    internal fun statsLimits(read: StatsRangeRead): StatsLimitsFacts = when (read) {
        is StatsRangeRead.Unreadable -> StatsLimitsFacts.Unreadable(read.code)
        // Whether the stored set is coherent is shown by «Estadísticas» itself, the only file allowed to check it (ADR 0060).
        is StatsRangeRead.Read -> StatsLimitsFacts.Declared(read.values.rangeLowMgDl != null || read.values.rangeHighMgDl != null,
            read.values.veryHighAboveMgDl != null)
    }

    /** Reads [spec] with its own class only when it exists at its version; else the switch is off or unknown. */
    private fun gated(probe: StoreProbe, spec: StoreSpec, absent: String, read: () -> NoticeSwitch): NoticeSwitch =
        when (val facts = probe.look(spec)) {
            StoreFacts.Absent -> NoticeSwitch.Off(absent)
            is StoreFacts.Present -> if (facts.version == spec.expectedVersion) read()
                else NoticeSwitch.Unknown(StoreStatus.item(spec, facts).code ?: StoreStatus.OLDER_SCHEMA)
            is StoreFacts.Unreadable -> NoticeSwitch.Unknown(facts.code)
            is StoreFacts.Unavailable -> NoticeSwitch.Unknown(facts.code)
        }

    private fun notice(
        context: Context, id: String, title: String, channel: String, source: String, usesAlarm: Boolean,
        clock: LocalClockText, log: () -> DiagnosticLogRead, limits: () -> org.bolusai.status.SystemLimits,
        state: (Long, org.bolusai.status.DiagnosticEvent?) -> Pair<NoticeSwitch, NextRun>,
    ) = FunctionProvider(id, StatusGroup.NOTICES, title) { now ->
        val read = log()
        val available = read as? DiagnosticLogRead.Available
        val lastRun = available?.latest(source)
        val (switch, next) = state(now, lastRun)
        listOf(NoticeStatus.item(NoticeFacts(id, title, switch, AndroidLimits.channelBlocked(context, channel), usesAlarm,
            lastRun, available?.latest(source, DiagnosticOutcome.FAILED), (read as? DiagnosticLogRead.Failed)?.code, next),
            limits(), StatusTimes(now, clock)))
    }
}
