package org.bolusai.next.ui

import androidx.lifecycle.ViewModel
import org.bolusai.insulin.DoseEvent
import org.bolusai.insulin.DoseEvents
import org.bolusai.insulin.RapidInsulin
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealEvents
import org.bolusai.meallog.MealNote
import org.bolusai.meals.MealContent
import org.bolusai.meals.NutritionBasis
import org.bolusai.meals.draftField
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle

/** The period Historial lists and adds up (ADR 0045). */
internal sealed interface HistoryPeriod {
    /** The last seven days for the totals; the list goes back page by page (ADR 0036). */
    data object LastWeek : HistoryPeriod

    /** Whole local days, both included: the list and the totals cover only them. */
    data class Dates(val from: LocalDate, val to: LocalDate) : HistoryPeriod
}

internal enum class HistoryKind { DOSE, MEAL, EXERCISE }

/**
 * The form of one entry of Historial being edited (ADR 0045). The texts are what the user sees and types. [eventId] is
 * the idempotency key of the correction, chosen when the form opens and kept across retries of «Guardar».
 */
internal data class HistoryEdit(
    val targetId: String,
    val kind: HistoryKind,
    val eventId: String,
    val units: String = "",
    val carbs: String = "",
    val fiber: String = "",
    val fat: String = "",
    val protein: String = "",
    val name: String = "",
    val whenText: String,
    val note: String = "",
    /** ADR 0115: only of an exercise; blank minutes leave a running one running. */
    val minutes: String = "",
    val intensity: org.bolusai.exercise.ExerciseIntensity? = null,
    val running: Boolean = false,
    /** ADR 0129: only of a dose. */
    val insulin: RapidInsulin? = null,
)

/** What a «Guardar» of the form amounts to. Nothing is stored when the form still shows the entry as it is. */
internal sealed interface HistoryChange {
    data object Unchanged : HistoryChange
    data class Invalid(val code: String) : HistoryChange
    /** [insulin] is null when it was not changed (ADR 0129). */
    data class Dose(val unitsText: String, val takenAtEpochMs: Long, val note: String?, val insulin: RapidInsulin? = null) :
        HistoryChange
    data class Meal(val meal: MealNote, val takenAtEpochMs: Long, val note: String?) : HistoryChange
    data class Exercise(val startedAtEpochMs: Long, val minutes: Int?, val intensity: org.bolusai.exercise.ExerciseIntensity,
                        val note: String?) : HistoryChange
}

/**
 * Pure rules of the Historial form (ADR 0045): it fills the form from an entry and reads it back. It never invents a
 * value: a blank optional nutrient stays unknown, a time that cannot be read in the zone of the phone, or that the
 * zone makes ambiguous, is rejected, and a field still showing the stored value keeps it exactly.
 */
internal object HistoryEditing {
    const val UNITS_INVALID = "history.edit.units_missing_or_invalid"
    const val CARBS_INVALID = "history.edit.carbs_missing_or_invalid"
    const val QUANTITY_INVALID = "history.edit.quantity_invalid"
    const val TIME_INVALID = "history.edit.time_invalid"
    const val TIME_AMBIGUOUS = "history.edit.time_ambiguous"
    const val NAME_INVALID = "history.edit.name_invalid"
    const val NOTE_INVALID = "history.edit.note_invalid"
    const val DATES_INVALID = "history.dates.invalid"
    const val DATES_REVERSED = "history.dates.reversed"

    private val WHEN = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm").withResolverStyle(ResolverStyle.STRICT)
    private val DAY = DateTimeFormatter.ofPattern("dd/MM/uuuu").withResolverStyle(ResolverStyle.STRICT)

    fun whenText(epochMs: Long, zone: ZoneId): String = WHEN.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    fun dayText(date: LocalDate): String = DAY.format(date)

    fun dose(dose: DoseEvent.Dose, eventId: String, zone: ZoneId) = HistoryEdit(dose.eventId, HistoryKind.DOSE, eventId,
        units = DoseHistoryText.units(dose.unitsText), whenText = whenText(dose.takenAtEpochMs, zone), note = dose.note.orEmpty(),
        insulin = dose.insulinUsed)

    fun meal(meal: MealEvent.Meal, eventId: String, zone: ZoneId) = HistoryEdit(meal.eventId, HistoryKind.MEAL, eventId,
        carbs = MealLogText.grams(meal.carbsText), fiber = meal.fiberText?.let(MealLogText::grams).orEmpty(),
        fat = meal.fatText?.let(MealLogText::grams).orEmpty(), protein = meal.proteinText?.let(MealLogText::grams).orEmpty(),
        name = meal.name.orEmpty(), whenText = whenText(meal.takenAtEpochMs, zone), note = meal.note.orEmpty())

    /**
     * The instant typed in [text], or the stored one when the field still shows it (seconds are never lost). A local
     * time the zone skips or repeats has no single instant: it is rejected, never guessed. Basal (ADR 0046) reads its
     * form with the same rule; a new entry has no stored instant.
     */
    fun instant(text: String, zone: ZoneId, storedEpochMs: Long?): Pair<Long?, String?> {
        val typed = text.trim()
        if (storedEpochMs != null && typed == whenText(storedEpochMs, zone)) return storedEpochMs to null
        val local = try {
            LocalDateTime.parse(typed, WHEN)
        } catch (_: DateTimeParseException) {
            return null to TIME_INVALID
        }
        val offsets = zone.rules.getValidOffsets(local)
        if (offsets.size != 1) return null to TIME_AMBIGUOUS
        return local.toInstant(offsets.single()).toEpochMilli() to null
    }

