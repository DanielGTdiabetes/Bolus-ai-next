package org.bolusai.externalsync

import org.bolusai.externalsync.Fx.MIN
import org.bolusai.externalsync.Fx.T0
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContractsTest {
    /** FIPS 180-4 test vectors (standards values, not Legacy ones). */
    @Test
    fun sha1MatchesTheStandardVectors() {
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", Sha1.hex("abc".encodeToByteArray()))
        assertEquals("da39a3ee5e6b4b0d3255bfef95601890afd80709", Sha1.hex(ByteArray(0)))
        assertEquals("84983e441c3bd26ebaae4aa1f95129e5e54670f1",
            Sha1.hex("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray()))
    }

    /** bolus_ai `_auth_headers`: the secret travels only as its SHA-1 hex in `API-SECRET`. */
    @Test
    fun theSecretTravelsOnlyHashed() {
        val headers = NightscoutContract.authHeaders("abc")
        assertEquals(listOf("API-SECRET" to "a9993e364706816aba3e25717850c26c9cd0d89d", "Accept" to "application/json"), headers)
        assertTrue(headers.none { it.second.contains("abc") && it.first == "API-SECRET" && it.second == "abc" })
        val request = NightscoutRequests.postTreatment(NightscoutAddress.parse("https://ns.example.test")!!, "abc", "[]")
        assertEquals("POST", request.method)
        assertEquals("/api/v1/treatments", request.pathAndQuery)
        assertTrue(("Content-Type" to "application/json") in request.headers)
        assertTrue(!request.toString().contains("a9993e") && !request.toString().contains("[]"))
    }

    @Test
    fun instantsAreUtcIsoWithMilliseconds() {
        assertEquals("2026-06-25T12:00:00.000Z", IsoInstant.format(T0))
        assertEquals("1970-01-01T00:00:00.000Z", IsoInstant.format(0))
        assertEquals("2024-02-29T23:59:59.999Z", IsoInstant.format(1_709_251_199_999L))
        assertEquals("1969-12-31T23:59:59.999Z", IsoInstant.format(-1))
    }

    @Test
    fun aDexcomNoteRoundTripsAndRefusesInvalidValues() {
        val note = DexcomNote(DexcomContract.ACTION_INSULIN, DexcomContract.FAST_ACTING, 3.25, null, T0, 123)
        assertEquals(note, DexcomNote.parse(note.canonical()))
        assertNull(DexcomNote.parse(note.copy(glucoseMgDl = 0).canonical()))
        assertNull(DexcomNote.parse(note.copy(insulinUnits = 0.0).canonical()))
        assertNull(DexcomNote.parse(DexcomNote(DexcomContract.ACTION_MEAL, null, null, 0, T0, 100).canonical()))
        assertNull(DexcomNote.parse("action=x"))
        assertEquals(DexcomNote(DexcomContract.ACTION_MEAL, null, null, 43, T0, 100),
            DexcomNote.parse("action=com.bolusai.ADD_MEAL_EVENT;carbs=43;timestamp=$T0;glucose=100"))
    }

    @Test
    fun unitsAreNeverZeroOrGuessed() {
        assertEquals(3.25, DecimalText.units("3.25"))
        assertNull(DecimalText.units("0"))
        assertNull(DecimalText.units("1,5"))
        assertNull(DecimalText.units(""))
    }

    @Test
    fun theRemoteIdIsReadFromAnArrayOrAnObject() {
        assertEquals("5f1", NightscoutContract.remoteId("[{\"_id\":\"5f1\"}]"))
        assertEquals("5f2", NightscoutContract.remoteId("{\"_id\":\"5f2\"}"))
        assertNull(NightscoutContract.remoteId(""))
        assertNull(NightscoutContract.remoteId("[{\"_id\":\"../x\"}]"))
        assertNull(NightscoutContract.remoteId("not json"))
    }

    @Test
    fun theAddressAcceptsOnlyAPlainHttpOrHttpsBase() {
        assertEquals(NightscoutAddress("https", "ns.example.test", 443, "/"), NightscoutAddress.parse(" https://NS.example.test "))
        assertEquals(NightscoutAddress("http", "nas.local", 1337, "/ns"), NightscoutAddress.parse("http://nas.local:1337/ns"))
        assertEquals("/ns/api/v1/status.json", NightscoutAddress.parse("http://nas.local:1337/ns/")!!.target(NightscoutContract.STATUS))
        listOf("ftp://x", "https://user@x", "https://x/?q=1", "https://x#a", "https://x:0", "https://x:", "x", "https://x/../y")
            .forEach { assertNull(NightscoutAddress.parse(it), it) }
        assertEquals("https://ns.example.test", NightscoutAddress.parse("https://ns.example.test/")!!.text)
    }

    @Test
    fun plainHttpForTheLocalNetworkEncodesEveryMethod() {
        val address = NightscoutAddress.parse("http://nas.local:1337")!!
        val get = String(NsHttp11.encode(NightscoutRequests.status(address, "abc")).map { it.toInt().toChar() }.toCharArray())
        assertTrue(get.startsWith("GET /api/v1/status.json HTTP/1.1\r\nHost: nas.local:1337\r\n"))
        assertTrue(!get.contains("Content-Length"))
        val post = String(NsHttp11.encode(NightscoutRequests.postTreatment(address, "abc", "[1]")).map { it.toInt().toChar() }.toCharArray())
        assertTrue(post.contains("Content-Length: 3\r\n") && post.endsWith("\r\n\r\n[1]"))
        assertFailsWith<IllegalArgumentException> {
            NsHttp11.encode(NsRequest("GET", address, "/", listOf("A" to "b\r\nX: y"), null))
        }
    }

    @Test
    fun theConnectionCheckSaysTheRealCause() {
        assertEquals(ConnectionCheck.Reachable, ConnectionCheck.of(NsExchange.Answered(200, "{}")))
        assertEquals(ConnectionCheck.Failed(ExternalSyncCodes.NS_UNAUTHORIZED, "401"), ConnectionCheck.of(NsExchange.Answered(401, "")))
        assertEquals(ConnectionCheck.Failed(ExternalSyncCodes.NS_UNREACHABLE, "tls"), ConnectionCheck.of(NsExchange.Unreachable("tls")))
        assertEquals(ConnectionCheck.Failed(ExternalSyncCodes.NS_TIMEOUT, null), ConnectionCheck.of(NsExchange.TimedOut))
    }

    @Test
    fun retriesWaitLongerEachTimeUpToAnHour() {
        assertEquals(T0 + MIN, ExternalSyncLimits.retryAt(T0, 1))
        assertEquals(T0 + 4 * MIN, ExternalSyncLimits.retryAt(T0, 3))
        assertEquals(T0 + 60 * MIN, ExternalSyncLimits.retryAt(T0, 30))
    }
}
