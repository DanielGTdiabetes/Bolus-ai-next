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

    fun now(): Long = clock()
    fun fresh(): Boolean = session.fresh(clock())
    fun use(): ScaleUse = session.use(clock())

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
        ScaleCodes.OUT_OF_RANGE -> "Peso fuera del rango de la báscula (${ProzisScale.MIN_GRAMS} a ${ProzisScale.MAX_GRAMS} g)"
        ScaleCodes.STALE -> "La báscula ha dejado de dar el peso"
        ScaleCodes.ZERO -> "La báscula marca 0 g"
        else -> "La báscula no está disponible"
    } + " ($code)."

    /** The weight shown: only one that has just arrived. */
    fun weight(state: ScaleState, fresh: Boolean): String {
        val reading = state.reading
        return if (state.phase == ScalePhase.CONNECTED && fresh && reading is ScaleReading.Weight) "${reading.grams} g" else "-- g"
    }

    /** The line under the weight: stable or not, or why there is no weight. Null when not connected. */
    fun detail(state: ScaleState, fresh: Boolean, nowMs: Long): String? {
        if (state.phase != ScalePhase.CONNECTED) return null
        return when (val reading = state.reading) {
            ScaleReading.None -> "Esperando el primer peso"
            is ScaleReading.Weight -> when {
                !fresh -> silent(nowMs - reading.atMs)
                reading.stable -> "Peso estable"
                else -> "Pesando…"
            }
            is ScaleReading.OutOfRange -> if (fresh) cause(ScaleCodes.OUT_OF_RANGE) else silent(nowMs - reading.atMs)
        }
    }

    private fun silent(ageMs: Long): String {
        val seconds = ageMs / 1_000
        return if (seconds > 0) "Sin peso de la báscula desde hace $seconds s (${ScaleCodes.STALE})."
        else cause(ScaleCodes.STALE)
    }
}

/**
 * bolus_ai's «Báscula» (ScalePage, ScaleSection) as a local screen: state, weight, «Conectar», «Tarar» and «Usar peso».
 * Its lines are repainted in place by [refresh] as weights arrive, several a second, so the buttons stay under the
 * finger. «Usar peso en Alimentos» takes the weight as the grams of the food weighed; «Usar peso como hidratos en
 * Bolo» is bolus_ai's button as it is (ADR 0075).
 */
internal class ScaleScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: ScaleModel,
    private val connect: () -> Unit,
    private val openPermissions: () -> Unit,
    private val useWeight: (grams: Int) -> Unit,
    private val useAsCarbs: (grams: Int) -> Unit,
) {
    private val kit = FormKit(context)
    private val ui = kit.views
    private lateinit var status: TextView
    private lateinit var weight: TextView
    private lateinit var detail: TextView
    private lateinit var notice: TextView
    private lateinit var connectButton: Button
    private lateinit var permissionsButton: Button
    private lateinit var tareButton: Button
    private lateinit var useButton: Button
    private lateinit var carbsButton: Button
    private val tick = Runnable { refresh() }

    fun render() {
        ui.help(content, context.getString(R.string.scale_help), "scale:help")
        val card = kit.card(content, context.getString(R.string.scale_card), "scale:card")
        status = ui.text(card, "", "scale:status", 15f, bold = true)
        weight = ui.text(card, "", "scale:weight", 40f, bold = true)
        detail = ui.help(card, "", "scale:detail")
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
        // bolus_ai's own «Usar Peso»: the grams on the scale become Bolo's carbohydrates, for a food that is all sugar.
        carbsButton = ui.secondary(card, context.getString(R.string.scale_use_as_carbs), "scale:use_as_carbs", true) {
            (model.use() as? ScaleUse.Grams)?.let { useAsCarbs(it.grams) } ?: refresh()
        }
        refresh()
    }

    /** Repaints the lines from the model. While connected it runs again each second, so a silent scale is seen. */
    fun refresh() {
        if (!::status.isInitialized) return
        content.removeCallbacks(tick)
        val state = model.state
        val fresh = model.fresh()
        val connected = state.phase == ScalePhase.CONNECTED
        status.text = ScaleText.status(state)
        weight.text = ScaleText.weight(state, fresh)
        weight.contentDescription = weight.text
        show(detail, ScaleText.detail(state, fresh, model.now()))
        show(notice, state.notice?.let(ScaleText::cause))
        connectButton.text = ScaleText.connect(state)
        permissionsButton.visibility = visible(state.notice == ScaleCodes.PERMISSION_MISSING)
        tareButton.visibility = visible(connected)
        useButton.visibility = visible(connected)
        val usable = model.use() is ScaleUse.Grams
        ui.enable(useButton, usable)
        carbsButton.visibility = visible(connected)
        ui.enable(carbsButton, usable)
        if (connected && status.isAttachedToWindow) content.postDelayed(tick, 1_000)
    }

    private fun show(view: TextView, text: String?) {
        view.text = text.orEmpty()
        view.visibility = visible(text != null)
    }

    private fun visible(shown: Boolean) = if (shown) android.view.View.VISIBLE else android.view.View.GONE
}
