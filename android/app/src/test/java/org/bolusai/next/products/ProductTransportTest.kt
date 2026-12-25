package org.bolusai.next.products

import org.bolusai.products.CodeRead
import org.bolusai.products.ProductCauses
import org.bolusai.products.ProductCodes
import org.bolusai.products.ProductEndpoint
import org.bolusai.products.ProductExchange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.xml.parsers.DocumentBuilderFactory

/** ADR 0117: what the only connection of the barcode sends and accepts, with a synthetic connection. No network. */
class ProductTransportTest {
    private class Connection(url: URL, private val status: Int, private val body: ByteArray, private val failure: IOException? = null) :
        HttpURLConnection(url) {
        val sent = mutableMapOf<String, String>()
        var closed = false
        override fun setRequestProperty(key: String, value: String) { sent[key] = value }
        override fun getResponseCode(): Int { failure?.let { throw it }; return status }
        override fun getInputStream(): InputStream = ByteArrayInputStream(body)
        override fun getErrorStream(): InputStream = ByteArrayInputStream(body)
        override fun connect() = Unit
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
    }

    private val code = (ProductCodes.typed("3017620422003") as CodeRead.Valid).code
    private lateinit var last: Connection

    private fun get(status: Int = 200, body: ByteArray = "{}".toByteArray(), failure: IOException? = null): ProductExchange =
        ProductHttpTransport("0.1.0-dev", open = { url -> Connection(url, status, body, failure).also { last = it } }).get(code)

    @Test fun oneGetToOneHostWithTheCodeAndAGenericAgent() {
        assertEquals(ProductExchange.Answered(200, "{}"), get())
        assertEquals("https", last.url.protocol)
        assertEquals("world.openfoodfacts.org", last.url.host)
        assertEquals(ProductEndpoint.path(code), last.url.file)
        assertEquals("GET", last.requestMethod)
        assertFalse(last.instanceFollowRedirects)
        assertFalse(last.useCaches)
        assertEquals(mapOf("User-Agent" to "BolusAINext/0.1.0-dev", "Accept" to "application/json"), last.sent)
        assertTrue(last.connectTimeout > 0 && last.readTimeout > 0)
        assertTrue(last.closed)
    }

    @Test fun anErrorOrARedirectIsReturnedAndNeverFollowed() {
        assertEquals(ProductExchange.Answered(302, "x"), get(302, "x".toByteArray()))
        assertEquals(ProductExchange.Answered(503, "x"), get(503, "x".toByteArray()))
    }

    @Test fun anAnswerThatIsTooLargeIsDropped() {
        val limit = ProductHttpTransport.MAX_RESPONSE_BYTES
        assertTrue(get(body = ByteArray(limit) { 32 }) is ProductExchange.Answered)
        assertEquals(ProductExchange.Failed(ProductCauses.TOO_LARGE), get(body = ByteArray(limit + 1) { 32 }))
        assertTrue(last.closed)
    }

    @Test fun everyFailureOfTheConnectionHasItsCause() {
        mapOf(SocketTimeoutException() to ProductCauses.TIMED_OUT, UnknownHostException() to ProductCauses.OFFLINE,
            NoRouteToHostException() to ProductCauses.OFFLINE, ConnectException() to ProductCauses.CONNECTION_FAILED,
            IOException() to ProductCauses.CONNECTION_FAILED).forEach { (failure, cause) ->
            assertEquals(ProductExchange.Failed(cause), get(failure = failure))
            assertTrue(last.closed)
        }
    }
}

/** ADR 0117: the system trusts certificates for exactly the host the transport reaches. */
class ProductNetworkSecurityConfigTest {
    private val root: Element = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(File("src/main/res/xml/network_security_config.xml")).documentElement

    private fun Element.elements(): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>()

    @Test fun theHostIsAloneWithoutSubdomainsCleartextOrUserAuthorities() {
        val product = root.elements().single { config -> config.elements().any { it.textContent == ProductEndpoint.HOST } }
        assertEquals("false", product.getAttribute("cleartextTrafficPermitted"))
        assertEquals(listOf("domain", "trust-anchors"), product.elements().map { it.tagName })
        assertEquals("false", product.elements().first().getAttribute("includeSubdomains"))
        val certificates = product.elements().last().elements().single()
        assertEquals("system", certificates.getAttribute("src"))
        assertEquals(1, certificates.attributes.length)
    }
}
