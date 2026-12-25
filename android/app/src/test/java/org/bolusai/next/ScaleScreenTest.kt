package org.bolusai.next

import org.bolusai.next.scale.ScaleRadio
import org.bolusai.next.ui.ScaleModel
import org.bolusai.next.ui.ScaleText
import org.bolusai.scale.ScaleCodes
import org.bolusai.scale.ScalePhase
import org.bolusai.scale.ScaleReading
import org.bolusai.scale.ScaleState
import org.bolusai.scale.ScaleUse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR 0075: the scale's model and texts, with a radio that is only a recorder. */
class ScaleScreenTest {
    private class Radio(var refusal: String? = null) : ScaleRadio {
        var events: ScaleRadio.Events? = null
        val sent = mutableListOf<String>()
        var stops = 0
        override fun start(events: ScaleRadio.Events): String? = refusal.also { if (it == null) this.events = events }
        override fun stop() { stops++ }
        override fun send(command: String) { sent += command }
    }

    private var now = 10_000L
    private fun weight(grams: Int) = byteArrayOf(6, 0, 0, 0, (grams shr 8).toByte(), (grams and 0xFF).toByte())

    private fun connected(radio: Radio): ScaleModel = ScaleModel(radio) { now }.apply {
        connect()
        radio.events!!.found("PROZIS Bit Scale")
        radio.events!!.ready()
    }

    @Test fun connectingTaresAndThenStartsTheStreamAsLegacy() {
        val radio = Radio()
        val model = ScaleModel(radio) { now }
        var changes = 0
        model.changed = { changes++ }
        model.connect()
        assertEquals(ScalePhase.SCANNING, model.state.phase)
        model.connect()
        radio.events!!.found("PROZIS Bit Scale")
        assertTrue(radio.sent.isEmpty())
        radio.events!!.ready()
        assertEquals(listOf("st", "gwc"), radio.sent)
        assertEquals(ScaleState(ScalePhase.CONNECTED, "PROZIS Bit Scale"), model.state)
        assertEquals(3, changes)
    }

    @Test fun aSearchThatCannotStartShowsItsCause() {
        val radio = Radio(ScaleCodes.BLUETOOTH_OFF)
        val model = ScaleModel(radio) { now }
        model.connect()
        assertEquals(ScaleState(notice = ScaleCodes.BLUETOOTH_OFF), model.state)
        assertEquals("El Bluetooth está apagado (scale.bluetooth.off).", ScaleText.cause(model.state.notice!!))
        model.refuse(ScaleCodes.PERMISSION_MISSING)
        assertEquals(ScaleCodes.PERMISSION_MISSING, model.state.notice)
    }

    @Test fun theWeightIsShownAndUsedOnlyWhileItKeepsArriving() {
        val radio = Radio()
        val model = connected(radio)
        assertEquals("-- g", ScaleText.weight(model.state))
        assertEquals("Esperando el primer peso", ScaleText.detail(model.state))
        // The scale accepts the tare of connecting: zero, without waiting for a frame it will not send.
        radio.events!!.commandAccepted("gwc")
        assertEquals("-- g", ScaleText.weight(model.state))
        radio.events!!.commandAccepted("st")
        assertEquals("0 g", ScaleText.weight(model.state))
        assertNull(ScaleText.detail(model.state))
        assertEquals(ScaleUse.Unavailable(ScaleCodes.ZERO), model.use())
        radio.events!!.payload(weight(162))
        assertEquals("162 g", ScaleText.weight(model.state))
        assertNull(ScaleText.detail(model.state))
        assertEquals("Batería de la báscula: 0 %", ScaleText.battery(model.state))
        assertEquals(ScaleUse.Grams(162), model.use())
        repeat(5) { now += 100; radio.events!!.payload(weight(162)) }
        assertEquals("Peso estable", ScaleText.detail(model.state))
        // The scale is silent while the weight rests: the weight stays, as on its own display.
        now += 60_000
        assertEquals("162 g", ScaleText.weight(model.state))
        assertEquals(ScaleUse.Grams(162), model.use())
    }

    @Test fun outOfRangeShowsNoWeight() {
        val radio = Radio()
        val model = connected(radio)
        radio.events!!.payload(weight(300))
        radio.events!!.payload(weight(2_001))
        assertEquals("-- g", ScaleText.weight(model.state))
        assertEquals("Peso fuera del rango de la báscula (0 a 2000 g). Si has quitado el recipiente, pulsa «Tarar» " +
            "(scale.reading.out_of_range).",
            ScaleText.detail(model.state))
    }

