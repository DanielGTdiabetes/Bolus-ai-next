package org.bolusai.next.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.bolusai.mfp.MfpAmount
import org.bolusai.mfp.MfpFailure
import org.bolusai.mfp.MfpImportKind
import org.bolusai.mfp.MfpMeal
import org.bolusai.mfp.MfpNutrient
import org.bolusai.mfp.MfpStableReading
import org.bolusai.next.R
import org.bolusai.next.application.MfpDraftImport
import org.bolusai.next.application.MfpImportOutcome
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Texts of the MyFitnessPal screen. Pure, so every state has a tested, specific message. */
internal object MfpLinkText {
    const val TITLE = "MyFitnessPal"
    const val OFF = "Enlace apagado. Next no abre ninguna conexión."
    const val ON = "Enlace encendido. Next solo se conecta a MyFitnessPal cuando abres la página o lees el diario."
    const val ABOUT = "Solo lectura: no escribe en MyFitnessPal ni envía nada a ningún otro servicio. " +
        "La sesión se queda en este móvil. Lo leído pasa a un borrador que revisas antes de usarlo."
    const val LINK_ON = "Enlace encendido"
    const val LINK_OFF = "Enlace apagado"
    const val TURN_ON = "Encender el enlace con MyFitnessPal"
    const val TURN_OFF = "Apagar el enlace"
    const val DATE_HINT = "Día del diario (AAAA-MM-DD)"
    const val OPEN = "Abrir MyFitnessPal (iniciar sesión o ver el diario)"
    const val READ = "Leer el diario de ese día"
    const val READING = "Leyendo el diario: dos cargas separadas unos segundos, tres si cambia entre ellas…"
    const val SIGN_OUT = "Cerrar la sesión de MyFitnessPal en este móvil"
    const val SIGN_OUT_QUESTION = "¿Cerrar la sesión de MyFitnessPal en este móvil? Se borran sus cookies y datos " +
        "web de Next. No afecta a la app de MyFitnessPal ni a otros dispositivos."
    const val SIGNED_OUT = "Sesión cerrada en este móvil."
    const val CONFIRM = "Confirmar"
    const val CANCEL = "Cancelar"
    const val NO_MEALS = "El diario de ese día no tiene comidas con alimentos."
    const val IMPORT = "Importar al borrador"
    const val IMPORTING = "Importando…"
    const val NOT_USED = "No se usa ninguna lectura anterior."
    private val TIME = DateTimeFormatter.ofPattern("dd/MM HH:mm:ss")

    fun notice(code: String): String = when (code) {
        MfpLinkModel.DATE_INVALID -> "Escribe el día como AAAA-MM-DD, por ejemplo 2026-11-28 ($code)."
        MfpLinkModel.SWITCH_NOT_STORED -> "No se pudo guardar el interruptor; sigue como estaba ($code)."
        MfpExitText.SWITCH_NOT_STORED -> MfpExitText.notice(code)
        else -> code
    }

    /** What happened and what the user can do. Never "sin conexión" for something else (ADR 0032, section 2). */
    fun failure(failure: MfpFailure): String = when (failure) {
        MfpFailure.HOST_NOT_ALLOWED -> "La página llevó a una dirección que no es www.myfitnesspal.com. No se ha leído nada."
        MfpFailure.CONSENT_REQUIRED -> "MyFitnessPal pide responder a su consentimiento de publicidad. Ábrelo abajo, " +
            "respóndelo y vuelve a leer."
        MfpFailure.CHALLENGE -> "MyFitnessPal muestra una comprobación (captcha). Ábrela abajo, resuélvela y vuelve a leer."
        MfpFailure.BLOCKED -> "MyFitnessPal ha bloqueado esta sesión o esta dirección. No insistas; espera antes de " +
            "volver a intentarlo."
        MfpFailure.SESSION_REJECTED -> "MyFitnessPal rechazó la sesión. Inicia sesión abajo y vuelve a leer."
        MfpFailure.RATE_LIMITED -> "MyFitnessPal limita las peticiones. Espera antes de volver a leer."
        MfpFailure.SERVER_ERROR -> "MyFitnessPal respondió con un error suyo. Vuelve a leer más tarde."
        MfpFailure.DIARY_LOCKED -> "El diario está protegido con clave en MyFitnessPal y no se puede leer."
        MfpFailure.DATE_NOT_CONFIRMED -> "La página no confirma que sea el día pedido. No se atribuye a ese día."
        MfpFailure.UNEXPECTED_PAGE -> "La página no es el diario. Si pide iniciar sesión, hazlo abajo y vuelve a leer."
        MfpFailure.AMBIGUOUS_MEALS -> "El diario tiene una comida sin nombre o dos con el mismo nombre; no se pueden distinguir."
        MfpFailure.COLUMNS_NOT_RECOGNIZED -> "El diario no muestra ninguna columna que Next reconozca (hidratos, grasa, " +
            "proteína, fibra o energía, con sus nombres en inglés). Puede que la página haya llegado en otro idioma. " +
            "No se importa nada."
        MfpFailure.TRANSPORT_FAILED -> "No se pudo cargar la página: sin red, tiempo agotado o respuesta ilegible."
    } + " (${failure.code}) $NOT_USED"

