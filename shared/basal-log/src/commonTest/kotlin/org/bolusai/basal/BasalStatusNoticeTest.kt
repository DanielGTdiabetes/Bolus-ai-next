package org.bolusai.basal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR 0096, part 1: an episode of «Estado basal» is said once; nothing is added to the finding. Synthetic data only. */
class BasalStatusNoticeTest {
    private val today = "2026-12-07"

    private fun status(wakes: Map<String, Double>, nights: List<BasalNight> = emptyList()) =
        AssessBasalStatus.assess(BasalTimelines.build(today, BasalStatusRules.STATUS_DAYS, emptyMap(), wakes, nights))

    private val high = mapOf("2026-12-07" to 150.0, "2026-12-06" to 160.0, "2026-12-05" to 170.0)
    private val fine = mapOf("2026-12-07" to 110.0, "2026-12-06" to 100.0)
    private val hypoNight = BasalNight("2026-12-07", 62, 3)
    private val quietNight = BasalNight("2026-12-06", 95, 0)

    @Test
    fun aNewFindingIsSaidOnceAndOpensItsEpisode() {
        val decision = BasalStatusNoticeEpisodes.decide(status(high), signal = true, open = null)
        val notify = assertIs<BasalStatusNoticeDecision.Notify>(decision)
        assertEquals(BasalStatusFinding.WAKE_MEAN_HIGH, notify.status.finding)
        assertEquals(BasalStatusFinding.WAKE_MEAN_HIGH, notify.open)
        assertTrue(notify.signal)
    }

    @Test
    fun theSameFindingIsNotSaidAgainWhileItsEpisodeLasts() {
        val decision = BasalStatusNoticeEpisodes.decide(status(high), signal = true, open = BasalStatusFinding.WAKE_MEAN_HIGH)
        assertEquals(BasalStatusNoticeDecision.Quiet(BasalStatusFinding.WAKE_MEAN_HIGH), decision)
    }

    @Test
    fun aChangedFindingIsSaidAgain() {
        val decision = BasalStatusNoticeEpisodes.decide(status(high, listOf(hypoNight)), signal = true,
            open = BasalStatusFinding.WAKE_MEAN_HIGH)
        val notify = assertIs<BasalStatusNoticeDecision.Notify>(decision)
        assertEquals(BasalStatusFinding.ONE_NIGHT_HYPO, notify.status.finding)
        assertEquals(1, notify.status.nightHypos)
    }

    @Test
    fun basalOkAndNoDataCloseTheEpisodeSoTheNextFindingIsSaid() {
        assertEquals(BasalStatusNoticeDecision.Quiet(null),
            BasalStatusNoticeEpisodes.decide(status(fine, listOf(quietNight)), false, BasalStatusFinding.WAKE_MEAN_HIGH))
        assertEquals(BasalStatusNoticeDecision.Quiet(null),
            BasalStatusNoticeEpisodes.decide(BasalStatus.NoData, false, BasalStatusFinding.ONE_NIGHT_HYPO))
        assertIs<BasalStatusNoticeDecision.Notify>(BasalStatusNoticeEpisodes.decide(status(high), true, null))
    }

    @Test
    fun okIsNeverNotifiedAndEveryOtherFindingHasAStableCode() {
        assertNull(BasalStatusNoticeRules.code(BasalStatusFinding.OK))
        assertEquals(4, BasalStatusNoticeRules.CODES.toSet().size)
        for (finding in BasalStatusFinding.entries.filter { it != BasalStatusFinding.OK }) {
            assertEquals(finding, BasalStatusNoticeRules.fromCode(BasalStatusNoticeRules.code(finding)!!))
        }
        assertNull(BasalStatusNoticeRules.fromCode("ok"))
        assertNull(BasalStatusNoticeRules.fromCode(""))
    }
}

/** ADR 0096, part 2: the suggestion has its own episode in the same notice. Synthetic data only. */
class BasalNoticeOutcomeTest {
    private val ok = BasalStatus.Assessed(BasalStatusFinding.OK, BasalStatusConfidence.HIGH, 3, 3, 0, 110.0)
    private val high = BasalStatus.Assessed(BasalStatusFinding.WAKE_MEAN_HIGH, BasalStatusConfidence.HIGH, 3, 3, 0, 160.0)
    private val raise = BasalAdjustment.Raise("2026-12-20", 16.0, 18.0, listOf(160.0, 150.0, 170.0), emptyList())
    private val lower = BasalAdjustment.Lower("2026-12-20", 16.0, 14.0, BasalLowerReason.WAKE_LOW, 65.0)
    private val hold = BasalAdjustment.Hold("2026-12-20", 16.0, BasalHoldReason.WAKES_NOT_ALL_HIGH)

    @Test fun aRaiseAfterAnOpenHighEpisodeIsSaidWithTheFindingForContext() {
        val outcome = BasalNoticeOutcomes.decide(high, true, BasalStatusFinding.WAKE_MEAN_HIGH, raise, null)
        assertTrue(outcome.notify)
        assertEquals(high, outcome.status)
        assertEquals(raise, outcome.suggestion)
        assertEquals("raise", outcome.openKind)
        assertEquals(BasalStatusFinding.WAKE_MEAN_HIGH, outcome.open)
    }

    @Test fun theSameSuggestionIsNotSaidAgain() {
        val outcome = BasalNoticeOutcomes.decide(high, true, BasalStatusFinding.WAKE_MEAN_HIGH, raise, "raise")
        assertEquals(false, outcome.notify)
        assertEquals("raise", outcome.openKind)
    }

    @Test fun aLowerAloneWithStatusOkIsSaid() {
        val outcome = BasalNoticeOutcomes.decide(ok, false, null, lower, null)
        assertTrue(outcome.notify)
        assertNull(outcome.status)
        assertEquals("lower", outcome.openKind)
    }

    @Test fun noChangeClosesTheSuggestionAndUnknownKeepsIt() {
        assertNull(BasalNoticeOutcomes.decide(ok, false, null, hold, "raise").openKind)
        assertNull(BasalNoticeOutcomes.decide(ok, false, null, null, "raise").openKind)
        val unknown = BasalNoticeOutcomes.decide(ok, false, null, BasalAdjustment.Unknown("x"), "raise")
        assertEquals("raise", unknown.openKind)
        assertEquals(false, unknown.notify)
        assertNull(unknown.suggestion)
    }

    @Test fun withTheSwitchOffItIsTheNoticeOfBefore() {
        val outcome = BasalNoticeOutcomes.decide(high, false, null, null, null)
        assertTrue(outcome.notify)
        assertNull(outcome.suggestion)
        assertEquals(BasalStatusFinding.WAKE_MEAN_HIGH, outcome.open)
    }
}
