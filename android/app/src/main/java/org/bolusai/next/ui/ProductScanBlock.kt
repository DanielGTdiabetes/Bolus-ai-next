package org.bolusai.next.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.lifecycle.ViewModel
import org.bolusai.meals.DraftField
import org.bolusai.meals.MealFood
import org.bolusai.meals.MealFoodInput
import org.bolusai.meals.MealFoods
import org.bolusai.next.R
import org.bolusai.next.application.PlateFoods
import org.bolusai.next.mealphoto.PlateCamera
import org.bolusai.next.products.BarcodeDecoder
import org.bolusai.next.products.LumaFrame
import org.bolusai.next.products.ProductSource
import org.bolusai.next.products.ProductStore
import org.bolusai.next.products.SavedProduct
import org.bolusai.next.products.SavedProductRead
import org.bolusai.plate.PlateAmount
import org.bolusai.plate.PlateEntry
import org.bolusai.products.CodeRead
import org.bolusai.products.LookUpProduct
import org.bolusai.products.LookupResult
import org.bolusai.products.Nutrient
import org.bolusai.products.ProductBasis
import org.bolusai.products.ProductCauses
import org.bolusai.products.ProductChecks
import org.bolusai.products.ProductCode
import org.bolusai.products.ProductCodes
import org.bolusai.products.ProductNotice
import org.bolusai.products.ProductTransport
import org.bolusai.products.ProductValues
import org.bolusai.products.ScanAgreement
import org.bolusai.scale.ScaleUse
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** Texts of «Código de barras» (ADR 0117). Pure, so every cause has a tested message. */
internal object ProductScanText {
    const val TITLE = "Código de barras"
    const val SCAN = "Escanear código"
    const val CLOSE = "Cerrar cámara"
    const val AIM = "Acerca el código de barras hasta que se lea."
    const val NUMBER = "Número del código"
    const val SEARCH = "Buscar"
    const val SEARCH_AGAIN = "Volver a buscar"
    const val SEARCHING = "Buscando en Open Food Facts…"
    const val BY_HAND = "Escribir los valores de la etiqueta"
    const val NAME = "Producto"
    const val COMPARE = "Compara con la etiqueta y corrige lo que no coincida."
    const val CARBS_KIND = "Hidratos sin la fibra, como en las etiquetas europeas. Una etiqueta de EE. UU. los da con la fibra incluida."
    const val SOURCE = "Datos: Open Food Facts (licencia ODbL), escritos por voluntarios."
    const val USE_SCALE = "Usar el peso de la báscula"
    const val SCALE_NOT_FOR_MILLILITRES = "La báscula da gramos y estos valores son por 100 ml: escribe los mililitros."
    const val ADD = "Añadir a Mi plato"
    const val USE = "Usar en el bolo"
    const val DRAFT = "Pasar a borrador"
    const val DRAFTED = "Guardado en Comidas como borrador."
    const val DISCARD = "Descartar"
    const val NAME_MISSING = "Falta el nombre del producto."
    const val CARBS_MISSING = "Faltan los hidratos. Están en la etiqueta."
    const val NOT_NUMBERS = "Revisa los valores: tienen que ser gramos, sin signos."
    const val AMOUNT_MISSING = "Falta cuánto vas a comer."
    const val CAMERA_DENIED = "photo.camera.permission_denied"

    private val DAY = DateTimeFormatter.ofPattern("dd-MM-yyyy")

    fun per(basis: ProductBasis) = "Por 100 ${basis.unit}"
    fun amount(basis: ProductBasis) = if (basis == ProductBasis.GRAMS) "Peso (g)" else "Cantidad (ml)"
    fun code(code: ProductCode) = "Código ${code.text}"
    fun saved(atEpochMs: Long, zone: ZoneId) =
        "Valores que usaste el ${DAY.format(Instant.ofEpochMilli(atEpochMs).atZone(zone))}, guardados en este móvil."

