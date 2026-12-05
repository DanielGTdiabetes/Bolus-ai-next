package org.bolusai.next.ui

import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.bolusai.mealphoto.EstimateFailure
import org.bolusai.mealphoto.EstimateProvider
import org.bolusai.mealphoto.EstimateRejection
import org.bolusai.mealphoto.EstimateResult
import org.bolusai.mealphoto.EstimatedFood
import org.bolusai.mealphoto.Grams
import org.bolusai.mealphoto.MealPhotoEstimate
import org.bolusai.mealphoto.PhotoSettings
import org.bolusai.mealphoto.PhotoSettingsForm
import org.bolusai.mealphoto.PhotoSetup
import org.bolusai.next.R
import org.bolusai.next.application.PhotoImportOutcome
import org.bolusai.next.application.PhotoNames
import org.bolusai.next.mealphoto.PlatePhotos

/**
 * Texts of the photo estimate and its settings (ADR 0062). Pure, so every state has a tested, specific message. No
 * text carries a key, the photo or anything the provider wrote: only stable codes and the HTTP status.
 */
internal object PhotoEstimateText {
    const val TITLE = "Estimar hidratos desde una foto"
    const val ABOUT = "La foto sale del móvil solo al pulsar «Enviar», y solo al proveedor elegido en Ajustes → " +
        "IA / Visión. No se guarda: se borra al llegar la respuesta. La estimación no calcula ninguna dosis; " +
        "pasa a un borrador de Comidas que revisas."
    const val PEN_HINT = "Si puedes, deja junto al plato tu pluma de insulina entera y a la misma altura que la comida: " +
        "sirve de referencia de tamaño."
    const val PICK = "Elegir foto"
    const val PICK_OTHER = "Elegir otra foto"
    const val PREPARING = "Preparando la foto…"
    const val SEND = "Enviar"
    const val SENDING = "Enviando la foto y esperando la respuesta…"
    const val DISCARD = "Descartar"
    const val IMPORT = "Pasar a borrador"
    const val IMPORTING = "Pasando a borrador…"
    const val CAMERA = "Hacer la foto con la cámara aún no está en Next: haz la foto con la app de cámara y elígela aquí."
    const val OPEN_SETTINGS = "Ajustes de IA / Visión"
    const val WITH_SCALE = "Con la báscula conectada, el peso que marque al pulsar «Enviar» acompaña a la foto."
    fun sentWeight(grams: Int): String = "Peso enviado con la foto: $grams g."

    fun ready(setup: PhotoSetup.Ready): String =
        "Proveedor: ${PhotoNames.provider(setup.provider)} · modelo ${setup.model}."

    fun notReady(setup: PhotoSetup.NotReady): String =
        "No se puede enviar: ${cause(setup.rejection)} (${PhotoNames.provider(setup.provider)})."

    fun photo(width: Int, height: Int, bytes: Int): String =
        "Foto lista: $width × $height px, ${(bytes + 1023) / 1024} KB, sin ubicación ni otros datos de la foto original."

    fun notice(code: String): String = when (code) {
        PlatePhotos.UNREADABLE -> "No se pudo leer la foto elegida ($code)."
        PhotoEstimateModel.SETTINGS_NOT_STORED -> "No se pudieron guardar los ajustes; siguen como estaban ($code)."
        else -> code
    }

