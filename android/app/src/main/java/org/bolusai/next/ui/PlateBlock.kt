package org.bolusai.next.ui

import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.graphics.drawable.toDrawable
import androidx.lifecycle.ViewModel
import org.bolusai.meals.DraftField
import org.bolusai.meals.MealFood
import org.bolusai.meals.MealFoodInput
import org.bolusai.meals.MealFoods
import org.bolusai.next.R
import org.bolusai.next.application.PlateFoods
import org.bolusai.next.plate.ClosablePlateStore
import org.bolusai.plate.NutrientTotal
import org.bolusai.plate.OpenPlate
import org.bolusai.plate.PlateAppend
import org.bolusai.plate.PlateCodes
import org.bolusai.plate.PlateEntry
import org.bolusai.plate.PlateEvent
import org.bolusai.plate.PlateOrigin
import org.bolusai.plate.PlateRead
import org.bolusai.plate.PlateRules
import org.bolusai.plate.PlateState
import org.bolusai.plate.PlateTotals
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Texts of «Mi plato» (ADR 0121). Pure, so every state has a tested message. */
internal object PlateText {
    const val TITLE = "Mi plato"
    const val EMPTY = "Sin alimentos. Se añaden con una foto, desde Alimentos o a mano."
    const val USE = "Usar en el bolo"
    const val USING = "Pasando al bolo…"
    const val EMPTY_IT = "Vaciar el plato"
    const val EMPTY_QUESTION = "¿Vaciar Mi plato? Se quitan todos sus alimentos."
    const val HAND = "Añadir a mano"
    const val HAND_NAME = "Alimento"
    const val HAND_CARBS_MISSING = "Faltan los hidratos."
    const val HAND_INVALID = "Revisa los datos: hace falta un nombre y cantidades en gramos, sin signos."
    const val ADD = "Añadir al plato"
    const val CANCEL = "Cancelar"
    const val SAVE = "Guardar"
    const val AMOUNT_INVALID = "La cantidad no es válida."
    const val REMOVE = "Quitar"
    const val NOT_USED_BUSY = "No se ha podido elegir para el bolo porque se estaba guardando otra comida. Pulsa otra vez."
    const val CHANGED_MEANWHILE = "El plato ha cambiado mientras se pasaba al bolo. Pulsa otra vez."
    const val CHANGED_IN_MEALS = "Has cambiado en Comidas la comida hecha con este plato. ¿La sustituyo por lo que hay ahora en Mi plato?"
    const val REPLACE = "Sustituir"
    const val CLOSES = "Mi plato se cierra con esta dosis."
    const val UNVERIFIED = "No se puede leer el registro de dosis: los alimentos que pueden tener ya su dosis no se muestran."
    const val YES = "Sí, es de Mi plato"
    const val NO = "No"

    private val HOUR = DateTimeFormatter.ofPattern("HH:mm")
    private val DAY_HOUR = DateTimeFormatter.ofPattern("dd-MM, HH:mm")

    fun at(epochMs: Long, now: Long, zone: ZoneId): String {
        val local = Instant.ofEpochMilli(epochMs).atZone(zone)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return (if (local.toLocalDate() == today) HOUR else DAY_HOUR).format(local)
    }

    fun comma(text: String) = text.replace('.', ',')

    fun count(entries: Int) = if (entries == 1) "1 alimento" else "$entries alimentos"

    fun started(plate: OpenPlate, now: Long, zone: ZoneId): String =
        "${count(plate.entries.size)} · empezado: ${at(plate.startedAtEpochMs, now, zone)}"

    /** «Hidratos: 45 g», or what is missing and where, with the known part never shown as the total. */
    fun total(name: String, total: NutrientTotal): String = when {
        total.total != null -> "$name: ${comma(total.total!!)} g"
        else -> "$name: sin dato en ${total.missingIn.joinToString(", ")}" + (total.atLeast?.let { " · al menos ${comma(it)} g" } ?: "")
    }

    fun others(totals: PlateTotals): List<Pair<String, String>> = listOf(
        "fiber" to total("Fibra", totals.fiber), "fat" to total("Grasa", totals.fat), "protein" to total("Proteína", totals.protein))

