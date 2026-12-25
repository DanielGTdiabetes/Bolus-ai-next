package org.bolusai.next.zone

import org.bolusai.engine.candidate.CandidateCodec
import org.bolusai.engine.candidate.Input
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.application.TestCalculationForm
import org.bolusai.profile.CanonicalDecimal
import org.bolusai.profile.ConfirmationContract
import org.bolusai.profile.ConfirmationEvent
import org.bolusai.profile.ConfirmationEventKind
import org.bolusai.profile.GlucoseUnit
import org.bolusai.profile.OperationId
import org.bolusai.profile.ParameterSchedule
import org.bolusai.profile.ProfileCatalog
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
import org.bolusai.profile.TimeSegment
import org.bolusai.profile.TimeZoneRules
import org.bolusai.profile.ZoneComparison
import org.bolusai.profile.ZonePair
import org.bolusai.status.DiagnosticOutcome
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/**
 * ADR 0120 in the app: the platform's time zone database, the texts, what each check of the notice remembers and says,
 * and that the calculation is the same with and without the difference on screen. Synthetic settings only.
 */
class ZoneNoticeAppTest {
    /** 2026-10-12T08:30:00Z: 10:30 in Europe/Madrid, 09:30 in Atlantic/Canary, 14:00 in Asia/Kolkata. */
    private val at = 1_791_793_800_000L
    /** 2026-01-15T09:00:00Z, with every zone of Europe in winter time. */
    private val winter = 1_768_467_600_000L
    private val phoneOfTheTest: TimeZone = TimeZone.getDefault()