    /** The real cause of a missing estimate, with what the user can do about it, and its stable code. */
    fun cause(rejection: EstimateRejection): String {
        val text = when (rejection.failure) {
            EstimateFailure.NO_PROVIDER -> "no hay proveedor elegido"
            EstimateFailure.NO_KEY -> "falta la clave de API de este proveedor; escríbela en Ajustes → IA / Visión"
            EstimateFailure.NO_MODEL -> "falta el modelo de este proveedor; escríbelo en Ajustes → IA / Visión"
            EstimateFailure.NO_BASE_URL -> "falta la dirección del servidor compatible"
            EstimateFailure.BASE_URL_INVALID -> "la dirección del servidor compatible no es válida" +
                (if (rejection.detail == "https_not_supported") ": solo se admite http en la red local" else "")
            EstimateFailure.ADDRESS_NOT_LOCAL -> "la dirección del servidor compatible no está en la red local"
            EstimateFailure.SETTINGS_UNREADABLE -> "no se pudieron leer los ajustes o la clave guardada en este móvil"
            EstimateFailure.PHOTO_EMPTY -> "la foto está vacía"
            EstimateFailure.PHOTO_TOO_LARGE -> "la foto es demasiado grande para enviarla"
            EstimateFailure.PHOTO_UNREADABLE -> "no se pudo leer la foto"
            EstimateFailure.UNREACHABLE -> "no se pudo conectar con el proveedor (sin red, nombre no encontrado o conexión rechazada)"
            EstimateFailure.TIMEOUT -> "el proveedor tardó demasiado en responder"
            EstimateFailure.AUTHENTICATION -> "el proveedor rechazó la clave de API; revísala en Ajustes → IA / Visión"
            EstimateFailure.FORBIDDEN -> "la clave no tiene permiso para este modelo o esta función"
            EstimateFailure.QUOTA -> "la cuenta del proveedor no tiene saldo o cuota disponible"
            EstimateFailure.RATE_LIMITED -> "el proveedor limita las peticiones; espera antes de volver a enviar"
            EstimateFailure.OVERLOADED -> "el proveedor está saturado; vuelve a enviar más tarde"
            EstimateFailure.SERVER_ERROR -> "el proveedor respondió con un error suyo"
            EstimateFailure.MODEL_NOT_FOUND -> "el proveedor no reconoce ese modelo; revísalo en Ajustes → IA / Visión"
            EstimateFailure.REQUEST_REJECTED -> "el proveedor rechazó la petición (puede que el modelo no admita fotos)"
            EstimateFailure.REQUEST_TOO_LARGE -> "el proveedor rechazó la foto por tamaño"
            EstimateFailure.UNEXPECTED_STATUS -> "el proveedor respondió algo inesperado"
            EstimateFailure.REFUSED -> "el modelo se negó a estimar esta foto"
            EstimateFailure.TRUNCATED -> "la respuesta se cortó antes de terminar"
            EstimateFailure.MALFORMED_ENVELOPE -> "la respuesta del proveedor no tiene el formato esperado"
            EstimateFailure.NOT_JSON -> "la respuesta no es el JSON pedido"
            EstimateFailure.SCHEMA -> "la respuesta no sigue el esquema pedido"
            EstimateFailure.EMPTY -> "el modelo no encontró ningún alimento"
            EstimateFailure.INCOHERENT -> "la respuesta tiene valores incoherentes"
        }
        val codes = listOfNotNull(rejection.failure.code, rejection.httpStatus?.let { "HTTP $it" }, rejection.detail)
        return "$text (${codes.joinToString(", ")})"
    }

    fun rejected(rejection: EstimateRejection): String =
        "Sin estimación: ${cause(rejection)}. No se ha guardado nada y la foto se ha borrado."

    private fun grams(value: Grams): String = when (value) {
        is Grams.Known -> "${value.text.replace('.', ',')} g"
        Grams.Unknown -> "sin dato"
    }

    fun food(food: EstimatedFood): String = buildString {
        append(food.name)
        if (food.quantity.isNotBlank()) append(" · ${food.quantity}")
        append("\nHidratos ${grams(food.carbs)} · fibra ${grams(food.fiber)} · grasa ${grams(food.fat)} · " +
            "proteína ${grams(food.protein)}")
    }

    fun provenance(estimate: MealPhotoEstimate): String =
        "Estimado por ${PhotoNames.provider(estimate.provenance.provider)} · modelo ${estimate.provenance.model} · " +
            estimate.provenance.promptVersion

    fun reference(estimate: MealPhotoEstimate): String = "Referencia de tamaño: ${PhotoNames.reference(estimate)}"