    private fun grams(field: DraftField) = when (field) {
        DraftField.Missing -> "sin dato"
        is DraftField.Entered -> "${comma(field.text)} g"
    }

    fun amount(entry: PlateEntry): String? = entry.amount?.let { "${comma(it.text)} ${it.unit}" }
        ?: (entry.food.quantity as? DraftField.Entered)?.text

    fun entry(entry: PlateEntry, now: Long, zone: ZoneId): String =
        listOfNotNull(entry.name, amount(entry), at(entry.atEpochMs, now, zone)).joinToString(" · ")

    fun nutrients(food: MealFood): String = "Hidratos ${grams(food.carbs)} · fibra ${grams(food.fiber)} · grasa ${grams(food.fat)} · " +
        "proteína ${grams(food.protein)}"

    fun added(plate: OpenPlate?): String = "Añadido a Mi plato" +
        (plate?.let { ". ${total("Hidratos", PlateTotals.of(it.entries).carbs)} en ${count(it.entries.size)}" } ?: "") + "."

    fun failure(code: String): String = when (code) {
        PlateCodes.ALREADY_ADDED -> "Ya se había añadido a Mi plato ($code)."
        PlateCodes.UNSUPPORTED_SCHEMA, PlateCodes.CORRUPT_ROW, PlateCodes.READ_FAILED -> "No se puede leer Mi plato ($code)."
        else -> "No se ha podido guardar en Mi plato ($code)."
    }

    fun notClosed(code: String) = "La dosis está anotada, pero Mi plato no se ha podido cerrar ($code). Vacíalo para no contarlo otra vez."

    /** A dose noted after the first food and not linked to the plate: it may already hold it. */
    fun doseSince(atEpochMs: Long, now: Long, zone: ZoneId) =
        "Hay una dosis anotada (${at(atEpochMs, now, zone)}) después de empezar este plato. Si era para él, vacíalo."

    fun isItThisPlate(plate: OpenPlate, now: Long, zone: ZoneId) =
        "Mi plato sigue abierto (${total("hidratos", PlateTotals.of(plate.entries).carbs)}, ${started(plate, now, zone)}). ¿Esta dosis es de ese plato?"

    fun dosedBefore(atEpochMs: Long, now: Long, zone: ZoneId) = "Esta comida ya tiene su dosis (${at(atEpochMs, now, zone)})."

    fun offer(plate: OpenPlate, now: Long, zone: ZoneId) =
        "${total("Hidratos", PlateTotals.of(plate.entries).carbs)} · ${started(plate, now, zone)}"
}

/**
 * The plate in progress while the activity lives. Everything it holds of the plate comes from the store; the rest is
 * what is being typed and whether Bolo has the plate.
 */
internal class PlateModel(private val store: ClosablePlateStore, private val clock: () -> Long, private val ids: () -> String) : ViewModel() {
    /** The plate as Bolo's manual carbohydrates hold it. */
    data class Handed(val plateId: String, val entries: List<PlateEntry>, val carbs: String)
    class HandForm { var name = ""; var carbs = ""; var fiber = ""; var fat = ""; var protein = "" }

    var state: PlateState? = null
        private set
    var readFailure: String? = null
        private set
    var rejection: String? = null
    /** What the last «Usar en el bolo» or addition said, next to the buttons. */
    var notice: String? = null
    var notClosed: String? = null
    var using = false
    var handed: Handed? = null
    /** A plate already dosed or changed whose meal the person chose again in Comidas. */
    var reusedPlateId: String? = null
    /** The meal already asked out of Bolo, so a store that cannot clear it is not asked again and again. */
    var clearedFor: String? = null

    var editing: String? = null
    var editText = ""
    var editInvalid = false
    /** Null follows the number of foods: a long plate starts folded so its total and button stay at hand. */
    var listOpen: Boolean? = null
    var hand: HandForm? = null
    var handError: String? = null

    val open: OpenPlate? get() = state?.open
    private var notedDoses: () -> Set<String>? = { null }

    /** [notedDoses] are the ids of every dose of the ledger, or null when it cannot be read. */
    fun load(notedDoses: () -> Set<String>? = this.notedDoses) {
        this.notedDoses = notedDoses
        when (val read = store.read()) {
            is PlateRead.Failed -> { state = null; readFailure = read.code }
            is PlateRead.Available -> { state = PlateRules.state(read.events, notedDoses()); readFailure = null }
        }
    }