    fun readAt(epochMs: Long, zone: ZoneId, loads: Int): String =
        "Leído a las ${TIME.format(Instant.ofEpochMilli(epochMs).atZone(zone))} en $loads cargas de la página."

    fun changed(ids: List<String>): String = "Cambiaron mientras se leía y no se importan; vuelve a leer cuando " +
        "termines de editarlas en MyFitnessPal: ${ids.joinToString(", ")}"

    private fun label(nutrient: MfpNutrient): String = when (nutrient) {
        MfpNutrient.CARBOHYDRATES -> "Hidratos"
        MfpNutrient.FAT -> "Grasa"
        MfpNutrient.PROTEIN -> "Proteína"
        MfpNutrient.FIBER -> "Fibra"
        MfpNutrient.CALORIES -> "Energía"
    }

    /** One line per nutrient. An unknown value says so with its code; it is never shown as a number. */
    fun meal(meal: MfpMeal): String = buildList {
        add("${meal.name} · ${meal.foods.size} alimentos · ${meal.id.text}")
        MfpNutrient.entries.forEach { nutrient ->
            val unit = if (nutrient == MfpNutrient.CALORIES) "kcal" else "g"
            add("${label(nutrient)}: " + when (val amount = meal.totals[nutrient]) {
                is MfpAmount.Known -> "${MfpDraftImport.decimal(amount).replace('.', ',')} $unit"
                is MfpAmount.Unknown -> "sin dato (${amount.reason.code})"
            })
        }
    }.joinToString("\n")

    fun outcome(outcome: MfpImportOutcome): String = when (outcome) {
        is MfpImportOutcome.Imported -> when (outcome.kind) {
            MfpImportKind.NEW_MEAL -> "Importada como borrador nuevo. Revísala en Comidas."
            // ADR 0034: only the current content of a draft is kept; the import replaces it.
            else -> "Importada en el mismo borrador: sus datos se han sustituido por los de MyFitnessPal. Revísala en Comidas."
        }
        is MfpImportOutcome.AlreadyImported -> "Ya estaba importada esta misma versión; no se ha cambiado nada."
        is MfpImportOutcome.Failed -> "No se ha importado (${outcome.code})."
    }

    fun columns(names: List<String>): String =
        "Columnas que muestra tu diario en MyFitnessPal: ${names.joinToString(", ").ifEmpty { "ninguna" }}. " +
            "Un nutriente sin columna queda sin dato."

    fun address(url: String): String = "Dirección final de la última página leída: $url"

    fun blocked(hosts: List<String>): String =
        "Direcciones que la página pidió y Next no dejó salir: ${hosts.joinToString(", ")}"
}

