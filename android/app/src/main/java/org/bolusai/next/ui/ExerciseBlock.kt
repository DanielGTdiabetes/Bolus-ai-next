package org.bolusai.next.ui

import android.content.Context
import android.text.InputType
import android.widget.LinearLayout
import androidx.lifecycle.ViewModel
import org.bolusai.exercise.ExerciseAlertRules
import org.bolusai.exercise.ExerciseAppendOutcome
import org.bolusai.exercise.ExerciseEvent
import org.bolusai.exercise.ExerciseEvents
import org.bolusai.exercise.ExerciseHistory
import org.bolusai.exercise.ExerciseIntensity
import org.bolusai.exercise.ExerciseLogCodes
import org.bolusai.exercise.ExerciseLogRead
import org.bolusai.next.R
import org.bolusai.next.exercise.ClosableExerciseLog
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Pure text of the exercise log (ADR 0115), testable without views. */
internal object ExerciseText {
    const val TITLE = "Anotar ejercicio"
    /** Fold of the exercise notes in Historial. */
    const val FOLD = "exercise:card"
    const val START = "Empezó (dd/mm/aaaa hh:mm)"
    const val MINUTES = "Minutos"
    const val MINUTES_RUNNING = "Minutos (en blanco, sigue en marcha)"
    const val INTENSITY = "Intensidad"
    const val SAVE = "Guardar"
    const val START_NOW = "Empezar ahora"
    const val FINISH = "Terminar"
    const val RUNNING_TITLE = "Ejercicio en marcha"
    const val RUNNING_ASK = "¿Ya has terminado? Pulsa «Terminar» o escribe en Historial los minutos que duró."
    const val LOW_ALERT = "Avisar antes de una baja con ejercicio"
    const val LOW_ALERT_HELP = "Con ejercicio anotado en Historial, el riesgo de hipoglucemia avisa con " +
        "${ExerciseAlertRules.DURING_LOW_AT_OR_BELOW_MGDL} mg/dL o menos mientras dura y con " +
        "${ExerciseAlertRules.AFTER_LOW_AT_OR_BELOW_MGDL} mg/dL o menos hasta ${ExerciseAlertRules.AFTER_HOURS} horas " +
        "después de terminar. Solo con los avisos activados."

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

    fun unavailable(code: String) = "Registro de ejercicio no disponible ($code)"

    fun intensity(intensity: ExerciseIntensity): String = when (intensity) {
        ExerciseIntensity.LOW -> "Baja"
        ExerciseIntensity.MODERATE -> "Moderada"
        ExerciseIntensity.HIGH -> "Alta"
    }

    /** What was noted, without its hour: the minutes, or that it still runs, and the intensity. */
    fun content(session: ExerciseEvent.Session): String =
        (session.durationMinutes?.let { "$it min" } ?: "en marcha") + " · intensidad ${intensity(session.intensity).lowercase()}"

    fun line(session: ExerciseEvent.Session, zone: ZoneId) =
        "${DoseHistoryText.time(session.startedAtEpochMs, zone)} · ${content(session)}"

    /** «Desde las 18:05», with the date when the session began another day. */
    fun since(session: ExerciseEvent.Session, zone: ZoneId, nowEpochMs: Long): String {
        val began = Instant.ofEpochMilli(session.startedAtEpochMs).atZone(zone)
        val today = Instant.ofEpochMilli(nowEpochMs).atZone(zone).toLocalDate()
        return if (began.toLocalDate() == today) "Desde las ${CLOCK.format(began)}"
        else "Desde el ${DoseHistoryText.time(session.startedAtEpochMs, zone)}"
    }

    fun running(session: ExerciseEvent.Session, zone: ZoneId, nowEpochMs: Long) =
        "${since(session, zone, nowEpochMs)} · intensidad ${intensity(session.intensity).lowercase()}"

    fun saved(session: ExerciseEvent.Session, zone: ZoneId) = "Guardado: ${line(session, zone)}."

    fun voidQuestion(session: ExerciseEvent.Session, zone: ZoneId) =
        "¿Anular el ejercicio ${line(session, zone)}? Dejará de contar para el aviso de baja con ejercicio."

    /** The cause of a rejected note in plain words, or null when the code is not of the exercise log. */
    fun cause(code: String): String? = when (code) {
        ExerciseEditing.INTENSITY_MISSING -> "Elige la intensidad"
        ExerciseLogCodes.INVALID_DURATION -> "Escribe los minutos, un número entero entre 1 y ${ExerciseEvents.MAX_MINUTES}"
        ExerciseEditing.FINISH_TOO_LONG -> "Lleva más de ${ExerciseEvents.MAX_MINUTES} minutos en marcha: edítalo en la lista " +
            "de abajo con los minutos que duró"
        ExerciseLogCodes.STARTED_AFTER_NOTE -> "La hora no puede ser posterior a ahora"
        ExerciseLogCodes.ALREADY_RUNNING -> "Ya hay un ejercicio en marcha; termínalo antes"
        else -> null
    }
}

