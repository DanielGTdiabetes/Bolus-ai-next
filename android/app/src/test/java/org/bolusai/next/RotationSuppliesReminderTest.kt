package org.bolusai.next

import org.bolusai.basal.BasalReminderTime
import org.bolusai.injection.InMemorySiteLog
import org.bolusai.injection.InjectionSiteLog
import org.bolusai.injection.InjectionSites
import org.bolusai.injection.InjectionZones
import org.bolusai.injection.InsulinKind
import org.bolusai.injection.SiteClock
import org.bolusai.injection.SiteLogRead
import org.bolusai.next.basal.ReminderWindow
import org.bolusai.next.ui.BodyMapGeometry
import org.bolusai.next.ui.ReminderChange
import org.bolusai.next.ui.ReminderText
import org.bolusai.next.ui.SiteText
import org.bolusai.next.ui.SpotMark
import org.bolusai.next.ui.SupplyChange
import org.bolusai.next.ui.SupplyFields
import org.bolusai.next.ui.SupplyText
import org.bolusai.supplies.InMemorySupplyStore
import org.bolusai.supplies.SupplyClock
import org.bolusai.supplies.SupplyEntry
import org.bolusai.supplies.SupplyItem
import org.bolusai.supplies.SupplyLog
import org.bolusai.supplies.SupplyRead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** ADR 0050, 0051 and 0052: pure text, form rules and map geometry of the sites, the reminder and the supplies. */
class RotationSuppliesReminderTest {
    private val madrid = ZoneId.of("Europe/Madrid")
    private val now = LocalDateTime.of(2026, 12, 4, 20, 30).atZone(madrid).toInstant().toEpochMilli()

    @Test
    fun formNotesTheSuggestionUnlessTheUserChoosesAnotherOrNone() {
        val log = InjectionSiteLog(InMemorySiteLog(), SiteClock { now }, "test")
        val read = log.read()
        // Empty history: bolus_ai's first point, as its rotation.
        assertEquals("abd_l_top:1", SiteText.formChoice(InsulinKind.RAPID, emptyMap(), read))
        assertEquals("abd_r_bot:2", SiteText.formChoice(InsulinKind.RAPID, mapOf(InsulinKind.RAPID to "abd_r_bot:2"), read))
        assertNull(SiteText.formChoice(InsulinKind.RAPID, mapOf(InsulinKind.RAPID to SiteText.NONE), read))
        // Unknown history: no suggestion is invented.
        assertNull(SiteText.formChoice(InsulinKind.BASAL, emptyMap(), SiteLogRead.Failed("injection_sites.read_failed")))
        assertNull(SiteText.formChoice(InsulinKind.BASAL, emptyMap(), null))
    }

    /** ADR 0056: the dose form names the point that is due above its map, with bolus_ai's label. */
    @Test
    fun theDuePointIsNamedAboveTheMap() {
        val state = (InjectionSiteLog(InMemorySiteLog(), SiteClock { now }, "test").read() as SiteLogRead.Available).state
        val rapid = state.next(InsulinKind.RAPID)
        assertEquals("Toca: ${org.bolusai.injection.InjectionSites.label(InsulinKind.RAPID, rapid)}",
            SiteText.due(InsulinKind.RAPID, rapid))
        assertEquals(SiteText.next(InsulinKind.BASAL, state.next(InsulinKind.BASAL)).replace("Siguiente sugerido", "Toca"),
            SiteText.due(InsulinKind.BASAL, state.next(InsulinKind.BASAL)))
    }

    @Test
    fun mapShowsLegacyLabelsAndTheNextPoint() {
        val log = InjectionSiteLog(InMemorySiteLog(), SiteClock { now }, "test")
        log.markLast("m1", InsulinKind.BASAL, InjectionSites.parse(InsulinKind.BASAL, "leg_right:1")!!)
        val state = (log.read() as SiteLogRead.Available).state
        assertEquals("Siguiente sugerido: Glúteo Izquierdo", SiteText.next(InsulinKind.BASAL, state.next(InsulinKind.BASAL)))
        assertTrue(SiteText.last(InsulinKind.BASAL, state.last(InsulinKind.BASAL), madrid).startsWith("Último: Muslo Derecho · "))
        assertTrue(SiteText.entry(InsulinKind.BASAL, state.history(InsulinKind.BASAL).single(), madrid).endsWith(SiteText.FROM_MAP))
    }

