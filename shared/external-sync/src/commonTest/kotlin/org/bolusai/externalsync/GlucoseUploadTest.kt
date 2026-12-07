package org.bolusai.externalsync

import org.bolusai.externalsync.Fx.HOUR
import org.bolusai.externalsync.Fx.MIN
import org.bolusai.externalsync.Fx.T0
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GlucoseUploadTest {
    private val address = NightscoutAddress.parse("https://ns.example.test")!!
    private fun readings(count: Int, from: Long) = (0 until count).map { GlucoseReading(from + it * 5 * MIN, 100 + it) }
    private val noArrow: (GlucoseReading) -> String? = { null }

    @Test
    fun theBackfillIsEveryReadingSinceTheActivationOldestFirstAndBounded() {
        val all = readings(10, T0 - 30 * MIN).shuffled()
        val pending = GlucoseUpload.pending(T0 + 20 * MIN, T0, all, uploaded = setOf(T0 + 5 * MIN))
        assertEquals(listOf(T0, T0 + 10 * MIN, T0 + 15 * MIN), pending.map { it.measuredAtEpochMs })
        val old = GlucoseUpload.pending(T0 + 50 * HOUR, T0 - 100 * HOUR, listOf(GlucoseReading(T0, 100), GlucoseReading(T0 + 3 * HOUR, 110)), emptySet())
        assertEquals(listOf(T0 + 3 * HOUR), old.map { it.measuredAtEpochMs })
        assertEquals(GlucoseUpload.BATCH_MAX, GlucoseUpload.batch(readings(400, T0)).size)
    }

    @Test
    fun twoValuesAtTheSameInstantOrOutsideTheProducerRangeAreHeldBack() {
        val pending = GlucoseUpload.pending(T0 + HOUR, T0, listOf(GlucoseReading(T0, 100), GlucoseReading(T0, 101),
            GlucoseReading(T0 + MIN, 0), GlucoseReading(T0 + 2 * MIN, 120), GlucoseReading(T0 + 2 * MIN, 120)), emptySet())
        assertEquals(listOf(GlucoseReading(T0 + 2 * MIN, 120)), pending)
    }

    /** bolus_ai `upload_sgv` (e48c4ab): `type`, `sgv`, `date`, `dateString` and `device`; Next adds `direction` only when known. */
    @Test
    fun theEntriesHaveTheLegacyShapeAndADirectionOnlyWhenKnown() {
        val body = GlucoseUpload.body(listOf(GlucoseReading(T0, 120), GlucoseReading(T0 + 5 * MIN, 125))) {
            if (it.measuredAtEpochMs == T0 + 5 * MIN) GlucoseUpload.direction("FORTY_FIVE_UP") else null
        }
        assertEquals("[{\"type\":\"sgv\",\"sgv\":120,\"date\":$T0,\"dateString\":\"2026-06-25T12:00:00Z\"," +
            "\"device\":\"Dexcom G7 via Bolus AI\"},{\"type\":\"sgv\",\"sgv\":125,\"date\":${T0 + 5 * MIN}," +
            "\"dateString\":\"2026-06-25T12:05:00Z\",\"direction\":\"FortyFiveUp\",\"device\":\"Dexcom G7 via Bolus AI\"}]", body)
        assertEquals(null, GlucoseUpload.direction("NONE"))
        assertEquals("DoubleDown", GlucoseUpload.direction("DOUBLE_DOWN"))
    }

    @Test
    fun theDuplicateCheckIsLegacysQuery() {
        assertEquals("/api/v1/entries/sgv.json?find%5Bdate%5D%5B%24gte%5D=${T0 - 2_000}&find%5Bdate%5D%5B%24lte%5D=" +
            "${T0 + 5 * MIN + 2_000}&count=290", GlucoseUpload.checkPath(readings(2, T0)))
        assertEquals(setOf(T0 to 120), GlucoseUpload.present("[{\"date\":$T0,\"sgv\":120,\"type\":\"sgv\"},{\"x\":1}]"))
        assertEquals(emptySet(), GlucoseUpload.present(""))
        assertEquals(null, GlucoseUpload.present("{\"error\":1}"))
    }

    @Test
    fun aPassChecksThenPostsOnlyWhatNightscoutLacksAndConfirmsOnA2xx() {
        val all = readings(3, T0)
        val ns = FakeNightscout { request ->
            if (request.method == "GET") NsExchange.Answered(200, "[{\"date\":$T0,\"sgv\":100}]") else NsExchange.Answered(200, "[]")
        }
        val pass = GlucoseUploader.run(T0 + HOUR, T0, address, "abc", GlucoseRead.Available(all), emptySet(), noArrow, ns)
        pass as GlucosePass.Done
        assertEquals(all, pass.uploaded.sortedBy { it.measuredAtEpochMs })
        assertEquals(0, pass.pending)
        assertEquals(listOf("GET", "POST"), ns.requests.map { it.method })
        assertTrue(!ns.requests[1].body!!.contains("\"date\":$T0,"))
        assertTrue(ns.requests.all { ("API-SECRET" to Sha1.hex("abc".encodeToByteArray())) in it.headers })
    }

    @Test
    fun aLostAnswerIsNotUploadedAndTheRetryFindsItWithoutPostingTwice() {
        val all = readings(2, T0)
        var holds = emptyList<GlucoseReading>()
        val lost = FakeNightscout { request ->
            if (request.method == "GET") NsExchange.Answered(200, "[]") else { holds = all; NsExchange.TimedOut }
        }
        val first = GlucoseUploader.run(T0 + HOUR, T0, address, "abc", GlucoseRead.Available(all), emptySet(), noArrow, lost)
        first as GlucosePass.Failed
        assertEquals(ExternalSyncCodes.NS_TIMEOUT, first.code)
        assertEquals(2, first.pending)
        assertEquals(T0, first.oldestPendingEpochMs)
        assertTrue(first.confirmed.isEmpty())
        // After a restart the uploaded set is whatever was stored: nothing. Nightscout holds them now.
        val retry = FakeNightscout { request ->
            if (request.method == "GET") NsExchange.Answered(200, holds.joinToString(",", "[", "]") { "{\"date\":${it.measuredAtEpochMs},\"sgv\":${it.mgDl}}" })
            else error("must not post")
        }
        val second = GlucoseUploader.run(T0 + HOUR + MIN, T0, address, "abc", GlucoseRead.Available(all), emptySet(), noArrow, retry)
        assertEquals(GlucosePass.Done(all, 0), second)
        assertEquals(listOf("GET"), retry.requests.map { it.method })
    }

    @Test
    fun withoutSwitchAddressOrReadingsNothingIsSent() {
        val ns = FakeNightscout { error("no request expected") }
        val all = GlucoseRead.Available(readings(1, T0))
        assertEquals(GlucosePass.Off, GlucoseUploader.run(T0, null, address, "abc", all, emptySet(), noArrow, ns))
        assertEquals(GlucosePass.NothingPending, GlucoseUploader.run(T0 + MIN, T0, address, "abc", all, setOf(T0), noArrow, ns))
        assertEquals(GlucosePass.Failed(ExternalSyncCodes.NS_NOT_CONFIGURED, null, 1, T0),
            GlucoseUploader.run(T0 + MIN, T0, null, null, all, emptySet(), noArrow, ns))
        assertEquals(GlucosePass.Failed(ExternalSyncCodes.DEXCOM_GLUCOSE_UNREADABLE, "x", 0, null),
            GlucoseUploader.run(T0 + MIN, T0, address, "abc", GlucoseRead.Unavailable("x"), emptySet(), noArrow, ns))
    }

    @Test
    fun anUnauthorizedCheckStopsThePassAndKeepsEverythingPending() {
        val ns = FakeNightscout { NsExchange.Answered(401, "") }
        val pass = GlucoseUploader.run(T0 + HOUR, T0, address, "abc", GlucoseRead.Available(readings(4, T0)), emptySet(), noArrow, ns)
        assertEquals(GlucosePass.Failed(ExternalSyncCodes.NS_UNAUTHORIZED, "401", 4, T0), pass)
        assertEquals(1, ns.requests.size)
    }
}