    /** A stored quantity shown as typed keeps its exact text; anything else must be a valid decimal. */
    private fun quantity(text: String, stored: String?): DecimalInput {
        if (stored != null && text.trim() == MealLogText.grams(stored)) return DecimalInput.Valid(
            org.bolusai.profile.CanonicalDecimal(stored))
        return DecimalInputs.parse(text)
    }

    private fun note(text: String, valid: (String) -> Boolean): Pair<String?, Boolean> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null to true
        return trimmed to valid(trimmed)
    }

    fun dose(edit: HistoryEdit, original: DoseEvent.Dose, zone: ZoneId): HistoryChange {
        val units = (quantity(edit.units, original.unitsText) as? DecimalInput.Valid)?.value?.text
            ?.takeIf { it != "0" } ?: return HistoryChange.Invalid(UNITS_INVALID)
        val (at, timeCode) = instant(edit.whenText, zone, original.takenAtEpochMs)
        if (at == null) return HistoryChange.Invalid(checkNotNull(timeCode))
        val (note, noteValid) = note(edit.note, DoseEvents::isNote)
        if (!noteValid) return HistoryChange.Invalid(NOTE_INVALID)
        val insulin = edit.insulin?.takeIf { it != original.insulinUsed }
        if (units == original.unitsText && at == original.takenAtEpochMs && note == original.note && insulin == null) {
            return HistoryChange.Unchanged
        }
        return HistoryChange.Dose(units, at, note, insulin)
    }

    fun meal(edit: HistoryEdit, original: MealEvent.Meal, zone: ZoneId): HistoryChange {
        val carbs = (quantity(edit.carbs, original.carbsText) as? DecimalInput.Valid)?.value?.text
            ?: return HistoryChange.Invalid(CARBS_INVALID)
        fun optional(text: String, stored: String?): Pair<String?, Boolean> = when (val parsed = quantity(text, stored)) {
            DecimalInput.Blank -> null to true
            is DecimalInput.Invalid -> null to false
            is DecimalInput.Valid -> parsed.value.text to true
        }
        val nutrients = listOf(optional(edit.fiber, original.fiberText), optional(edit.fat, original.fatText),
            optional(edit.protein, original.proteinText))
        if (nutrients.any { !it.second }) return HistoryChange.Invalid(QUANTITY_INVALID)
        val (name, nameValid) = note(edit.name) { it.length <= MealEvents.MAX_NAME_LENGTH && it.none(Char::isISOControl) }
        if (!nameValid) return HistoryChange.Invalid(NAME_INVALID)
        val (at, timeCode) = instant(edit.whenText, zone, original.takenAtEpochMs)
        if (at == null) return HistoryChange.Invalid(checkNotNull(timeCode))
        val (note, noteValid) = note(edit.note, MealEvents::isNote)
        if (!noteValid) return HistoryChange.Invalid(NOTE_INVALID)
        val meal = MealNote(carbs, nutrients[0].first, nutrients[1].first, nutrients[2].first, name)
        if (meal == MealNote(original.carbsText, original.fiberText, original.fatText, original.proteinText, original.name) &&
            at == original.takenAtEpochMs && note == original.note) return HistoryChange.Unchanged
        return HistoryChange.Meal(meal, at, note)
    }

    /** The custom period typed as two dates, or the stable code of why it cannot be read. */
    fun dates(fromText: String, toText: String): Pair<HistoryPeriod.Dates?, String?> {
        val (from, to) = try {
            LocalDate.parse(fromText.trim(), DAY) to LocalDate.parse(toText.trim(), DAY)
        } catch (_: DateTimeParseException) {
            return null to DATES_INVALID
        }
        return if (from.isAfter(to)) null to DATES_REVERSED else HistoryPeriod.Dates(from, to) to null
    }

    /**
     * «Guardar en Mis platos» (Legacy «Guardar como favorito»): the meal of the form as a new dish to review and save
     * in its own form. The amounts of the log are total grams; a blank one stays missing, never zero.
     */
    fun dish(edit: HistoryEdit): MealContent = MealContent(name = draftField(edit.name.trim()),
        carbs = draftField(edit.carbs.trim()), fat = draftField(edit.fat.trim()), protein = draftField(edit.protein.trim()),
        fiber = draftField(edit.fiber.trim()), notes = draftField(edit.note.trim()), basis = NutritionBasis.TOTAL_GRAMS)
}

/**
 * What Historial keeps while the activity lives (ADR 0036, 0045): the entries shown, the stored calculations unfolded,
 * the period, the form being edited and the last message. Nothing here is stored on disk.
 */
internal class HistoryModel : ViewModel() {
    var shown = HistoryText.PAGE
    val open = mutableSetOf<String>()
    /** The meals whose «Cómo fue» is unfolded (ADR 0128). */
    val reviews = mutableSetOf<String>()
    /** Folded «Anotar dosis» and «Anotar comida» (ADR 0047); kept while Historial repaints. */
    val folds = mutableMapOf<String, Boolean>()
    var period: HistoryPeriod = HistoryPeriod.LastWeek
    /** Whether the two date fields of the custom period are shown. */
    var choosingDates = false
    var fromText = ""
    var toText = ""
    var edit: HistoryEdit? = null
    /** The stable code of the last rejected action, shown with its sentence until the next action. */
    var rejection: String? = null

    /** Leaving the screen starts it again from the last seven days. */
    fun reset() {
        shown = HistoryText.PAGE
        open.clear()
        reviews.clear()
        folds.clear()
        period = HistoryPeriod.LastWeek
        choosingDates = false
        fromText = ""
        toText = ""
        edit = null
        rejection = null
    }
}