    fun total(estimate: MealPhotoEstimate): String {
        val sum = estimate.foods.fold(java.math.BigDecimal.ZERO) { acc, food -> acc + java.math.BigDecimal(food.carbs.text) }
        return "Hidratos estimados: ${sum.stripTrailingZeros().toPlainString().replace('.', ',')} g en ${estimate.foods.size} alimentos"
    }

    fun outcome(outcome: PhotoImportOutcome): String = when (outcome) {
        is PhotoImportOutcome.Imported -> "Pasada a un borrador nuevo. Revísala en Comidas."
        is PhotoImportOutcome.AlreadyImported -> "Esta estimación ya estaba en un borrador; no se ha cambiado nada."
        is PhotoImportOutcome.Failed -> "No se ha pasado a borrador (${outcome.code})."
    }

    // Settings.
    const val SETTINGS_TITLE = "IA / Visión"
    const val SETTINGS_ABOUT = "Proveedor que estima los hidratos de una foto del plato. Cada proveedor guarda su " +
        "propia clave y su modelo: cambiar de proveedor no borra ni mezcla nada. La clave se guarda cifrada en este " +
        "móvil y no se vuelve a mostrar."
    const val PROVIDER = "Proveedor"
    const val MODEL = "Modelo"
    const val BASE_URL = "Dirección del servidor compatible (solo red local, http)"
    const val BASE_URL_HELP = "Por ejemplo, el nombre o la dirección de tu servidor en casa, con su puerto y la ruta " +
        "hasta /v1. Debe estar en tu red local."
    const val KEY = "Clave de API"
    const val KEY_NEW = "Nueva clave de API (puedes pegarla)"
    const val KEY_OPTIONAL = "Clave de API, si tu servidor la pide (puedes pegarla)"
    const val REMOVE_KEY = "Borrar la clave guardada"
    const val KEEP_KEY = "No borrar la clave"
    const val SAVE = "Guardar"
    const val SAVED = "Guardado."

    fun modelHelp(provider: EstimateProvider): String = when (provider) {
        EstimateProvider.ANTHROPIC -> "Viene escrito ${PhotoSettings.initialModel(provider)}; puedes cambiarlo por " +
            "otro modelo de Anthropic que admita fotos."
        EstimateProvider.OPENAI -> "Escribe un modelo de OpenAI que admita fotos y respuestas con esquema JSON."
        EstimateProvider.OPENAI_COMPATIBLE -> "Escribe el nombre del modelo tal como lo publica tu servidor; debe " +
            "admitir fotos."
    }

    fun keyState(state: PhotoSettingsForm.KeyState): String = when (state) {
        is PhotoSettingsForm.KeyState.Saved -> "Clave guardada" + (state.lastFour?.let { " (…$it)" } ?: "") +
            ". Para cambiarla escribe la nueva abajo."
        is PhotoSettingsForm.KeyState.WillReplace ->
            if (state.replacesSaved) "Al guardar, la nueva clave sustituye a la guardada." else "Al guardar, se guarda la nueva clave."
        PhotoSettingsForm.KeyState.WillRemove -> "Al guardar, se borra la clave guardada."
        PhotoSettingsForm.KeyState.None -> "No hay clave guardada para este proveedor."
    }

    fun readiness(setup: PhotoSetup): String = when (setup) {
        is PhotoSetup.Ready -> "Con estos valores se puede enviar: " + ready(setup)
        is PhotoSetup.NotReady -> "Con estos valores no se puede enviar: ${cause(setup.rejection)}."
    }
}