    private fun append(events: List<PlateEvent>): Boolean {
        // A plate chosen again in Comidas stops being the person's choice as soon as that plate changes.
        if (reusedPlateId == open?.id) reusedPlateId = null
        clearedFor = null
        val outcome = store.append(events)
        rejection = (outcome as? PlateAppend.Rejected)?.code
        notice = null
        load()
        return rejection == null
    }

    fun newId(): String = ids()
    fun now(): Long = clock()
    fun add(entries: List<PlateEntry>): Boolean = append(entries.map(PlateEvent::Added))
    fun remove(entryId: String): Boolean = append(listOf(PlateEvent.Removed(clock(), entryId)))
    fun empty(): Boolean = open?.let { append(listOf(PlateEvent.Emptied(clock(), it.id))) } ?: false
    fun used(plateId: String, draftRevision: Long): Boolean = append(listOf(PlateEvent.Used(clock(), plateId, draftRevision)))

    /** Called right before the dose is noted. The dose is noted whatever this says; a failure is told. */
    fun dosing(doseEventId: String, plateId: String, entryIds: List<String>) {
        notClosed = if (append(listOf(PlateEvent.Dosing(clock(), plateId, doseEventId, entryIds)))) null else rejection
        rejection = null
    }

    fun edit(entry: PlateEntry) {
        editing = if (editing == entry.id) null else entry.id
        editText = entry.amount?.text.orEmpty()
        editInvalid = false
    }

    fun saveEdit(): Boolean {
        val plate = open ?: return false
        val entry = plate.entries.singleOrNull { it.id == editing } ?: return false
        val corrected = PlateFoods.corrected(plate, entry, editText)
        editInvalid = corrected == null
        if (corrected == null) return false
        if (!append(listOf(PlateEvent.Corrected(clock(), entry.id, corrected.first, corrected.second)))) return false
        editing = null
        return true
    }

    fun addHand(): Boolean {
        val form = hand ?: return false
        val food = (MealFoods.read(form.name, "", form.carbs, form.fat, form.protein, form.fiber) as? MealFoodInput.Valid)?.food
        handError = when {
            food == null -> PlateText.HAND_INVALID
            food.carbs == DraftField.Missing -> PlateText.HAND_CARBS_MISSING
            else -> null
        }
        if (food == null || handError != null || !add(listOf(PlateFoods.hand(newId(), now(), food)))) return false
        hand = null
        return true
    }

    /**
     * The foods a dose calculated now would dose, or null when it is not a dose of the plate. [mealId] is the meal the
     * calculation uses, null with the carbohydrates typed by hand.
     */
    fun covering(mealId: String?, manual: Boolean): List<String>? {
        val plate = open ?: return null
        val covered = when {
            manual -> plate.entryIds.takeIf { handed?.plateId == plate.id }
            PlateRules.plateOf(mealId) == plate.id -> plate.usedEntryIds
            else -> null
        }
        return covered?.takeIf { it.isNotEmpty() }
    }

    /** The meal [mealId] in Bolo no longer says what the plate says, and the person did not choose it again. */
    fun outOfStep(mealId: String?): Boolean {
        val plateId = PlateRules.plateOf(mealId) ?: return false
        if (state == null || plateId == reusedPlateId) return false
        return open?.let { it.id == plateId && it.draftCurrent } != true
    }

    override fun onCleared() = store.close()
}