    @Test
    fun everySiteHasOneSpotInsideThePictureAndApartFromTheOthers() {
        InsulinKind.entries.forEach { kind ->
            val spots = BodyMapGeometry.spots(kind)
            assertEquals(InjectionZones.sites(kind).map { it.id }, spots.map { it.siteId })
            spots.forEach { assertTrue(it.x in 0.1f..0.9f && it.y in 0.1f..0.9f) }
            spots.forEach { spot ->
                assertEquals(spot, BodyMapGeometry.hit(spots, spot.x, spot.y, 0.06f))
                spots.filter { it != spot }.forEach { other ->
                    assertTrue(Math.hypot((spot.x - other.x).toDouble(), (spot.y - other.y).toDouble()) > 0.05)
                }
            }
        }
        // The abdomen is seen from the front: the user's left is on the right of the picture, point 1 nearest the midline.
        val abdomen = BodyMapGeometry.spots(InsulinKind.RAPID).associateBy { it.siteId }
        assertTrue(abdomen.getValue("abd_l_mid:1").x > 0.5f && abdomen.getValue("abd_r_mid:1").x < 0.5f)
        assertTrue(abdomen.getValue("abd_l_mid:3").x > abdomen.getValue("abd_l_mid:1").x)
        assertTrue(abdomen.getValue("abd_l_top:1").y < abdomen.getValue("abd_l_bot:1").y)
        // The legs are seen from behind: their left is on the left.
        val legs = BodyMapGeometry.spots(InsulinKind.BASAL).associateBy { it.siteId }
        assertTrue(legs.getValue("leg_left:1").x < 0.5f && legs.getValue("glute_right:1").x > 0.5f)
        assertNull(BodyMapGeometry.hit(BodyMapGeometry.spots(InsulinKind.BASAL), 0.5f, 0.95f, 0.06f))
        assertEquals(SpotMark.CHOSEN, BodyMapGeometry.mark("a", "a", "a", "a"))
        assertEquals(SpotMark.NEXT, BodyMapGeometry.mark("a", "a", "a", null))
        assertEquals(SpotMark.LAST, BodyMapGeometry.mark("a", "a", "b", null))
    }

    @Test
    fun suppliesFormStatesOnlyWhatTheUserTyped() {
        val log = SupplyLog(InMemorySupplyStore(), SupplyClock { now }, "test")
        val empty = (log.read() as SupplyRead.Available).state
        assertEquals("Agujas: Sin contar · sin aviso", SupplyText.status(empty, SupplyItem.NEEDLES))
        val blank = SupplyItem.entries.associateWith { SupplyFields("", "") }
        assertEquals(SupplyChange.Entries(SupplyItem.entries.map { SupplyEntry(it, null, null) }), SupplyText.read(blank, empty))
        assertEquals(SupplyChange.Invalid(SupplyText.QUANTITY_INVALID),
            SupplyText.read(blank + (SupplyItem.NEEDLES to SupplyFields("1,5", "")), empty))
        assertEquals(SupplyChange.Invalid(SupplyText.THRESHOLD_INVALID),
            SupplyText.read(blank + (SupplyItem.NEEDLES to SupplyFields("30", "0")), empty))
        val entries = (SupplyText.read(blank + (SupplyItem.NEEDLES to SupplyFields("21", "20")), empty) as SupplyChange.Entries)
        var id = 0
        log.save(empty, entries.entries) { "s${id++}" }
        log.use(SupplyItem.NEEDLES, "dose-1")
        val state = (log.read() as SupplyRead.Available).state
        assertEquals("Agujas: 20 · aviso con menos de 20", SupplyText.status(state, SupplyItem.NEEDLES))
        log.use(SupplyItem.NEEDLES, "dose-2")
        val low = (log.read() as SupplyRead.Available).state
        assertEquals("Agujas: 19 · aviso con menos de 20 · Stock bajo", SupplyText.status(low, SupplyItem.NEEDLES))
        assertEquals("Quedan pocas agujas: 19", SupplyText.notice(SupplyItem.NEEDLES, 19))
        // Once counted, the count cannot be blanked.
        assertEquals(SupplyChange.Invalid(SupplyText.QUANTITY_REQUIRED), SupplyText.read(blank, low))
    }

    @Test
    fun reminderTimeIsDeclaredOrNone() {
        assertEquals(ReminderChange.Time(null), ReminderText.read(" "))
        assertEquals(ReminderChange.Time(BasalReminderTime(22 * 60)), ReminderText.read("22:00"))
        assertEquals(ReminderChange.Invalid(ReminderText.TIME_INVALID), ReminderText.read("25:00"))
        assertEquals(ReminderChange.Invalid(ReminderText.TIME_INVALID), ReminderText.read("22"))
        assertEquals("¿Te has puesto la basal de hoy? Última anotada: 14 U.", ReminderText.notice("14"))
        assertEquals("¿Te has puesto la basal de hoy?", ReminderText.notice(null))
    }

    @Test
    fun reminderWindowKeepsTheWallClockTimeAcrossSummerTime() {
        val time = BasalReminderTime(22 * 60)
        // 2027-03-28: Madrid moves from UTC+1 to UTC+2 at 02:00.
        val morning = LocalDateTime.of(2027, 3, 28, 9, 0).atZone(madrid).toInstant().toEpochMilli()
        val window = ReminderWindow.of(morning, madrid, time)
        assertEquals("2027-03-28", window.day)
        assertEquals(LocalDateTime.of(2027, 3, 28, 22, 0).atZone(madrid).toInstant().toEpochMilli(), window.dueMs)
        assertEquals(LocalDateTime.of(2027, 3, 29, 0, 0).atZone(madrid).toInstant().toEpochMilli(), window.dayEndMs)
        assertEquals(LocalDateTime.of(2027, 3, 29, 22, 0).atZone(madrid).toInstant().toEpochMilli(), window.dueTomorrowMs)
    }
}
