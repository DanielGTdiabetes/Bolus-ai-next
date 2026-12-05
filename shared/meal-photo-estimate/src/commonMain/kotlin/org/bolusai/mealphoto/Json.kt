package org.bolusai.mealphoto

/**
 * A strict RFC 8259 JSON value (ADR 0062). The module has no dependency, so it carries this small codec instead of a
 * serialisation library. Numbers keep their exact text: nothing is converted to a floating point value, so an amount
 * is never rounded on its way to a meal draft.
 */
sealed interface JsonValue

data class JsonString(val value: String) : JsonValue

/** [text] is the number exactly as written, already checked against the JSON grammar. */
data class JsonNumber(val text: String) : JsonValue

data class JsonBoolean(val value: Boolean) : JsonValue

data object JsonNull : JsonValue

data class JsonArray(val items: List<JsonValue>) : JsonValue

/** Members in their written order. A name written twice is rejected by [Json.parse]. */
data class JsonObject(val members: Map<String, JsonValue>) : JsonValue {
    operator fun get(name: String): JsonValue? = members[name]
}

/** Thrown by [Json.parse] for any text that is not exactly one JSON value. Carries no part of the text. */
class JsonSyntaxException(val position: Int) : Exception("json.syntax at $position")

object Json {
    /** Deepest nesting accepted; a technical bound against hostile input, far above the estimate's own depth. */
    private const val MAX_DEPTH = 32

    /**
     * Parses [text] as exactly one JSON value. Whitespace around it is allowed; anything else around it, comments,
     * trailing commas, duplicate member names and invalid escapes are rejected.
     */
    fun parse(text: String): JsonValue = Parser(text).run {
        skipWhitespace()
        val value = value(0)
        skipWhitespace()
        if (index != text.length) fail()
        value
    }

    fun write(value: JsonValue): String = StringBuilder().also { write(value, it) }.toString()

    private fun write(value: JsonValue, out: StringBuilder) {
        when (value) {
            is JsonString -> quote(value.value, out)
            is JsonNumber -> out.append(value.text)
            is JsonBoolean -> out.append(value.value)
            JsonNull -> out.append("null")
            is JsonArray -> {
                out.append('[')
                value.items.forEachIndexed { index, item -> if (index > 0) out.append(','); write(item, out) }
                out.append(']')
            }
            is JsonObject -> {
                out.append('{')
                value.members.entries.forEachIndexed { index, (name, item) ->
                    if (index > 0) out.append(',')
                    quote(name, out)
                    out.append(':')
                    write(item, out)
                }
                out.append('}')
            }
        }
    }

    private fun quote(text: String, out: StringBuilder) {
        out.append('"')
        for (char in text) {
            when {
                char == '"' -> out.append("\\\"")
                char == '\\' -> out.append("\\\\")
                char == '\n' -> out.append("\\n")
                char == '\r' -> out.append("\\r")
                char == '\t' -> out.append("\\t")
                char < ' ' -> out.append("\\u").append(char.code.toString(16).padStart(4, '0'))
                else -> out.append(char)
            }
        }
        out.append('"')
    }

    private class Parser(private val text: String) {
        var index = 0

        fun fail(): Nothing = throw JsonSyntaxException(index)

        fun skipWhitespace() {
            while (index < text.length && text[index] in " \t\n\r") index++
        }

        private fun expect(char: Char) {
            if (index >= text.length || text[index] != char) fail()
            index++
        }

        private fun literal(word: String, value: JsonValue): JsonValue {
            if (!text.startsWith(word, index)) fail()
            index += word.length
            return value
        }

        fun value(depth: Int): JsonValue {
            if (depth > MAX_DEPTH || index >= text.length) fail()
            return when (text[index]) {
                '{' -> obj(depth)
                '[' -> array(depth)
                '"' -> JsonString(string())
                't' -> literal("true", JsonBoolean(true))
                'f' -> literal("false", JsonBoolean(false))
                'n' -> literal("null", JsonNull)
                else -> number()
            }
        }

        private fun obj(depth: Int): JsonObject {
            expect('{')
            val members = LinkedHashMap<String, JsonValue>()
            skipWhitespace()
            if (index < text.length && text[index] == '}') { index++; return JsonObject(members) }
            while (true) {
                skipWhitespace()
                if (index >= text.length || text[index] != '"') fail()
                val name = string()
                if (name in members) fail()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                members[name] = value(depth + 1)
                skipWhitespace()
                if (index >= text.length) fail()
                when (text[index++]) {
                    ',' -> continue
                    '}' -> return JsonObject(members)
                    else -> { index--; fail() }
                }
            }
        }

        private fun array(depth: Int): JsonArray {
            expect('[')
            val items = mutableListOf<JsonValue>()
            skipWhitespace()
            if (index < text.length && text[index] == ']') { index++; return JsonArray(items) }
            while (true) {
                skipWhitespace()
                items += value(depth + 1)
                skipWhitespace()
                if (index >= text.length) fail()
                when (text[index++]) {
                    ',' -> continue
                    ']' -> return JsonArray(items)
                    else -> { index--; fail() }
                }
            }
        }

        private fun string(): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                if (index >= text.length) fail()
                val char = text[index++]
                when {
                    char == '"' -> return out.toString()
                    char < ' ' -> { index--; fail() }
                    char != '\\' -> out.append(char)
                    else -> {
                        if (index >= text.length) fail()
                        when (text[index++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (index + 4 > text.length) fail()
                                val code = text.substring(index, index + 4)
                                if (!code.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) fail()
                                out.append(code.toInt(16).toChar())
                                index += 4
                            }
                            else -> { index--; fail() }
                        }
                    }
                }
            }
        }

        private fun number(): JsonNumber {
            val start = index
            if (index < text.length && text[index] == '-') index++
            if (index >= text.length) fail()
            if (text[index] == '0') index++
            else if (text[index] in '1'..'9') digits()
            else fail()
            if (index < text.length && text[index] == '.') { index++; requireDigits() }
            if (index < text.length && (text[index] == 'e' || text[index] == 'E')) {
                index++
                if (index < text.length && (text[index] == '+' || text[index] == '-')) index++
                requireDigits()
            }
            return JsonNumber(text.substring(start, index))
        }

        private fun digits() {
            while (index < text.length && text[index] in '0'..'9') index++
        }

        private fun requireDigits() {
            val start = index
            digits()
            if (index == start) fail()
        }
    }
}

/** Shorthands to build request bodies. */
internal fun jsonObject(vararg members: Pair<String, JsonValue>): JsonObject = JsonObject(linkedMapOf(*members))
internal fun jsonArray(vararg items: JsonValue): JsonArray = JsonArray(items.toList())
internal fun jsonString(value: String): JsonString = JsonString(value)
internal fun jsonStrings(vararg values: String): JsonArray = JsonArray(values.map(::JsonString))