/** Views of the Escanear screen: pick a photo, send it, read the answer and pass it to a draft. */
internal class PhotoEstimateScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: PhotoEstimateModel,
    private val pick: () -> Unit,
    private val import: (PhotoAnswer, MealPhotoEstimate) -> Unit,
    private val openSettings: () -> Unit,
    private val repaint: () -> Unit,
    /** The weight of the connected scale right now, or why there is none; null when no scale is connected (ADR 0075). */
    private val weigh: (() -> org.bolusai.scale.ScaleUse)? = null,
) {
    private val views = PhotoViews(context, content)

    fun render() {
        views.label(PhotoEstimateText.TITLE, size = 18f, bold = true)
        views.label(PhotoEstimateText.ABOUT, "photo:about", 13f, ink = R.color.secondary_text)
        when (val setup = model.setup()) {
            is PhotoSetup.Ready -> views.label(PhotoEstimateText.ready(setup), "photo:setup")
            is PhotoSetup.NotReady -> {
                views.label(PhotoEstimateText.notReady(setup), "photo:setup", ink = R.color.error_text)
                views.button(PhotoEstimateText.OPEN_SETTINGS, "photo:open_settings", run = openSettings)
            }
        }
        views.label(PhotoEstimateText.PEN_HINT, "photo:pen_hint", 13f, ink = R.color.secondary_text)
        val busy = model.preparing || model.sending
        views.button(if (model.photo == null) PhotoEstimateText.PICK else PhotoEstimateText.PICK_OTHER, "photo:pick", !busy, pick)
        views.label(PhotoEstimateText.CAMERA, "photo:camera", 12f, ink = R.color.secondary_text)
        model.notice?.let { views.label(PhotoEstimateText.notice(it), "photo:notice", ink = R.color.error_text) }
        if (model.preparing) views.label(PhotoEstimateText.PREPARING, "photo:preparing")
        model.photo?.let { photo ->
            views.label(PhotoEstimateText.photo(photo.width, photo.height, photo.photo.bytes.size), "photo:ready")
            views.button(if (model.sending) PhotoEstimateText.SENDING else PhotoEstimateText.SEND, "photo:send",
                !model.sending && model.setup() is PhotoSetup.Ready) {
                // bolus_ai sends the weight the scale shows, when it shows one, with the photo.
                model.send((weigh?.invoke() as? org.bolusai.scale.ScaleUse.Grams)?.grams)
            }
            if (weigh != null) views.label(PhotoEstimateText.WITH_SCALE, "photo:with_scale", 13f, ink = R.color.secondary_text)
        }
        model.sentWeight?.let { views.label(PhotoEstimateText.sentWeight(it), "photo:sent_weight") }
        model.answer?.let(::answer)
        if (model.photo != null || model.answer != null) {
            views.button(PhotoEstimateText.DISCARD, "photo:discard", !model.sending) { model.discard(); repaint() }
        }
    }

    private fun answer(answer: PhotoAnswer) {
        when (val result = answer.result) {
            is EstimateResult.Rejected -> views.label(PhotoEstimateText.rejected(result.rejection), "photo:rejected",
                ink = R.color.error_text)
            is EstimateResult.Accepted -> {
                val estimate = result.estimate
                views.label(PhotoEstimateText.total(estimate), "photo:total", bold = true)
                views.label(PhotoEstimateText.reference(estimate), "photo:reference")
                estimate.foods.forEachIndexed { index, food -> views.label(PhotoEstimateText.food(food), "photo:food:$index") }
                views.label(PhotoEstimateText.provenance(estimate), "photo:provenance", 12f, ink = R.color.secondary_text)
                model.imported?.let { views.label(PhotoEstimateText.outcome(it), "photo:outcome", bold = true) }
                views.button(if (model.importing) PhotoEstimateText.IMPORTING else PhotoEstimateText.IMPORT, "photo:import",
                    !model.importing) { import(answer, estimate) }
            }
        }
    }
}

