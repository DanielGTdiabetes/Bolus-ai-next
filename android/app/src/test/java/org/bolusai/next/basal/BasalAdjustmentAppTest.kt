package org.bolusai.next.basal

import org.bolusai.basal.BasalAdjustment
import org.bolusai.basal.BasalClock
import org.bolusai.basal.BasalDoseLog
import org.bolusai.basal.BasalEvent
import org.bolusai.basal.BasalHoldReason
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalLowerReason
import org.bolusai.basal.BasalNightRise
import org.bolusai.basal.BasalNoticeOutcomes
import org.bolusai.basal.BasalStatus
import org.bolusai.basal.BasalStatusConfidence
import org.bolusai.basal.BasalStatusFinding
import org.bolusai.basal.InMemoryBasalLog
import org.bolusai.basal.SuggestBasalAdjustment
import org.bolusai.dexcomg7.GlucoseChartPoint
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.R
import org.bolusai.next.ui.BasalAdjustmentForm
import org.bolusai.profile.BasalAdjustmentProfile
import org.bolusai.profile.CanonicalDecimal
import org.bolusai.profile.ConfirmationContract
import org.bolusai.profile.ConfirmationEvent
import org.bolusai.profile.ConfirmationEventKind
import org.bolusai.profile.GlucoseUnit
import org.bolusai.profile.OperationId
import org.bolusai.profile.ParameterSchedule
import org.bolusai.profile.ProfileCodec
import org.bolusai.profile.ProfileContent
import org.bolusai.profile.ProfileFailure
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
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * ADR 0096, part 2, in the app: the box of Ajustes, what the suggestion reads from the basal log and Dexcom, and what
 * Basal and the notice say. Synthetic profile, doses and readings only.
 */
