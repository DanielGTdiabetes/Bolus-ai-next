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
    const val PEN_HINT = "Si puedes, deja junto al plato tu pluma de insulina entera y a la misma altura que la comida: " +
        "sirve de referencia de tamaño."
    const val TAKE = "Hacer foto"
    const val TAKE_OTHER = "Hacer otra foto"
    const val PICK = "Elegir de la galería"
    const val PICK_OTHER = "Elegir otra de la galería"
    const val SHOOT = "Disparar"
    const val CAPTURING = "Haciendo la foto…"
    const val CAMERA_CLOSE = "Cerrar la cámara"
    const val NOTE = "Comentario (opcional)"
    const val NOTE_HINT = "Qué lleva el plato, cómo está hecho o cuánto hay. Se envía con la foto."

    const val PREPARING = "Preparando la foto…"
    const val SEND = "Enviar"
    const val SENDING = "Enviando la foto y esperando la respuesta…"
    const val DISCARD = "Descartar"
    const val IMPORT = "Pasar a borrador"
    const val IMPORTING = "Pasando a borrador…"
    const val USE_IN_BOLUS = "Usar en el bolo"
    const val NOT_USED_BUSY = "Guardada en un borrador de Comidas, pero no se ha podido elegir para el bolo porque " +
        "se estaba guardando otra comida. Pulsa otra vez «Usar en el bolo»."
    const val OPEN_SETTINGS = "Ajustes de IA / Visión"
    const val WITH_SCALE = "Con la báscula conectada, el peso que marque al pulsar «Enviar» acompaña a la foto."
    const val ADD_TO_PLATE = "Añadir a Mi plato"
    const val WITH_PLATE = "Con la foto se envían los nombres de lo que ya hay en Mi plato, para no contarlo dos veces."
    fun sentWeight(grams: Int): String = "Peso enviado con la foto: $grams g."

    fun ready(setup: PhotoSetup.Ready): String =
        "Proveedor: ${PhotoNames.provider(setup.provider)} · modelo ${setup.model}."

    fun notReady(setup: PhotoSetup.NotReady): String =
        "No se puede enviar: ${cause(setup.rejection)} (${PhotoNames.provider(setup.provider)})."

    fun photo(width: Int, height: Int, bytes: Int): String =
        "Foto lista: $width × $height px, ${(bytes + 1023) / 1024} KB, sin ubicación ni otros datos de la foto original."

    fun notice(code: String): String = when (code) {
        PlatePhotos.UNREADABLE -> "No se pudo leer la foto ($code)."
        PhotoEstimateModel.CAMERA_PERMISSION_DENIED -> "Next no tiene permiso para usar la cámara. Puedes darlo en " +
            "los ajustes del sistema o elegir una foto de la galería ($code)."
        org.bolusai.next.mealphoto.PlateCamera.UNAVAILABLE -> "No se pudo abrir la cámara trasera; puedes elegir una " +
            "foto de la galería ($code)."
        org.bolusai.next.mealphoto.PlateCamera.CAPTURE_FAILED -> "No se pudo hacer la foto; vuelve a intentarlo ($code)."
        org.bolusai.scale.ScaleCodes.TARE_PENDING, org.bolusai.scale.ScaleCodes.BOWL_LIFTED -> "No se ha enviado: el peso de la " +
            "báscula no es solo el de este alimento. ${ScaleText.cause(code)}"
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

/**
 * Views of the Escanear screen: take a photo with the camera or pick one, add a note, send them, read the answer and
 * use it in Bolo or pass it to a draft.
 */
internal class PhotoEstimateScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: PhotoEstimateModel,
    private val pick: () -> Unit,
    /** Asks for the camera permission when needed and opens the camera (ADR 0094). */
    private val openCamera: () -> Unit,
    /** The camera preview while the camera is open; null when it is closed. */
    private val cameraPreview: View?,
    /** Presses the shutter. */
    private val shoot: () -> Unit,
    /** Saves the answer as a draft of its own. */
    private val import: (PhotoAnswer, MealPhotoEstimate) -> Unit,
    /** ADR 0121: adds the answer to «Mi plato»; with `true` the whole plate also goes to Bolo. */
    private val addToPlate: (PhotoAnswer, MealPhotoEstimate, Boolean) -> Unit,
    private val openSettings: () -> Unit,
    private val repaint: () -> Unit,
    /** The weight of the connected scale right now, or why there is none; null when no scale is connected (ADR 0075). */
    private val weigh: (() -> org.bolusai.scale.ScaleUse)? = null,
    /** The names of what is already on «Mi plato» (ADR 0121). */
    private val alreadyOnPlate: List<String> = emptyList(),
) {
    private val views = PhotoViews(context, content)
    private val kit = FormKit(context)

    /** The photo in memory, reduced to what the frame needs. Null when it cannot be decoded: the empty plate is shown. */
    private fun shown(bytes: ByteArray): android.graphics.Bitmap? {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= context.resources.displayMetrics.widthPixels) sample *= 2
        return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
    }

    fun render() {
        // Only the real cause when nothing can be sent; the provider, model and prompt are in the draft notes.
        (model.setup() as? PhotoSetup.NotReady)?.let { setup ->
            views.label(PhotoEstimateText.notReady(setup), "photo:setup", ink = R.color.error_text)
            views.button(PhotoEstimateText.OPEN_SETTINGS, "photo:open_settings", run = openSettings)
        }
        val busy = model.preparing || model.sending || model.capturing
        val hasPhoto = model.photo != null
        if (model.cameraOpen && cameraPreview != null) {
            (cameraPreview.parent as? android.view.ViewGroup)?.removeView(cameraPreview)
            content.addView(cameraPreview, LinearLayout.LayoutParams(-1,
                (context.resources.displayMetrics.heightPixels * CAMERA_SHARE).toInt()))
            views.button(if (model.capturing) PhotoEstimateText.CAPTURING else PhotoEstimateText.SHOOT, "photo:shoot",
                !model.capturing) { shoot() }
            views.button(PhotoEstimateText.CAMERA_CLOSE, "photo:camera_close", !model.capturing) {
                model.closeCamera(); repaint()
            }
            views.button(if (hasPhoto) PhotoEstimateText.PICK_OTHER else PhotoEstimateText.PICK, "photo:pick", !busy, run = pick)
        } else {
            // ADR 0126: the viewfinder shows the photo that would be sent, or the empty plate until there is one.
            content.addView(Viewfinder(context, model.photo?.let { shown(it.photo.bytes) }), LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = kit.dp(14)
            })
            val row = kit.columns(content)
            views.button(if (hasPhoto) PhotoEstimateText.TAKE_OTHER else PhotoEstimateText.TAKE, "photo:take", !busy, kit.cell(row)) { openCamera() }
                .also { if (!hasPhoto) Surfaces.primary(it) } // ADR 0103: the photo is what this screen starts with
            views.button(if (hasPhoto) PhotoEstimateText.PICK_OTHER else PhotoEstimateText.PICK, "photo:pick", !busy, kit.cell(row)) { pick() }
        }
        views.label(PhotoEstimateText.PEN_HINT, "photo:pen_hint", 13f, ink = R.color.secondary_text)
        model.notice?.let { views.label(PhotoEstimateText.notice(it), "photo:notice", ink = R.color.error_text) }
        views.label(PhotoEstimateText.NOTE, size = 13f, ink = R.color.secondary_text)
        views.field("photo:note", model.note, PhotoEstimateText.NOTE_HINT,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
            multiLine = true, maxLength = org.bolusai.mealphoto.PlatePhoto.MAX_NOTE_CHARS, enabled = !model.sending) {
            model.note = it
        }
        if (model.preparing) views.label(PhotoEstimateText.PREPARING, "photo:preparing")
        model.photo?.let { photo ->
            views.label(PhotoEstimateText.photo(photo.width, photo.height, photo.photo.bytes.size), "photo:ready")
            views.button(if (model.sending) PhotoEstimateText.SENDING else PhotoEstimateText.SEND, "photo:send",
                !model.sending && model.setup() is PhotoSetup.Ready) {
                // bolus_ai sends the weight the scale shows, when it shows one, with the photo.
                val use = weigh?.invoke()
                val held = (use as? org.bolusai.scale.ScaleUse.Unavailable)?.code
                    ?.takeIf { it == org.bolusai.scale.ScaleCodes.TARE_PENDING || it == org.bolusai.scale.ScaleCodes.BOWL_LIFTED }
                if (held != null) model.notWeighed(held)
                else model.send((use as? org.bolusai.scale.ScaleUse.Grams)?.grams, alreadyOnPlate)
            }.also { Surfaces.primary(it) } // ADR 0103: with a photo, sending it is the main action
            if (alreadyOnPlate.isNotEmpty()) views.label(PhotoEstimateText.WITH_PLATE, "photo:with_plate", 13f, ink = R.color.secondary_text)
            if (weigh != null) views.label(PhotoEstimateText.WITH_SCALE, "photo:with_scale", 13f, ink = R.color.secondary_text)
        }
        model.sentWeight?.let { views.label(PhotoEstimateText.sentWeight(it), "photo:sent_weight") }
        model.answer?.let(::answer)
        if (model.photo != null || model.answer != null) {
            views.button(PhotoEstimateText.DISCARD, "photo:discard", !model.sending) { model.discard(); repaint() }
                .also { Surfaces.danger(it) }
        }
    }

    private fun answer(answer: PhotoAnswer) {
        when (val result = answer.result) {
            is EstimateResult.Rejected -> views.label(PhotoEstimateText.rejected(result.rejection), "photo:rejected",
                ink = R.color.error_text)
            is EstimateResult.Accepted -> {
                val estimate = result.estimate
                views.label(PhotoEstimateText.total(estimate), "photo:total", 20f, bold = true, ink = R.color.carbs_text)
                views.label(PhotoEstimateText.reference(estimate), "photo:reference", 13f, ink = R.color.secondary_text)
                val foods = kit.views.card(content)
                estimate.foods.forEachIndexed { index, food ->
                    if (index > 0) kit.views.divider(foods)
                    val (name, detail) = PhotoEstimateText.food(food).split("\n", limit = 2).let { it[0] to it.getOrNull(1) }
                    Pieces(context).row(foods, R.drawable.ic_meal, DuoTone.AMBER, name, detail, 40, titleTag = "photo:food:$index")
                }
                model.imported?.let { views.label(PhotoEstimateText.outcome(it), "photo:outcome", bold = true) }
                if (model.notUsedBusy) views.label(PhotoEstimateText.NOT_USED_BUSY, "photo:not_used", ink = R.color.error_text)
                // Owner report 2026-12-11: the estimate goes to the calculation from here, without a detour by Comidas.
                views.button(PhotoEstimateText.USE_IN_BOLUS, "photo:use_in_bolus", !model.importing) {
                    addToPlate(answer, estimate, true)
                }.also { Surfaces.primary(it) }
                model.plateNotice?.let { views.label(it, "photo:plate_notice", bold = true) }
                // On the plate it is one meal with the rest: a draft of its own would be the same food twice.
                if (!model.onPlate) {
                    views.button(PhotoEstimateText.ADD_TO_PLATE, "photo:add_to_plate", !model.importing) { addToPlate(answer, estimate, false) }
                    views.button(if (model.importing) PhotoEstimateText.IMPORTING else PhotoEstimateText.IMPORT, "photo:import",
                        !model.importing) { import(answer, estimate) }
                }
            }
        }
    }

    private companion object {
        /** Part of the screen height the camera preview takes. Layout only. */
        const val CAMERA_SHARE = 0.55f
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
        views.label(PhotoEstimateText.SETTINGS_ABOUT, "photo:settings:about", 13f, ink = R.color.secondary_text)
        model.formNotice?.let { views.label(PhotoEstimateText.notice(it), "photo:settings:notice", ink = R.color.error_text) }
        val form = model.form ?: return
        val provider = form.selected
        val fields = form.fields(provider)
        views.label(PhotoEstimateText.PROVIDER, size = 13f, ink = R.color.secondary_text)
        FormKit(context).choices(content, EstimateProvider.entries.map { option ->
            FormKit.Option(PhotoNames.provider(option), "photo:settings:provider:${option.code}", option == provider) { form.select(option); repaint() }
        })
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
            views.button(PhotoEstimateText.REMOVE_KEY, "photo:settings:remove_key") { form.setRemoveKey(provider, true); repaint() }.also { Surfaces.danger(it) }
        } else if (state == PhotoSettingsForm.KeyState.WillRemove) {
            views.button(PhotoEstimateText.KEEP_KEY, "photo:settings:remove_key") { form.setRemoveKey(provider, false); repaint() }
        }
        views.label(PhotoEstimateText.readiness(org.bolusai.mealphoto.PhotoSetups.check(form.preview())),
            "photo:settings:readiness", 13f)
        if (model.saved && !form.dirty) views.label(PhotoEstimateText.SAVED, "photo:settings:saved")
        views.button(PhotoEstimateText.SAVE, "photo:settings:save") { model.saveForm(); repaint() }.also { Surfaces.primary(it) }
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

    fun button(text: String, tag: String, enabled: Boolean = true, parent: LinearLayout = content, run: () -> Unit) = Button(context).apply {
        this.text = text
        this.tag = tag
        isAllCaps = false
        isEnabled = enabled
        setOnClickListener { run() }
        parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        Surfaces.button(this) // ADR 0103
    }

    /** A text field. A [secret] field is never autofilled or saved by the system and shows dots, but accepts paste. */
    fun field(
        tag: String,
        value: String,
        hint: String,
        type: Int,
        secret: Boolean = false,
        multiLine: Boolean = false,
        maxLength: Int? = null,
        enabled: Boolean = true,
        changed: (String) -> Unit,
    ) =
        EditText(context).apply {
            this.tag = tag
            this.hint = hint
            contentDescription = hint
            // Single line first: setting it after the type would replace the dots of a password with plain text.
            isSingleLine = !multiLine
            if (multiLine) { minLines = 2; maxLines = 6 }
            inputType = type
            maxLength?.let { filters = arrayOf(android.text.InputFilter.LengthFilter(it)) }
            isEnabled = enabled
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
            Surfaces.field(this) // ADR 0103
        }
}