/** The card of «Mi plato», the same in Escanear and Alimentos; [tag] tells them apart. */
internal class PlateScreen(
    private val context: Context,
    private val model: PlateModel,
    private val tag: String,
    private val useTag: String,
    private val zone: ZoneId,
    /** When a dose not linked to the plate was noted after its first food, or null. */
    private val doseSince: Long?,
    private val use: () -> Unit,
    /** The plate changed: Bolo follows it and the screen is painted again. */
    private val changed: () -> Unit,
    private val repaint: () -> Unit,
    /** With the drawn plate over the card, where the plate is what the screen is about. */
    private val picture: Boolean = false,
) {
    private val kit = FormKit(context)
    private val ui = kit.views

    fun render(parent: LinearLayout, whenEmpty: Boolean) {
        val plate = model.open
        if (plate == null && !whenEmpty && model.readFailure == null && model.rejection == null) return
        val now = model.now()
        val totals = plate?.let { PlateTotals.of(it.entries) }
        if (picture && plate != null && totals != null) picture(parent, plate, totals)
        val card = kit.card(parent, PlateText.TITLE, tag)
        if (plate == null) {
            if (model.readFailure == null) ui.help(card, PlateText.EMPTY, "$tag:empty")
            messages(card)
            if (model.readFailure == null) hand(card)
            return
        }
        checkNotNull(totals)
        ui.help(card, PlateText.started(plate, now, zone), "$tag:started")
        ui.text(card, totals.carbs.total?.let { context.getString(R.string.foods_plate_total, it) }
            ?: PlateText.total("Hidratos", totals.carbs), "$tag:total", 20f, bold = true, ink = R.color.carbs_text)
        PlateText.others(totals).forEach { (name, line) -> ui.help(card, line, "$tag:total:$name") }
        doseSince?.let { ui.notice(card, PlateText.doseSince(it, now, zone), "$tag:dose_since") }
        ui.primary(card, if (model.using) PlateText.USING else PlateText.USE, useTag, !model.using, use)
        messages(card)
        val open = model.listOpen ?: (plate.entries.size <= SHORT)
        if (plate.entries.size > SHORT) {
            ui.inline(card, if (open) "Ocultar los alimentos" else "Ver los ${plate.entries.size} alimentos", "$tag:list", true) {
                model.listOpen = !open; repaint()
            }
        }
        // The newest is always in view, so what was just added can be checked and corrected.
        plate.entries.forEachIndexed { index, entry ->
            if (open || index == plate.entries.lastIndex) entry(card, index, entry, now)
        }
        hand(card)
        ui.danger(card, PlateText.EMPTY_IT, "$tag:clear", !model.using) {
            android.app.AlertDialog.Builder(context).setMessage(PlateText.EMPTY_QUESTION)
                .setNegativeButton(PlateText.CANCEL, null)
                .setPositiveButton(PlateText.EMPTY_IT) { _, _ -> model.empty(); changed() }.show()
        }
    }

    /** ADR 0126: the plate with its ring in Escanear. Without the three amounts of every food there is no ring to draw. */
    private fun picture(parent: LinearLayout, plate: OpenPlate, totals: PlateTotals) {
        val amounts = listOf(totals.carbs, totals.protein, totals.fat).map { it.total?.toDoubleOrNull() }
        val parts = if (amounts.any { it == null }) emptyList() else
            listOf(R.color.carbs_fill, R.color.tone_teal, R.color.tone_violet).mapIndexed { index, ink -> Part(amounts[index]!!, ink) }
        parent.addView(PlatePicture(context).show(parts, PlateText.count(plate.entries.size),
            totals.carbs.total?.let { "${PlateText.comma(it)} g" } ?: "sin dato", context.getString(R.string.plate_carbs)),
            LinearLayout.LayoutParams(-1, -2).apply { marginStart = -parent.paddingLeft; marginEnd = -parent.paddingRight })
    }

    private fun messages(card: LinearLayout) {
        if (model.state?.unverified == true) ui.notice(card, PlateText.UNVERIFIED, "$tag:unverified")
        model.notice?.let { ui.text(card, it, "$tag:notice") }
        (model.readFailure ?: model.rejection)?.let {
            ui.text(card, PlateText.failure(it), "$tag:failure", ink = R.color.error_text)
        }
    }

    private fun entry(card: LinearLayout, index: Int, entry: PlateEntry, now: Long) {
        ui.divider(card)
        val (icon, tone) = when (entry.origin) {
            PlateOrigin.PHOTO -> R.drawable.ic_camera to DuoTone.VIOLET
            PlateOrigin.BARCODE -> R.drawable.ic_box to DuoTone.BLUE
            PlateOrigin.CATALOG -> R.drawable.ic_book to DuoTone.TEAL
            PlateOrigin.HAND -> R.drawable.ic_meal to DuoTone.AMBER
        }
        val line = Pieces(context).row(card, icon, tone, PlateText.entry(entry, now, zone), null, 40, titleTag = "$tag:item:$index")
        val words = Pieces.words(line)
        ui.help(words, PlateText.nutrients(entry.food), "$tag:item:$index:nutrients")
        if (entry.amount != null) {
            words.isClickable = true
            words.isFocusable = true
            words.tag = "$tag:edit:$index"
            words.contentDescription = "Corregir la cantidad de ${PlateText.entry(entry, now, zone)}"
            words.background = android.graphics.drawable.RippleDrawable(PressFeedback.ripple(context), null,
                android.graphics.Color.WHITE.toDrawable())
            words.setOnClickListener { model.edit(entry); repaint() }
        }
        ui.inline(line, PlateText.REMOVE, "$tag:remove:$index", !model.using) { model.remove(entry.id); changed() }
        if (model.editing != entry.id) return
        kit.field(card, "Cantidad (${entry.amount?.unit})", "$tag:amount", model.editText) { model.editText = it }
        if (model.editInvalid) ui.text(card, PlateText.AMOUNT_INVALID, "$tag:amount:invalid", ink = R.color.error_text)
        ui.primary(card, PlateText.SAVE, "$tag:amount:save", !model.using) { if (model.saveEdit()) changed() else repaint() }
    }

    private fun hand(card: LinearLayout) {
        val form = model.hand ?: run {
            ui.secondary(card, PlateText.HAND, "$tag:hand", true) { model.hand = PlateModel.HandForm(); model.handError = null; repaint() }
            return
        }
        kit.field(card, PlateText.HAND_NAME, "$tag:hand:name", form.name) { form.name = it }.words()
        val first = kit.columns(card)
        kit.field(kit.cell(first), "Hidratos (g)", "$tag:hand:carbs", form.carbs) { form.carbs = it }
        kit.field(kit.cell(first), "Fibra (g), opcional", "$tag:hand:fiber", form.fiber) { form.fiber = it }
        val second = kit.columns(card)
        kit.field(kit.cell(second), "Grasa (g), opcional", "$tag:hand:fat", form.fat) { form.fat = it }
        kit.field(kit.cell(second), "Proteína (g), opcional", "$tag:hand:protein", form.protein) { form.protein = it }
        model.handError?.let { ui.text(card, it, "$tag:hand:error", ink = R.color.error_text) }
        ui.primary(card, PlateText.ADD, "$tag:hand:add", !model.using) { if (model.addHand()) changed() else repaint() }
        ui.secondary(card, PlateText.CANCEL, "$tag:hand:cancel", true) { model.hand = null; repaint() }
    }

    private companion object {
        /** Up to this many foods the list is always shown whole. Layout only. */
        const val SHORT = 3
    }
}

