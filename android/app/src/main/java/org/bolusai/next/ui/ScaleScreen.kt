package org.bolusai.next.ui

import android.content.Context
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.ViewModel
import org.bolusai.next.R
import org.bolusai.next.scale.ScaleRadio
import org.bolusai.scale.ProzisScale
import org.bolusai.scale.ScaleCodes
import org.bolusai.scale.ScalePhase
import org.bolusai.scale.ScaleReading
import org.bolusai.scale.ScaleSession
import org.bolusai.scale.ScaleState
import org.bolusai.scale.ScaleUse

/**
 * The scale in use (ADR 0075). Memory only: no weight is stored, logged or sent, and the connection ends when the app
 * leaves the screen of the phone. [clock] is monotonic.
 */
internal class ScaleModel(private val radio: ScaleRadio, private val clock: () -> Long) : ViewModel(), ScaleRadio.Events {
    private val session = ScaleSession()
    val state: ScaleState get() = session.state

    /** Called on every change of state or weight; the screen repaints its own lines, never the whole page. */
    var changed: (() -> Unit)? = null

    fun use(): ScaleUse = session.use()

    fun connect() {
        if (state.phase != ScalePhase.IDLE) return
        val refusal = radio.start(this)
        if (refusal == null) session.scanning() else session.refused(refusal)
        changed?.invoke()
    }

    /** The search cannot start for a reason found outside the radio, such as a permission the user denied. */
    fun refuse(code: String) {
        radio.stop()
        session.refused(code)
        changed?.invoke()
    }

    fun disconnect() {
        if (state == ScaleState()) return
        radio.stop()
        session.stopped(null)
        changed?.invoke()
    }

    fun tare() {
        if (state.phase == ScalePhase.CONNECTED) radio.send(ProzisScale.COMMAND_TARE)
    }

    /** ADR 0121: a weighed food went to the plate; the scale is tared, as on connecting, so the next one is weighed alone. */
    fun foodAdded() {
        if (state.phase != ScalePhase.CONNECTED) return
        session.foodAdded()
        changed?.invoke()
        radio.send(ProzisScale.COMMAND_TARE)
    }

    override fun found(deviceName: String) { session.found(deviceName); changed?.invoke() }

    /** bolus_ai tares on connecting («aunque marque cero no es real») and then starts the weight stream. */
    override fun ready() {
        session.ready()
        radio.send(ProzisScale.COMMAND_TARE)
        radio.send(ProzisScale.COMMAND_START)
        changed?.invoke()
    }

    override fun payload(payload: ByteArray) { session.payload(clock(), payload); changed?.invoke() }
    override fun stopped(code: String) { session.stopped(code); changed?.invoke() }
    override fun commandAccepted(command: String) {
        if (command != ProzisScale.COMMAND_TARE) return
        session.tared(clock())
        changed?.invoke()
    }

    override fun commandRejected() { session.commandRejected(); changed?.invoke() }

    override fun onCleared() {
        changed = null
        radio.stop()
    }
}

/** What the scale screen says. Plain text from the state, so it is tested without a phone. */
internal object ScaleText {
    fun status(state: ScaleState): String = when (state.phase) {
        ScalePhase.IDLE -> "Desconectada"
        ScalePhase.SCANNING -> "Buscando la báscula…"
        ScalePhase.CONNECTING -> "Conectando con ${name(state)}…"
        ScalePhase.CONNECTED -> "Conectada · ${name(state)}"
    }

    private fun name(state: ScaleState) = state.deviceName?.takeIf { it.isNotBlank() } ?: "la báscula"

    fun connect(state: ScaleState): String = when (state.phase) {
        ScalePhase.IDLE -> "Conectar"
        ScalePhase.SCANNING, ScalePhase.CONNECTING -> "Cancelar"
        ScalePhase.CONNECTED -> "Desconectar"
    }