    @After fun restoreZone() = TimeZone.setDefault(phoneOfTheTest)

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    /** Two ratios, so a zone read in the wrong place would choose another segment: 20 g/U until 10:00, then 10 g/U. */
    private fun state(zone: String?): ProfileGateState.Evaluated {
        val content = ProfileContent(ProfileCatalog.CURRENT_SCHEMA, Setting.Declared(GlucoseUnit.MG_DL),
            if (zone == null) Setting.NotConfigured else Setting.Declared(ProfileTimeZone(zone)), listOf(
                ParameterSchedule(ProfileParameter.CARB_RATIO, listOf(TimeSegment(0, 600, entered("20")),
                    TimeSegment(600, 1440, entered("10")))),
                ParameterSchedule.allDay(ProfileParameter.INSULIN_SENSITIVITY, entered("40")),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered("110"))))
            .withLimit(ProfileLimit.ROUND_STEP, entered("0.1")).withLimit(ProfileLimit.MAX_BOLUS, entered("15"))
            .withLimit(ProfileLimit.MAX_CORRECTION, entered("5")).withLimit(ProfileLimit.MAX_IOB, entered("0"))
            .withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, entered("0"))
        val version = ProfileVersion(1, content, ProfileCodec.sha256(content), ProfileOrigin.MANUAL, null, 1L, "test/synthetic")
        val events = if (zone == null) emptyList() else listOf(ConfirmationEvent(1,
            OperationId("00000000-0000-4000-8000-000000000001"), ConfirmationEventKind.CONFIRM, ConfirmationContract.CURRENT,
            1, version.contentSha256, null, 0, 2L, "test/synthetic"))
        return ProfileGateState.of((ProfileRecord.validate(listOf(version), events) as ProfileRecordRead.Loaded).record,
            TimeZoneRules { true }) as ProfileGateState.Evaluated
    }

    private val missing = ProfileGateState.of((ProfileRecord.validate(emptyList(), emptyList()) as ProfileRecordRead.Loaded).record,
        TimeZoneRules { true })

    private class FakeRecord(var memory: ZoneNoticeMemory = ZoneNoticeMemory(), var works: Boolean = true) : ZoneNoticeRecord {
        var writes = 0
        override fun read() = memory
        override fun write(memory: ZoneNoticeMemory): Boolean {
            if (!works) return false
            writes++
            this.memory = memory
            return true
        }
    }

    private val record = FakeRecord()
    private var noticesOn = true
    private val shown = mutableListOf<String>()
    private var withdrawn = 0

    private fun check(settings: ProfileGateState?, phone: String, now: Long = at) =
        ZoneNoticeCheck(record, AndroidZoneOffsets, { noticesOn }, { shown += ZoneText.notice(it) }, { withdrawn++ })
            .run(settings, now, phone)

    @Test fun theZonesOfThePlatformAreComparedByTheirHour() {
        assertTrue(PhoneZone.compare(state("Europe/Madrid"), at, "Europe/Paris") is ZoneComparison.Same)
        val canary = PhoneZone.compare(state("Europe/Madrid"), at, "Atlantic/Canary") as ZoneComparison.Different
        assertEquals(630 to 570, canary.saved.minuteOfDay to canary.phone.minuteOfDay)
        // Algiers has no summer time: the same hour as Madrid in January, another one in October.
        assertTrue(PhoneZone.compare(state("Europe/Madrid"), winter, "Africa/Algiers") is ZoneComparison.Same)
        assertTrue(PhoneZone.compare(state("Europe/Madrid"), at, "Africa/Algiers") is ZoneComparison.Different)
        // A phone on a fixed offset has an hour although it has no region name.
        assertTrue(PhoneZone.compare(state("Europe/Madrid"), at, "GMT+02:00") is ZoneComparison.Same)
    }

    @Test fun aZoneTheCalculationCannotUseKeepsTheCauseTheCalculationGives() {
        for (settings in listOf(null, ProfileGateState.ReadPending, ProfileGateState.Unreadable(ProfileFailure.CONFLICT),
            missing, state(null), state("Mars/Olympus"))) {
            val cause = (TestCalculation.localMinute(settings, at) as Input.Unavailable).cause
            val comparison = PhoneZone.compare(settings, at, "Atlantic/Canary")
            assertEquals(ZoneComparison.Unknown(cause), comparison)
            assertNull(ZoneText.line(comparison))
        }
    }

    @Test fun theHourOfTheLineIsTheOneTheCalculationUses() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        val difference = PhoneZone.compare(state("Europe/Madrid"), at) as ZoneComparison.Different
        assertEquals("Asia/Kolkata", difference.phone.id)
        assertEquals(Input.Provided(difference.saved.minuteOfDay), TestCalculation.localMinute(state("Europe/Madrid"), at))
    }

    @Test fun theTextsNameBothZonesAndHoursAndNoProject() {
        val canary = PhoneZone.compare(state("Europe/Madrid"), at, "Atlantic/Canary")
        val line = "El móvil está en Atlantic/Canary, 09:30. Los tramos siguen la hora de Europe/Madrid, 10:30."
        assertEquals(line, ZoneText.line(canary))
        assertEquals(line, ZoneText.bolusLine(canary, hourDeclared = false))
        assertEquals("$line La hora de la comida que escribes elige el tramo tal cual, sin pasarla de una zona a la otra.",
            ZoneText.bolusLine(canary, hourDeclared = true))
        val same = PhoneZone.compare(state("Europe/Madrid"), at, "Europe/Paris")
        assertNull(ZoneText.line(same))
        assertNull(ZoneText.bolusLine(same, hourDeclared = true))
        assertEquals("El móvil está en Atlantic/Canary. Los tramos del bolo siguen la hora de Europe/Madrid, 1 h más. " +
            "Puedes cambiar la zona en Ajustes → Cálculo.", ZoneText.notice(canary as ZoneComparison.Different))
        fun ahead(phone: String) =
            ZoneText.notice(PhoneZone.compare(state("Europe/Madrid"), at, phone) as ZoneComparison.Different)
        assertTrue(ahead("Asia/Kolkata").contains("Europe/Madrid, 3 h 30 min menos."))
        assertTrue(ahead("America/New_York").contains("Europe/Madrid, 6 h más."))
        for (text in listOf(line, ZoneText.TITLE, ZoneText.CHANNEL_NAME, ZoneText.CHANNEL_ABOUT, ZoneText.STATUS,
            ZoneText.STATUS_NAME, ZoneText.NEXT_RUN, ZoneText.DECLARED_HOUR, ZoneText.notice(canary))) {
            assertFalse(text, Regex("bolus_ai|legacy|hermes|techne", RegexOption.IGNORE_CASE).containsMatchIn(text))
        }
    }

    @Test fun theNoticeIsShownOncePerPairAndAgainAfterTheHoursAgree() {
        val madrid = state("Europe/Madrid")
        assertNull(check(madrid, "Europe/Madrid"))
        assertEquals(DiagnosticOutcome.OK to ZoneNoticeCheck.NOTIFIED, check(madrid, "Atlantic/Canary"))
        // Every reading of Dexcom afterwards, with the zone it remembers: nothing more is said or written.
        val writes = record.writes
        repeat(3) { assertNull(check(null, "Atlantic/Canary")) }
        assertEquals(1, shown.size)
        assertEquals(writes, record.writes)
        // Back home by a zone with the same hour: the notice goes, and the next trip is said again.
        val before = withdrawn
        assertNull(check(null, "Europe/Paris"))
        assertEquals(before + 1, withdrawn)
        assertEquals(ZoneNoticeMemory("Europe/Madrid"), record.memory)
        assertEquals(DiagnosticOutcome.OK to ZoneNoticeCheck.NOTIFIED, check(null, "Atlantic/Canary"))
        assertEquals(2, shown.size)
    }

    @Test fun savingTheZoneOfThePhoneWithdrawsTheNotice() {
        check(state("Europe/Madrid"), "Atlantic/Canary")
        assertNull(check(state("Atlantic/Canary"), "Atlantic/Canary"))
        assertEquals(1 to 1, shown.size to withdrawn)
        assertEquals(ZoneNoticeMemory("Atlantic/Canary"), record.memory)
    }

    @Test fun withoutAZoneToCompareNothingIsSaid() {
        // Never opened since it was installed: nothing is remembered, and nothing is read to find out.
        assertNull(check(null, "Atlantic/Canary"))
        assertEquals(0 to 0, shown.size to record.writes)
        // A pending or unreadable read keeps the zone remembered.
        record.memory = ZoneNoticeMemory("Europe/Madrid")
        check(ProfileGateState.ReadPending, "Europe/Madrid")
        check(ProfileGateState.Unreadable(ProfileFailure.CONFLICT), "Europe/Madrid")
        assertEquals("Europe/Madrid", record.memory.savedZone)
        // Settings read without a zone, or not stored at all, forget it.
        for (settings in listOf(state(null), missing)) {
            record.memory = ZoneNoticeMemory("Europe/Madrid")
            assertNull(check(settings, "Atlantic/Canary"))
            assertNull(record.memory.savedZone)
        }
        assertNull(check(state("Mars/Olympus"), "Atlantic/Canary"))
        assertEquals(0, shown.size)
    }

    @Test fun aNoticeThatCannotBeShownOrRecordedIsNotClaimed() {
        noticesOn = false
        assertNull(check(state("Europe/Madrid"), "Atlantic/Canary"))
        assertEquals(ZoneNoticeMemory("Europe/Madrid"), record.memory)
        noticesOn = true
        assertEquals(DiagnosticOutcome.OK to ZoneNoticeCheck.NOTIFIED, check(null, "Atlantic/Canary"))
        assertEquals(1, shown.size)
        // If the pair cannot be kept it is not shown either: it would come back with every reading.
        record.works = false
        assertEquals(DiagnosticOutcome.FAILED to ZoneNoticeCheck.RECORD_FAILED, check(null, "America/New_York"))
        assertEquals(1, shown.size)
    }

    @Test fun theRecordKeepsTheOrderAndDropsWhatIsNotAPair() {
        val said = listOf(ZonePair("Europe/Madrid", "Atlantic/Canary"), ZonePair("Europe/Madrid", "GMT+05:30"))
        assertEquals(ZoneNoticeMemory("Europe/Madrid", said),
            ZoneNoticeRecordText.decode("Europe/Madrid", ZoneNoticeRecordText.encode(said)))
        assertEquals(ZoneNoticeMemory(), ZoneNoticeRecordText.decode(null, null))
        assertEquals(ZoneNoticeMemory(), ZoneNoticeRecordText.decode("not a zone", "Europe/Madrid\n|x\na|b|c\n"))
    }

    /** The line is for display: the canonical request, its fingerprint and the dose are those of before, byte for byte. */
    @Test fun theCalculationIsTheSameWithAndWithoutTheLine() {
        val settings = state("Europe/Madrid")
        val form = TestCalculationForm(carbs = "60", fiber = "0", fat = "0", protein = "0", glucoseMgDl = "190",
            glucoseEnteredAtEpochMs = at - 60_000, iobUnits = "0")
        for (typed in listOf(form, form.copy(mealTimeDeclared = true, mealTime = "09:45"))) {
            fun run(phone: String): Triple<String?, String, String> {
                TimeZone.setDefault(TimeZone.getTimeZone(phone))
                val line = ZoneText.bolusLine(PhoneZone.compare(settings, at), typed.mealTimeDeclared)
                val request = TestCalculation.request(at, settings, null, null, typed)
                return Triple(line, CandidateCodec.encode(request), TestCalculation.calculate(request).inputFingerprintSha256)
            }
            val home = run("Europe/Madrid")
            assertNull(home.first)
            for (phone in listOf("Atlantic/Canary", "Asia/Kolkata", "America/New_York")) {
                val away = run(phone)
                assertTrue(away.first!!.startsWith("El móvil está en $phone, "))
                assertEquals(home.second, away.second)
                assertEquals(home.third, away.third)
            }
        }
    }
}
