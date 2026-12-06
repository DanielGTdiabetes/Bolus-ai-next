package org.bolusai.externalsync

/**
 * The Dexcom app's event receiver as bolus_ai's companion writes to it (ADR 0092, `DexcomEventWriter.kt` at
 * `e48c4ab`): an explicit broadcast to [PACKAGE]/[RECEIVER] with these actions and extras. Only `DexcomEventEmitter`
 * of the app sends it.
 */
object DexcomContract {
    const val PACKAGE = "com.dexcom.g7"
    const val RECEIVER = "com.bolusai.EventInjectorReceiver"
    const val ACTION_INSULIN = "com.bolusai.ADD_INSULIN_EVENT"
    const val ACTION_MEAL = "com.bolusai.ADD_MEAL_EVENT"
    const val EXTRA_INSULIN_TYPE = "insulinType"
    const val EXTRA_INSULIN_UNITS = "insulinUnits"
    const val EXTRA_CARBS = "carbs"
    const val EXTRA_TIMESTAMP = "timestamp"
    const val EXTRA_GLUCOSE = "glucose"
    const val FAST_ACTING = "FAST_ACTING"
    const val LONG_ACTING = "LONG_ACTING"
}

/**
 * One Dexcom note, ready to broadcast. Insulin notes carry [insulinUnits] (a Double extra) and their type; a carbs
 * note carries whole [carbs] grams (an Int extra). [glucoseMgDl] is the real reading matched to the entry.
 */
data class DexcomNote(
    val action: String,
    val insulinType: String?,
    val insulinUnits: Double?,
    val carbs: Int?,
    val timestampEpochMs: Long,
    val glucoseMgDl: Int,
) {
    /** Canonical text stored as the delivery's payload: what was (or will be) broadcast, for Historial and audit. */
    fun canonical(): String = listOfNotNull(
        "action=$action",
        insulinType?.let { "insulinType=$it" },
        insulinUnits?.let { "insulinUnits=$it" },
        carbs?.let { "carbs=$it" },
        "timestamp=$timestampEpochMs",
        "glucose=$glucoseMgDl",
    ).joinToString(";")

    companion object {
        /** Inverse of [canonical]; null for any other text. */
        fun parse(text: String): DexcomNote? {
            val fields = text.split(";").associate { part ->
                val equals = part.indexOf('=')
                if (equals <= 0) return null
                part.substring(0, equals) to part.substring(equals + 1)
            }
            val action = fields["action"] ?: return null
            val note = DexcomNote(action, fields["insulinType"], fields["insulinUnits"]?.let { it.toDoubleOrNull() ?: return null },
                fields["carbs"]?.let { it.toIntOrNull() ?: return null },
                fields["timestamp"]?.toLongOrNull() ?: return null, fields["glucose"]?.toIntOrNull() ?: return null)
            return note.takeIf { it.canonical() == text && it.valid() }
        }
    }

    fun valid(): Boolean = glucoseMgDl in ExternalSyncLimits.DEXCOM_GLUCOSE_RANGE && when (action) {
        DexcomContract.ACTION_INSULIN -> carbs == null && insulinUnits != null && insulinUnits.isFinite() && insulinUnits > 0.0 &&
            (insulinType == DexcomContract.FAST_ACTING || insulinType == DexcomContract.LONG_ACTING)
        DexcomContract.ACTION_MEAL -> insulinType == null && insulinUnits == null && carbs != null && carbs > 0
        else -> false
    }
}

/** Canonical decimal text of the ledgers (`^(0|[1-9][0-9]{0,5})(\.[0-9]{0,2}[1-9])?$`). */
object DecimalText {
    private val CANONICAL = Regex("^(0|[1-9][0-9]{0,5})(\\.[0-9]{0,2}[1-9])?$")

    fun isCanonical(text: String): Boolean = CANONICAL.matches(text)

