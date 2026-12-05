package org.bolusai.status

/**
 * How one element of «Estado» is now (ADR 0065). Every level except [OK] carries the real cause in the item's summary
 * and, when something fails or is missing, a stable code. There is no level for «pending policy»: that is never a
 * state of this screen.
 */
enum class StatusLevel(val code: String) {
    /** Works as expected. */
    OK("ok"),

    /** Switched off by the user; nothing is wrong. */
    OFF("off"),

    /** Nothing has happened yet (no file, no reading, no run). Not an error and never shown as `0`. */
    ABSENT("absent"),

    /** Works, but something limits it or needs a look (an older schema, a failed last run, a system limit). */
    WARNING("warning"),

    /** Does not work now, with its cause. */
    ERROR("error"),
}

/** The sections of «Estado», in the order they are shown. */
enum class StatusGroup(val code: String, val title: String) {
    SOURCES("sources", "Fuentes de datos"),
    NOTICES("notices", "Avisos y recordatorios"),
    STORES("stores", "Almacenes locales"),
    APP("app", "Aplicación"),
}

/**
 * A technical fact of an item for the export: a stable key and a value that is a code, a count, a flag or an instant
 * in epoch milliseconds. Never a glucose value, a dose, a meal, a cookie, a session or a key (ADR 0065, «Saneado»).
 */
data class StatusFact(val key: String, val value: String)

/**
 * One line of «Estado»: [title], [level], the real cause or state in [summary], its stable [code] when it is not
 * [StatusLevel.OK], more [lines] (instants with their age, the next run) and [facts] for the export.
 */
data class StatusItem(
    val id: String,
    val group: StatusGroup,
    val title: String,
    val level: StatusLevel,
    val summary: String,
    val code: String? = null,
    val lines: List<String> = emptyList(),
    val facts: List<StatusFact> = emptyList(),
) {
    init {
        require(DiagnosticTokens.valid(id)) { "status.item.invalid_id" }
        require(code == null || DiagnosticTokens.valid(code)) { "status.item.invalid_code" }
        require(level == StatusLevel.OK || level == StatusLevel.OFF || code != null) { "status.item.code_required" }
    }
}

/**
 * One source of items. Adding an element to «Estado» is one provider and its test: the screen, the export and the
 * counts take whatever the providers return, in the order they are listed.
 */
interface StatusProvider {
    /** Stable id, used when the provider itself fails. */
    val id: String
    val group: StatusGroup
    val title: String

    fun items(nowEpochMs: Long): List<StatusItem>
}

/** All the items at one instant. */
data class LocalStatusReport(val nowEpochMs: Long, val items: List<StatusItem>) {
    fun count(level: StatusLevel): Int = items.count { it.level == level }

    /** The header line: a count of what needs a look, or that nothing does. Real states only. */
    fun headline(): String {
        val errors = count(StatusLevel.ERROR)
        val warnings = count(StatusLevel.WARNING)
        if (errors == 0 && warnings == 0) return "Sin errores en este móvil."
        val parts = buildList {
            if (errors > 0) add(if (errors == 1) "1 elemento con error" else "$errors elementos con error")
            if (warnings > 0) add(if (warnings == 1) "1 elemento por revisar" else "$warnings elementos por revisar")
        }
        return parts.joinToString(" · ") + "."
    }
}

/**
 * Reads every provider at [nowEpochMs] from the injected clock. A provider that throws becomes one error item with
 * [PROVIDER_FAILED]: one broken source never hides the others, and nothing is retried or repaired here.
 */
class ReadLocalStatus(private val providers: List<StatusProvider>, private val clock: () -> Long) {
    fun read(): LocalStatusReport {
        val now = clock()
        return LocalStatusReport(now, providers.flatMap { provider ->
            try {
                provider.items(now)
            } catch (e: Exception) {
                listOf(StatusItem(provider.id, provider.group, provider.title, StatusLevel.ERROR,
                    "No se ha podido comprobar (${e::class.simpleName ?: "error"}).", PROVIDER_FAILED))
            }
        })
    }

    companion object {
        const val PROVIDER_FAILED = "status.provider_failed"
    }
}
