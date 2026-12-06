package org.bolusai.next.externalsync

import org.bolusai.externalsync.ExternalSyncCodes
import org.bolusai.externalsync.NightscoutTransport
import org.bolusai.externalsync.NsExchange
import org.bolusai.externalsync.NsHttp11
import org.bolusai.externalsync.NsRequest
import org.bolusai.mealphoto.Http11
import org.bolusai.mealphoto.LocalNetwork
import org.bolusai.mealphoto.PhotoExchange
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
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory

/**
 * The only class of the external writes that opens connections (ADR 0092); with the MyFitnessPal session and the photo
 * transport, the only ones in the app (`scripts/verify.ps1`). It sends one request and returns what happened; it never
 * logs a request, a header or an answer, never follows a redirect and never retries (the outbox decides).
 *
 * - HTTPS goes to the address the user saved. The app's network configuration trusts no authority by default (ADR
 *   0032), so this connection, and only this one, carries its own trust: the authorities the system ships ("system:"
 *   aliases of `AndroidCAStore`), never those a user or an app added. The platform's hostname verification is left as
 *   it is; no certificate error is ever overridden.
 * - Plain HTTP goes only to a server of the local network, after every address its name resolves to is checked to be
 *   local ([LocalNetwork]), over a socket to a checked address, as the photo transport does (ADR 0062).
 */
internal class AndroidNightscoutTransport : NightscoutTransport {
    override fun send(request: NsRequest): NsExchange {
        if (ExternalSyncGuard.active) return NsExchange.Refused(ExternalSyncCodes.UNAVAILABLE_IN_INSTRUMENTATION)
        return try {
            when (request.address.scheme) {
                "https" -> https(request)
                "http" -> local(request)
                else -> NsExchange.Refused(ExternalSyncCodes.NS_URL_INVALID)
            }
        } catch (_: SocketTimeoutException) {
            NsExchange.TimedOut
        } catch (_: UnknownHostException) {
            NsExchange.Unreachable("dns")
        } catch (_: ConnectException) {
            NsExchange.Unreachable("connection_refused")
        } catch (_: SSLException) {
            NsExchange.Unreachable("tls")
        } catch (_: IOException) {
            NsExchange.Unreachable("io")
        } catch (_: GeneralSecurityException) {
            NsExchange.Unreachable("trust_store")
        } catch (_: SecurityException) {
            NsExchange.Unreachable("permission")
        } catch (_: IllegalArgumentException) {
            NsExchange.Refused(ExternalSyncCodes.NS_URL_INVALID)
        }
    }

    private fun https(request: NsRequest): NsExchange {
        val address = request.address
        val connection = URL("https", address.host, address.port, address.target(request.pathAndQuery))
            .openConnection() as HttpsURLConnection
        try {
            connection.sslSocketFactory = systemAuthorities()
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.requestMethod = request.method
            request.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            val body = request.body?.toByteArray(Charsets.UTF_8)
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            val stream = (if (status >= HttpURLConnection.HTTP_BAD_REQUEST) connection.errorStream else connection.inputStream)
                ?: return NsExchange.Answered(status, "")
            val bytes = stream.use { read(it) } ?: return NsExchange.Unreachable("too_large")
            return NsExchange.Answered(status, bytes.toString(Charsets.UTF_8))
        } finally {
            connection.disconnect()
        }
    }

    private fun local(request: NsRequest): NsExchange {
        val addresses = InetAddress.getAllByName(request.address.host)
        if (addresses.isEmpty() || addresses.any { !LocalNetwork.isLocal(it.address) }) {
            return NsExchange.Refused(ADDRESS_NOT_LOCAL)
        }
        Socket().use { socket ->
            socket.connect(InetSocketAddress(addresses.first(), request.address.port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = READ_TIMEOUT_MS
            socket.getOutputStream().apply { write(NsHttp11.encode(request)); flush() }
            val bytes = read(socket.getInputStream()) ?: return NsExchange.Unreachable("too_large")
            return when (val answer = Http11.decode(bytes)) {
                is PhotoExchange.Answered -> NsExchange.Answered(answer.status, answer.body)
                is PhotoExchange.Unreachable -> NsExchange.Unreachable(answer.cause)
                PhotoExchange.TimedOut -> NsExchange.TimedOut
                is PhotoExchange.Refused -> NsExchange.Unreachable("http.refused")
            }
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

    internal companion object {
        const val ADDRESS_NOT_LOCAL = "external_sync.nightscout.address_not_local"
        /**
         * Technical limits of one request, those of bolus_ai's companion client (8 s and 12 s, `DexcomBolusEventClient.kt`,
         * e48c4ab8). A pass started by a Dexcom reading runs inside the receiver's window: with a server that does not
         * answer, the pass stops at its first failure, well inside that window.
         */
        const val CONNECT_TIMEOUT_MS = 8_000
        const val READ_TIMEOUT_MS = 12_000
        const val BUFFER = 16 * 1024
        private const val SYSTEM_ALIAS = "system:"

        @Volatile private var factory: SSLSocketFactory? = null

        /** The system's own authorities only, built once per process; user-added ones are left out. */
        private fun systemAuthorities(): SSLSocketFactory = factory ?: synchronized(this) {
            factory ?: run {
                val installed = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
                val system = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }
                installed.aliases().toList().filter { it.startsWith(SYSTEM_ALIAS) }.forEach { alias ->
                    val certificate: Certificate = installed.getCertificate(alias) ?: return@forEach
                    system.setCertificateEntry(alias, certificate)
                }
                if (system.size() == 0) throw java.security.KeyStoreException("external_sync.nightscout.no_system_authorities")
                val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(system) }
                SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }.socketFactory.also { factory = it }
            }
        }
    }
}