    /** The units as the Double extra the Dexcom app reads; null when the text is not canonical or not above zero. */
    fun units(text: String): Double? = text.takeIf(::isCanonical)?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }

    /**
     * Whole grams rounded half up, as bolus_ai's `_round_carbs_grams` (`ROUND_HALF_UP`): 42.5 → 43, 10.5 → 11.
     * Null when the text is not canonical.
     */
    fun gramsHalfUp(text: String): Int? {
        if (!isCanonical(text)) return null
        val whole = text.substringBefore('.').toInt()
        val firstDecimal = text.substringAfter('.', "0").first().digitToInt()
        return whole + if (firstDecimal >= 5) 1 else 0
    }
}

/** Nightscout's REST API as bolus_ai's backend uses it (`nightscout_client.py`, `treatment_logger.py` at `e48c4ab`). */
object NightscoutContract {
    const val TREATMENTS = "/api/v1/treatments"
    const val ENTRIES = "/api/v1/entries"
    const val ENTRIES_SGV = "/api/v1/entries/sgv.json"
    const val STATUS = "/api/v1/status.json"
    const val MEAL_BOLUS = "Meal Bolus"
    const val CORRECTION_BOLUS = "Correction Bolus"

    /** The note bolus_ai gives the second part of a split bolus (`HomePage.jsx`). */
    const val SPLIT_NOTE = "Bolo Dividido (Parte 2)"

    /** Who wrote the treatment; a fixed identifier of the app. */
    const val ENTERED_BY = "BolusAI-Next"

    /**
     * The device of the glucose entries. It is bolus_ai's own value (`upload_sgv`), kept so that whatever reads the
     * glucose of Nightscout by its device keeps finding it after the relay (ADR 0092).
     */
    const val SGV_DEVICE = "Dexcom G7 via Bolus AI"

    /** Header of the secret: its SHA-1 in lowercase hex, never the secret itself. */
    fun authHeaders(secret: String): List<Pair<String, String>> =
        listOf("API-SECRET" to Sha1.hex(secret.encodeToByteArray()), "Accept" to "application/json")

    /** One treatment of [Treatment], as the JSON array Nightscout's POST takes. */
    fun treatmentBody(treatment: Treatment): String = Json.write(JsonArray(listOf(treatmentObject(treatment))))

    fun treatmentObject(t: Treatment): JsonObject {
        val members = linkedMapOf<String, JsonValue>(
            "eventType" to JsonString(t.eventType),
            "created_at" to JsonString(IsoInstant.format(t.createdAtEpochMs)),
            "insulin" to JsonNumber(t.insulinText),
        )
        t.carbsText?.let { members["carbs"] = JsonNumber(it) }
        t.fatText?.let { members["fat"] = JsonNumber(it) }
        t.proteinText?.let { members["protein"] = JsonNumber(it) }
        t.fiberText?.let { members["fiber"] = JsonNumber(it) }
        t.notes?.let { members["notes"] = JsonString(it) }
        members["enteredBy"] = JsonString(ENTERED_BY)
        return JsonObject(members)
    }

    /** The `_id` of the first object of a POST answer (an array or an object); null when there is none. */
    fun remoteId(answer: String): String? = try {
        when (val value = Json.parse(answer)) {
            is JsonArray -> (value.items.firstOrNull() as? JsonObject)?.let(::id)
            is JsonObject -> id(value)
            else -> null
        }
    } catch (_: JsonSyntaxException) {
        null
    }