class BasalAdjustmentAppTest {
    private val madrid = ZoneId.of("Europe/Madrid")

    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 1, day, hour, minute).atZone(madrid).toInstant().toEpochMilli()

    private fun date(day: Int) = "2026-01-${day.toString().padStart(2, '0')}"

    private val log = BasalDoseLog(InMemoryBasalLog(), BasalClock { at(30, 9) }, "test")

    private fun dose(day: Int, units: String) = log.noteDose("d$day", units, at(day, 22), date(day), null)
    private fun wake(day: Int, mgDl: String) =
        log.noteCheckIn("w$day", mgDl, at(day, 7), date(day), BasalEvent.CheckIn.SOURCE_MANUAL)

    /** Readings every 5 minutes through the night of [day], from [from] at 00:00 to [to] at 06:00 (mg/dL). */
    private fun night(day: Int, from: Int, to: Int): List<GlucoseChartPoint> = (0..72).map { step ->
        GlucoseChartPoint(at(day, 0) + step * 5 * 60_000L, from + (to - from) * step / 72)
    }

    private fun series(now: Long, points: List<GlucoseChartPoint>) =
        GlucoseChartPresentation.Series(now - 1, now, points, emptyList(), 0)

    private fun value(text: String?) = if (text == null) ProfileValue.NotConfigured else ProfileValue.Entered(CanonicalDecimal(text))

    private fun content(switch: String?): ProfileContent {
        val base = ProfileContent(2, Setting.Declared(GlucoseUnit.MG_DL), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, value("10")),
                ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, value("40")),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, value("110"))),
            mapOf(ProfileLimit.ROUND_STEP to value("0.5"), ProfileLimit.MAX_BOLUS to value("15"),
                ProfileLimit.MAX_CORRECTION to value("5")))
        return if (switch != null) base.withLimit(ProfileLimit.BASAL_ADJUSTMENT_ENABLED, value(switch)) else base
    }

    private fun state(content: ProfileContent): ProfileGateState {
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = listOf(ConfirmationEvent(1, OperationId("00000000-0000-4000-8000-000000000001"),
            ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT, 1, version.contentSha256, null, 0, 2L, "test/synthetic"))
        val record = (ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record
        return ProfileGateState.of(record, TimeZoneRules { true })
    }

    @Test fun theBoxIsOffUnlessTickedAndAnUnreadProfileIsUnknown() {
        assertEquals(BasalAdjustmentProfile.Off, BasalAdjustmentInputs.settings(state(content(null))))
        assertEquals(BasalAdjustmentProfile.Off, BasalAdjustmentInputs.settings(state(content("0"))))
        assertEquals(BasalAdjustmentProfile.On, BasalAdjustmentInputs.settings(state(content("1"))))
        assertEquals(BasalAdjustmentProfile.Unavailable("profile.read.pending"), BasalAdjustmentInputs.settings(null))
        assertEquals(BasalAdjustmentProfile.Unavailable("profile.read.pending"),
            BasalAdjustmentInputs.settings(ProfileGateState.ReadPending))
        assertTrue(BasalAdjustmentForm.isOn(content("1")))
        assertFalse(BasalAdjustmentForm.isOn(content("0")))
        assertFalse(BasalAdjustmentForm.isOn(content(null)))
        assertEquals(R.string.profile_basal_adjustment_error_switch,
            BasalAdjustmentForm.message(ProfileFailure.BASAL_ADJUSTMENT_SWITCH_INVALID))
        assertNull(BasalAdjustmentForm.message(ProfileFailure.CARB_CURVE_SWITCH_INVALID))
    }

    @Test fun threeHighMorningsAfterRisingNightsSuggestRaisingByTwoUnits() {
        (20..29).forEach { dose(it, "16") }
        wake(27, "160"); wake(28, "150"); wake(29, "170")
        val now = at(29, 9)
        val adjustment = BasalAdjustmentInputs.suggest(now, madrid, log.read(),
            series(now, night(27, 110, 150) + night(28, 105, 160) + night(29, 120, 175)), NO_ZONE_CHANGE)
        val raise = adjustment as BasalAdjustment.Raise
        assertEquals(16.0, raise.fromU, 0.0)
        assertEquals(18.0, raise.toU, 0.0)
        assertEquals(listOf(55, 55, 40), raise.rises.map { it.riseMgDl })
        assertEquals(listOf("Sugerencia: subir la basal de 16 U a 18 U",
            "3 mañanas seguidas por encima de 130 mg/dL (170, 150 y 160) y la glucosa subió de noche (+55, +55 y +40 mg/dL)."),
            BasalAdjustmentText.lines(raise))
        // The readings are read from 00:00 of the first of the three nights.
        assertEquals(at(27, 0), BasalAdjustmentInputs.windowStart(now, madrid))
    }

    @Test fun beforeSixTheNightOfTodayIsNotEvaluatedYet() {
        (20..30).forEach { dose(it, "16") }
        wake(30, "60")
        val now = at(30, 3)
        // The night of the 30th has not ended: the day evaluated is the 29th, without a low.
        val adjustment = BasalAdjustmentInputs.suggest(now, madrid, log.read(), series(now, night(29, 110, 120)), NO_ZONE_CHANGE)
        assertEquals(BasalAdjustment.Hold(date(29), 16.0, BasalHoldReason.WAKES_MISSING), adjustment)
    }

    @Test fun aNightHypoSuggestsLoweringAtOnce() {
        (20..30).forEach { dose(it, "16") }
        wake(30, "95")
        val now = at(30, 9)
        val points = night(30, 110, 100).map { if (it.measuredAtEpochMs == at(30, 3)) GlucoseChartPoint(it.measuredAtEpochMs, 58) else it }
        val lower = BasalAdjustmentInputs.suggest(now, madrid, log.read(), series(now, points), NO_ZONE_CHANGE) as BasalAdjustment.Lower
        assertEquals(BasalLowerReason.NIGHT_HYPO, lower.reason)
        assertEquals(listOf("Sugerencia: bajar la basal de 16 U a 14 U", "Por la hipoglucemia de la noche del 30/1."),
            BasalAdjustmentText.lines(lower))
    }

    @Test fun anUnreadableLogOrUnreadableNightsSuggestNothing() {
        val now = at(30, 9)
        assertEquals(BasalAdjustment.Unknown("basal_log.read_failed"), BasalAdjustmentInputs.suggest(now, madrid,
            BasalLogRead.Failed("basal_log.read_failed"), series(now, emptyList()), NO_ZONE_CHANGE))
        assertEquals(BasalAdjustment.Unknown(BasalAdjustmentInputs.NIGHTS_UNREADABLE), BasalAdjustmentInputs.suggest(now,
            madrid, log.read(), GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "dexcom_storage.denied"), NO_ZONE_CHANGE))
        assertEquals(listOf("Sin sugerencia", "No hay ninguna dosis de basal anotada."),
            BasalAdjustmentText.lines(BasalAdjustment.Unknown(SuggestBasalAdjustment.NO_DOSE)))
    }

    @Test fun theNoticeLeadsWithTheSuggestionAndKeepsTheFinding() {
        val status = BasalStatus.Assessed(BasalStatusFinding.WAKE_MEAN_HIGH, BasalStatusConfidence.MEDIUM, 3, 3, 0, 160.0)
        val raise = BasalAdjustment.Raise(date(29), 16.0, 18.0, listOf(170.0, 150.0, 160.0),
            listOf(BasalNightRise(date(29), 120, 175), BasalNightRise(date(28), 105, 160), BasalNightRise(date(27), 110, 150)))
        // The finding was already said: the new raise is said on its own.
        val outcome = BasalNoticeOutcomes.decide(status, true, BasalStatusFinding.WAKE_MEAN_HIGH, raise, null)
        assertTrue(outcome.notify)
        val (short, long) = BasalStatusNoticeText.notice(outcome)
        assertEquals("Sugerencia: subir la basal de 16 U a 18 U", short)
        assertTrue(long, long.startsWith("$short. 3 mañanas seguidas"))
        assertTrue(long, long.contains("Glucosa al levantarte alta: media de 160 mg/dL"))
        // Without a finding to say, the suggestion alone.
        val lower = BasalAdjustment.Lower(date(29), 16.0, 14.0, BasalLowerReason.WAKE_LOW, 65.0)
        val alone = BasalStatusNoticeText.notice(BasalNoticeOutcomes.decide(BasalStatus.Assessed(BasalStatusFinding.OK,
            BasalStatusConfidence.MEDIUM, 3, 3, 0, 100.0), false, null, lower, null))
        assertEquals("Sugerencia: bajar la basal de 16 U a 14 U. Por la glucosa al levantarte del 29/1: 65 mg/dL.", alone.second)
    }

    @Test fun noTextNamesTheProjectNorFillsADoseIn() {
        val texts = BasalHoldReason.entries.flatMap { BasalAdjustmentText.lines(BasalAdjustment.Hold(date(29), 16.0, it)) } +
            BasalAdjustmentText.lines(BasalAdjustment.Waiting(date(29), date(27), date(31), 16.0)) +
            BasalAdjustmentText.lines(BasalAdjustment.AlreadyChanged(date(29), date(29))) +
            BasalAdjustmentText.unavailable("profile.unreadable") + BasalAdjustmentText.HELP + BasalAdjustmentText.TITLE
        for (text in texts) {
            assertFalse(text, Regex("bolus_ai|legacy|hermes", RegexOption.IGNORE_CASE).containsMatchIn(text))
            assertFalse(text, text.contains("Usar esta dosis"))
        }
    }
}
