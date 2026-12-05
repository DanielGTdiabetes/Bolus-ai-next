package org.bolusai.next.mealphoto

import org.bolusai.mealphoto.EstimateFailure
import org.bolusai.mealphoto.Http11
import org.bolusai.mealphoto.LocalNetwork
import org.bolusai.mealphoto.PhotoExchange
import org.bolusai.mealphoto.PhotoRequest
import org.bolusai.mealphoto.PhotoTransport
import org.bolusai.mealphoto.ProviderEndpoints
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

/**
 * Process barrier of the photo estimate (ADR 0062): the instrumentation runner activates it, so no test reaches a
 * provider, the network or the installed app's keys, whatever a test forgets to inject.
 */
internal object MealPhotoGuard {
    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() { active = true }
}

/**
 * The only class of the photo estimate that opens connections (ADR 0062); with the MyFitnessPal session, the only
 * ones in the app (`scripts/verify.ps1`). It sends one request and returns what happened; it never logs a request,
 * a header or an answer, and never retries (the user decides).
 *
 * - HTTPS goes only to the two fixed provider hosts, through the platform client, so the network security
 *   configuration (which trusts the system authorities for these hosts alone) applies to it.
 * - Plain HTTP goes only to a compatible server the user declared, and only after every address its name resolves to
 *   is checked to be in the local network ([LocalNetwork]); the socket connects to a checked address. The platform
 *   client refuses cleartext by the app's configuration, which stays closed for everything else.
 */
internal class AndroidPhotoTransport : PhotoTransport {
    override fun send(request: PhotoRequest): PhotoExchange {
        if (MealPhotoGuard.active) return PhotoExchange.Refused(EstimateFailure.UNREACHABLE)
        return try {
            when (request.url.scheme) {
                "https" -> https(request)
                "http" -> local(request)
                else -> PhotoExchange.Unreachable("scheme")
            }
        } catch (_: SocketTimeoutException) {
            PhotoExchange.TimedOut
        } catch (_: UnknownHostException) {
            PhotoExchange.Unreachable("dns")
        } catch (_: ConnectException) {
            PhotoExchange.Unreachable("connection_refused")
        } catch (_: SSLException) {
            PhotoExchange.Unreachable("tls")
        } catch (_: IOException) {
            PhotoExchange.Unreachable("io")
        } catch (_: SecurityException) {
            PhotoExchange.Unreachable("permission")
        }
    }

    private fun https(request: PhotoRequest): PhotoExchange {
        val url = request.url
        if (url.host !in ProviderEndpoints.httpsHosts || url.port != HTTPS_PORT) return PhotoExchange.Unreachable("host_not_allowed")
        val connection = URL("https", url.host, url.port, url.path).openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.requestMethod = "POST"
            connection.doOutput = true
            request.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            val body = request.body.toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            val stream = (if (status >= HttpURLConnection.HTTP_BAD_REQUEST) connection.errorStream else connection.inputStream)
                ?: return PhotoExchange.Answered(status, "")
            val bytes = stream.use { read(it) } ?: return PhotoExchange.Unreachable("too_large")
            return PhotoExchange.Answered(status, bytes.toString(Charsets.UTF_8))
        } finally {
            connection.disconnect()
        }
    }

    private fun local(request: PhotoRequest): PhotoExchange {
        val addresses = InetAddress.getAllByName(request.url.host)
        if (addresses.isEmpty() || addresses.any { !LocalNetwork.isLocal(it.address) }) {
            return PhotoExchange.Refused(EstimateFailure.ADDRESS_NOT_LOCAL)
        }
        Socket().use { socket ->
            socket.connect(InetSocketAddress(addresses.first(), request.url.port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = READ_TIMEOUT_MS
            socket.getOutputStream().apply { write(Http11.encode(request)); flush() }
            return Http11.decode(read(socket.getInputStream()) ?: return PhotoExchange.Unreachable("too_large"))
        }
    }

    /** Reads up to [Http11.MAX_RESPONSE_BYTES]; `null` when the answer is larger. */
    private fun read(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return out.toByteArray()
            out.write(buffer, 0, count)
            if (out.size() > Http11.MAX_RESPONSE_BYTES) return null
        }
    }

    private companion object {
        const val HTTPS_PORT = 443
        /** Technical limits. A model thinking about a photo can take a while to answer; connecting cannot. */
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 180_000
        const val BUFFER = 16 * 1024
    }
}