/** Pure rules of the exercise form and of its editing in Historial (ADR 0115). Nothing is filled in for the person. */
internal object ExerciseEditing {
    const val INTENSITY_MISSING = "exercise.edit.intensity_missing"
    const val FINISH_TOO_LONG = "exercise.edit.finish_too_long"

    /** Whole minutes, or null when the text is not a number the log takes. */
    fun minutes(text: String): Int? = text.trim().takeIf { it.length in 1..4 && it.all { c -> c in '0'..'9' } }?.toInt()
        ?.takeIf { it in 1..ExerciseEvents.MAX_MINUTES }

    fun edit(session: ExerciseEvent.Session, eventId: String, zone: ZoneId) = HistoryEdit(session.eventId,
        HistoryKind.EXERCISE, eventId, whenText = HistoryEditing.whenText(session.startedAtEpochMs, zone),
        note = session.note.orEmpty(), minutes = session.durationMinutes?.toString().orEmpty(), intensity = session.intensity,
        running = session.running)

    /** A session still running keeps running with the minutes blank; one that ended needs them. */
    fun read(edit: HistoryEdit, original: ExerciseEvent.Session, zone: ZoneId): HistoryChange {
        val (at, code) = HistoryEditing.instant(edit.whenText, zone, original.startedAtEpochMs)
        if (at == null) return HistoryChange.Invalid(checkNotNull(code))
        val minutes = if (original.running && edit.minutes.isBlank()) null
            else minutes(edit.minutes) ?: return HistoryChange.Invalid(ExerciseLogCodes.INVALID_DURATION)
        val intensity = edit.intensity ?: return HistoryChange.Invalid(INTENSITY_MISSING)
        val note = edit.note.trim().ifEmpty { null }
        if (note != null && !ExerciseEvents.isNote(note)) return HistoryChange.Invalid(HistoryEditing.NOTE_INVALID)
        if (at == original.startedAtEpochMs && minutes == original.durationMinutes && intensity == original.intensity &&
            note == original.note) return HistoryChange.Unchanged
        return HistoryChange.Exercise(at, minutes, intensity, note)
    }
}

/**
 * State of the local exercise log (ADR 0115). The log is the source of truth: this model caches the last read, the form
 * being typed and the last message.
 */
internal class ExerciseModel(
    private val store: ClosableExerciseLog,
    val log: ExerciseHistory,
    private val newId: () -> String,
) : ViewModel() {
    var state: ExerciseLogRead? = null
        private set
    var rejection: String? = null
        private set
    /** What the last action stored, shown until the next one. */
    var saved: ExerciseEvent.Session? = null
        private set
    /** Null until the form is drawn: it then starts at the hour of that moment, and the person changes it. */
    var typedStart: String? = null
    var typedMinutes = ""
    var intensity: ExerciseIntensity? = null

    /** Told after something was stored, so the glucose alerts look again with the new exercise. */
    var stored: () -> Unit = {}

    private val sessions get() = (state as? ExerciseLogRead.Available)?.state?.sessions.orEmpty()
    val running: ExerciseEvent.Session? get() = sessions.firstOrNull { it.running }

    fun session(eventId: String): ExerciseEvent.Session? = sessions.firstOrNull { it.eventId == eventId }

    fun load() {
        state = log.read()
    }

    /** Reads the log again after an append made with [eventId]; returns its rejection, or null when it is stored. */
    fun applied(outcome: ExerciseAppendOutcome, eventId: String): String? {
        load()
        rejection = (outcome as? ExerciseAppendOutcome.Rejected)?.code
        saved = if (rejection == null) session(eventId) else null
        if (rejection == null) stored()
        return rejection
    }

    private fun refuse(code: String) {
        rejection = code
        saved = null
    }

    /** «Guardar» of the form. */
    fun save(zone: ZoneId) {
        val (at, code) = HistoryEditing.instant(typedStart.orEmpty(), zone, null)
        if (at == null) return refuse(checkNotNull(code))
        val minutes = ExerciseEditing.minutes(typedMinutes) ?: return refuse(ExerciseLogCodes.INVALID_DURATION)
        val chosen = intensity ?: return refuse(ExerciseEditing.INTENSITY_MISSING)
        val id = newId()
        if (applied(log.note(id, at, minutes, chosen), id) == null) clear()
    }

    fun start() {
        val chosen = intensity ?: return refuse(ExerciseEditing.INTENSITY_MISSING)
        val id = newId()
        if (applied(log.start(id, chosen), id) == null) clear()
    }

    fun finish() {
        val session = running ?: return
        val id = newId()
        if (applied(log.finish(id, session), id) == ExerciseLogCodes.INVALID_DURATION) refuse(ExerciseEditing.FINISH_TOO_LONG)
    }

    /** The edited form of Historial, as a correction of [original]. Its message is the one of that form, not of this one. */
    fun corrected(eventId: String, original: ExerciseEvent.Session, change: HistoryChange.Exercise): String? = quiet(
        log.correct(eventId, original, change.startedAtEpochMs, change.minutes, change.intensity, change.note))

    fun voided(target: ExerciseEvent.Session): String? = quiet(log.void(newId(), target.eventId))

    private fun quiet(outcome: ExerciseAppendOutcome): String? {
        load()
        rejection = null
        saved = null
        val code = (outcome as? ExerciseAppendOutcome.Rejected)?.code
        if (code == null) stored()
        return code
    }

    private fun clear() {
        typedStart = null
        typedMinutes = ""
        intensity = null
    }

    /** Leaving the screen forgets what was typed and the last message; what is stored stays. */
    fun reset() {
        clear()
        rejection = null
        saved = null
    }

    override fun onCleared() = store.close()
}

