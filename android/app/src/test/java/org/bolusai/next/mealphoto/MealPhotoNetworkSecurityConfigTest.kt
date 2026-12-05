package org.bolusai.next.mealphoto

import org.bolusai.mealphoto.ProviderEndpoints
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * ADR 0062: the system trusts certificates for exactly the two provider hosts the photo transport may reach, without
 * subdomains, cleartext or user authorities; the MyFitnessPal configuration is checked by its own test.
 */
class MealPhotoNetworkSecurityConfigTest {
    private val root: Element = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(File("src/main/res/xml/network_security_config.xml")).documentElement

    private fun Element.elements(): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>()

    private val photo get() = root.elements().single { config ->
        config.tagName == "domain-config" &&
            config.elements().any { it.tagName == "domain" && it.textContent == ProviderEndpoints.ANTHROPIC_HOST }
    }

    @Test fun theProviderHostsAreExactlyThoseOfTheTransportWithoutSubdomains() {
        val domains = photo.elements().filter { it.tagName == "domain" }
            .associate { it.textContent to it.getAttribute("includeSubdomains") }
        assertEquals(ProviderEndpoints.httpsHosts.associateWith { "false" }, domains)
    }

    @Test fun theyTrustOnlyTheSystemAuthoritiesAndNeverCleartext() {
        assertEquals("false", photo.getAttribute("cleartextTrafficPermitted"))
        assertEquals(listOf("domain", "domain", "trust-anchors"), photo.elements().map { it.tagName })
        val certificates = photo.elements().single { it.tagName == "trust-anchors" }.elements().single()
        assertEquals("certificates", certificates.tagName)
        assertEquals("system", certificates.getAttribute("src"))
        assertEquals(1, certificates.attributes.length)
    }
}
