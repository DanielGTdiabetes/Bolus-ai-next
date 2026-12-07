package org.bolusai.externalsync

/**
 * The address of the user's Nightscout: `https` (or `http` for a server of the local network, checked by the
 * platform), a host, a port and a base path. User info, query and fragment are refused, so nothing hides in them.
 */
data class NightscoutAddress(val scheme: String, val host: String, val port: Int, val basePath: String) {
    /** [pathAndQuery] below the base path, e.g. `/api/v1/treatments`. */
    fun target(pathAndQuery: String): String = basePath.trimEnd('/') + pathAndQuery

    /** What Ajustes shows of a stored address; the secret is never part of it. */
    val text: String get() = "$scheme://${if (':' in host) "[$host]" else host}${defaultPort()}${basePath.trimEnd('/')}"

    private fun defaultPort() = if ((scheme == "https" && port == 443) || (scheme == "http" && port == 80)) "" else ":$port"

    companion object {
        fun parse(text: String): NightscoutAddress? {
            val trimmed = text.trim()
            val match = Regex("^(https?)://([^/?#@\\s]+)(/[^?#\\s]*)?$", RegexOption.IGNORE_CASE).matchEntire(trimmed)
                ?: return null
            val scheme = match.groupValues[1].lowercase()
            val authority = match.groupValues[2]
            val path = match.groupValues[3].ifEmpty { "/" }
            val (host, portText) = if (authority.startsWith("[")) {
                val close = authority.indexOf(']')
                if (close < 0) return null
                val rest = authority.substring(close + 1)
                when {
                    rest.isEmpty() -> authority.substring(1, close) to null
                    rest.startsWith(":") -> authority.substring(1, close) to rest.substring(1)
                    else -> return null
                }
            } else {
                if (authority.count { it == ':' } > 1) return null
                if (':' in authority) authority.substringBefore(':') to authority.substringAfter(':') else authority to null
            }
            if (host.isEmpty() || !host.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in ".-:" }) return null
            if (':' in host && !authority.startsWith("[")) return null
            if (path.contains("..") || !path.all { it.isLetterOrDigit() || it in "/-._~" }) return null
            val port = when (portText) {
                null -> if (scheme == "https") 443 else 80
                else -> portText.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toIntOrNull()?.takeIf { it in 1..65535 }
                    ?: return null
            }
            return NightscoutAddress(scheme, host.lowercase(), port, path)
        }
    }
}

/** One request to Nightscout. [toString] hides the headers (the hashed secret) and the body. */
class NsRequest(
    val method: String,
    val address: NightscoutAddress,
    val pathAndQuery: String,
    val headers: List<Pair<String, String>>,
    val body: String?,
) {
    override fun toString(): String = "NsRequest($method ${address.scheme}://${address.host}:${address.port})"
}

fun interface NightscoutTransport {
    fun send(request: NsRequest): NsExchange
}

/** Builds the requests of the writes; the platform transport sends them and returns what happened. */
object NightscoutRequests {
    private fun json(secret: String) = NightscoutContract.authHeaders(secret) + ("Content-Type" to "application/json")

    fun postTreatment(address: NightscoutAddress, secret: String, body: String) =
        NsRequest("POST", address, NightscoutContract.TREATMENTS, json(secret), body)

    fun deleteTreatment(address: NightscoutAddress, secret: String, remoteId: String) =
        NsRequest("DELETE", address, NightscoutContract.deletePath(remoteId), NightscoutContract.authHeaders(secret), null)

    fun status(address: NightscoutAddress, secret: String) =
        NsRequest("GET", address, NightscoutContract.STATUS, NightscoutContract.authHeaders(secret), null)

    fun checkEntries(address: NightscoutAddress, secret: String, batch: List<GlucoseReading>) =
        NsRequest("GET", address, GlucoseUpload.checkPath(batch), NightscoutContract.authHeaders(secret), null)

    fun postEntries(address: NightscoutAddress, secret: String, body: String) =
        NsRequest("POST", address, NightscoutContract.ENTRIES, json(secret), body)
}

/** What «Probar conexión» says: the real result, never collapsed into «sin conexión». */
sealed interface ConnectionCheck {
    data object Reachable : ConnectionCheck
    data class Failed(val code: String, val detail: String?) : ConnectionCheck

    companion object {
        fun of(exchange: NsExchange): ConnectionCheck = when (exchange) {
            is NsExchange.Answered -> when (exchange.status) {
                in 200..299 -> Reachable
                401, 403 -> Failed(ExternalSyncCodes.NS_UNAUTHORIZED, exchange.status.toString())
                in 500..599 -> Failed(ExternalSyncCodes.NS_SERVER_ERROR, exchange.status.toString())
                else -> Failed(ExternalSyncCodes.NS_HTTP_STATUS, exchange.status.toString())
            }
            NsExchange.TimedOut -> Failed(ExternalSyncCodes.NS_TIMEOUT, null)
            is NsExchange.Unreachable -> Failed(ExternalSyncCodes.NS_UNREACHABLE, exchange.cause)
            is NsExchange.Refused -> Failed(exchange.code, null)
        }
    }
}

