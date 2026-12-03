package org.bolusai.next

import org.bolusai.insulin.CalculationRecord
import org.bolusai.insulin.DoseHistoryLog
import org.bolusai.insulin.DoseOrigin
import org.bolusai.insulin.InMemoryDoseLedger
import org.bolusai.insulin.LedgerRead
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.ui.HistoryText
import org.bolusai.next.ui.HistoryView
import org.bolusai.next.ui.HomeSummary
import org.bolusai.next.ui.HomeSummaryText
import org.bolusai.profile.CanonicalDecimal
import org.bolusai.profile.ConfirmationContract
import org.bolusai.profile.ConfirmationEvent
import org.bolusai.profile.ConfirmationEventKind
import org.bolusai.profile.GlucoseUnit
import org.bolusai.profile.InsulinCurveCode
import org.bolusai.profile.OperationId
import org.bolusai.profile.ParameterSchedule
import org.bolusai.profile.ProfileCodec
import org.bolusai.profile.ProfileContent
import org.bolusai.profile.ProfileGateState
import org.bolusai.profile.ProfileLimit
import org.bolusai.profile.ProfileOrigin
import org.bolusai.profile.ProfileParameter
import org.bolusai.profile.ProfileRecord
import org.bolusai.profile.ProfileRecordRead
import org.bolusai.profile.ProfileTimeZone
import org.bolusai.profile.ProfileValue
import org.bolusai.profile.ProfileVersion
import org.bolusai.profile.Setting
import org.bolusai.profile.TimeZoneRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * ADR 0036: Inicio and Historial read the local dose ledger. Synthetic profile and doses only: linear curve with DIA
 * 4 h, so a 2 U dose two hours ago leaves exactly 1 U. An unknown ledger is never shown as zero or as "no doses".
 */
class ActivitySummaryTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    /** 2026-10-12T08:30:00Z, 10:30 in Madrid. */
    private val at = 1_791_793_800_000L
    private val zone = ZoneId.of("Europe/Madrid")
    private var now = at - 5 * hour
    private val ledger = InMemoryDoseLedger()
    private val log = DoseHistoryLog(ledger, { now }, "test/synthetic")

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private fun profile(action: Boolean = true): ProfileGateState {
        var content = ProfileContent(2, Setting.Declared(GlucoseUnit.MG_DL), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
                ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))),
            mapOf(ProfileLimit.ROUND_STEP to entered("0.1"), ProfileLimit.MAX_BOLUS to entered("15"),
                ProfileLimit.MAX_CORRECTION to entered("5")))
        content = content.withLimit(ProfileLimit.MAX_IOB, entered("0")).withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, entered("0"))
        if (action) {
            content = content.withLimit(ProfileLimit.INSULIN_DIA, entered("4"))
                .withInsulinCurve(Setting.Declared(InsulinCurveCode.LINEAR))
        }
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = listOf(ConfirmationEvent(1, OperationId("00000000-0000-4000-8000-000000000001"),
            ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT, 1, version.contentSha256, null, 0, 2L,
            "test/synthetic"))
        return ProfileGateState.of((ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record,
            TimeZoneRules { true })
    }

    private fun home(doses: LedgerRead? = log.read(), profile: ProfileGateState? = profile(), atMs: Long = at): HomeSummary =
        HomeSummaryText.compose(atMs, TestCalculation.iob(atMs, profile, doses), TestCalculation.lastBolus(atMs, doses), doses,
            zone)

    @Test fun anUnknownLedgerIsNeverShownAsZeroOrAsNoDoses() {
        for (doses in listOf(null, LedgerRead.Failed("dose_ledger.read_failed"), log.read())) {
            val summary = home(doses)
            assertEquals(HomeSummaryText.NO_DATA, summary.iob.value)
            assertEquals(HomeSummaryText.NO_DATA, summary.lastBolus.value)
            assertEquals(HomeSummaryText.NO_DATA, summary.cob.value)
            assertTrue(summary.recent.isEmpty())
            assertFalse(summary.recentEmpty == HomeSummaryText.NO_RECENT)
            assertFalse((summary.notes + summary.recentEmpty).any { "0 U" in it })
        }
        assertEquals(listOf("IOB y Último bolo: leyendo los datos", "COB: ${HomeSummaryText.COB_CAUSE}"), home(null).notes)
        val failed = home(LedgerRead.Failed("dose_ledger.read_failed"))
        assertEquals("IOB y Último bolo: registro de dosis no disponible (dose_ledger.read_failed)", failed.notes.first())
        assertEquals("Registro de dosis no disponible (dose_ledger.read_failed)", failed.recentEmpty)
        assertEquals("IOB y Último bolo: registro de dosis sin empezar; se empieza en Bolo", home().notes.first())
    }

    @Test fun theIobIsTheEngineValueAndTheLastBolusTheNewestActiveDose() {
        log.startTracking("t1")
        now = at - 3 * hour
        log.noteDose("d1", "1.5", DoseOrigin.USER_NOTE, null)
        now = at - 2 * hour
        log.noteDose("d2", "2", DoseOrigin.USER_NOTE, null)
        val summary = home()
        // Linear, DIA 4 h: 1.5 U three hours ago leaves 0.375 U and 2 U two hours ago leaves 1 U.
        assertEquals("1,375 U", summary.iob.value)
        assertNull(summary.iob.detail)
        assertEquals("2 U", summary.lastBolus.value)
        assertEquals("hace 2 h 0 min", summary.lastBolus.detail)
        // Only the COB has no value: Next has no rule for it.
        assertEquals(listOf("COB: ${HomeSummaryText.COB_CAUSE}"), summary.notes)
        assertEquals(listOf("12/10 08:30 · 2 U · anotada a mano", "12/10 07:30 · 1,5 U · anotada a mano"), summary.recent)
        // A voided dose is neither on board nor the last bolus.
        now = at - hour
        log.voidDose("v1", "d2")
        val afterVoid = home()
        assertEquals("0,375 U", afterVoid.iob.value)
        assertEquals("1,5 U", afterVoid.lastBolus.value)
        assertEquals("hace 3 h 0 min", afterVoid.lastBolus.detail)
        assertEquals(1, afterVoid.recent.size)
    }

    @Test fun aLedgerThatCoversTheActionWithoutDosesSaysZeroAndNone() {
        log.startTracking("t1")
        val summary = home()
        assertEquals("0 U", summary.iob.value)
        assertEquals(HomeSummaryText.NO_BOLUS, summary.lastBolus.value)
        assertEquals("desde 12/10 05:30", summary.lastBolus.detail)
        assertEquals(HomeSummaryText.NO_RECENT, summary.recentEmpty)
    }

    @Test fun everyBlockedIobNamesItsCause() {
        now = at - hour
        log.startTracking("t1")
        assertEquals("IOB: el registro de dosis aún no cubre toda la acción de la insulina", home().notes.first())
        // The last bolus is still known when the IOB is not.
        assertEquals(HomeSummaryText.NO_BOLUS, home().lastBolus.value)
        val covering = InMemoryDoseLedger().also { DoseHistoryLog(it, { at - 5 * hour }, "test/synthetic").startTracking("t1") }
        assertEquals("IOB: revisa la acción de la insulina en Ajustes → Cálculo (profile.insulin_curve.not_configured)",
            home(covering.read(), profile(action = false)).notes.first())
        assertEquals("IOB: leyendo los datos", home(covering.read(), ProfileGateState.ReadPending).notes.first())
        assertEquals("IOB: faltan los ajustes de cálculo",
            HomeSummaryText.cause("profile.missing", covering.read()).let { "IOB: $it" })
        // A dose after the instant shown: neither value is given.
        now = at + 60_000
        log.noteDose("d1", "1", DoseOrigin.USER_NOTE, null)
        val future = home()
        assertEquals(HomeSummaryText.NO_DATA, future.iob.value)
        assertEquals(HomeSummaryText.NO_DATA, future.lastBolus.value)
        assertTrue(future.notes.any { "last_bolus.dose_in_the_future" in it })
    }

    @Test fun elapsedTimeIsWholeMinutesAndAnOldBolusShowsItsDate() {
        assertEquals("hace 0 min", HomeSummaryText.elapsed(0))
        assertEquals("hace 59 min", HomeSummaryText.elapsed(59))
        assertEquals("hace 1 h 5 min", HomeSummaryText.elapsed(65))
        log.startTracking("t1")
        now = at - 2 * hour
        log.noteDose("d1", "2", DoseOrigin.USER_NOTE, null)
        assertEquals("12/10 08:30", home(atMs = at + 2 * day).lastBolus.detail)
    }

    private fun loaded(limit: Int = HistoryText.PAGE, atMs: Long = at) =
        HistoryText.view(log.read(), zone, atMs, limit) as HistoryView.Loaded

    @Test fun anUnknownHistoryIsNotAnEmptyHistory() {
        assertEquals(HistoryView.Unavailable("Historial no disponible (dose_ledger.read_pending)"),
            HistoryText.view(null, zone, at, HistoryText.PAGE))
        assertEquals(HistoryView.Unavailable("Historial no disponible (dose_ledger.read_failed)"),
            HistoryText.view(LedgerRead.Failed("dose_ledger.read_failed"), zone, at, HistoryText.PAGE))
        assertEquals(HistoryView.NotStarted, HistoryText.view(log.read(), zone, at, HistoryText.PAGE))
        log.startTracking("t1")
        val empty = loaded()
        assertEquals(0, empty.total)
        assertTrue(empty.days.isEmpty())
        assertEquals("Registro completo declarado desde 12/10 05:30", empty.since)
        // Five hours of ledger are not seven days.
        assertEquals("Desde el inicio del registro: 0 U en 0 dosis", empty.period)
    }

    @Test fun dosesAreListedByDayNewestFirstAndVoidedOnesNeverCount() {
        now = at - 10 * day
        log.startTracking("t1")
        now = at - 9 * day
        log.noteDose("d1", "1.5", DoseOrigin.USER_NOTE, null)
        now = at - 26 * hour
        val record = CalculationRecord("a".repeat(64), "request", "total=1.0\nusable_for_treatment=false\n")
        log.noteDose("d2", "1", DoseOrigin.TEST_CALCULATION, record)
        now = at - 2 * hour
        log.noteDose("d3", "2", DoseOrigin.USER_NOTE, null)
        now = at - hour
        log.noteDose("d4", "0.25", DoseOrigin.USER_NOTE, null)
        now = at - 30 * 60_000
        log.voidDose("v1", "d4")

        val view = loaded()
        assertEquals("Últimos 7 días: 3 U en 2 dosis", view.period)
        assertEquals(listOf("Hoy · 1 dosis · 2 U", "Ayer · 1 dosis · 1 U", "03/10/2026 · 1 dosis · 1,5 U"), view.days.map { it.header })
        assertEquals(listOf("09:30 · 0,25 U · anotada a mano · anulada", "08:30 · 2 U · anotada a mano"),
            view.days[0].entries.map { it.line })
        assertEquals(listOf(true, false), view.days[0].entries.map { it.voided })
        val calculated = view.days[1].entries.single()
        assertEquals("08:30 · 1 U · cálculo de prueba", calculated.line)
        // The stored record is shown as it was written; nothing is parsed or recomputed.
        assertEquals(record.resultText, calculated.calculation)
        assertNull(view.days[0].entries[1].calculation)
        assertEquals(4, view.total)
        assertEquals(4, view.shown)

        // A page cuts the list, never the totals of a day.
        val page = loaded(limit = 2)
        assertEquals(listOf("Hoy · 1 dosis · 2 U"), page.days.map { it.header })
        assertEquals(2, page.shown)
        assertEquals(4, page.total)
        assertEquals("Se muestran las 2 anotaciones más recientes de 4.", HistoryText.page(page.shown, page.total))

        // Totals are exact decimal sums.
        assertEquals("3,75", HistoryText.total((log.read() as LedgerRead.Available).state.doses.takeLast(1) +
            (log.read() as LedgerRead.Available).state.doses.take(1) + (log.read() as LedgerRead.Available).state.voided))
    }
}