    fun cause(code: String): String = when (code) {
        ProductCauses.CODE_BLANK -> "Escribe el número que hay bajo las barras"
        ProductCauses.CODE_NOT_DIGITS -> "El código solo lleva números"
        ProductCauses.CODE_LENGTH -> "El código tiene que tener 8, 12 o 13 números"
        ProductCauses.CODE_CHECK_DIGIT -> "El número no es correcto: su última cifra no cuadra con las demás"
        ProductCauses.CODE_IN_STORE -> "Es un código propio de la tienda, no del producto, y no se puede buscar. Escribe los valores de la etiqueta"
        ProductCauses.UNKNOWN -> "Open Food Facts no tiene este producto. Escribe los valores de la etiqueta"
        ProductCauses.RATE_LIMITED -> "Se han hecho demasiadas búsquedas seguidas. Espera un minuto o escribe los valores"
        ProductCauses.SERVER_ERROR -> "Open Food Facts tiene un fallo en su servidor. Prueba más tarde o escribe los valores"
        ProductCauses.OFFLINE -> "Sin conexión a Internet. Escribe los valores de la etiqueta"
        ProductCauses.TIMED_OUT -> "Open Food Facts ha tardado demasiado en responder. Prueba otra vez o escribe los valores"
        ProductCauses.CONNECTION_FAILED -> "No se ha podido conectar con Open Food Facts. Prueba otra vez o escribe los valores"
        ProductCauses.OTHER_PRODUCT -> "Open Food Facts ha respondido con otro producto. Escribe los valores de la etiqueta"
        ProductCauses.UNEXPECTED_STATUS, ProductCauses.NOT_JSON, ProductCauses.UNEXPECTED_ANSWER, ProductCauses.TOO_LARGE ->
            "No se entiende la respuesta de Open Food Facts. Escribe los valores de la etiqueta"
        PlateCamera.UNAVAILABLE -> "No se puede abrir la cámara. Escribe el número"
        CAMERA_DENIED -> "Falta el permiso de la cámara. Escribe el número"
        else -> if (code.startsWith("product.storage")) "No se han podido leer o guardar los productos usados en este móvil"
            else "No se ha podido completar"
    } + " ($code)."

    fun notice(notice: ProductNotice): String = when (notice) {
        ProductNotice.PER_SERVING -> "Se anotaron por ración y están pasados a 100: compáralos con la etiqueta."
        ProductNotice.PACKAGE_IN_MILLILITRES -> "El envase va en mililitros y los datos dicen por 100 g: mira cuál pone la etiqueta."
        ProductNotice.BASIS_UNKNOWN -> "No dice si son por 100 g o por 100 ml: míralo en la etiqueta."
    }

    const val CHAIN_OWN = "Es un código corto de una cadena de tiendas: comprueba que sea este producto."

    /** Why a value was left blank; null when it is there or the label simply does not give it. */
    fun rejected(name: String, value: Nutrient): String? = (value as? Nutrient.Rejected)?.let {
        "$name: " + when (it.cause) {
            ProductCauses.NEGATIVE -> "el dato es negativo"
            ProductCauses.OVER_100 -> "el dato pasa de 100 g por cada 100"
            ProductCauses.WRONG_UNIT -> "el dato no viene en gramos"
            ProductCauses.SUM_OVER_100 -> "hidratos, grasa y proteína suman más de 100 g por cada 100"
            else -> "el dato no se puede usar"
        } + " (${it.cause})."
    }

    fun rejected(values: ProductValues): List<String> = listOfNotNull(rejected("Hidratos", values.carbs),
        rejected("Fibra", values.fiber), rejected("Grasa", values.fat), rejected("Proteína", values.protein))
}

/** The values of a product, per 100, as the person sees and corrects them. */
internal class ProductForm(
    val code: ProductCode?,
    var name: String = "",
    var basis: ProductBasis = ProductBasis.GRAMS,
    values: ProductValues? = null,
    val source: ProductSource = ProductSource.LABEL,
    val savedAt: Long? = null,
    val lines: List<String> = emptyList(),
) {
    private fun text(value: Nutrient?) = (value as? Nutrient.Known)?.text.orEmpty()
    var carbs = text(values?.carbs)
    var fiber = text(values?.fiber)
    var fat = text(values?.fat)
    var protein = text(values?.protein)
    var amount = ""
}