/**
 * The glucose upload to Nightscout (ADR 0092). Every stored Dexcom reading measured since the switch was turned on and
 * not yet confirmed is sent, oldest first, in one array per pass; a reading counts as uploaded only after a 2xx. As
 * bolus_ai's `upload_sgv`, Nightscout is first asked which of them it already holds (same `date` and `sgv`), so a
 * retry after a lost answer never posts a reading twice.
 */
object GlucoseUpload {
    /** Technical bound of the backfill: readings older than this are not uploaded (declared in ADR 0092). */
    const val BACKFILL_MS = 48 * 3_600_000L

    /** Readings per POST; a day of readings every five minutes. Technical. */
    const val BATCH_MAX = 288

    /** The margin of bolus_ai's duplicate check, ±2 s around the readings. */
    const val CHECK_MARGIN_MS = 2_000L

    /**
     * The readings to upload now, oldest first: measured since [activationEpochMs] and inside the backfill bound, not
     * yet [uploaded], in 1..400 mg/dL as the producer states them. Two readings with the same instant and different
     * values are both held back: which one is right is unknown.
     */
    fun pending(nowEpochMs: Long, activationEpochMs: Long, readings: List<GlucoseReading>, uploaded: Set<Long>):
        List<GlucoseReading> {
        val from = maxOf(activationEpochMs, nowEpochMs - BACKFILL_MS)
        val byInstant = readings.filter { it.measuredAtEpochMs in from..nowEpochMs }.groupBy { it.measuredAtEpochMs }
        return byInstant.values.mapNotNull { same -> same.distinct().singleOrNull() }
            .filter { it.mgDl in ExternalSyncLimits.DEXCOM_GLUCOSE_RANGE && it.measuredAtEpochMs !in uploaded }
            .sortedBy { it.measuredAtEpochMs }
    }

    /** The first batch of [pending]. */
    fun batch(pending: List<GlucoseReading>): List<GlucoseReading> = pending.take(BATCH_MAX)

    /** bolus_ai's `get_sgv_range` query: `find[date][$gte]`, `find[date][$lte]` in epoch ms and `count`, URL-encoded. */
    fun checkPath(batch: List<GlucoseReading>): String {
        val from = batch.minOf { it.measuredAtEpochMs } - CHECK_MARGIN_MS
        val to = batch.maxOf { it.measuredAtEpochMs } + CHECK_MARGIN_MS
        return "${NightscoutContract.ENTRIES_SGV}?find%5Bdate%5D%5B%24gte%5D=$from&find%5Bdate%5D%5B%24lte%5D=$to" +
            "&count=${batch.size + BATCH_MAX}"
    }

    /** The (date, sgv) pairs Nightscout says it holds; null when the answer is not a JSON array. */
    fun present(answer: String): Set<Pair<Long, Int>>? {
        val value = try {
            Json.parse(answer.ifBlank { "[]" })
        } catch (_: JsonSyntaxException) {
            return null
        }
        val items = (value as? JsonArray)?.items ?: return null
        return items.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val date = (obj["date"] as? JsonNumber)?.text?.toLongOrNull() ?: return@mapNotNull null
            val sgv = (obj["sgv"] as? JsonNumber)?.text?.toIntOrNull() ?: return@mapNotNull null
            date to sgv
        }.toSet()
    }

    /**
     * The entries array, in bolus_ai's shape: `type`, `sgv` (mg/dL), `date` (ms), `dateString` (UTC), `device`, and
     * `direction` only for a reading whose arrow is known ([directionOf]); a reading without one carries none.
     */
    fun body(batch: List<GlucoseReading>, directionOf: (GlucoseReading) -> String?): String = Json.write(JsonArray(batch.map { reading ->
        val members = linkedMapOf<String, JsonValue>(
            "type" to JsonString("sgv"),
            "sgv" to JsonNumber(reading.mgDl.toString()),
            "date" to JsonNumber(reading.measuredAtEpochMs.toString()),
            "dateString" to JsonString(IsoInstant.format(reading.measuredAtEpochMs).replace(".000Z", "Z")),
        )
        directionOf(reading)?.let { members["direction"] = JsonString(it) }
        members["device"] = JsonString(NightscoutContract.SGV_DEVICE)
        JsonObject(members)
    }))

    /** Nightscout's names of the seven Dexcom arrows (bolus_ai's `DEXCOM_TO_NIGHTSCOUT_TREND`); null for any other. */
    fun direction(trendName: String?): String? = when (trendName) {
        "DOUBLE_UP" -> "DoubleUp"
        "SINGLE_UP" -> "SingleUp"
        "FORTY_FIVE_UP" -> "FortyFiveUp"
        "FLAT" -> "Flat"
        "FORTY_FIVE_DOWN" -> "FortyFiveDown"
        "SINGLE_DOWN" -> "SingleDown"
        "DOUBLE_DOWN" -> "DoubleDown"
        else -> null
    }
}