    private fun id(obj: JsonObject): String? = ((obj["_id"] ?: obj["id"]) as? JsonString)?.value
        ?.takeIf { it.isNotEmpty() && it.length <= 64 && it.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' } }

    fun deletePath(remoteId: String): String = "$TREATMENTS/$remoteId"
}

/**
 * A treatment as Nightscout receives it. Numbers keep the exact canonical text of the ledgers; a nutrient that was not
 * stated is null and left out, never sent as 0.
 */
data class Treatment(
    val eventType: String,
    val createdAtEpochMs: Long,
    val insulinText: String,
    val carbsText: String?,
    val fatText: String?,
    val proteinText: String?,
    val fiberText: String?,
    val notes: String?,
)

/** ISO-8601 instants in UTC with milliseconds (`2026-06-25T12:00:00.000Z`), without a platform clock. */
object IsoInstant {
    fun format(epochMs: Long): String {
        val days = floorDiv(epochMs, 86_400_000L)
        val msOfDay = epochMs - days * 86_400_000L
        // Civil date from days since 1970-01-01 (H. Hinnant's algorithm).
        val z = days + 719_468
        val era = floorDiv(z, 146_097)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val day = doy - (153 * mp + 2) / 5 + 1
        val month = if (mp < 10) mp + 3 else mp - 9
        val year = yoe + era * 400 + if (month <= 2) 1 else 0
        val h = msOfDay / 3_600_000
        val m = msOfDay / 60_000 % 60
        val s = msOfDay / 1_000 % 60
        val ms = msOfDay % 1_000
        return "${pad(year, 4)}-${pad(month, 2)}-${pad(day, 2)}T${pad(h, 2)}:${pad(m, 2)}:${pad(s, 2)}.${pad(ms, 3)}Z"
    }

    private fun floorDiv(a: Long, b: Long): Long = (a / b).let { if ((a % b != 0L) && ((a < 0) != (b < 0))) it - 1 else it }

    private fun pad(value: Long, width: Int) = value.toString().padStart(width, '0')
}

/** SHA-1 (FIPS 180-4) for the `API-SECRET` header, without a platform API so its vector is tested in common code. */
object Sha1 {
    fun hex(input: ByteArray): String = digest(input).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    fun digest(input: ByteArray): ByteArray {
        var h0 = 0x67452301
        var h1 = 0xEFCDAB89.toInt()
        var h2 = 0x98BADCFE.toInt()
        var h3 = 0x10325476
        var h4 = 0xC3D2E1F0.toInt()
        val bitLength = input.size.toLong() * 8
        val padded = ByteArray(((input.size + 8) / 64 + 1) * 64)
        input.copyInto(padded)
        padded[input.size] = 0x80.toByte()
        for (i in 0 until 8) padded[padded.size - 1 - i] = (bitLength ushr (8 * i)).toByte()
        val w = IntArray(80)
        for (chunk in padded.indices step 64) {
            for (i in 0 until 16) {
                w[i] = ((padded[chunk + 4 * i].toInt() and 0xff) shl 24) or ((padded[chunk + 4 * i + 1].toInt() and 0xff) shl 16) or
                    ((padded[chunk + 4 * i + 2].toInt() and 0xff) shl 8) or (padded[chunk + 4 * i + 3].toInt() and 0xff)
            }
            for (i in 16 until 80) w[i] = (w[i - 3] xor w[i - 8] xor w[i - 14] xor w[i - 16]).rotateLeft(1)
            var a = h0
            var b = h1
            var c = h2
            var d = h3
            var e = h4
            for (i in 0 until 80) {
                val (f, k) = when (i) {
                    in 0..19 -> ((b and c) or (b.inv() and d)) to 0x5A827999
                    in 20..39 -> (b xor c xor d) to 0x6ED9EBA1
                    in 40..59 -> ((b and c) or (b and d) or (c and d)) to 0x8F1BBCDC.toInt()
                    else -> (b xor c xor d) to 0xCA62C1D6.toInt()
                }
                val temp = a.rotateLeft(5) + f + e + k + w[i]
                e = d
                d = c
                c = b.rotateLeft(30)
                b = a
                a = temp
            }
            h0 += a; h1 += b; h2 += c; h3 += d; h4 += e
        }
        return intArrayOf(h0, h1, h2, h3, h4).flatMap { v -> (3 downTo 0).map { (v ushr (8 * it)).toByte() } }.toByteArray()
    }
}
