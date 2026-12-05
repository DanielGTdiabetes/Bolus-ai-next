package org.bolusai.engine.autosens

import org.bolusai.engine.candidate.EngineSha256
import org.bolusai.engine.isfcheck.PythonRound
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Python text formatting used by the Legacy reason strings: `f"{x:.2f}"`, `f"{x:.1f}"` and `f"{x:.2%}"`. Python
 * rounds the exact binary value half to even ([PythonRound]) and keeps the sign of a negative value that rounds to
 * zero (`-0.00`).
 */
internal object PythonText {
    fun fixed(x: Double, digits: Int): String {
        require(x.isFinite()) { "engine.autosens.non_finite_text" }
        val rounded = PythonRound.round(x, digits)
        var scale = 1L
        repeat(digits) { scale *= 10 }
        val scaled = abs(rounded * scale).roundToLong()
        val negative = x < 0.0 || (x == 0.0 && 1.0 / x < 0.0)
        val whole = scaled / scale
        val fraction = (scaled % scale).toString().padStart(digits, '0')
        return (if (negative) "-" else "") + whole + (if (digits > 0) ".$fraction" else "")
    }

    /** `f"{x:.2%}"`: CPython multiplies the double by 100 and formats it with two decimals and a percent sign. */
    fun percent2(x: Double): String = fixed(x * 100, 2) + "%"
}

/** Deterministic canonical text helpers for the input fingerprints of this package. */
internal object AutosensCodec {
    fun double(value: Double): String = value.toRawBits().toULong().toString(16).padStart(16, '0')

    fun text(value: String?): String = if (value == null) "~" else "${value.length}:$value"

    fun sha256(text: String): String = EngineSha256.hex(text.encodeToByteArray())
}