/** «Código de barras» (ADR 0117). The code leaves the phone only when it is scanned or «Buscar» is pressed. */
internal class ProductScanModel(
    private val store: ProductStore,
    transport: ProductTransport,
    private val clock: () -> Long,
    private val ids: () -> String,
    private val worker: Executor = Executors.newSingleThreadExecutor(),
    private val main: (() -> Unit) -> Unit = { task -> Handler(Looper.getMainLooper()).post(task) },
) : ViewModel() {
    /** What the person decided to eat: the food of the plate and the values to keep for the next time. */
    data class Portion(val entry: PlateEntry, val saved: SavedProduct?)

    private val lookup = LookUpProduct(transport)
    private val decoder = BarcodeDecoder()
    @Volatile private var agreement = ScanAgreement()
    private var request = 0

    var changed: (() -> Unit)? = null
    var scanning = false
        private set
    var searching = false
        private set
    var number = ""
    var code: ProductCode? = null
        private set
    var failure: String? = null
        private set
    var form: ProductForm? = null
        private set
    var formError: String? = null
        private set
    /** What the last button said, next to it. */
    var notice: String? = null
    var importing = false

    fun openCamera() {
        clear()
        agreement = ScanAgreement()
        scanning = true
    }

    fun closeCamera() { scanning = false }

    fun cameraFailed(cause: String) {
        scanning = false
        failure = cause
        changed?.invoke()
    }

    /** One frame, on the camera's thread. Two frames in a row must agree before the code is taken. */
    fun frame(frame: LumaFrame) {
        val agreed = decoder.decode(frame)?.let(agreement::offer) ?: return
        main { if (scanning) { scanning = false; number = agreed.text; found(agreed) } }
    }

    /** «Buscar» with the number typed. */
    fun search() {
        scanning = false
        when (val read = ProductCodes.typed(number)) {
            is CodeRead.Invalid -> { reset(); failure = read.cause; changed?.invoke() }
            is CodeRead.Valid -> found(read.code)
        }
    }

    /** A code already used answers with the values kept, without a connection. */
    private fun found(read: ProductCode) {
        when (val saved = store.find(read)) {
            is SavedProductRead.Failed -> ask(read, saved.code)
            is SavedProductRead.Available -> {
                val product = saved.product ?: return ask(read)
                reset()
                code = read
                form = ProductForm(read, product.name, product.basis, product.values, product.source, product.atEpochMs)
                changed?.invoke()
            }
        }
    }

    fun searchAgain() { code?.let { ask(it) } }

    private fun ask(asked: ProductCode, storeFailure: String? = null) {
        val kept = form
        reset()
        val current = request
        code = asked
        searching = true
        notice = storeFailure?.let(ProductScanText::cause)
        changed?.invoke()
        worker.execute {
            val result = lookup.find(asked)
            main {
                if (current == request) {
                    searching = false
                    when (result) {
                        // «Volver a buscar» that fails leaves the values that were there.
                        is LookupResult.Failed -> { failure = result.cause; form = kept }
                        is LookupResult.Found -> result.product.let { product ->
                            form = ProductForm(asked, product.name ?: product.brands.orEmpty(), product.basis, product.values,
                                ProductSource.OPEN_FOOD_FACTS, lines = product.notices.map(ProductScanText::notice) +
                                    ProductScanText.rejected(product.values))
                        }
                    }
                    changed?.invoke()
                }
            }
        }
    }

    /** The values are written from the label, for the code in hand or for none. */
    fun byHand() {
        val kept = code
        reset()
        code = kept
        form = ProductForm(kept)
    }

    /** The food of the plate for what the form says, or null with its cause in [formError]. */
    fun portion(): Portion? {
        val form = form ?: return null
        val read = (MealFoods.read(form.name.ifBlank { "-" }, "", form.carbs, form.fat, form.protein, form.fiber) as? MealFoodInput.Valid)?.food
        fun known(field: DraftField) = ProductChecks.typed((field as? DraftField.Entered)?.text)
        val values = read?.let { ProductChecks.together(ProductValues(known(it.carbs), known(it.fiber), known(it.fat), known(it.protein))) }
        val amount = PlateFoods.amount(form.amount)
        formError = when {
            form.name.isBlank() -> ProductScanText.NAME_MISSING
            read == null || values == null -> ProductScanText.NOT_NUMBERS
            ProductScanText.rejected(values).isNotEmpty() -> ProductScanText.rejected(values).first()
            values.carbs == Nutrient.Missing -> ProductScanText.CARBS_MISSING
            amount == null -> if (form.amount.isBlank()) ProductScanText.AMOUNT_MISSING else PlateText.AMOUNT_INVALID
            else -> null
        }
        if (formError != null || read == null || values == null || amount == null) return null
        val per100: MealFood = read
        val now = clock()
        // A number of the shop names its label, not a product: it is not kept for the next time.
        val saved = form.code?.takeIf { !it.inStore }
            ?.let { SavedProduct(it, now, per100.name.let { name -> (name as DraftField.Entered).text }, form.basis, values, form.source) }
        return Portion(PlateFoods.product("product:${ids()}", now, per100, PlateAmount(amount, form.basis.unit), form.code?.text,
            form.source == ProductSource.OPEN_FOOD_FACTS), saved)
    }

    /** The portion is on the plate or in a draft: its values are kept and the card is ready for another product. */
    fun done(portion: Portion, said: String) {
        val failed = portion.saved?.let(store::save)
        clear()
        notice = said + failed?.let { " " + ProductScanText.cause(it) }.orEmpty()
    }

    private fun reset() {
        request++
        searching = false
        code = null
        failure = null
        form = null
        formError = null
        notice = null
    }

    /** Drops the product in hand; an answer on its way is ignored when it arrives. */
    fun clear() {
        reset()
        scanning = false
        number = ""
        importing = false
    }

    override fun onCleared() {
        changed = null
        clear()
        (worker as? java.util.concurrent.ExecutorService)?.shutdown()
        store.close()
    }
}

