package org.bolusai.next

import org.bolusai.exercise.ExerciseAppendOutcome
import org.bolusai.exercise.ExerciseEvent
import org.bolusai.exercise.ExerciseHistory
import org.bolusai.exercise.ExerciseIntensity
import org.bolusai.exercise.ExerciseLogCodes
import org.bolusai.exercise.ExerciseLogRead
import org.bolusai.exercise.InMemoryExerciseLog
import org.bolusai.insulin.DoseHistoryLog
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.InMemoryDoseLedger
import org.bolusai.meallog.InMemoryMealLog
import org.bolusai.next.exercise.ClosableExerciseLog
import org.bolusai.next.ui.ExerciseEditing
import org.bolusai.next.ui.ExerciseModel
import org.bolusai.next.ui.ExerciseText
import org.bolusai.next.ui.HistoryChange
import org.bolusai.next.ui.HistoryEditing
import org.bolusai.next.ui.HistoryKind
import org.bolusai.next.ui.HistoryText
import org.bolusai.next.ui.HistoryView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** ADR 0115: «Anotar ejercicio», its place in Historial and its editing. Synthetic sessions only. */
class ExerciseBlockTest {
    private val minute = 60_000L
    private val hour = 60 * minute
    /** 2026-10-12T08:30:00Z, 10:30 in Madrid. */
    private val at = 1_791_793_800_000L
    private val zone = ZoneId.of("Europe/Madrid")
    private var now = at
    private val store = InMemoryExerciseLog()
    private var failWith: String? = null
    private val closable = object : ClosableExerciseLog {
        override fun read() = store.read()
        override fun append(event: ExerciseEvent): ExerciseAppendOutcome =
            failWith?.let { ExerciseAppendOutcome.Rejected(it) } ?: store.append(event)
        override fun close() = Unit
    }
    private val log = ExerciseHistory(closable, { now }, "test/synthetic")
    private var ids = 0
    private var checks = 0
    private val model = ExerciseModel(closable, log) { "x${++ids}" }.apply { stored = { checks++ }; load() }

    private fun sessions() = (store.read() as ExerciseLogRead.Available).state.sessions

    @Test fun theIntensitiesAreThoseOfThePlannedExerciseOfBolo() {
        assertEquals(org.bolusai.engine.candidate.ExerciseIntensity.entries.map { it.code }, ExerciseIntensity.entries.map { it.code })
        assertEquals(listOf("Baja", "Moderada", "Alta"), ExerciseIntensity.entries.map(ExerciseText::intensity))
    }

    @Test fun guardarNotesWhatWasTypedAndSaysIt() {
        model.typedStart = "12/10/2026 09:00"
        model.typedMinutes = "45"
        model.intensity = ExerciseIntensity.HIGH
        model.save(zone)
        val session = sessions().single()
        assertEquals(at - 90 * minute, session.startedAtEpochMs)
        assertEquals(45, session.durationMinutes)
        assertEquals("Guardado: 12/10 09:00 · 45 min · intensidad alta.", ExerciseText.saved(checkNotNull(model.saved), zone))
        assertNull(model.rejection)
        // The form starts again and the alerts look once.
        assertNull(model.typedStart)
        assertEquals("", model.typedMinutes)
        assertNull(model.intensity)
        assertEquals(1, checks)
    }

    @Test fun whatIsMissingIsSaidAndNothingIsFilledIn() {
        fun attempt(start: String, minutes: String, intensity: ExerciseIntensity?): String? {
            model.typedStart = start
            model.typedMinutes = minutes
            model.intensity = intensity
            model.save(zone)
            return model.rejection
        }
        val ok = "12/10/2026 09:00"
        assertEquals(HistoryEditing.TIME_INVALID, attempt("9:00", "45", ExerciseIntensity.LOW))
        assertEquals(ExerciseLogCodes.INVALID_DURATION, attempt(ok, "", ExerciseIntensity.LOW))
        assertEquals(ExerciseLogCodes.INVALID_DURATION, attempt(ok, "0", ExerciseIntensity.LOW))
        assertEquals(ExerciseLogCodes.INVALID_DURATION, attempt(ok, "4,5", ExerciseIntensity.LOW))
        assertEquals(ExerciseEditing.INTENSITY_MISSING, attempt(ok, "45", null))
        assertEquals(ExerciseLogCodes.STARTED_AFTER_NOTE, attempt("12/10/2026 10:31", "45", ExerciseIntensity.LOW))
        assertEquals("45", model.typedMinutes)
        failWith = ExerciseLogCodes.WRITE_FAILED
        assertEquals(ExerciseLogCodes.WRITE_FAILED, attempt(ok, "45", ExerciseIntensity.LOW))
        assertEquals("No se ha guardado (exercise_log.write_failed).", HistoryText.rejected(checkNotNull(model.rejection)))
        assertEquals("Elige la intensidad (exercise.edit.intensity_missing).", HistoryText.rejected(ExerciseEditing.INTENSITY_MISSING))
        assertEquals(emptyList<ExerciseEvent.Session>(), sessions())
        assertNull(model.saved)
        assertEquals(0, checks)
    }