    @Test fun tareGoesOutOnlyWhenConnected() {
        val radio = Radio()
        val model = ScaleModel(radio) { now }
        model.tare()
        assertTrue(radio.sent.isEmpty())
        model.connect()
        radio.events!!.found("PROZIS")
        radio.events!!.ready()
        model.tare()
        assertEquals(listOf("st", "gwc", "st"), radio.sent)
    }

    @Test fun disconnectingOrLosingTheScaleForgetsTheWeight() {
        val radio = Radio()
        val model = connected(radio)
        radio.events!!.payload(weight(162))
        radio.events!!.stopped(ScaleCodes.DISCONNECTED)
        assertEquals(ScaleState(notice = ScaleCodes.DISCONNECTED), model.state)
        assertEquals("-- g", ScaleText.weight(model.state))
        assertNull(ScaleText.detail(model.state))
        val again = connected(radio)
        radio.events!!.payload(weight(162))
        val stops = radio.stops
        again.disconnect()
        assertEquals(ScaleState(), again.state)
        assertEquals(stops + 1, radio.stops)
        again.disconnect()
        assertEquals(stops + 1, radio.stops)
    }

    @Test fun everyStateHasItsLineAndButton() {
        assertEquals("Desconectada", ScaleText.status(ScaleState()))
        assertEquals("Conectar", ScaleText.connect(ScaleState()))
        assertEquals("Buscando la báscula…", ScaleText.status(ScaleState(ScalePhase.SCANNING)))
        assertEquals("Cancelar", ScaleText.connect(ScaleState(ScalePhase.SCANNING)))
        assertEquals("Conectando con PROZIS Bit Scale…", ScaleText.status(ScaleState(ScalePhase.CONNECTING, "PROZIS Bit Scale")))
        assertEquals("Conectada · la báscula", ScaleText.status(ScaleState(ScalePhase.CONNECTED, "")))
        assertEquals("Desconectar", ScaleText.connect(ScaleState(ScalePhase.CONNECTED)))
        // Every code of the module has its own sentence and ends with the code.
        listOf(ScaleCodes.ANDROID_UNSUPPORTED, ScaleCodes.PERMISSION_MISSING, ScaleCodes.BLUETOOTH_UNAVAILABLE,
            ScaleCodes.BLUETOOTH_OFF, ScaleCodes.NOT_FOUND, ScaleCodes.SCAN_FAILED, ScaleCodes.CONNECT_FAILED,
            ScaleCodes.SERVICE_MISSING, ScaleCodes.CHANNEL_MISSING, ScaleCodes.NOTIFICATIONS_FAILED,
            ScaleCodes.DISCONNECTED, ScaleCodes.COMMAND_REJECTED, ScaleCodes.NOT_CONNECTED, ScaleCodes.NO_READING,
            ScaleCodes.OUT_OF_RANGE, ScaleCodes.ZERO).forEach { code ->
            val text = ScaleText.cause(code)
            assertTrue(code, text.endsWith(" ($code).") && !text.startsWith("La báscula no está disponible"))
        }
        assertEquals("162 g", ScaleText.weight(ScaleState(ScalePhase.CONNECTED, reading = ScaleReading.Weight(162, true, 0))))
    }

    /** ADR 0121: the bowl stays on the scale; the next ingredient is weighed alone. */
    @Test fun aFoodAddedToThePlateTaresTheScaleAndItsWeightIsNotUsedAgain() {
        val radio = Radio()
        val model = connected(radio)
        radio.events!!.commandAccepted("st")
        radio.events!!.payload(weight(120))
        assertEquals(ScaleUse.Grams(120), model.use())
        model.foodAdded()
        assertEquals(listOf("st", "gwc", "st"), radio.sent)
        assertEquals(ScaleUse.Unavailable(ScaleCodes.TARE_PENDING), model.use())
        assertEquals("-- g", ScaleText.weight(model.state))
        assertEquals(ScaleText.cause(ScaleCodes.TARE_PENDING), ScaleText.detail(model.state))
        radio.events!!.commandAccepted("st")
        radio.events!!.payload(weight(80))
        assertEquals(ScaleUse.Grams(80), model.use())
        assertEquals("80 g", ScaleText.weight(model.state))
    }

    @Test fun withoutAConnectedScaleAddingAFoodSendsNothing() {
        val radio = Radio()
        ScaleModel(radio) { now }.foodAdded()
        assertTrue(radio.sent.isEmpty())
    }
}
