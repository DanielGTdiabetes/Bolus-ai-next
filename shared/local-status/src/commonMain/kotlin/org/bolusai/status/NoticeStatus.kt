package org.bolusai.status

/**
 * What the system allows the notices of Next, as Android (or another platform) reports it. Null means the platform
 * cannot say it (an older Android, for example); it is shown as unknown, never as allowed.
 */
data class SystemLimits(
    val notificationsAllowed: Boolean,
    val backgroundRestricted: Boolean?,
    val standbyRestricted: Boolean?,
    val batteryOptimized: Boolean?,
)

/** Whether the user has this notice on. [Unknown] is a store that cannot be read: never «off» or «on». */
sealed interface NoticeSwitch {
    /** [detail] says what is on, for example `Cada día a las 22:00`. */
    data class On(val detail: String? = null) : NoticeSwitch
    data class Off(val reason: String) : NoticeSwitch
    data class Unknown(val code: String) : NoticeSwitch
}

/** When the notice will act next, when that is known. */
sealed interface NextRun {
    /** An inexact alarm near [epochMs]. */
    data class Alarm(val epochMs: Long) : NextRun

    /** No alarm: it acts when [trigger] happens, for example «al anotar una dosis». */
    data class OnEvent(val trigger: String) : NextRun
    data object Unknown : NextRun
}

/** The facts of one local notice or reminder. [channelBlocked] is null when its channel does not exist yet. */
data class NoticeFacts(
    val id: String,
    val title: String,
    val switch: NoticeSwitch,
    val channelBlocked: Boolean?,
    val usesAlarm: Boolean,
    val lastRun: DiagnosticEvent?,
    val lastFailure: DiagnosticEvent?,
    val logUnknown: String?,
    val next: NextRun,
)

/** The local notices and reminders in «Estado» (ADR 0051, 0052, 0053, 0038, 0035) and the system item. */
object NoticeStatus {
    const val SYSTEM_ID = "system"
    const val SYSTEM_TITLE = "Permisos y sistema"
    const val NOTIFICATIONS_BLOCKED = "status.notice.notifications_blocked"
    const val CHANNEL_BLOCKED = "status.notice.channel_blocked"
    const val BACKGROUND_RESTRICTED = "status.notice.background_restricted"
    const val STANDBY_RESTRICTED = "status.notice.standby_restricted"
    const val LAST_RUN_FAILED = "status.notice.last_run_failed"