    @Test fun startNowRunsUntilTerminar() {
        model.start()
        assertEquals(ExerciseEditing.INTENSITY_MISSING, model.rejection)
        model.intensity = ExerciseIntensity.MODERATE
        model.start()
        val running = checkNotNull(model.running)
        now = at + 40 * minute
        assertEquals("Desde las 10:30 · intensidad moderada", ExerciseText.running(running, zone, now))
        assertEquals("Desde el 12/10 10:30 · intensidad moderada", ExerciseText.running(running, zone, at + 24 * hour))
        model.finish()
        assertNull(model.running)
        assertEquals(40, sessions().single().durationMinutes)
        assertEquals("Guardado: 12/10 10:30 · 40 min · intensidad moderada.", ExerciseText.saved(checkNotNull(model.saved), zone))
        assertEquals(2, checks)
        model.reset()
        assertNull(model.saved)
    }

    @Test fun aForgottenSessionIsNotEndedWithAGuess() {
        model.intensity = ExerciseIntensity.LOW
        model.start()
        now = at + 10_000 * minute
        model.finish()
        assertEquals(ExerciseEditing.FINISH_TOO_LONG, model.rejection)
        assertTrue(checkNotNull(model.running).running)
    }

    private fun view(dose: DoseHistoryLog, exercise: ExerciseLogRead?) =
        HistoryText.view(dose.read(), InMemoryMealLog().read(), zone, now, HistoryText.PAGE, exercise = exercise)

    @Test fun historialListsItByDayAmongTheOthersWithoutTouchingTheTotals() {
        now = at - 3 * hour
        val doses = DoseHistoryLog(InMemoryDoseLedger(), { now }, "test/synthetic")
        doses.startTracking("t1")
        now = at - hour
        doses.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        now = at
        log.note("s1", at - 2 * hour, 45, ExerciseIntensity.MODERATE)
        log.note("s2", at - 26 * hour, 20, ExerciseIntensity.LOW)
        log.void("v1", "s2")
        log.start("s3", ExerciseIntensity.HIGH)
        val view = view(doses, log.read()) as HistoryView.Loaded
        val without = view(doses, null) as HistoryView.Loaded
        assertEquals(without.period, view.period)
        assertEquals(without.days.first().header, view.days.first().header)
        assertEquals(listOf("10:30 · Ejercicio · en marcha · intensidad alta", "09:30 · 2 U · anotada a mano",
            "08:30 · Ejercicio · 45 min · intensidad moderada"), view.days.first().entries.map { it.line })
        assertEquals(listOf(HistoryKind.EXERCISE, HistoryKind.DOSE, HistoryKind.EXERCISE), view.days.first().entries.map { it.kind })
        val voided = view.days.last().entries.single()
        assertEquals("08:30 · Ejercicio · 20 min · intensidad baja · anulada", voided.line)
        assertTrue(voided.voided && !voided.editable)
        assertNull(view.exercise)
    }

    @Test fun exerciseIsListedBeforeTheOtherLogsStartAndAnUnreadableOneSaysWhy() {
        val doses = DoseHistoryLog(InMemoryDoseLedger(), { now }, "test/synthetic")
        assertEquals(HistoryView.NotStarted, view(doses, log.read()))
        assertEquals(HistoryView.NotStarted, view(doses, null))
        log.note("s1", at - 2 * hour, 45, ExerciseIntensity.MODERATE)
        assertEquals(1, (view(doses, log.read()) as HistoryView.Loaded).total)
        doses.startTracking("t1")
        assertEquals("Registro de ejercicio no disponible (exercise_log.read_failed)",
            (view(doses, ExerciseLogRead.Failed("exercise_log.read_failed")) as HistoryView.Loaded).exercise)
    }

    @Test fun editingCorrectsByANewEventAndABlankKeepsItRunning() {
        log.start("s1", ExerciseIntensity.LOW)
        val running = sessions().single()
        val form = ExerciseEditing.edit(running, "c1", zone)
        assertEquals("", form.minutes)
        assertEquals("12/10/2026 10:30", form.whenText)
        assertEquals(HistoryChange.Unchanged, ExerciseEditing.read(form, running, zone))
        assertEquals(HistoryChange.Exercise(at - 30 * minute, null, ExerciseIntensity.HIGH, "Bici"),
            ExerciseEditing.read(form.copy(whenText = "12/10/2026 10:00", intensity = ExerciseIntensity.HIGH, note = " Bici "), running, zone))
        val change = ExerciseEditing.read(form.copy(minutes = "30"), running, zone) as HistoryChange.Exercise
        assertEquals(HistoryChange.Exercise(at, 30, ExerciseIntensity.LOW, null), change)
        assertNull(model.corrected("c1", running, change))
        assertEquals(1, checks)
        val ended = sessions().single()
        assertEquals("s1", ended.replacesEventId)
        // One that ended does not start running again because its minutes are blank.
        assertEquals(HistoryChange.Invalid(ExerciseLogCodes.INVALID_DURATION),
            ExerciseEditing.read(ExerciseEditing.edit(ended, "c2", zone).copy(minutes = ""), ended, zone))
        assertEquals(HistoryChange.Invalid(HistoryEditing.NOTE_INVALID),
            ExerciseEditing.read(ExerciseEditing.edit(ended, "c2", zone).copy(note = "a\u0007"), ended, zone))
        assertNull(model.voided(ended))
        assertEquals(emptyList<ExerciseEvent.Session>(), sessions())
        assertEquals(ExerciseLogCodes.ALREADY_VOIDED, model.voided(ended))
        assertEquals(2, checks)
    }
}
