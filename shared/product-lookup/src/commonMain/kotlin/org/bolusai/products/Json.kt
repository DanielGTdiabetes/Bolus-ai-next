package org.bolusai.products

/** A number as it was written, so no binary rounding happens before the module's own. */
internal data class JsonNumber(val text: String)

/** Minimal strict JSON reader. Null for anything that is not one valid document, repeated names and deep nesting included. */
internal object Json {
    private const val MAX_DEPTH = 32
    private class Invalid : RuntimeException()

    fun read(text: String): Any? = try {
        Reader(text).document()
    } catch (_: Invalid) {
        null
    }

    private class Reader(private val text: String) {
        private var at = 0

        fun document(): Any? {
            val value = value(0)
            space()
            if (at != text.length) throw Invalid()
            return value
        }

        private fun space() { while (at < text.length && text[at] in " \t\r\n") at++ }
        private fun next(): Char = if (at < text.length) text[at++] else throw Invalid()
        private fun expect(c: Char) { if (next() != c) throw Invalid() }
        private fun peek(): Char { space(); return if (at < text.length) text[at] else throw Invalid() }

        private fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw Invalid()
            return when (peek()) {
                '{' -> members(depth)
                '[' -> elements(depth)
                '"' -> string()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> number()
            }
        }

        private fun word(word: String, value: Any?): Any? {
            if (!text.startsWith(word, at)) throw Invalid()
            at += word.length
            return value
        }

        private fun members(depth: Int): Map<String, Any?> {
            val members = LinkedHashMap<String, Any?>()
            expect('{')
            if (peek() == '}') { at++; return members }
            while (true) {
                if (peek() != '"') throw Invalid()
                val name = string()
                if (peek() != ':') throw Invalid()
                at++
                val value = value(depth + 1)
                if (name in members) throw Invalid()
                members[name] = value
                when (peek()) { ',' -> at++; '}' -> { at++; return members }; else -> throw Invalid() }
            }
        }

        private fun elements(depth: Int): List<Any?> {
            val elements = mutableListOf<Any?>()
            expect('[')
            if (peek() == ']') { at++; return elements }
            while (true) {
                elements += value(depth + 1)
                when (peek()) { ',' -> at++; ']' -> { at++; return elements }; else -> throw Invalid() }
            }
        }

        private fun string(): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                when (val c = next()) {
                    '"' -> return out.toString()
                    '\\' -> when (val e = next()) {
                        '"', '\\', '/' -> out.append(e)
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000c')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            val hex = (1..4).map { next() }.joinToString("")
                            if (hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) throw Invalid()
                            out.append(hex.toInt(16).toChar())
                        }
                        else -> throw Invalid()
                    }
                    else -> if (c < ' ') throw Invalid() else out.append(c)
                }
            }
        }

        private fun number(): JsonNumber {
            val match = NUMBER.matchAt(text, at) ?: throw Invalid()
            at = match.range.last + 1
            return JsonNumber(match.value)
        }
    }

    private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
}
