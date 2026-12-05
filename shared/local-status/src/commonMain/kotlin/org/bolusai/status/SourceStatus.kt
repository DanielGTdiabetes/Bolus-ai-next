package org.bolusai.status

/** What the Dexcom observation log says, as counts and instants only: never a glucose value (ADR 0021, ADR 0065). */
sealed interface DexcomLogFacts {
    data class Read(
        val messages: Int,
        val storedReadings: Int,
        val unreadable: Int,
        val rejectedByCode: Map<String, Int>,
        val lastReceivedAtEpochMs: Long?,
    ) : DexcomLogFacts

    data class Unreadable(val code: String) : DexcomLogFacts
}

/**
 * Dexcom in «Estado»: the last broadcast received and its age, or why there is none. [permissionGranted] is whether
 * Next holds the producer's permission (null when it could not be asked).
 */
object DexcomStatus {
    const val ID = "dexcom"
    const val TITLE = "Dexcom"
    const val PERMISSION_MISSING = "status.dexcom.permission_missing"
    const val NO_BROADCASTS = "status.dexcom.no_broadcasts"
    const val NO_VALID_READING = "status.dexcom.no_valid_reading"
    const val RECEIVED_IN_FUTURE = "status.dexcom.received_in_future"

    fun item(log: DexcomLogFacts, permissionGranted: Boolean?, times: StatusTimes): StatusItem {
        fun item(level: StatusLevel, summary: String, code: String?, lines: List<String> = emptyList(),
                 facts: List<StatusFact> = emptyList()) =
            StatusItem(ID, StatusGroup.SOURCES, TITLE, level, summary, code, lines,
                listOf(StatusFact("permission", when (permissionGranted) { true -> "granted"; false -> "missing"; null -> "unknown" })) + facts)
        if (log is DexcomLogFacts.Unreadable) {
            return item(StatusLevel.ERROR, "No se puede leer el registro de Dexcom (${log.code}).", log.code)
        }
        log as DexcomLogFacts.Read
        val facts = listOf(
            StatusFact("messages", log.messages.toString()),
            StatusFact("readings_stored", log.storedReadings.toString()),
            StatusFact("unreadable", log.unreadable.toString()),
            StatusFact("last_received_epoch_ms", log.lastReceivedAtEpochMs?.toString() ?: "none"),
        ) + log.rejectedByCode.entries.sortedBy { it.key }.map { (code, count) -> StatusFact("rejected.$code", count.toString()) }
        val last = log.lastReceivedAtEpochMs
        val lastLine = last?.let { "Última emisión recibida: ${times.past(it)}." }
        val rejections = log.rejectedByCode.entries.sortedBy { it.key }.map { (code, count) -> "Rechazadas por $code: $count." } +
            if (log.unreadable > 0) listOf("Ilegibles: ${log.unreadable}.") else emptyList()
        return when {
            last != null && times.inFuture(last) -> item(StatusLevel.ERROR,
                "La última emisión tiene una hora posterior a la del móvil: revisa la hora del teléfono.",
                RECEIVED_IN_FUTURE, listOfNotNull(lastLine), facts)
            permissionGranted == false -> item(StatusLevel.ERROR,
                "Next no tiene el permiso de Dexcom: no puede recibir sus emisiones.", PERMISSION_MISSING,
                listOfNotNull(lastLine), facts)
            log.messages == 0 -> item(StatusLevel.ABSENT, "Todavía no ha llegado ninguna emisión de Dexcom.", NO_BROADCASTS,
                facts = facts)
            log.storedReadings == 0 -> item(StatusLevel.WARNING,
                "Han llegado ${log.messages} emisiones, pero ninguna con una lectura válida.", NO_VALID_READING,
                listOfNotNull(lastLine) + rejections, facts)
            else -> item(StatusLevel.OK, lastLine ?: "Recibiendo emisiones.", null,
                listOf("Emisiones: ${log.messages} · lecturas guardadas: ${log.storedReadings}.") + rejections, facts)
        }
    }
}

/** A finished reading of the MyFitnessPal diary, from the technical log. */
data class MfpReadNote(val atEpochMs: Long, val ok: Boolean, val code: String)