/** Outcome of one glucose pass, for the technical log and Diagnóstico. */
sealed interface GlucosePass {
    data object Off : GlucosePass
    data object NothingPending : GlucosePass

    /** [uploaded] readings confirmed now (sent, or already held by Nightscout); [pending] still waiting after the pass. */
    data class Done(val uploaded: List<GlucoseReading>, val pending: Int) : GlucosePass

    /** [confirmed] readings Nightscout already held are uploaded even when the post of the others failed. */
    data class Failed(val code: String, val detail: String?, val pending: Int, val oldestPendingEpochMs: Long?,
                      val confirmed: List<GlucoseReading> = emptyList()) : GlucosePass
}

/**
 * One glucose pass with an injected transport: check, then post what Nightscout does not hold. Records nothing
 * itself; the caller stores [GlucosePass.Done.uploaded].
 */
object GlucoseUploader {
    fun run(nowEpochMs: Long, activationEpochMs: Long?, address: NightscoutAddress?, secret: String?, glucose: GlucoseRead,
            uploaded: Set<Long>, directionOf: (GlucoseReading) -> String?, transport: NightscoutTransport): GlucosePass {
        if (activationEpochMs == null) return GlucosePass.Off
        val readings = when (glucose) {
            is GlucoseRead.Unavailable -> return GlucosePass.Failed(ExternalSyncCodes.DEXCOM_GLUCOSE_UNREADABLE, glucose.code, 0, null)
            is GlucoseRead.Available -> glucose.readings
        }
        val pending = GlucoseUpload.pending(nowEpochMs, activationEpochMs, readings, uploaded)
        if (pending.isEmpty()) return GlucosePass.NothingPending
        fun failed(code: String, detail: String?) = GlucosePass.Failed(code, detail, pending.size, pending.first().measuredAtEpochMs)
        if (address == null || secret == null) return failed(ExternalSyncCodes.NS_NOT_CONFIGURED, null)
        val batch = GlucoseUpload.batch(pending)
        val check = transport.send(NightscoutRequests.checkEntries(address, secret, batch))
        val held = when (val outcome = ConnectionCheck.of(check)) {
            is ConnectionCheck.Failed -> return failed(outcome.code, outcome.detail)
            ConnectionCheck.Reachable -> GlucoseUpload.present((check as NsExchange.Answered).body)
                ?: return failed(ExternalSyncCodes.NS_BAD_ANSWER, null)
        }
        val already = batch.filter { (it.measuredAtEpochMs to it.mgDl) in held }
        val toSend = batch - already.toSet()
        if (toSend.isEmpty()) return GlucosePass.Done(already, pending.size - already.size)
        val posted = transport.send(NightscoutRequests.postEntries(address, secret, GlucoseUpload.body(toSend, directionOf)))
        return when (val outcome = ConnectionCheck.of(posted)) {
            ConnectionCheck.Reachable -> GlucosePass.Done(already + toSend, pending.size - batch.size)
            is ConnectionCheck.Failed -> GlucosePass.Failed(outcome.code, outcome.detail, pending.size - already.size,
                toSend.first().measuredAtEpochMs, already)
        }
    }
}

/**
 * HTTP/1.1 over a plain connection, for a Nightscout of the local network only (ADR 0092, as ADR 0062): the platform
 * client refuses cleartext by the app's configuration, which stays closed for everything else.
 */
object NsHttp11 {
    fun encode(request: NsRequest): ByteArray {
        val body = request.body?.encodeToByteArray()
        val address = request.address
        val head = buildString {
            append(request.method).append(' ').append(address.target(request.pathAndQuery)).append(" HTTP/1.1\r\n")
            append("Host: ").append(if (':' in address.host) "[${address.host}]" else address.host).append(':')
                .append(address.port).append("\r\n")
            request.headers.forEach { (name, value) ->
                require(name.none { it == '\r' || it == '\n' || it == ':' } && value.none { it == '\r' || it == '\n' }) {
                    "nightscout.http.header_invalid"
                }
                append(name).append(": ").append(value).append("\r\n")
            }
            if (body != null) append("Content-Length: ").append(body.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }
        return head.encodeToByteArray() + (body ?: ByteArray(0))
    }
}
