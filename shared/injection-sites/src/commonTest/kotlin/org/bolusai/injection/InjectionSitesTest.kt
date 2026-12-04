package org.bolusai.injection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InjectionSitesTest {
    private var now = 10_000L
    private val store = InMemorySiteLog()
    private val log = InjectionSiteLog(store, SiteClock { now }, "test/1")

    private fun state() = (log.read() as SiteLogRead.Available).state
    private fun site(kind: InsulinKind, text: String) = checkNotNull(InjectionSites.parse(kind, text))

    @Test
    fun zonesAreLegacys() {
        assertEquals(InjectionRotationRules.LEGACY_SHA, ROTATION_VECTORS_SHA)
        val ours = InsulinKind.entries.flatMap { kind ->
            InjectionZones.of(kind).map { RotationZoneVector(kind.code, it.id, it.label, it.points) }
        }
        assertEquals(ROTATION_ZONE_VECTORS.map { listOf(it.kind, it.id, it.label, it.points) },
            ours.map { listOf(it.kind, it.id, it.label, it.points) })
    }

    @Test
    fun rotationMatchesEveryLegacyVector() {
        assertEquals(26, ROTATION_VECTORS.size)
        ROTATION_VECTORS.forEach { vector ->
            val kind = checkNotNull(InsulinKind.of(vector.kind))
            val last = vector.last?.let { text ->
                InjectionSites.parse(kind, text) ?: InjectionSite(text.substringBefore(':'), 1)
            }
            val next = InjectionSites.next(kind, last)
            assertEquals(vector.next, next.id, "after ${vector.last}")
            assertEquals(vector.nextLabel, InjectionSites.label(kind, next), "label after ${vector.last}")
        }
    }

    @Test
    fun parsingIsStrict() {
        assertEquals(InjectionSite("abd_r_mid", 3), InjectionSites.parse(InsulinKind.RAPID, "abd_r_mid:3"))
        listOf("abd_r_mid", "abd_r_mid:4", "abd_r_mid:0", "abd_r_mid:01", "leg_left:1", "abd_r_mid:1:2", "", "x:1")
            .forEach { assertNull(InjectionSites.parse(InsulinKind.RAPID, it), it) }
        assertNull(InjectionSites.parse(InsulinKind.BASAL, "leg_left:2"))
        assertNull(InjectionSites.parse(InsulinKind.BASAL, "abd_l_top:1"))
    }

    @Test
    fun emptyLogSuggestsTheFirstPointAndHasNoLast() {
        val state = state()
        assertNull(state.last(InsulinKind.RAPID))
        assertEquals("abd_l_top:1", state.next(InsulinKind.RAPID).id)
        assertEquals("leg_left:1", state.next(InsulinKind.BASAL).id)
    }

    @Test
    fun theLastNotedSiteDrivesTheSuggestionPerKind() {
        assertEquals(SiteAppendOutcome.Appended,
            log.noteWithDose("s1", InsulinKind.RAPID, site(InsulinKind.RAPID, "abd_l_top:3"), 9_000L, "dose1"))
        assertEquals(SiteAppendOutcome.Appended,
            log.noteWithDose("s2", InsulinKind.BASAL, site(InsulinKind.BASAL, "glute_right:1"), 9_500L, "basal1"))
        now = 20_000L
        assertEquals(SiteAppendOutcome.Appended, log.markLast("s3", InsulinKind.RAPID, site(InsulinKind.RAPID, "abd_r_bot:3")))
        val state = state()
        assertEquals("abd_r_bot:3", state.last(InsulinKind.RAPID)?.siteId)
        assertEquals(20_000L, state.last(InsulinKind.RAPID)?.usedAtEpochMs)
        assertEquals("abd_l_top:1", state.next(InsulinKind.RAPID).id)
        assertEquals("leg_left:1", state.next(InsulinKind.BASAL).id)
        assertEquals(listOf("s3", "s1"), state.history(InsulinKind.RAPID).map { it.eventId })
        assertEquals("s2", state.ofDose("basal1")?.eventId)
    }

    @Test
    fun retriesReplayAndADoseHasOneSite() {
        val first = site(InsulinKind.RAPID, "abd_l_mid:1")
        assertEquals(SiteAppendOutcome.Appended, log.noteWithDose("s1", InsulinKind.RAPID, first, 9_000L, "dose1"))
        now = 11_000L
        assertEquals(SiteAppendOutcome.Replayed, log.noteWithDose("s1", InsulinKind.RAPID, first, 9_000L, "dose1"))
        assertEquals(SiteAppendOutcome.Rejected(InjectionSiteCodes.EVENT_ID_CONFLICT),
            log.noteWithDose("s1", InsulinKind.RAPID, site(InsulinKind.RAPID, "abd_l_mid:2"), 9_000L, "dose1"))
        assertEquals(SiteAppendOutcome.Rejected(InjectionSiteCodes.DOSE_ALREADY_HAS_SITE),
            log.noteWithDose("s2", InsulinKind.RAPID, first, 9_000L, "dose1"))
        assertEquals(1, state().events.size)
    }

    @Test
    fun malformedEventsAreRejectedWithStableCodes() {
        fun append(event: SiteEvent) = store.append(event)
        val ok = SiteEvent("e1", 5L, "w", InsulinKind.RAPID, "abd_l_top:1", 5L)
        assertEquals(SiteAppendOutcome.Rejected(InjectionSiteCodes.INVALID_EVENT_ID), append(ok.copy(eventId = "bad id")))
        assertEquals(SiteAppendOutcome.Rejected(InjectionSiteCodes.INVALID_WRITER), append(ok.copy(writer = "")))
        assertEquals(SiteAppendOutcome.Rejected(InjectionSiteCodes.INVALID_SITE), append(ok.copy(siteId = "leg_left:1")))
        assertEquals(SiteAppendOutcome.Rejected(InjectionSiteCodes.USED_AFTER_NOTE), append(ok.copy(usedAtEpochMs = 6L)))
        assertEquals(SiteAppendOutcome.Rejected(InjectionSiteCodes.INVALID_EVENT_ID), append(ok.copy(doseEventId = "a b")))
        assertTrue(state().events.isEmpty())
    }

    @Test
    fun inconsistentEventsFoldToNull() {
        val event = SiteEvent("e1", 5L, "w", InsulinKind.BASAL, "leg_left:1", 5L, "d1")
        assertNull(SiteLogState.fold(listOf(event, event)))
        assertNull(SiteLogState.fold(listOf(event, event.copy(eventId = "e2"))))
        assertNull(SiteLogState.fold(listOf(event.copy(siteId = "leg_left:9"))))
    }
}
