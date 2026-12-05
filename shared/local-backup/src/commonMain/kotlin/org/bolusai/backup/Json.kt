package org.bolusai.backup

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Writes bytes somewhere: a document chosen by the user on Android, a file on iOS, a buffer in tests. */
fun interface ByteSink {
    fun write(bytes: ByteArray)
}

/** Reads bytes: fills [buffer] from [offset] with at most [length] bytes and returns how many, or -1 at the end. */
fun interface ByteSource {
    fun read(buffer: ByteArray, offset: Int, length: Int): Int
}

/** The canonical JSON text of the format: no insignificant whitespace, fixed key order, fixed escaping. */
internal object Canonical {
    fun string(value: String): String {
        val out = StringBuilder(value.length + 2).append('"')
        for (c in value) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c.code < 0x20 -> out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> out.append(c)
            }
        }
        return out.append('"').toString()
    }

    @OptIn(ExperimentalEncodingApi::class)
    fun value(value: BackupValue): String = when (value) {
        BackupValue.Null -> "null"
        is BackupValue.Integer -> value.value.toString()
        is BackupValue.Text -> string(value.value)
        is BackupValue.Real -> "{\"real\":${string(value.literal)}}"
        is BackupValue.Blob -> "{\"blob\":${string(Base64.encode(value.bytes))}}"
    }

    fun obj(o: SqlObject): String =
        "{\"type\":${string(o.type)},\"name\":${string(o.name)},\"table\":${string(o.table)},\"sql\":${string(o.sql)}}"

    fun strings(values: List<String>): String = values.joinToString(",", "[", "]") { string(it) }
}

/**
 * Strict pull reader of JSON text over UTF-8 bytes. Only what the format needs: objects with keys in a fixed order,
 * arrays, strings, integers, `null`. Any other text is [BackupCodes.MALFORMED]; the end of the bytes before the end of
 * the document is [BackupCodes.TRUNCATED]. Nothing is buffered beyond one chunk, so a large file is never held in memory.
 */
internal class JsonInput(private val source: ByteSource) {
    private val buffer = ByteArray(64 * 1024)
    private var length = 0
    private var position = 0
    private var ended = false
    private var pending = -2

    private fun byte(): Int {
        if (position == length) {
            if (ended) return -1
            length = source.read(buffer, 0, buffer.size)
            position = 0
            if (length <= 0) { ended = true; length = 0; return -1 }
        }
        return buffer[position++].toInt() and 0xff
    }

    /** Next code point, strictly decoded, or -1 at the end. */
    private fun decode(): Int {
        val b0 = byte()
        if (b0 < 0x80) return b0
        val (count, initial) = when {
            b0 and 0xe0 == 0xc0 -> 1 to (b0 and 0x1f)
            b0 and 0xf0 == 0xe0 -> 2 to (b0 and 0x0f)
            b0 and 0xf8 == 0xf0 -> 3 to (b0 and 0x07)
            else -> throw BackupRejected(BackupCodes.MALFORMED, detail = "utf8")
        }
        var cp = initial
        repeat(count) {
            val b = byte()
            if (b < 0) throw BackupRejected(BackupCodes.TRUNCATED)
            if (b and 0xc0 != 0x80) throw BackupRejected(BackupCodes.MALFORMED, detail = "utf8")
            cp = (cp shl 6) or (b and 0x3f)
        }
        val minimum = when (count) { 1 -> 0x80; 2 -> 0x800; else -> 0x10000 }
        if (cp < minimum || cp > 0x10ffff || cp in 0xd800..0xdfff) throw BackupRejected(BackupCodes.MALFORMED, detail = "utf8")
        return cp
    }

    private fun peekRaw(): Int {
        if (pending == -2) pending = decode()
        return pending
    }

    private fun next(): Int {
        val c = peekRaw()
        pending = -2
        return c
    }

    private fun skipSpace() {
        while (true) {
            when (peekRaw()) {
                ' '.code, '\n'.code, '\r'.code, '\t'.code -> next()
                else -> return
            }
        }
    }

    /** Next significant character without consuming it; throws [BackupCodes.TRUNCATED] at the end. */
    fun peek(): Char {
        skipSpace()
        val c = peekRaw()
        if (c < 0) throw BackupRejected(BackupCodes.TRUNCATED)
        return c.toChar()
    }