/** Turns a number field of [FormKit] into one for words. */
internal fun EditText.words() {
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
}

/** Bolo offers the plate in progress while it is not using it (as the MyFitnessPal meals, ADR 0108); it never picks it. */
internal class PlateOffer(private val context: Context, private val model: PlateModel, private val zone: ZoneId) {
    fun render(parent: LinearLayout, inBolus: Boolean, doseSince: Long?, use: () -> Unit) {
        val plate = model.open?.takeIf { !inBolus }
        if (plate == null && model.notClosed == null) return
        val ui = ProfileViews(context)
        val card = ui.card(parent, "plate:offer")
        ui.title(card, PlateText.TITLE)
        model.notClosed?.let { ui.text(card, PlateText.notClosed(it), "plate:offer:not_closed", ink = R.color.error_text) }
        if (plate == null) return
        val now = model.now()
        ui.text(card, PlateText.offer(plate, now, zone), "plate:offer:total")
        doseSince?.let { ui.notice(card, PlateText.doseSince(it, now, zone), "plate:offer:dose_since") }
        (model.rejection?.let(PlateText::failure) ?: model.notice)?.let { ui.text(card, it, "plate:offer:notice", ink = R.color.error_text) }
        ui.secondary(card, if (model.using) PlateText.USING else PlateText.USE, "plate:offer:use", !model.using, use)
    }
}