    /** The cause of [code], always with the code itself. */
    fun cause(code: String): String = when (code) {
        ScaleCodes.ANDROID_UNSUPPORTED -> "La báscula necesita Android 12 o posterior"
        ScaleCodes.PERMISSION_MISSING -> "Falta el permiso de dispositivos cercanos, necesario para buscar la báscula"
        ScaleCodes.BLUETOOTH_UNAVAILABLE -> "Este teléfono no tiene Bluetooth"
        ScaleCodes.BLUETOOTH_OFF -> "El Bluetooth está apagado"
        ScaleCodes.NOT_FOUND -> "No se encontró la báscula. Comprueba que esté encendida"
        ScaleCodes.SCAN_FAILED -> "No se pudo buscar la báscula"
        ScaleCodes.CONNECT_FAILED -> "No se pudo conectar con la báscula"
        ScaleCodes.SERVICE_MISSING, ScaleCodes.CHANNEL_MISSING, ScaleCodes.NOTIFICATIONS_FAILED ->
            "La báscula encontrada no ofrece el canal de peso esperado"
        ScaleCodes.DISCONNECTED -> "La báscula se ha desconectado"
        ScaleCodes.COMMAND_REJECTED -> "La báscula no aceptó una orden"
        ScaleCodes.NOT_CONNECTED -> "La báscula no está conectada"
        ScaleCodes.NO_READING -> "La báscula aún no ha dado ningún peso"
        ScaleCodes.OUT_OF_RANGE -> "Peso fuera del rango de la báscula (${ProzisScale.MIN_GRAMS} a ${ProzisScale.MAX_GRAMS} g). " +
            "Si has quitado el recipiente, pulsa «Tarar»"
        ScaleCodes.ZERO -> "La báscula marca 0 g"
        ScaleCodes.TARE_PENDING -> "La báscula aún no se ha puesto a cero tras el último alimento. Si no lo hace sola, pulsa «Tarar»"
        ScaleCodes.BOWL_LIFTED -> "Has levantado el recipiente, y el peso podría ser el de otro. Vuelve a ponerlo y espera a " +
            "que marque 0 g, o pulsa «Tarar» si usas otro"
        else -> "La báscula no está disponible"
    } + " ($code)."

    /** The weight shown: the last one of the live connection, as on the scale's own display. */
    fun weight(state: ScaleState): String {
        val reading = state.reading
        // ADR 0121: a weight that is not the next food's is not shown as if it were.
        return if (state.phase == ScalePhase.CONNECTED && state.hold == null && reading is ScaleReading.Weight) "${reading.grams} g" else "-- g"
    }

    /** The line under the weight: why there is no weight, or that it is stable. Null when there is nothing to add. */
    fun detail(state: ScaleState): String? {
        if (state.phase != ScalePhase.CONNECTED) return null
        state.hold?.let { return cause(it) }
        return when (val reading = state.reading) {
            ScaleReading.None -> "Esperando el primer peso"
            is ScaleReading.Weight -> if (reading.stable) "Peso estable" else null
            is ScaleReading.OutOfRange -> cause(ScaleCodes.OUT_OF_RANGE)
        }
    }

    fun battery(state: ScaleState): String? =
        state.batteryPercent?.takeIf { state.phase == ScalePhase.CONNECTED }?.let { "Batería de la báscula: $it %" }

}

/**
 * bolus_ai's «Báscula» (ScalePage, ScaleSection) as a local screen: state, weight, «Conectar», «Tarar» and «Usar peso».
 * Its lines are repainted in place by [refresh] as weights arrive, so the buttons stay under the finger. «Usar peso en
 * Alimentos» takes the weight as the grams of the food weighed. bolus_ai's «Usar peso», the grams as Bolo's
 * carbohydrates, is not here by the owner's decision of 2026-12-05 (ADR 0075): what is weighed is a plate of food.
 */