    fun item(facts: NoticeFacts, system: SystemLimits, times: StatusTimes): StatusItem {
        val lines = buildList {
            when {
                facts.logUnknown != null -> add("Última ejecución desconocida: no se puede leer el registro técnico (${facts.logUnknown}).")
                facts.lastRun != null -> add("Última ejecución: ${times.past(facts.lastRun.atEpochMs)} · ${facts.lastRun.code}.")
                else -> add("Sin ejecuciones anotadas en el registro técnico.")
            }
            if (facts.lastFailure != null && facts.lastFailure != facts.lastRun) {
                add("Último fallo: ${times.past(facts.lastFailure.atEpochMs)} · ${facts.lastFailure.code}.")
            }
            if (facts.switch is NoticeSwitch.On) when (val next = facts.next) {
                is NextRun.Alarm -> add("Próxima comprobación: ${times.future(next.epochMs)}, alarma inexacta.")
                is NextRun.OnEvent -> add("Se comprueba ${next.trigger}.")
                NextRun.Unknown -> add("Próxima comprobación desconocida.")
            }
        }
        val facts2 = listOf(
            StatusFact("switch", when (val s = facts.switch) {
                is NoticeSwitch.On -> "on"; is NoticeSwitch.Off -> "off"; is NoticeSwitch.Unknown -> "unknown:${s.code}"
            }),
            StatusFact("channel_blocked", facts.channelBlocked?.toString() ?: "no_channel_yet"),
            StatusFact("last_run_epoch_ms", facts.lastRun?.atEpochMs?.toString() ?: "none"),
            StatusFact("last_run_code", facts.lastRun?.code ?: "none"),
            StatusFact("last_failure_code", facts.lastFailure?.code ?: "none"),
            StatusFact("next_alarm_epoch_ms", (facts.next as? NextRun.Alarm)?.epochMs?.toString() ?: "none"),
        )
        fun item(level: StatusLevel, summary: String, code: String?) =
            StatusItem(facts.id, StatusGroup.NOTICES, facts.title, level, summary, code, lines, facts2)
        val switch = facts.switch
        val on = (switch as? NoticeSwitch.On)?.detail?.let { "Activado: $it." } ?: "Activado."
        val failedLast = facts.lastFailure != null &&
            (facts.lastRun == null || facts.lastFailure.atEpochMs >= facts.lastRun.atEpochMs)
        return when {
            switch is NoticeSwitch.Unknown -> item(StatusLevel.ERROR,
                "No se puede saber si está activado (${switch.code}).", switch.code)
            switch is NoticeSwitch.Off -> item(StatusLevel.OFF, switch.reason, null)
            !system.notificationsAllowed -> item(StatusLevel.ERROR,
                "$on Las notificaciones de Next están desactivadas: el aviso no se verá.", NOTIFICATIONS_BLOCKED)
            facts.channelBlocked == true -> item(StatusLevel.ERROR,
                "$on Su canal de notificaciones está desactivado en los ajustes del sistema.", CHANNEL_BLOCKED)
            facts.usesAlarm && system.backgroundRestricted == true -> item(StatusLevel.ERROR,
                "$on El sistema restringe Next en segundo plano: la alarma puede no sonar.", BACKGROUND_RESTRICTED)
            facts.usesAlarm && system.standbyRestricted == true -> item(StatusLevel.WARNING,
                "$on Android ha puesto Next en el grupo restringido de uso: la alarma puede retrasarse mucho.",
                STANDBY_RESTRICTED)
            failedLast -> item(StatusLevel.WARNING, "$on La última ejecución falló (${facts.lastFailure!!.code}).",
                LAST_RUN_FAILED)
            else -> item(StatusLevel.OK, on, null)
        }
    }

    /** The system item: notifications, background, battery and the kind of alarm every notice uses. */
    fun system(limits: SystemLimits): StatusItem {
        fun known(value: Boolean?, yes: String, no: String) = when (value) { true -> yes; false -> no; null -> "desconocido en esta versión de Android" }
        val lines = listOf(
            "Notificaciones de Next: ${if (limits.notificationsAllowed) "permitidas" else "desactivadas"}.",
            "Restricción en segundo plano: ${known(limits.backgroundRestricted, "activa", "no")}.",
            "Grupo de uso restringido: ${known(limits.standbyRestricted, "sí", "no")}.",
            "Optimización de batería: ${known(limits.batteryOptimized, "activa (en reposo el sistema puede retrasar las alarmas)", "desactivada para Next")}.",
            "Todos los avisos usan alarmas inexactas: no necesitan el permiso de alarmas exactas.",
        )
        val facts = listOf(
            StatusFact("notifications_allowed", limits.notificationsAllowed.toString()),
            StatusFact("background_restricted", limits.backgroundRestricted?.toString() ?: "unknown"),
            StatusFact("standby_restricted", limits.standbyRestricted?.toString() ?: "unknown"),
            StatusFact("battery_optimized", limits.batteryOptimized?.toString() ?: "unknown"),
            StatusFact("exact_alarms_used", "false"),
        )
        fun item(level: StatusLevel, summary: String, code: String?) =
            StatusItem(SYSTEM_ID, StatusGroup.NOTICES, SYSTEM_TITLE, level, summary, code, lines, facts)
        return when {
            !limits.notificationsAllowed -> item(StatusLevel.ERROR, "Las notificaciones de Next están desactivadas.", NOTIFICATIONS_BLOCKED)
            limits.backgroundRestricted == true -> item(StatusLevel.ERROR, "El sistema restringe Next en segundo plano.", BACKGROUND_RESTRICTED)
            limits.standbyRestricted == true -> item(StatusLevel.WARNING, "Android ha puesto Next en el grupo de uso restringido.", STANDBY_RESTRICTED)
            else -> item(StatusLevel.OK, "Nada del sistema impide los avisos.", null)
        }
    }
}