/**
 * Views of the exercise log (ADR 0115): [renderNotes] is «Anotar ejercicio» in Historial, which lists, edits and voids
 * the sessions; [renderRunning] is the card of Compañero while one has no end. The model stores; the activity repaints.
 */
internal class ExerciseScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: ExerciseModel,
    private val zone: ZoneId,
    private val nowEpochMs: Long,
    private val refresh: () -> Unit,
) {
    private val kit = FormKit(context)

    private fun outcome(box: LinearLayout, tag: String) {
        model.rejection?.let { kit.views.text(box, HistoryText.rejected(it), "$tag:rejected", 15f, false, R.color.error_text) }
        model.saved?.let { kit.views.text(box, ExerciseText.saved(it, zone), "$tag:saved") }
    }

    fun renderNotes(folds: MutableMap<String, Boolean>) {
        val running = model.running
        val box = kit.fold(content, ExerciseText.TITLE,
            running?.let { "En marcha · ${ExerciseText.running(it, zone, nowEpochMs)}" }, ExerciseText.FOLD,
            folds[ExerciseText.FOLD] ?: false) { folds[ExerciseText.FOLD] = it }
        kit.foldIcon(content, ExerciseText.FOLD, R.drawable.ic_exercise, DuoTone.GREEN)
        val read = model.state
        if (read !is ExerciseLogRead.Available) {
            kit.views.text(box, ExerciseText.unavailable((read as? ExerciseLogRead.Failed)?.code ?: "exercise_log.read_pending"),
                "exercise:state", 15f, false, R.color.error_text)
            return
        }
        if (running != null) {
            kit.views.text(box, "${ExerciseText.RUNNING_TITLE}. ${ExerciseText.running(running, zone, nowEpochMs)}",
                "exercise:running")
            kit.views.secondary(box, ExerciseText.FINISH, "exercise:finish", true) { model.finish(); refresh() }
        }
        kit.views.help(box, ExerciseText.INTENSITY)
        intensities(kit, box, "exercise:intensity", model.intensity) { model.intensity = it; refresh() }
        // ADR 0126: starting one now first; under it, the fields of one already done.
        if (running == null) {
            kit.views.secondary(box, ExerciseText.START_NOW, "exercise:start_now", true) { model.start(); refresh() }
        }
        val start = model.typedStart ?: HistoryEditing.whenText(nowEpochMs, zone).also { model.typedStart = it }
        kit.field(box, ExerciseText.START, "exercise:start", start) { model.typedStart = it }
            .inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_NORMAL
        kit.field(box, ExerciseText.MINUTES, "exercise:minutes", model.typedMinutes) { model.typedMinutes = it }
            .inputType = InputType.TYPE_CLASS_NUMBER
        outcome(box, "exercise")
        kit.views.primary(box, ExerciseText.SAVE, "exercise:save", true) { model.save(zone); refresh() }
    }

    /** Compañero asks for the end of a session that has none; nothing is drawn otherwise. */
    fun renderRunning() {
        val running = model.running
        if (running == null && model.saved == null) return
        val box = kit.card(content, running?.let { ExerciseText.RUNNING_TITLE } ?: "Ejercicio terminado", "exercise:companion")
        if (running != null) {
            // ADR 0126: the minutes gone in the ring, which goes round once an hour like the hand of a clock.
            val minutes = ((nowEpochMs - running.startedAtEpochMs) / 60_000L).coerceAtLeast(0)
            box.addView(ShareArc(context, 12f).show((minutes % 60) / 60.0, R.color.glucose_in, "$minutes", "min", 40f),
                LinearLayout.LayoutParams(kit.dp(140), kit.dp(140)).apply {
                    gravity = android.view.Gravity.CENTER_HORIZONTAL
                    topMargin = kit.dp(6)
                    bottomMargin = kit.dp(10)
                })
            kit.views.text(box, ExerciseText.running(running, zone, nowEpochMs), "exercise:companion:since")
            kit.views.help(box, ExerciseText.RUNNING_ASK, "exercise:companion:ask")
        }
        outcome(box, "exercise:companion")
        if (running != null) {
            kit.views.primary(box, ExerciseText.FINISH, "exercise:companion:finish", true) { model.finish(); refresh() }
        }
    }

    companion object {
        /** The three intensities as buttons; shared with the editing form of Historial. */
        fun intensities(kit: FormKit, box: LinearLayout, tag: String, chosen: ExerciseIntensity?, set: (ExerciseIntensity) -> Unit) =
            kit.choices(box, ExerciseIntensity.entries.map { intensity ->
                FormKit.Option(ExerciseText.intensity(intensity), "$tag:${intensity.code}", chosen == intensity) { set(intensity) }
            })
    }
}