internal class ScaleScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: ScaleModel,
    private val connect: () -> Unit,
    private val openPermissions: () -> Unit,
    private val useWeight: (grams: Int) -> Unit,
) {
    private val kit = FormKit(context)
    private val ui = kit.views
    private lateinit var status: TextView
    private lateinit var weight: TextView
    private lateinit var dial: ScaleDial
    private lateinit var detail: TextView
    private lateinit var notice: TextView
    private lateinit var battery: TextView
    private lateinit var connectButton: Button
    private lateinit var permissionsButton: Button
    private lateinit var tareButton: Button
    private lateinit var useButton: Button

    fun render() {
        val card = ui.card(content, "scale:card")
        val row = if (Pieces(context).stacks) LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            card.addView(this, LinearLayout.LayoutParams(-1, -2))
        } else ui.horizontal(card)
        // ADR 0126: the weight in the middle of the dial; the dial only repeats which part of the range it takes.
        val face = android.widget.FrameLayout(context).apply {
            row.addView(this, LinearLayout.LayoutParams(ui.dp(136), ui.dp(136)).apply { marginEnd = ui.dp(16) })
        }
        dial = ScaleDial(context).also { face.addView(it, android.widget.FrameLayout.LayoutParams(-1, -1)) }
        weight = TextView(context).apply {
            tag = "scale:weight"
            textSize = 26f
            maxLines = 1
            gravity = android.view.Gravity.CENTER
            setTextColor(context.getColor(R.color.primary_text))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setAutoSizeTextTypeUniformWithConfiguration(14, 28, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            face.addView(this, android.widget.FrameLayout.LayoutParams(ui.dp(88), ui.dp(48), android.view.Gravity.CENTER))
        }
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            row.addView(this, if (row.orientation == LinearLayout.VERTICAL) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(0, -2, 1f))
        }
        ui.title(words, context.getString(R.string.scale_card))
        status = ui.text(words, "", "scale:status", 14f, bold = true)
        detail = ui.help(words, "", "scale:detail")
        notice = ui.help(card, "", "scale:notice")
        connectButton = ui.secondary(card, "", "scale:connect", true) {
            if (model.state.phase == ScalePhase.IDLE) connect() else model.disconnect()
        }
        permissionsButton = ui.secondary(card, context.getString(R.string.scale_open_permissions), "scale:permissions", true) {
            openPermissions()
        }
        tareButton = ui.secondary(card, context.getString(R.string.scale_tare), "scale:tare", true) { model.tare() }
        useButton = ui.primary(card, context.getString(R.string.scale_use), "scale:use", true) {
            (model.use() as? ScaleUse.Grams)?.let { useWeight(it.grams) } ?: refresh()
        }
        battery = ui.help(card, "", "scale:battery")
        ui.help(card, context.getString(R.string.scale_help), "scale:help")
        refresh()
    }

    /** Repaints the lines from the model. */
    fun refresh() {
        if (!::status.isInitialized) return
        val state = model.state
        val connected = state.phase == ScalePhase.CONNECTED
        status.text = ScaleText.status(state)
        weight.text = ScaleText.weight(state)
        weight.contentDescription = weight.text
        val shown = (state.reading as? ScaleReading.Weight)?.takeIf { connected && state.hold == null }
        dial.show(shown?.let { it.grams.toDouble() / ProzisScale.MAX_GRAMS })
        show(detail, ScaleText.detail(state))
        show(notice, state.notice?.let(ScaleText::cause))
        show(battery, ScaleText.battery(state))
        connectButton.text = ScaleText.connect(state)
        permissionsButton.visibility = visible(state.notice == ScaleCodes.PERMISSION_MISSING)
        tareButton.visibility = visible(connected)
        useButton.visibility = visible(connected)
        val usable = model.use() is ScaleUse.Grams
        ui.enable(useButton, usable)
    }

    private fun show(view: TextView, text: String?) {
        view.text = text.orEmpty()
        view.visibility = visible(text != null)
    }

    private fun visible(shown: Boolean) = if (shown) android.view.View.VISIBLE else android.view.View.GONE
}
