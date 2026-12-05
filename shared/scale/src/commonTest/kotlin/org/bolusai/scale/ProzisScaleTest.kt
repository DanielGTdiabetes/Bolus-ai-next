package org.bolusai.scale

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProzisScaleTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    private fun weight(grams: Int) = bytes(0x06, 0x00, 0x00, 0x00, grams shr 8, grams and 0xFF)

    // The three payload vectors of bolus_ai's ScalePayloadParserTest at e48c4ab8, the second captured from the real scale.
    @Test fun readsThePayloadsOfLegacysParserTest() {
        assertEquals(ScaleFrame.Weight(500), ProzisScale.read(bytes(0x00, 0x57, 0x00, 0x00, 0x01, 0xF4)))
        assertEquals(ScaleFrame.Weight(162), ProzisScale.read(bytes(0x06, 0x00, 0x00, 0x00, 0x00, 0xA2)))
        assertEquals(ScaleFrame.TooShort, ProzisScale.read(bytes(0x00, 0x50, 0x00)))
        assertEquals(ScaleFrame.OutOfRange, ProzisScale.read(bytes(0x00, 0x50, 0xFF, 0xFF)))
        assertEquals(ScaleFrame.OutOfRange, ProzisScale.read(bytes(0x00, 0x50, 0x07, 0xD1)))
    }

    @Test fun theRangeIsZeroToTwoThousandGramsInclusive() {
        assertEquals(ScaleFrame.Weight(0), ProzisScale.read(weight(0)))
        assertEquals(ScaleFrame.Weight(2000), ProzisScale.read(weight(2000)))
        assertEquals(ScaleFrame.OutOfRange, ProzisScale.read(weight(2001)))
        assertEquals(ScaleFrame.OutOfRange, ProzisScale.read(bytes(0, 0, 0x80, 0x00)))
    }

    @Test fun theScaleIsKnownByItsNamePrefixWithoutCase() {
        assertTrue(ProzisScale.named("PROZIS Bit Scale"))
        assertTrue(ProzisScale.named("prozis-01"))
        assertFalse(ProzisScale.named("Bit Scale PROZIS"))
        assertFalse(ProzisScale.named(null))
    }

    @Test fun aWeightIsStableWithMoreThanFiveSamplesWithinThreeGramsInOneSecond() {
        val stability = WeightStability()
        val results = (0..5).map { stability.add(it * 150L, 100 + it % 4) }
        assertEquals(listOf(false, false, false, false, false, true), results)
        // A jump of more than three grams breaks it until the old samples leave the one-second window.
        assertFalse(stability.add(900, 110))
        assertFalse(stability.add(1_000, 110))
        val later = (0..5).map { stability.add(2_100 + it * 150L, 110) }
        assertEquals(listOf(false, false, false, false, false, true), later)
    }

    @Test fun samplesOlderThanOneSecondDoNotCount() {
        val stability = WeightStability()
        (0..4).forEach { stability.add(it * 10L, 50) }
        assertFalse(stability.add(1_041, 50))
    }

    @Test fun aClockThatGoesBackStartsTheWindowAgain() {
        val stability = WeightStability()
        (0..5).forEach { stability.add(1_000 + it * 100L, 50) }
        assertFalse(stability.add(10, 50))
    }

    private fun connected() = ScaleSession().apply { scanning(); found("PROZIS Bit Scale"); ready() }

    @Test fun theSessionGoesFromSearchToConnected() {
        val session = ScaleSession()
        assertEquals(ScaleState(), session.state)
        session.scanning()
        assertEquals(ScalePhase.SCANNING, session.state.phase)
        session.found("PROZIS Bit Scale")
        assertEquals(ScaleState(ScalePhase.CONNECTING, "PROZIS Bit Scale"), session.state)
        session.ready()
        assertEquals(ScaleState(ScalePhase.CONNECTED, "PROZIS Bit Scale"), session.state)
        assertEquals(ScaleUse.Unavailable(ScaleCodes.NO_READING), session.use(0))
    }

    @Test fun aPayloadBeforeTheChannelIsOpenIsIgnored() {
        val session = ScaleSession().apply { scanning(); found("PROZIS") }
        session.payload(0, weight(100))
        assertEquals(ScaleReading.None, session.state.reading)
        assertEquals(ScaleUse.Unavailable(ScaleCodes.NOT_CONNECTED), session.use(0))
    }

    @Test fun aFreshWeightCanBeUsedStableOrNot() {
        val session = connected()
        session.payload(1_000, weight(162))
        assertEquals(ScaleReading.Weight(162, false, 1_000), session.state.reading)
        assertEquals(ScaleUse.Grams(162), session.use(1_000))
        (1..5).forEach { session.payload(1_000 + it * 100L, weight(162)) }
        assertEquals(ScaleReading.Weight(162, true, 1_500), session.state.reading)
        assertEquals(ScaleUse.Grams(162), session.use(4_500))
    }

    @Test fun aSilentScaleLendsNoOldWeight() {
        val session = connected()
        session.payload(1_000, weight(162))
        assertEquals(ScaleUse.Unavailable(ScaleCodes.STALE), session.use(4_001))
        assertEquals(ScaleUse.Unavailable(ScaleCodes.STALE), session.use(999))
        // A frame that is not a weight does not renew it.
        session.payload(4_000, bytes(1, 2, 3))
        assertEquals(ScaleUse.Unavailable(ScaleCodes.STALE), session.use(4_001))
    }

    @Test fun zeroAndOutOfRangeAreNotUsable() {
        val session = connected()
        session.payload(0, weight(0))
        assertEquals(ScaleUse.Unavailable(ScaleCodes.ZERO), session.use(0))
        (1..6).forEach { session.payload(it * 100L, weight(300)) }
        session.payload(700, weight(2_001))
        // Legacy keeps showing the last valid weight here; Next shows none.
        assertEquals(ScaleReading.OutOfRange(700), session.state.reading)
        assertEquals(ScaleUse.Unavailable(ScaleCodes.OUT_OF_RANGE), session.use(700))
        // And the stability window starts again after it.
        session.payload(800, weight(300))
        assertEquals(ScaleReading.Weight(300, false, 800), session.state.reading)
    }

    @Test fun stoppingForgetsTheWeightAndKeepsTheCause() {
        val session = connected()
        session.payload(0, weight(162))
        session.stopped(ScaleCodes.DISCONNECTED)
        assertEquals(ScaleState(notice = ScaleCodes.DISCONNECTED), session.state)
        assertEquals(ScaleUse.Unavailable(ScaleCodes.NOT_CONNECTED), session.use(0))
        session.stopped(null)
        assertEquals(ScaleState(), session.state)
        session.refused(ScaleCodes.BLUETOOTH_OFF)
        assertEquals(ScaleState(notice = ScaleCodes.BLUETOOTH_OFF), session.state)
    }

    @Test fun aRejectedOrderIsNotedWithoutLosingTheConnection() {
        val session = connected()
        session.payload(0, weight(162))
        session.commandRejected()
        assertEquals(ScalePhase.CONNECTED, session.state.phase)
        assertEquals(ScaleCodes.COMMAND_REJECTED, session.state.notice)
        assertEquals(ScaleUse.Grams(162), session.use(0))
    }

    @Test fun theProtocolLiteralsAreLegacys() {
        assertEquals("6e400001-b5a3-f393-e0a9-e50e24dcca9e", ProzisScale.SERVICE_UUID)
        assertEquals("6e400002-b5a3-f393-e0a9-e50e24dcca9e", ProzisScale.WRITE_UUID)
        assertEquals("6e400003-b5a3-f393-e0a9-e50e24dcca9e", ProzisScale.NOTIFY_UUID)
        assertEquals("st", ProzisScale.COMMAND_TARE)
        assertEquals("gwc", ProzisScale.COMMAND_START)
        assertEquals(15_000L, ProzisScale.SCAN_TIMEOUT_MS)
    }
}