/** Views of Ajustes → IA / Visión: a plain form (ADR 0034) with one «Guardar». */
internal class PhotoSettingsScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: PhotoEstimateModel,
    private val repaint: () -> Unit,
) {
    private val views = PhotoViews(context, content)

    fun render() {
        model.openForm()
        views.label(PhotoEstimateText.SETTINGS_TITLE, size = 18f, bold = true)
        views.label(PhotoEstimateText.SETTINGS_ABOUT, "photo:settings:about", 13f, ink = R.color.secondary_text)
        model.formNotice?.let { views.label(PhotoEstimateText.notice(it), "photo:settings:notice", ink = R.color.error_text) }
        val form = model.form ?: return
        val provider = form.selected
        val fields = form.fields(provider)
        views.label(PhotoEstimateText.PROVIDER, size = 13f, ink = R.color.secondary_text)
        EstimateProvider.entries.forEach { option ->
            views.button((if (option == provider) "● " else "○ ") + PhotoNames.provider(option),
                "photo:settings:provider:${option.code}") { form.select(option); repaint() }
        }
        views.label(PhotoEstimateText.MODEL, size = 13f, ink = R.color.secondary_text)
        views.field("photo:settings:model", fields.model, PhotoEstimateText.MODEL, InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) { form.setModel(provider, it) }
        views.label(PhotoEstimateText.modelHelp(provider), "photo:settings:model_help", 12f, ink = R.color.secondary_text)
        if (provider == EstimateProvider.OPENAI_COMPATIBLE) {
            views.label(PhotoEstimateText.BASE_URL, size = 13f, ink = R.color.secondary_text)
            views.field("photo:settings:base_url", fields.baseUrl, PhotoEstimateText.BASE_URL,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI) { form.setBaseUrl(provider, it) }
            views.label(PhotoEstimateText.BASE_URL_HELP, size = 12f, ink = R.color.secondary_text)
        }
        views.label(PhotoEstimateText.KEY, size = 13f, ink = R.color.secondary_text)
        val state = form.keyState(provider)
        views.label(PhotoEstimateText.keyState(state), "photo:settings:key_state")
        val keyHint = if (provider == EstimateProvider.OPENAI_COMPATIBLE) PhotoEstimateText.KEY_OPTIONAL else PhotoEstimateText.KEY_NEW
        views.field("photo:settings:key", fields.newKey, keyHint,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, secret = true) { form.setNewKey(provider, it) }
        if (state is PhotoSettingsForm.KeyState.Saved) {
            views.button(PhotoEstimateText.REMOVE_KEY, "photo:settings:remove_key") { form.setRemoveKey(provider, true); repaint() }
        } else if (state == PhotoSettingsForm.KeyState.WillRemove) {
            views.button(PhotoEstimateText.KEEP_KEY, "photo:settings:remove_key") { form.setRemoveKey(provider, false); repaint() }
        }
        views.label(PhotoEstimateText.readiness(org.bolusai.mealphoto.PhotoSetups.check(form.preview())),
            "photo:settings:readiness", 13f)
        if (model.saved && !form.dirty) views.label(PhotoEstimateText.SAVED, "photo:settings:saved")
        views.button(PhotoEstimateText.SAVE, "photo:settings:save") { model.saveForm(); repaint() }
    }
}

/** The small set of views both screens draw; they own nothing. */
private class PhotoViews(private val context: Context, private val content: LinearLayout) {
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    fun label(text: String, tag: String? = null, size: Float = 15f, bold: Boolean = false, ink: Int = R.color.primary_text) =
        TextView(context).apply {
            this.text = text
            this.tag = tag
            textSize = size
            setTextColor(context.getColor(ink))
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setTextIsSelectable(true)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
            content.addView(this)
        }

    fun button(text: String, tag: String, enabled: Boolean = true, run: () -> Unit) = Button(context).apply {
        this.text = text
        this.tag = tag
        isAllCaps = false
        isEnabled = enabled
        setOnClickListener { run() }
        content.addView(this, LinearLayout.LayoutParams(-1, -2))
    }

    /** A text field. A [secret] field is never autofilled or saved by the system and shows dots, but accepts paste. */
    fun field(tag: String, value: String, hint: String, type: Int, secret: Boolean = false, changed: (String) -> Unit) =
        EditText(context).apply {
            this.tag = tag
            this.hint = hint
            contentDescription = hint
            // Single line first: setting it after the type would replace the dots of a password with plain text.
            isSingleLine = true
            inputType = type
            setText(value)
            if (secret) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                isSaveEnabled = false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) { changed(s?.toString().orEmpty()) }
            })
            content.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
}
