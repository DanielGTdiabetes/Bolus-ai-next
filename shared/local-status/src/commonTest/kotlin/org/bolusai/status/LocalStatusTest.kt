package org.bolusai.status

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalStatusTest {
    @Test fun statisticsLimitsShowWhetherDeclaredOrWhyUnreadable() {
        val none = StatsLimitsStatus.item(StatsLimitsFacts.Declared(rangeDeclared = false, veryHighDeclared = false))
        assertEquals(StatusLevel.OFF, none.level)
        assertNull(none.code)
        val range = StatsLimitsStatus.item(StatsLimitsFacts.Declared(rangeDeclared = true, veryHighDeclared = false))
        assertEquals(StatusLevel.OK, range.level)
        assertTrue(range.facts.contains(StatusFact("range_declared", "true")))
        assertTrue(range.facts.contains(StatusFact("very_high_declared", "false")))
        val unreadable = StatsLimitsStatus.item(StatsLimitsFacts.Unreadable("stats.range.unreadable"))
        assertEquals(StatusLevel.ERROR, unreadable.level)
        assertEquals("stats.range.unreadable", unreadable.code)
        assertTrue(unreadable.summary.contains("stats.range.unreadable"))
        assertEquals(StatusGroup.STORES, unreadable.group)
    }

    @Test fun theMorningSummaryIsAValidLogSource() {
        assertTrue(DiagnosticTokens.valid(DiagnosticSources.MORNING_SUMMARY))
        assertTrue(DiagnosticEvent.of(1L, DiagnosticSources.MORNING_SUMMARY, DiagnosticOutcome.OK, "morning_summary.notified") != null)
    }

    private val now = 1_800_000_000_000L
    private val times = StatusTimes(now, LocalClockText { "t$it" })
    private val min = 60_000L
    private val allowed = SystemLimits(true, false, false, false)

    // Dexcom

    @Test fun dexcomCorrectShowsLastReceptionWithItsAge() {
        val item = DexcomStatus.item(DexcomLogFacts.Read(10, 9, 0, emptyMap(), now - 5 * min), true, times)
        assertEquals(StatusLevel.OK, item.level)
        assertNull(item.code)
        assertTrue(item.summary.contains("hace 5 min"), item.summary)
    }

    @Test fun dexcomAbsentWhenNothingArrived() {
        val item = DexcomStatus.item(DexcomLogFacts.Read(0, 0, 0, emptyMap(), null), true, times)
        assertEquals(StatusLevel.ABSENT, item.level)
        assertEquals(DexcomStatus.NO_BROADCASTS, item.code)
    }

    @Test fun dexcomErrorsCarryTheirRealCause() {
        assertEquals("dexcom_observation.corrupt_storage",
            DexcomStatus.item(DexcomLogFacts.Unreadable("dexcom_observation.corrupt_storage"), true, times).code)
        assertEquals(DexcomStatus.PERMISSION_MISSING,
            DexcomStatus.item(DexcomLogFacts.Read(3, 3, 0, emptyMap(), now - min), false, times).code)
        val rejected = DexcomStatus.item(DexcomLogFacts.Read(4, 0, 1, mapOf("sender.untrusted" to 3), now - min), true, times)
        assertEquals(StatusLevel.WARNING, rejected.level)
        assertEquals(DexcomStatus.NO_VALID_READING, rejected.code)
        assertTrue(rejected.lines.any { it.contains("sender.untrusted: 3") })
        val future = DexcomStatus.item(DexcomLogFacts.Read(1, 1, 0, emptyMap(), now + 10 * min), true, times)
        assertEquals(DexcomStatus.RECEIVED_IN_FUTURE, future.code)
    }

    // MyFitnessPal

    @Test fun mfpLinkStates() {
        assertEquals(StatusLevel.OFF, MfpStatus.link(false, emptyList(), null, times).level)
        assertEquals(MfpStatus.NEVER_READ, MfpStatus.link(true, emptyList(), null, times).code)
        val ok = MfpStatus.link(true, listOf(MfpReadNote(now - 2 * min, true, "mfp.read.ok"),
            MfpReadNote(now - 9 * min, false, "mfp.page.session_rejected")), null, times)
        assertEquals(StatusLevel.OK, ok.level)
        assertTrue(ok.lines.any { it.contains("mfp.page.session_rejected") }, "the last error stays visible")
        val failed = MfpStatus.link(true, listOf(MfpReadNote(now - 9 * min, true, "mfp.read.ok"),
            MfpReadNote(now - 2 * min, false, "mfp.page.challenge")), null, times)
        assertEquals(MfpStatus.LAST_READ_FAILED, failed.code)
        assertTrue(failed.summary.contains("mfp.page.challenge"))
        assertEquals("technical_log.read_failed", MfpStatus.link(true, emptyList(), "technical_log.read_failed", times).code)
    }

    @Test fun mfpWatchStates() {
        assertEquals(StatusLevel.OFF, MfpStatus.watch(false, true, true).level)
        assertEquals(MfpStatus.WATCH_NOT_ENABLED, MfpStatus.watch(true, false, false).code)
        assertEquals("mfp.exit.watch_not_running", MfpStatus.watch(true, true, false).code)
        assertEquals(StatusLevel.OK, MfpStatus.watch(true, true, true).level)
    }

    // Notices

    private fun notice(switch: NoticeSwitch, lastRun: DiagnosticEvent? = null, lastFailure: DiagnosticEvent? = null,
                       channelBlocked: Boolean? = false, next: NextRun = NextRun.Alarm(now + 5 * min), logUnknown: String? = null) =
        NoticeFacts("notice.basal_reminder", "Recordatorio de basal", switch, channelBlocked, true, lastRun, lastFailure,
            logUnknown, next)

    private fun event(at: Long, outcome: DiagnosticOutcome, code: String) =
        DiagnosticEvent(at, DiagnosticSources.BASAL_REMINDER, outcome, code)

    @Test fun noticeCorrectShowsLastAndNextRun() {
        val item = NoticeStatus.item(notice(NoticeSwitch.On("cada día a las 22:00"),
            lastRun = event(now - 60 * min, DiagnosticOutcome.OK, "notified")), allowed, times)
        assertEquals(StatusLevel.OK, item.level)
        assertTrue(item.lines.any { it.startsWith("Última ejecución") && it.contains("hace 1 h") })
        assertTrue(item.lines.any { it.startsWith("Próxima") && it.contains("dentro de 5 min") })
    }

    @Test fun noticeOffAndNeverRun() {
        val off = NoticeStatus.item(notice(NoticeSwitch.Off("Sin hora de recordatorio.")), allowed, times)
        assertEquals(StatusLevel.OFF, off.level)
        assertTrue(off.lines.any { it.contains("Sin ejecuciones") })
        assertFalse(off.lines.any { it.startsWith("Próxima") })
    }

    @Test fun noticeErrorsCarryTheirRealCause() {
        assertEquals("basal_reminder.read_failed",
            NoticeStatus.item(notice(NoticeSwitch.Unknown("basal_reminder.read_failed")), allowed, times).code)
        assertEquals(NoticeStatus.NOTIFICATIONS_BLOCKED,
            NoticeStatus.item(notice(NoticeSwitch.On()), allowed.copy(notificationsAllowed = false), times).code)
        assertEquals(NoticeStatus.CHANNEL_BLOCKED, NoticeStatus.item(notice(NoticeSwitch.On(), channelBlocked = true), allowed, times).code)
        assertEquals(NoticeStatus.BACKGROUND_RESTRICTED,
            NoticeStatus.item(notice(NoticeSwitch.On()), allowed.copy(backgroundRestricted = true), times).code)
        val failed = NoticeStatus.item(notice(NoticeSwitch.On(), lastRun = event(now - 9 * min, DiagnosticOutcome.OK, "notified"),
            lastFailure = event(now - min, DiagnosticOutcome.FAILED, "basal_reminder.run_failed")), allowed, times)
        assertEquals(NoticeStatus.LAST_RUN_FAILED, failed.code)
        assertTrue(failed.summary.contains("basal_reminder.run_failed"))
        val unknownLog = NoticeStatus.item(notice(NoticeSwitch.On(), logUnknown = "technical_log.read_failed"), allowed, times)
        assertTrue(unknownLog.lines.first().contains("technical_log.read_failed"))
    }

    @Test fun systemItemNamesWhatLimitsTheNotices() {
        assertEquals(StatusLevel.OK, NoticeStatus.system(allowed).level)
        assertEquals(NoticeStatus.STANDBY_RESTRICTED, NoticeStatus.system(allowed.copy(standbyRestricted = true)).code)
        val unknown = NoticeStatus.system(SystemLimits(true, null, null, null))
        assertTrue(unknown.lines.any { it.contains("desconocido") })
        assertTrue(unknown.lines.any { it.contains("alarmas inexactas") })
    }

    // Stores

    private val spec = StoreSpec("meal-log.db", "Registro de comidas", 2, StoreKind.CLINICAL)

    @Test fun storeStates() {
        val ok = StoreStatus.item(spec, StoreFacts.Present(12_288, 2))
        assertEquals(StatusLevel.OK, ok.level)
        assertEquals("store.meal-log", ok.id)
        assertTrue(ok.summary.contains("12 KB"))
        assertEquals(StatusLevel.ABSENT, StoreStatus.item(spec, StoreFacts.Absent).level)
        assertEquals(StoreStatus.OLDER_SCHEMA, StoreStatus.item(spec, StoreFacts.Present(1, 1)).code)
        assertEquals(StoreStatus.NEWER_SCHEMA, StoreStatus.item(spec, StoreFacts.Present(1, 3)).code)
        assertEquals(StoreStatus.EMPTY_SCHEMA, StoreStatus.item(spec, StoreFacts.Present(0, 0)).code)
        assertEquals("status.store.corrupt", StoreStatus.item(spec, StoreFacts.Unreadable(10, "status.store.corrupt")).code)
        assertEquals(StatusLevel.ERROR, StoreStatus.item(spec, StoreFacts.Unavailable("x.unavailable")).level)
    }

    // App, log and report

    @Test fun technicalLogStates() {
        assertEquals(StatusLevel.ABSENT, AppStatus.technicalLog(DiagnosticLogRead.Available(emptyList()), times).level)
        assertEquals("technical_log.read_failed",
            AppStatus.technicalLog(DiagnosticLogRead.Failed("technical_log.read_failed"), times).code)
        val ok = AppStatus.technicalLog(DiagnosticLogRead.Available(listOf(event(now - min, DiagnosticOutcome.OK, "notified"))), times)
        assertEquals(StatusLevel.OK, ok.level)
    }

    @Test fun aFailingProviderBecomesOneErrorItemAndTheOthersStay() {
        val good = object : StatusProvider {
            override val id = "good"; override val group = StatusGroup.APP; override val title = "Bien"
            override fun items(nowEpochMs: Long) = listOf(AppStatus.version("1", 1, "android-36"))
        }
        val bad = object : StatusProvider {
            override val id = "bad"; override val group = StatusGroup.SOURCES; override val title = "Mal"
            override fun items(nowEpochMs: Long): List<StatusItem> = throw IllegalStateException("boom")
        }
        val report = ReadLocalStatus(listOf(bad, good)) { now }.read()
        assertEquals(listOf("bad", AppStatus.VERSION_ID), report.items.map { it.id })
        assertEquals(ReadLocalStatus.PROVIDER_FAILED, report.items[0].code)
        assertEquals("1 elemento con error.", report.headline())
    }

    @Test fun invalidTokensNeverEnterTheLog() {
        assertNull(DiagnosticEvent.of(now, "mfp_link", DiagnosticOutcome.FAILED, "Cookie: s=ABC"))
        assertNull(DiagnosticEvent.of(now, "MFP", DiagnosticOutcome.OK, "ok"))
        assertTrue(DiagnosticTokens.valid("mfp.page.session_rejected"))
    }

    @Test fun clearingEmptiesOnlyTheTechnicalLogAndNotesIt() {
        val log = InMemoryLog(mutableListOf(event(now - min, DiagnosticOutcome.OK, "notified")))
        val clinical = mutableListOf("dose", "meal", "basal", "reading", "calculation")
        assertNull(ClearTechnicalLog(log) { now }.run())
        assertEquals(listOf(DiagnosticLogCodes.CLEARED), log.events.map { it.code })
        assertEquals(listOf("dose", "meal", "basal", "reading", "calculation"), clinical)
        val failing = InMemoryLog(mutableListOf(), clearFails = "technical_log.write_failed")
        assertEquals("technical_log.write_failed", ClearTechnicalLog(failing) { now }.run())
        assertTrue(failing.events.isEmpty())
    }

    private class InMemoryLog(val events: MutableList<DiagnosticEvent>, val clearFails: String? = null) : DiagnosticLogStore {
        override fun read() = DiagnosticLogRead.Available(events.toList())
        override fun append(event: DiagnosticEvent): String? { events += event; return null }
        override fun clear(): String? { if (clearFails != null) return clearFails; events.clear(); return null }
    }
}