    fun expect(c: Char) {
        if (peek() != c) throw BackupRejected(BackupCodes.MALFORMED, detail = "expected $c")
        next()
    }

    /** True and consumed when the next significant character is [c]. */
    fun accept(c: Char): Boolean = if (peek() == c) { next(); true } else false

    fun key(name: String) {
        if (string() != name) throw BackupRejected(BackupCodes.MALFORMED, detail = "key $name")
        expect(':')
    }

    fun string(): String {
        expect('"')
        val out = StringBuilder()
        while (true) {
            val c = next()
            when {
                c < 0 -> throw BackupRejected(BackupCodes.TRUNCATED)
                c == '"'.code -> return out.toString()
                c < 0x20 -> throw BackupRejected(BackupCodes.MALFORMED, detail = "control")
                c == '\\'.code -> out.append(escape(out))
                c >= 0x10000 -> {
                    val v = c - 0x10000
                    out.append((0xd800 + (v shr 10)).toChar()).append((0xdc00 + (v and 0x3ff)).toChar())
                }
                else -> out.append(c.toChar())
            }
        }
    }

    private fun escape(out: StringBuilder): String {
        return when (val e = next()) {
            -1 -> throw BackupRejected(BackupCodes.TRUNCATED)
            '"'.code -> "\""
            '\\'.code -> "\\"
            '/'.code -> "/"
            'b'.code -> "\b"
            'f'.code -> "\u000c"
            'n'.code -> "\n"
            'r'.code -> "\r"
            't'.code -> "\t"
            'u'.code -> {
                var v = 0
                repeat(4) {
                    val h = next()
                    if (h < 0) throw BackupRejected(BackupCodes.TRUNCATED)
                    val d = h.toChar().digitToIntOrNull(16) ?: throw BackupRejected(BackupCodes.MALFORMED, detail = "escape")
                    v = v * 16 + d
                }
                v.toChar().toString()
            }
            else -> throw BackupRejected(BackupCodes.MALFORMED, detail = "escape ${e.toChar()}").also { out.clear() }
        }
    }

    /** An integer without fraction or exponent that fits in a Long. */
    fun long(): Long {
        peek()
        val text = StringBuilder()
        if (peekRaw() == '-'.code) text.append(next().toChar())
        while (peekRaw() in '0'.code..'9'.code) text.append(next().toChar())
        if (peekRaw() < 0) throw BackupRejected(BackupCodes.TRUNCATED)
        val digits = text.removePrefix("-")
        if (digits.isEmpty() || (digits.length > 1 && digits[0] == '0') || peekRaw() == '.'.code ||
            peekRaw() == 'e'.code || peekRaw() == 'E'.code) {
            throw BackupRejected(BackupCodes.MALFORMED, detail = "integer")
        }
        return text.toString().toLongOrNull() ?: throw BackupRejected(BackupCodes.MALFORMED, detail = "integer range")
    }

    fun int(): Int {
        val v = long()
        if (v < Int.MIN_VALUE || v > Int.MAX_VALUE) throw BackupRejected(BackupCodes.MALFORMED, detail = "int range")
        return v.toInt()
    }

    private fun literal(word: String) {
        peek()
        for (ch in word) {
            val c = next()
            if (c < 0) throw BackupRejected(BackupCodes.TRUNCATED)
            if (c != ch.code) throw BackupRejected(BackupCodes.MALFORMED, detail = word)
        }
    }

    /** One stored value of a row. */
    @OptIn(ExperimentalEncodingApi::class)
    fun value(): BackupValue = when (peek()) {
        'n' -> { literal("null"); BackupValue.Null }
        '"' -> BackupValue.Text(string())
        '{' -> {
            expect('{')
            val tag = string()
            expect(':')
            val text = string()
            expect('}')
            try {
                when (tag) {
                    "real" -> BackupValue.Real(text)
                    "blob" -> BackupValue.Blob(Base64.decode(text)).also {
                        if (Base64.encode(it.bytes) != text) throw IllegalArgumentException("blob")
                    }
                    else -> throw IllegalArgumentException(tag)
                }
            } catch (_: IllegalArgumentException) {
                throw BackupRejected(BackupCodes.MALFORMED, detail = "value")
            }
        }
        else -> BackupValue.Integer(long())
    }

    /** True when only whitespace remains. */
    fun atEnd(): Boolean {
        skipSpace()
        return peekRaw() < 0
    }
}