/** Views of the MyFitnessPal link. Builds views only; the activity owns the session and runs every action. */
internal class MfpLinkScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: MfpLinkModel,
    /** The session view when one exists. It is created only by an explicit action while the link is on. */
    private val web: View?,
    private val blockedHosts: List<String>,
    /** Final address of the last page read, shown with a failed reading. */
    private val lastReadAddress: String?,
    private val signedOut: Boolean,
    private val zone: ZoneId,
    private val toggle: (Boolean) -> Unit,
    private val open: () -> Unit,
    private val read: () -> Unit,
    private val signOut: () -> Unit,
    private val import: (MfpMeal, Long) -> Unit,
    /** ADR 0035: what the system says now about the exit service and the notices, and the actions of that block. */
    private val watchEnabled: Boolean = false,
    /** Whether Android has the exit service bound right now; enabled in the settings is not the same thing. */
    private val watchRunning: Boolean = false,
    private val noticesAllowed: Boolean = false,
    private val toggleExit: (Boolean) -> Unit = {},
    private val openWatchSettings: () -> Unit = {},
    private val allowNotices: () -> Unit = {},
) {
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private val kit = FormKit(context)

    /** Where [label] and [button] add: the screen, or the card being filled. */
    private var parent: LinearLayout = content

    private fun inCard(tag: String? = null, fill: () -> Unit) {
        parent = kit.views.card(content, tag)
        fill()
        parent = content
    }

    private fun label(text: String, tag: String? = null, size: Float = 15f, bold: Boolean = false,
                      ink: Int = R.color.primary_text) = TextView(context).apply {
        this.text = text
        this.tag = tag
        textSize = size
        setTextColor(context.getColor(ink))
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setTextIsSelectable(true)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
        this@MfpLinkScreen.parent.addView(this)
    }

    private fun button(text: String, tag: String, enabled: Boolean = true, run: () -> Unit) = Button(context).apply {
        this.text = text
        this.tag = tag
        isAllCaps = false
        isEnabled = enabled
        setOnClickListener { run() }
        this@MfpLinkScreen.parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        Surfaces.button(this) // ADR 0103
    }

    fun render() {
        kit.switchCard(content, R.drawable.ic_link, DuoTone.TEAL, if (model.enabled) MfpLinkText.LINK_ON else MfpLinkText.LINK_OFF,
            if (model.enabled) MfpLinkText.ON else MfpLinkText.OFF, "mfp:toggle", model.enabled, !(model.enabled && model.reading),
            if (model.enabled) MfpLinkText.TURN_OFF else MfpLinkText.TURN_ON, detailTag = "mfp:status") { toggle(it) }
        model.notice?.let { label(MfpLinkText.notice(it), "mfp:notice", ink = R.color.error_text) }
        if (!model.enabled) {
            label(MfpLinkText.ABOUT, "mfp:about", 13f, ink = R.color.secondary_text)
            return
        }
        label(MfpLinkText.DATE_HINT, size = 13f, ink = R.color.secondary_text)
        EditText(context).apply {
            tag = "mfp:date"
            setText(model.dateText)
            contentDescription = MfpLinkText.DATE_HINT
            inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE
            isEnabled = !model.reading
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) { model.dateText = s?.toString().orEmpty() }
            })
            content.addView(this, LinearLayout.LayoutParams(-1, -2))
            Surfaces.field(this) // ADR 0103
        }
        button(MfpLinkText.READ, "mfp:read", !model.reading, read).also { Surfaces.primary(it) }
        if (model.reading) label(MfpLinkText.READING, "mfp:reading")
        model.result?.let(::result)
        button(MfpLinkText.OPEN, "mfp:open", !model.reading, open)
        web?.let(::attach)
        if (blockedHosts.isNotEmpty()) {
            label(MfpLinkText.blocked(blockedHosts), "mfp:blocked", 12f, ink = R.color.secondary_text)
        }
        if (signedOut) label(MfpLinkText.SIGNED_OUT, "mfp:signed_out")
        exit()
        button(MfpLinkText.SIGN_OUT, "mfp:signout", !model.reading, signOut).also { Surfaces.danger(it) }
        label(MfpLinkText.ABOUT, "mfp:about", 13f, ink = R.color.secondary_text)
    }

    /** ADR 0035: the reading started by leaving the MyFitnessPal app, with its own switch and what it still needs. */
    private fun exit() {
        val card = kit.switchCard(content, R.drawable.ic_bell, DuoTone.AMBER, MfpExitText.TITLE,
            if (model.readOnExit) MfpExitText.ON else MfpExitText.OFF, "mfp:exit:toggle", model.readOnExit, true,
            if (model.readOnExit) MfpExitText.TURN_OFF else MfpExitText.TURN_ON, detailTag = "mfp:exit:status") { toggleExit(it) }
        parent = card
        label(MfpExitText.ABOUT, "mfp:exit:about", 13f, ink = R.color.secondary_text)
        if (model.readOnExit) exitState()
        parent = content
    }

    private fun exitState() {
        val watching = watchEnabled && watchRunning
        label(MfpExitText.watch(watchEnabled, watchRunning), "mfp:exit:watch",
            ink = if (watching) R.color.primary_text else R.color.error_text)
        if (!watching) button(MfpExitText.OPEN_WATCH_SETTINGS, "mfp:exit:watch_settings", run = openWatchSettings)
        label(if (noticesAllowed) MfpExitText.NOTICES_ON else MfpExitText.NOTICES_OFF, "mfp:exit:notices",
            ink = if (noticesAllowed) R.color.primary_text else R.color.error_text)
        if (!noticesAllowed) button(MfpExitText.ALLOW_NOTICES, "mfp:exit:allow_notices", run = allowNotices)
        label(model.lastExitRead?.let { MfpExitText.last(it, zone) } ?: MfpExitText.NEVER_READ, "mfp:exit:last", 13f,
            ink = R.color.secondary_text)
    }

    private fun result(view: MfpReadingView) {
        when (val reading = view.reading) {
            is MfpStableReading.Failed -> {
                label(MfpLinkText.failure(reading.failure), "mfp:failure", ink = R.color.error_text)
                lastReadAddress?.let { label(MfpLinkText.address(it), "mfp:address", 12f, ink = R.color.secondary_text) }
            }
            is MfpStableReading.Stable -> {
                label(MfpLinkText.readAt(view.readAtEpochMs, zone, reading.loads), "mfp:read_at", 13f,
                    ink = R.color.secondary_text)
                label(MfpLinkText.columns(reading.columns), "mfp:columns", 13f, ink = R.color.secondary_text)
                if (reading.changed.isNotEmpty()) {
                    label(MfpLinkText.changed(reading.changed.map { it.text }), "mfp:changed", ink = R.color.error_text)
                }
                if (reading.meals.isEmpty() && reading.changed.isEmpty()) label(MfpLinkText.NO_MEALS, "mfp:empty")
                reading.meals.forEachIndexed { index, meal -> inCard("mfp:card:$index") { meal(index, meal, view.readAtEpochMs) } }
            }
        }
    }

    private fun meal(index: Int, meal: MfpMeal, readAtEpochMs: Long) {
        // ADR 0126: the ring of the three amounts next to the text of the reading; without them, the tile of a meal.
        fun grams(nutrient: MfpNutrient) = (meal.totals[nutrient] as? MfpAmount.Known)?.let { org.bolusai.meals.DraftField.Entered(MfpDraftImport.decimal(it)) }
            ?: org.bolusai.meals.DraftField.Missing
        val card = parent
        val row = kit.views.horizontal(card)
        val carbs = grams(MfpNutrient.CARBOHYDRATES)
        row.addView(MealFigures.ring(context, MealFigures.parts(carbs, grams(MfpNutrient.PROTEIN), grams(MfpNutrient.FAT)), carbs),
            LinearLayout.LayoutParams(dp(60), dp(60)).apply { marginEnd = dp(14) })
        parent = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; row.addView(this, LinearLayout.LayoutParams(0, -2, 1f)) }
        label(MfpLinkText.meal(meal), "mfp:meal:$index")
        parent = card
        model.imports[meal.id]?.let { label(MfpLinkText.outcome(it), "mfp:outcome:$index", bold = true) }
        val busy = meal.id in model.importing
        button(if (busy) MfpLinkText.IMPORTING else MfpLinkText.IMPORT, "mfp:import:$index", !busy) { import(meal, readAtEpochMs) }
    }

    /** The session view keeps its page while the screen repaints: it moves between containers, it is not rebuilt. */
    @SuppressLint("ClickableViewAccessibility") // Only keeps the outer scroll from taking the page's own scrolling.
    private fun attach(web: View) {
        (web.parent as? ViewGroup)?.removeView(web)
        web.tag = "mfp:web"
        web.setOnTouchListener { touched, _ ->
            touched.parent?.requestDisallowInterceptTouchEvent(true)
            false
        }
        content.addView(web, LinearLayout.LayoutParams(-1, dp(WEB_HEIGHT_DP)).apply { bottomMargin = dp(8) })
    }

    private companion object {
        const val WEB_HEIGHT_DP = 520
    }
}
