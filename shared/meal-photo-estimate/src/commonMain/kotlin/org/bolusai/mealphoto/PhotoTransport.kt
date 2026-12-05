package org.bolusai.mealphoto

/**
 * The network as the adapters see it (ADR 0062). The platform supplies it; the adapters build the request and read
 * the answer, so every adapter is tested with synthetic answers and no test reaches a provider.
 *
 * [headers] can hold the API key: an implementation never logs a request, and [toString] hides the headers and body.
 */
class PhotoRequest(
    val url: ProviderUrl,
    val headers: List<Pair<String, String>>,
    val body: String,
) {
    override fun toString(): String = "PhotoRequest(${url.scheme}://${url.host}:${url.port}${url.path})"
}

sealed interface PhotoExchange {
    /** The provider answered. [body] is the text of the answer, whatever the status. */
    data class Answered(val status: Int, val body: String) : PhotoExchange

    /** Connecting or waiting for the answer took longer than the platform's limit. */
    data object TimedOut : PhotoExchange

    /**
     * No answer: no route, name not resolved, connection refused, TLS refused (including a host the system does not
     * trust) or the connection was cut. [cause] is a short stable code of the platform, never an exception message.
     */
    data class Unreachable(val cause: String) : PhotoExchange

    /** The platform refused to send it: the address is not in the local network, or a test barrier is active. */
    data class Refused(val failure: EstimateFailure) : PhotoExchange
}

fun interface PhotoTransport {
    fun send(request: PhotoRequest): PhotoExchange
}

/**
 * A parsed provider address. Only what the adapters need: http or https, host, port and path. User info, query and
 * fragment are not accepted, so nothing can hide in them.
 */
data class ProviderUrl(val scheme: String, val host: String, val port: Int, val path: String) {
    val text: String get() = "$scheme://${if (':' in host) "[$host]" else host}:$port$path"

    /** The same server with [suffix] appended to the path, for an endpoint below a base address. */
    fun resolve(suffix: String): ProviderUrl = copy(path = path.trimEnd('/') + suffix)

    companion object {
        /** `null` for anything that is not a plain `http` or `https` address with a host. */
        fun parse(text: String): ProviderUrl? {
            val trimmed = text.trim()
            val match = Regex("^(https?)://([^/?#@\\s]+)(/[^?#\\s]*)?$", RegexOption.IGNORE_CASE).matchEntire(trimmed)
                ?: return null
            val scheme = match.groupValues[1].lowercase()
            val authority = match.groupValues[2]
            val path = match.groupValues[3].ifEmpty { "/" }
            // [host] is null when the authority has no explicit port; an empty port after ':' is invalid.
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
                if (':' in authority) authority.substringBefore(':') to authority.substringAfter(':')
                else authority to null
            }
            if (host.isEmpty() || !host.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in ".-:" }) return null
            if (':' in host && !authority.startsWith("[")) return null
            val port = when (portText) {
                null -> if (scheme == "https") 443 else 80
                else -> portText.takeIf { it.all(Char::isDigit) }?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            }
            return ProviderUrl(scheme, host.lowercase(), port, path)
        }
    }
}

/**
 * Fixed endpoints of the two cloud providers. These two hosts and the ones of the MyFitnessPal link are the only
 * hosts the app's network security configuration trusts; `scripts/verify.ps1` reads them from this file.
 */
object ProviderEndpoints {
    const val ANTHROPIC_HOST = "api.anthropic.com"
    const val OPENAI_HOST = "api.openai.com"
    val ANTHROPIC_MESSAGES = ProviderUrl("https", ANTHROPIC_HOST, 443, "/v1/messages")
    val OPENAI_CHAT = ProviderUrl("https", OPENAI_HOST, 443, "/v1/chat/completions")

    /** Hosts an HTTPS request may go to. A compatible server is never reached over HTTPS (ADR 0062). */
    val httpsHosts: Set<String> = setOf(ANTHROPIC_HOST, OPENAI_HOST)
}

/**
 * Which addresses count as the local network for the OpenAI-compatible adapter (ADR 0062): loopback, the private
 * IPv4 ranges of RFC 1918, IPv4 and IPv6 link-local and IPv6 unique local addresses. The platform checks every
 * address the name resolves to and connects only to a checked one, so a public name cannot carry the photo out over
 * plain HTTP.
 */