/** The card of Escanear. */
internal class ProductScanScreen(
    private val context: Context,
    private val parent: LinearLayout,
    private val model: ProductScanModel,
    private val openCamera: () -> Unit,
    private val cameraPreview: View?,
    /** The weight of the connected scale, or why there is none; null without a scale. */
    private val weigh: (() -> ScaleUse)?,
    /** Adds the portion to «Mi plato»; with `true` the plate also goes to Bolo. */
    private val add: (ProductScanModel.Portion, Boolean) -> Unit,
    private val draft: (ProductScanModel.Portion) -> Unit,
    private val repaint: () -> Unit,
    private val zone: ZoneId,
) {
    private val kit = FormKit(context)
    private val ui = kit.views

    fun render() {
        val card = ui.card(parent, "product")
        val opener = Pieces(context).row(card, R.drawable.ic_box, DuoTone.VIOLET, ProductScanText.TITLE, null, 48)
        opener.setPadding(0, 0, 0, kit.dp(10))
        if (model.scanning && cameraPreview != null) {
            (cameraPreview.parent as? ViewGroup)?.removeView(cameraPreview)
            ui.help(card, ProductScanText.AIM, "product:aim")
            card.addView(cameraPreview, LinearLayout.LayoutParams(-1, (context.resources.displayMetrics.heightPixels * CAMERA_SHARE).toInt()))
            ui.secondary(card, ProductScanText.CLOSE, "product:camera_close", true) { model.closeCamera(); repaint() }
        } else {
            ui.secondary(card, ProductScanText.SCAN, "product:scan", !model.searching, openCamera)
        }
        kit.field(card, ProductScanText.NUMBER, "product:number", model.number) { model.number = it }.apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        ui.secondary(card, if (model.searching) ProductScanText.SEARCHING else ProductScanText.SEARCH, "product:search", !model.searching) {
            model.search()
        }
        model.failure?.let { ui.text(card, ProductScanText.cause(it), "product:failure", ink = R.color.error_text) }
        model.notice?.let { ui.text(card, it, "product:notice", bold = true) }
        val form = model.form
        if (form == null) {
            if (!model.searching) ui.secondary(card, ProductScanText.BY_HAND, "product:by_hand", true) { model.byHand(); repaint() }
            return
        }
        ui.divider(card)
        form(card, form)
    }

    private fun form(card: LinearLayout, form: ProductForm) {
        form.code?.let { ui.help(card, ProductScanText.code(it), "product:code") }
        form.savedAt?.let {
            ui.help(card, ProductScanText.saved(it, zone), "product:saved")
            ui.secondary(card, ProductScanText.SEARCH_AGAIN, "product:search_again", true) { model.searchAgain() }
        }
        if (form.code?.chainOwn == true) ui.notice(card, ProductScanText.CHAIN_OWN, "product:chain")
        form.lines.forEachIndexed { index, line -> ui.notice(card, line, "product:line:$index") }
        kit.field(card, ProductScanText.NAME, "product:name", form.name) { form.name = it }.words()
        if (form.source == ProductSource.OPEN_FOOD_FACTS) ui.help(card, ProductScanText.COMPARE, "product:compare")
        kit.choices(card, ProductBasis.entries.map { basis ->
            FormKit.Option(ProductScanText.per(basis), "product:basis:${basis.code}", form.basis == basis) { form.basis = basis; repaint() }
        })
        val first = kit.columns(card)
        kit.field(kit.cell(first), "Hidratos (g)", "product:carbs", form.carbs) { form.carbs = it }
        kit.field(kit.cell(first), "Fibra (g)", "product:fiber", form.fiber) { form.fiber = it }.hint = MISSING
        val second = kit.columns(card)
        kit.field(kit.cell(second), "Grasa (g)", "product:fat", form.fat) { form.fat = it }.hint = MISSING
        kit.field(kit.cell(second), "Proteína (g)", "product:protein", form.protein) { form.protein = it }.hint = MISSING
        ui.help(card, ProductScanText.CARBS_KIND, "product:carbs_kind")
        val amount = kit.field(card, ProductScanText.amount(form.basis), "product:amount", form.amount) { form.amount = it }
        if (weigh != null) {
            if (form.basis == ProductBasis.MILLILITRES) ui.help(card, ProductScanText.SCALE_NOT_FOR_MILLILITRES, "product:scale_cause")
            else {
                val cause = ui.help(card, "", "product:scale_cause").apply { visibility = View.GONE }
                ui.secondary(card, ProductScanText.USE_SCALE, "product:use_scale", true) {
                    val use = weigh.invoke()
                    if (use is ScaleUse.Grams) {
                        val grams = use.grams.toString()
                        amount.setText(grams)
                    }
                    cause.text = (use as? ScaleUse.Unavailable)?.let { ScaleText.cause(it.code) }.orEmpty()
                    cause.visibility = if (use is ScaleUse.Unavailable) View.VISIBLE else View.GONE
                }
            }
        }
        model.formError?.let { ui.text(card, it, "product:error", ink = R.color.error_text) }
        ui.primary(card, ProductScanText.ADD, "product:add", !model.importing) { portion { add(it, false) } }
        val others = kit.columns(card)
        ui.secondary(kit.cell(others), ProductScanText.USE, "product:use_in_bolus", !model.importing) { portion { add(it, true) } }
        ui.secondary(kit.cell(others), ProductScanText.DRAFT, "product:draft", !model.importing) { portion(draft) }
        ui.danger(card, ProductScanText.DISCARD, "product:discard", !model.importing) { model.clear(); repaint() }
        if (form.source == ProductSource.OPEN_FOOD_FACTS) ui.help(card, ProductScanText.SOURCE, "product:source")
    }

    private fun portion(run: (ProductScanModel.Portion) -> Unit) { model.portion()?.let(run) ?: repaint() }

    private companion object {
        const val MISSING = "Sin dato"

        /** Part of the screen height the camera takes. Layout only. */
        const val CAMERA_SHARE = 0.35f
    }
}
