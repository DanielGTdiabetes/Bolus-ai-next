package org.bolusai.next.products

import org.bolusai.products.ProductCauses
import org.bolusai.products.ProductCode
import org.bolusai.products.ProductEndpoint
import org.bolusai.products.ProductExchange
import org.bolusai.products.ProductTransport
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection

/**
 * Process barrier of the barcode (ADR 0117): the instrumentation runner activates it, so no test asks Open Food Facts
 * nor opens the products saved by the installed app.
 */
internal object ProductGuard {
    const val REAL_DATABASE_DENIED = "product.real_database_denied_in_instrumentation"

    @Volatile var active: Boolean = false
        private set

    fun activateForInstrumentation() { active = true }
}

/**
 * The only class of the barcode that opens a connection (ADR 0117): one GET to one host over HTTPS, with the code in
 * the path and a generic agent. It follows no redirect, keeps no cookie or cache, never logs and never retries.
 */
internal class ProductHttpTransport(
    private val version: String,
    /** Test seam for the JVM; production opens the platform client. */
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpsURLConnection },
) : ProductTransport {
    override fun get(code: ProductCode): ProductExchange {
        if (ProductGuard.active) return ProductExchange.Failed(ProductCauses.CONNECTION_FAILED)
        return try {
            request(code)
        } catch (_: SocketTimeoutException) {
            ProductExchange.Failed(ProductCauses.TIMED_OUT)
        } catch (_: UnknownHostException) {
            ProductExchange.Failed(ProductCauses.OFFLINE)
        } catch (_: NoRouteToHostException) {
            ProductExchange.Failed(ProductCauses.OFFLINE)
        } catch (_: ConnectException) {
            ProductExchange.Failed(ProductCauses.CONNECTION_FAILED)
        } catch (_: IOException) {
            ProductExchange.Failed(ProductCauses.CONNECTION_FAILED)
        } catch (_: SecurityException) {
            ProductExchange.Failed(ProductCauses.CONNECTION_FAILED)
        }
    }

    private fun request(code: ProductCode): ProductExchange {
        val connection = open(URL("https", ProductEndpoint.HOST, ProductEndpoint.path(code)))
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.requestMethod = "GET"
            connection.setRequestProperty("User-Agent", ProductEndpoint.userAgent(version))
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            val stream = (if (status >= HttpURLConnection.HTTP_BAD_REQUEST) connection.errorStream else connection.inputStream)
                ?: return ProductExchange.Answered(status, "")
            val bytes = stream.use(::read) ?: return ProductExchange.Failed(ProductCauses.TOO_LARGE)
            return ProductExchange.Answered(status, bytes.toString(Charsets.UTF_8))
        } finally {
            connection.disconnect()
        }
    }

    /** Null when the answer is larger than any product asked with a few fields, or too slow to end. */
    private fun read(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER)
        val limit = System.nanoTime() + TOTAL_TIMEOUT_NS
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return out.toByteArray()
            out.write(buffer, 0, count)
            if (out.size() > MAX_RESPONSE_BYTES) return null
            if (System.nanoTime() > limit) throw SocketTimeoutException()
        }
    }

    internal companion object {
        /** Technical limits. */
        const val MAX_RESPONSE_BYTES = 256 * 1024
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 15_000
        private const val TOTAL_TIMEOUT_NS = 30_000_000_000L
        private const val BUFFER = 8 * 1024
    }
}
