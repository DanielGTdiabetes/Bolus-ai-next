package org.bolusai.status

/** What a local store holds, so the export can say which kind it read and «Borrar registro técnico» which it may touch. */
enum class StoreKind(val code: String) {
    CLINICAL("clinical"),
    SETTINGS("settings"),
    TECHNICAL("technical"),
}

/** A local store: its file, its title, the schema version this Next uses and its kind. */
data class StoreSpec(val file: String, val title: String, val expectedVersion: Int, val kind: StoreKind) {
    val id: String get() = "store." + file.removeSuffix(".db")
}

/**
 * What a read-only look at a store found, without creating, migrating or repairing it. [sizeBytes] counts the file and
 * its journal files.
 */
sealed interface StoreFacts {
    data object Absent : StoreFacts
    data class Present(val sizeBytes: Long, val version: Int) : StoreFacts
    data class Unreadable(val sizeBytes: Long?, val code: String) : StoreFacts

    /** The look was not allowed, for example during instrumentation. Nothing was opened. */
    data class Unavailable(val code: String) : StoreFacts
}

object StoreStatus {
    const val EMPTY_SCHEMA = "status.store.empty_schema"
    const val OLDER_SCHEMA = "status.store.older_schema"
    const val NEWER_SCHEMA = "status.store.newer_schema"

    fun item(spec: StoreSpec, facts: StoreFacts): StatusItem {
        val base = listOf(StatusFact("file", spec.file), StatusFact("kind", spec.kind.code),
            StatusFact("expected_version", spec.expectedVersion.toString()))
        fun item(level: StatusLevel, summary: String, code: String?, more: List<StatusFact>) =
            StatusItem(spec.id, StatusGroup.STORES, spec.title, level, summary, code, facts = base + more)
        return when (facts) {
            StoreFacts.Absent -> item(StatusLevel.ABSENT,
                "Todavía no existe: se crea al guardar el primer dato.", "status.store.absent", listOf(StatusFact("exists", "false")))
            is StoreFacts.Unavailable -> item(StatusLevel.ERROR, "No se ha comprobado (${facts.code}).", facts.code, emptyList())
            is StoreFacts.Unreadable -> item(StatusLevel.ERROR,
                "No se puede abrir (${facts.code})" + (facts.sizeBytes?.let { " · ${StatusTimes.size(it)}" } ?: "") + ".",
                facts.code, listOf(StatusFact("size_bytes", facts.sizeBytes?.toString() ?: "unknown")))
            is StoreFacts.Present -> {
                val more = listOf(StatusFact("size_bytes", facts.sizeBytes.toString()), StatusFact("version", facts.version.toString()))
                val size = StatusTimes.size(facts.sizeBytes)
                when {
                    facts.version == spec.expectedVersion -> item(StatusLevel.OK, "Versión ${facts.version} · $size.", null, more)
                    facts.version == 0 -> item(StatusLevel.WARNING,
                        "El archivo existe sin esquema · $size: se inicializa al abrir su pantalla.", EMPTY_SCHEMA, more)
                    facts.version < spec.expectedVersion -> item(StatusLevel.WARNING,
                        "Versión ${facts.version}, anterior a la ${spec.expectedVersion} de esta Next · $size: se actualiza " +
                            "al abrir su pantalla, o esa pantalla muestra por qué no.", OLDER_SCHEMA, more)
                    else -> item(StatusLevel.ERROR,
                        "Versión ${facts.version}, posterior a la ${spec.expectedVersion} que conoce esta Next · $size: " +
                            "no se usa ni se modifica.", NEWER_SCHEMA, more)
                }
            }
        }
    }
}

/**
 * What the limits of «Estadísticas» (ADR 0060) say, without their values: only whether each one is declared, or why
 * they cannot be read. The values never reach this module nor the export; their coherence is shown by «Estadísticas».
 */
sealed interface StatsLimitsFacts {
    data class Declared(val rangeDeclared: Boolean, val veryHighDeclared: Boolean) : StatsLimitsFacts
    data class Unreadable(val code: String) : StatsLimitsFacts

    /** Not looked at, for example during instrumentation. */
    data class Unavailable(val code: String) : StatsLimitsFacts
}

object StatsLimitsStatus {
    const val ID = "settings.glucose_stats"
    const val TITLE = "Límites de Estadísticas"

    private fun yes(value: Boolean) = if (value) "declarado" else "sin declarar"

    fun item(facts: StatsLimitsFacts): StatusItem = when (facts) {
        is StatsLimitsFacts.Unreadable -> StatusItem(ID, StatusGroup.STORES, TITLE, StatusLevel.ERROR,
            "No se pueden leer (${facts.code}).", facts.code)
        is StatsLimitsFacts.Unavailable -> StatusItem(ID, StatusGroup.STORES, TITLE, StatusLevel.ERROR,
            "No se ha comprobado (${facts.code}).", facts.code)
        is StatsLimitsFacts.Declared -> {
            val lines = listOf("Rango: ${yes(facts.rangeDeclared)} · Muy alta: ${yes(facts.veryHighDeclared)}.")
            val more = listOf(StatusFact("range_declared", facts.rangeDeclared.toString()),
                StatusFact("very_high_declared", facts.veryHighDeclared.toString()))
            when {
                !facts.rangeDeclared && !facts.veryHighDeclared -> StatusItem(ID, StatusGroup.STORES, TITLE, StatusLevel.OFF,
                    "Sin límites declarados.", lines = lines, facts = more)
                else -> StatusItem(ID, StatusGroup.STORES, TITLE, StatusLevel.OK, "Límites declarados.", lines = lines,
                    facts = more)
            }
        }
    }
}

/** The app itself: its version and the technical log. */
object AppStatus {
    const val VERSION_ID = "app.version"
    const val LOG_ID = "technical_log"

    fun version(versionName: String, versionCode: Long, platform: String): StatusItem =
        StatusItem(VERSION_ID, StatusGroup.APP, "Versión de Next", StatusLevel.OK, "$versionName ($versionCode).",
            lines = listOf("Sistema: $platform."),
            facts = listOf(StatusFact("version_name", versionName), StatusFact("version_code", versionCode.toString()),
                StatusFact("platform", platform)))

    fun technicalLog(read: DiagnosticLogRead, times: StatusTimes): StatusItem = when (read) {
        is DiagnosticLogRead.Failed -> StatusItem(LOG_ID, StatusGroup.APP, "Registro técnico", StatusLevel.ERROR,
            "No se puede leer (${read.code}).", read.code)
        is DiagnosticLogRead.Available -> if (read.events.isEmpty()) StatusItem(LOG_ID, StatusGroup.APP, "Registro técnico",
            StatusLevel.ABSENT, "Sin entradas todavía.", "technical_log.empty", facts = listOf(StatusFact("events", "0")))
        else StatusItem(LOG_ID, StatusGroup.APP, "Registro técnico", StatusLevel.OK,
            "${read.events.size} entradas (se guardan las ${DiagnosticLogCodes.MAX_EVENTS} últimas de cada origen).",
            lines = listOf("Desde ${times.past(read.events.first().atEpochMs)}.",
                "Última: ${times.past(read.events.last().atEpochMs)} · ${read.events.last().source} · ${read.events.last().code}."),
            facts = listOf(StatusFact("events", read.events.size.toString()),
                StatusFact("oldest_epoch_ms", read.events.first().atEpochMs.toString())))
    }
}
