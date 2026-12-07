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