object LocalNetwork {
    fun isLocal(address: ByteArray): Boolean = when (address.size) {
        4 -> {
            val a = address[0].toInt() and 0xff
            val b = address[1].toInt() and 0xff
            a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)
        }
        16 -> {
            val first = address[0].toInt() and 0xff
            val second = address[1].toInt() and 0xff
            val loopback = address.take(15).all { it.toInt() == 0 } && address[15].toInt() == 1
            val mappedV4 = address.take(10).all { it.toInt() == 0 } &&
                (address[10].toInt() and 0xff) == 0xff && (address[11].toInt() and 0xff) == 0xff
            loopback || (first and 0xfe) == 0xfc || (first == 0xfe && (second and 0xc0) == 0x80) ||
                (mappedV4 && isLocal(address.copyOfRange(12, 16)))
        }
        else -> false
    }
}

/**
 * HTTP/1.1 over a plain connection, for the compatible adapter on the local network only (ADR 0062). The platform's
 * HTTP client refuses cleartext by the app's network security configuration, which stays closed for everything else;
 * this codec lets the platform write the request and read the answer over a connection it opened to a checked address.
 */
object Http11 {
    /** Largest answer read; a technical bound, far above any estimate. */
    const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024

    fun encode(request: PhotoRequest): ByteArray {
        val body = request.body.encodeToByteArray()
        val url = request.url
        val head = buildString {
            append("POST ").append(url.path).append(" HTTP/1.1\r\n")
            append("Host: ").append(if (':' in url.host) "[${url.host}]" else url.host).append(':').append(url.port).append("\r\n")
            request.headers.forEach { (name, value) ->
                require(name.none { it == '\r' || it == '\n' || it == ':' } && value.none { it == '\r' || it == '\n' }) {
                    "photo.http.header_invalid"
                }
                append(name).append(": ").append(value).append("\r\n")
            }
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }
        return head.encodeToByteArray() + body
    }

    /** Reads a complete answer: status line, headers, then a body by length, by chunks or up to the close. */
    fun decode(bytes: ByteArray): PhotoExchange {
        val headEnd = indexOf(bytes, "\r\n\r\n".encodeToByteArray())
        if (headEnd < 0) return PhotoExchange.Unreachable("http.incomplete_head")
        val lines = bytes.copyOfRange(0, headEnd).decodeToString().split("\r\n")
        val status = Regex("^HTTP/1\\.[01] ([0-9]{3})(?: .*)?$").matchEntire(lines.first())?.groupValues?.get(1)?.toInt()
            ?: return PhotoExchange.Unreachable("http.bad_status_line")
        val headers = lines.drop(1).mapNotNull { line ->
            val colon = line.indexOf(':')
            if (colon <= 0) null else line.substring(0, colon).trim().lowercase() to line.substring(colon + 1).trim()
        }
        val raw = bytes.copyOfRange(headEnd + 4, bytes.size)
        val chunked = headers.any { it.first == "transfer-encoding" && it.second.lowercase().contains("chunked") }
        val length = headers.lastOrNull { it.first == "content-length" }?.second
        val body = when {
            chunked -> dechunk(raw) ?: return PhotoExchange.Unreachable("http.bad_chunks")
            length != null -> {
                val size = length.toIntOrNull()?.takeIf { it >= 0 } ?: return PhotoExchange.Unreachable("http.bad_length")
                if (raw.size < size) return PhotoExchange.Unreachable("http.truncated_body")
                raw.copyOfRange(0, size)
            }
            else -> raw
        }
        return PhotoExchange.Answered(status, body.decodeToString())
    }

    private fun dechunk(raw: ByteArray): ByteArray? {
        val out = ArrayList<Byte>()
        var index = 0
        while (true) {
            val lineEnd = indexOf(raw, "\r\n".encodeToByteArray(), index)
            if (lineEnd < 0) return null
            val size = raw.copyOfRange(index, lineEnd).decodeToString().substringBefore(';').trim().toIntOrNull(16)
                ?: return null
            index = lineEnd + 2
            if (size == 0) return out.toByteArray()
            if (size < 0 || index + size + 2 > raw.size) return null
            for (i in index until index + size) out += raw[i]
            index += size + 2
        }
    }

    private fun indexOf(bytes: ByteArray, target: ByteArray, from: Int = 0): Int {
        outer@ for (i in from..bytes.size - target.size) {
            for (j in target.indices) if (bytes[i + j] != target[j]) continue@outer
            return i
        }
        return -1
    }
}