/**
 * MyFitnessPal in «Estado»: the link (ADR 0032) and the reading on leaving its app (ADR 0035). Only switches, codes and
 * instants: never a cookie, the session, a meal or its nutrients.
 */
object MfpStatus {
    const val LINK_ID = "mfp.link"
    const val WATCH_ID = "mfp.watch"
    const val LINK_TITLE = "MyFitnessPal · enlace"
    const val WATCH_TITLE = "MyFitnessPal · lectura al salir"
    const val NEVER_READ = "status.mfp.never_read"
    const val LAST_READ_FAILED = "status.mfp.last_read_failed"
    const val WATCH_NOT_ENABLED = "status.mfp.watch_not_enabled"

    /** The code the link screen already shows for a service enabled but not bound (ADR 0035). */
    const val WATCH_NOT_RUNNING = "mfp.exit.watch_not_running"

    /** [reads] are the readings of the log, any order; [readsUnknown] is the code when the log cannot be read. */
    fun link(enabled: Boolean, reads: List<MfpReadNote>, readsUnknown: String?, times: StatusTimes): StatusItem {
        val lastOk = reads.filter { it.ok }.maxByOrNull { it.atEpochMs }
        val lastError = reads.filter { !it.ok }.maxByOrNull { it.atEpochMs }
        val lines = buildList {
            lastOk?.let { add("Última lectura correcta: ${times.past(it.atEpochMs)}.") }
            lastError?.let { add("Último error: ${it.code}, ${times.past(it.atEpochMs)}.") }
            readsUnknown?.let { add("No se puede leer el registro técnico ($it): última lectura desconocida.") }
        }
        val facts = listOf(
            StatusFact("enabled", enabled.toString()),
            StatusFact("last_ok_epoch_ms", lastOk?.atEpochMs?.toString() ?: "none"),
            StatusFact("last_error_code", lastError?.code ?: "none"),
            StatusFact("last_error_epoch_ms", lastError?.atEpochMs?.toString() ?: "none"),
        )
        fun item(level: StatusLevel, summary: String, code: String?) =
            StatusItem(LINK_ID, StatusGroup.SOURCES, LINK_TITLE, level, summary, code, lines, facts)
        return when {
            !enabled -> item(StatusLevel.OFF, "Desactivado por ti: Next no se conecta a MyFitnessPal.", null)
            readsUnknown != null -> item(StatusLevel.WARNING, "Enlazado; no se sabe cómo fue la última lectura.", readsUnknown)
            lastError != null && (lastOk == null || lastError.atEpochMs > lastOk.atEpochMs) ->
                item(StatusLevel.WARNING, "Enlazado; la última lectura falló (${lastError.code}).", LAST_READ_FAILED)
            lastOk != null -> item(StatusLevel.OK, "Enlazado; la última lectura fue correcta.", null)
            else -> item(StatusLevel.ABSENT, "Enlazado; todavía no se ha leído el diario.", NEVER_READ)
        }
    }

    /** [readOnExit] counts only while the link is on, as its switch (ADR 0035). */
    fun watch(readOnExit: Boolean, enabledBySystem: Boolean, running: Boolean): StatusItem {
        val facts = listOf(StatusFact("read_on_exit", readOnExit.toString()),
            StatusFact("service_enabled_by_system", enabledBySystem.toString()), StatusFact("service_running", running.toString()))
        fun item(level: StatusLevel, summary: String, code: String?) =
            StatusItem(WATCH_ID, StatusGroup.SOURCES, WATCH_TITLE, level, summary, code, facts = facts)
        return when {
            !readOnExit -> item(StatusLevel.OFF, "Desactivada por ti: el diario solo se lee desde su botón.", null)
            !enabledBySystem -> item(StatusLevel.ERROR,
                "El servicio de accesibilidad de Next está desactivado en los ajustes del sistema: no se lee nada al salir.",
                WATCH_NOT_ENABLED)
            !running -> item(StatusLevel.ERROR,
                "El servicio está activado, pero el sistema no lo tiene en marcha: apágalo y enciéndelo en accesibilidad.",
                WATCH_NOT_RUNNING)
            else -> item(StatusLevel.OK, "El servicio está en marcha: al salir de MyFitnessPal se lee el diario de hoy.", null)
        }
    }
}
