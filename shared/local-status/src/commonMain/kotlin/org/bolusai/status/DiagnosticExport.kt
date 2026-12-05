package org.bolusai.status

/**
 * Last barrier before a text leaves the app in an export (ADR 0065). The export is built only from codes, counts,
 * instants and texts Next composes itself; this still removes anything shaped like a secret in case one slipped in:
 * addresses, `cookie=…`/`token: …`-style assignments (an `Authorization` loses its scheme and its credential),
 * `Bearer …`, e-mail addresses and long opaque runs (24 or more
 * characters with three digits or more and a letter: cookies, tokens, keys, hashes). Control characters are dropped.
 */
object DiagnosticSanitizer {
    const val REDACTED = "[retirado]"

    private val address = Regex("(?i)\\b[a-z][a-z0-9+.-]*://\\S+")
    private val assignment = Regex(
        "(?i)\\b(set-cookie|cookie|cookies|session[a-z_]*|[a-z_]*token|bearer|authorization|password|passwd|secret|" +
            "api[_-]?key|private[_-]?key|csrf[a-z_]*)\\b\\s*[:=]\\s*(?:(?:bearer|basic|token)\\s+)?[^\\s,;]+" +
            "(\\s*;\\s*[^\\s,;]+=[^\\s,;]+)*")
    private val bearer = Regex("(?i)\\bbearer\\s+\\S+")
    private val email = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val opaque = Regex("[A-Za-z0-9+/=_-]{24,}")
    private val control = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]")

    fun clean(text: String): String {
        var out = control.replace(text, "")
        out = address.replace(out, REDACTED)
        out = assignment.replace(out) { "${it.groupValues[1]}=$REDACTED" }
        out = bearer.replace(out, REDACTED)
        out = email.replace(out, REDACTED)
        out = opaque.replace(out) { m -> if (m.value.count(Char::isDigit) >= 3 && m.value.any(Char::isLetter)) REDACTED else m.value }
        return out
    }
}

/**
 * «Exportar diagnóstico» (ADR 0065): the report of «Estado» and the technical log as JSON. Minimum data by design:
 * states, codes, counts and instants; no glucose value, dose, meal, cookie, session or key. Every string goes through
 * [DiagnosticSanitizer], and an event whose parts are not stable tokens is replaced, never copied.
 */
object DiagnosticExport {
    const val FORMAT = "bolus-next-diagnostic-v1"
    const val DATA_POLICY = "Solo estados, códigos, contadores y marcas de tiempo. Sin valores de glucosa, dosis, " +
        "comidas, cookies, sesiones, claves ni tokens."
    const val INVALID_TOKEN = "invalid_token"

    fun compose(report: LocalStatusReport, log: DiagnosticLogRead, clock: LocalClockText): String {
        val json = Json()
        json.obj {
            field("format", FORMAT)
            field("generated_at_epoch_ms", report.nowEpochMs)
            field("generated_at_local", clock.text(report.nowEpochMs))
            field("data_policy", DATA_POLICY)
            field("headline", report.headline())
            array("items") {
                report.items.forEach { item ->
                    obj {
                        field("id", item.id)
                        field("group", item.group.code)
                        field("title", item.title)
                        field("level", item.level.code)
                        field("code", item.code)
                        field("summary", item.summary)
                        array("lines") { item.lines.forEach { value(it) } }
                        obj("facts") { item.facts.forEach { field(token(it.key), it.value) } }
                    }
                }
            }
            obj("technical_log") {
                when (log) {
                    is DiagnosticLogRead.Failed -> field("error", log.code)
                    is DiagnosticLogRead.Available -> {
                        field("count", log.events.size.toLong())
                        array("events") {
                            log.events.forEach { event ->
                                obj {
                                    field("at_epoch_ms", event.atEpochMs)
                                    field("at_local", clock.text(event.atEpochMs))
                                    field("source", token(event.source))
                                    field("outcome", event.outcome.code)
                                    field("code", token(event.code))
                                }
                            }
                        }
                    }
                }
            }
        }
        return json.toString()
    }

    private fun token(value: String) = if (DiagnosticTokens.valid(value)) value else INVALID_TOKEN

    /** A small JSON writer: every string is sanitized and escaped. */
    private class Json {
        private val out = StringBuilder()
        private val first = ArrayDeque<Boolean>()

        private fun separator() {
            if (first.isEmpty()) return
            if (first.last()) first[first.size - 1] = false else out.append(',')
        }

        private fun key(name: String) { separator(); string(name); out.append(':') }

        private fun string(value: String) {
            out.append('"')
            DiagnosticSanitizer.clean(value).forEach { c ->
                when (c) {
                    '"' -> out.append("\\\"")
                    '\\' -> out.append("\\\\")
                    '\n' -> out.append("\\n")
                    '\r' -> out.append("\\r")
                    '\t' -> out.append("\\t")
                    else -> out.append(c)
                }
            }
            out.append('"')
        }

        fun obj(name: String? = null, body: Json.() -> Unit) {
            if (name != null) key(name) else separator()
            out.append('{'); first.addLast(true); body(); first.removeLast(); out.append('}')
        }

        fun array(name: String, body: Json.() -> Unit) {
            key(name); out.append('['); first.addLast(true); body(); first.removeLast(); out.append(']')
        }

        fun value(text: String) { separator(); string(text) }
        fun field(name: String, text: String?) { key(name); if (text == null) out.append("null") else string(text) }
        fun field(name: String, number: Long) { key(name); out.append(number) }

        override fun toString() = out.toString()
    }
}
