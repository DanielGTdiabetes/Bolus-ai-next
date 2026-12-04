package org.bolusai.injection

/**
 * Rotation of injection sites (ADR 0050), the counterpart of bolus_ai's `injection_sites.py`, `async_injection_manager.py`
 * and `InjectionSiteSelector.jsx` at `e48c4ab896751091f323379b17c6211aff793487`. It says which point was used last for
 * each kind of insulin, which one comes next and what was used before. Every entry is a local note: it grants no
 * treatment authority, never changes a dose, is never synchronised and never reaches Legacy, Dexcom or Nightscout.
 *
 * The zones, their points and their order are Legacy's (`ZONES`), and so is the rotation (`_calc_next`). They are not
 * clinical values: no dose, unit, time or limit depends on them.
 */
enum class InsulinKind(val code: String) {
    /** Rapid insulin of the boluses; Legacy's `rapid`, alias `bolus`. */
    RAPID("rapid"),

    /** Long-acting insulin; Legacy's `basal`. */
    BASAL("basal"),
    ;

    companion object {
        fun of(code: String): InsulinKind? = entries.firstOrNull { it.code == code }
    }
}

/** One zone of the body: [id] as Legacy stores it, its label and how many points it holds (Legacy's `count`). */
data class InjectionZone(val id: String, val label: String, val points: Int)

/** A point of a zone, `zone:point` as Legacy writes it (`abd_l_top:2`). [point] counts from 1. */
data class InjectionSite(val zoneId: String, val point: Int) {
    val id: String get() = "$zoneId:$point"
}

/** Where the zones and the rotation come from; checked against the captured vectors by verify_legacy_vectors.py. */
object InjectionRotationRules {
    const val LEGACY_SHA: String = "e48c4ab896751091f323379b17c6211aff793487"
}

object InjectionZones {
    /** Legacy `_RAPID_ZONES`: the abdomen, left then right, top to bottom, three points each. */
    val RAPID: List<InjectionZone> = listOf(
        InjectionZone("abd_l_top", "Abdomen Izquierdo (Arriba)", 3),
        InjectionZone("abd_l_mid", "Abdomen Izquierdo (Medio)", 3),
        InjectionZone("abd_l_bot", "Abdomen Izquierdo (Bajo)", 3),
        InjectionZone("abd_r_top", "Abdomen Derecho (Arriba)", 3),
        InjectionZone("abd_r_mid", "Abdomen Derecho (Medio)", 3),
        InjectionZone("abd_r_bot", "Abdomen Derecho (Bajo)", 3),
    )

    /** Legacy `ZONES["basal"]`: thighs and buttocks, one point each. */
    val BASAL: List<InjectionZone> = listOf(
        InjectionZone("leg_left", "Muslo Izquierdo", 1),
        InjectionZone("leg_right", "Muslo Derecho", 1),
        InjectionZone("glute_left", "Glúteo Izquierdo", 1),
        InjectionZone("glute_right", "Glúteo Derecho", 1),
    )

    fun of(kind: InsulinKind): List<InjectionZone> = when (kind) {
        InsulinKind.RAPID -> RAPID
        InsulinKind.BASAL -> BASAL
    }

    /** Every point of [kind] in rotation order. */
    fun sites(kind: InsulinKind): List<InjectionSite> =
        of(kind).flatMap { zone -> (1..zone.points).map { InjectionSite(zone.id, it) } }
}

object InjectionSites {
    /**
     * The site [text] names for [kind], strictly: an existing zone of that kind and a point inside it, written
     * `zone:point`. Unlike Legacy's `set_current_site` nothing is clamped or completed: anything else is null.
     */
    fun parse(kind: InsulinKind, text: String): InjectionSite? {
        val parts = text.split(':')
        if (parts.size != 2) return null
        val zone = InjectionZones.of(kind).firstOrNull { it.id == parts[0] } ?: return null
        val point = parts[1].takeIf { it.length in 1..2 && it.all(Char::isDigit) && !it.startsWith('0') }?.toInt()
            ?: return null
        return if (point in 1..zone.points) InjectionSite(zone.id, point) else null
    }

    /**
     * Legacy `_calc_next`: the next point of the same zone while there is one, else the first point of the next zone,
     * back to the first zone after the last. With no site used yet it is the first point of the first zone, as Legacy
     * (`_calc_next(None)` and the selector without history).
     */
    fun next(kind: InsulinKind, last: InjectionSite?): InjectionSite {
        val zones = InjectionZones.of(kind)
        if (last == null) return InjectionSite(zones.first().id, 1)
        val index = zones.indexOfFirst { it.id == last.zoneId }
        if (index < 0) return InjectionSite(zones.first().id, 1)
        val zone = zones[index]
        return if (last.point < zone.points) InjectionSite(zone.id, last.point + 1)
        else InjectionSite(zones[(index + 1) % zones.size].id, 1)
    }

    /** Legacy `_get_site_from_id`: the zone label, with « - Punto N» when the zone has several points. */
    fun label(kind: InsulinKind, site: InjectionSite): String {
        val zone = InjectionZones.of(kind).firstOrNull { it.id == site.zoneId } ?: return site.id
        return if (zone.points > 1) "${zone.label} - Punto ${site.point}" else zone.label
    }
}

object InjectionSiteCodes {
    const val STATUS = "local_note_not_treatment_authority"
    const val INVALID_EVENT_ID = "injection_sites.invalid_event_id"
    const val INVALID_WRITER = "injection_sites.invalid_writer"
    const val INVALID_SITE = "injection_sites.invalid_site"
    const val USED_AFTER_NOTE = "injection_sites.used_after_note"
    const val DOSE_ALREADY_HAS_SITE = "injection_sites.dose_already_has_site"
    const val EVENT_ID_CONFLICT = "injection_sites.event_id_conflict"
    const val WRITE_FAILED = "injection_sites.write_failed"
    const val READ_FAILED = "injection_sites.read_failed"
    const val UNSUPPORTED_SCHEMA = "injection_sites.unsupported_schema"
    const val CORRUPT_ROW = "injection_sites.corrupt_row"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "injection_sites.unavailable_in_instrumentation"
}

/**
 * One appended fact: the site [siteId] of [kind] was used at [usedAtEpochMs]. With [doseEventId] it is the site of
 * that dose of the dose ledger (rapid) or of the basal log (basal), noted with it; without, the user marked it on the
 * body map as the last one used (Legacy's `/injection/manual`). [eventId] is the idempotency key, [atEpochMs] the
 * injected clock when it was noted.
 */
data class SiteEvent(
    val eventId: String,
    val atEpochMs: Long,
    val writer: String,
    val kind: InsulinKind,
    val siteId: String,
    val usedAtEpochMs: Long,
    val doseEventId: String? = null,
) {
    val site: InjectionSite? get() = InjectionSites.parse(kind, siteId)
}

object SiteEvents {
    private val EVENT_ID = Regex("[A-Za-z0-9_-]{1,64}")

    /** Structural validation shared by the use case and the storage codec. Returns a stable code or null. */
    fun defect(event: SiteEvent): String? = when {
        !EVENT_ID.matches(event.eventId) -> InjectionSiteCodes.INVALID_EVENT_ID
        event.writer.isEmpty() || event.writer.length > 128 || event.writer.any { it.code !in 0x20..0x7e } ->
            InjectionSiteCodes.INVALID_WRITER
        event.site == null -> InjectionSiteCodes.INVALID_SITE
        event.doseEventId != null && !EVENT_ID.matches(event.doseEventId) -> InjectionSiteCodes.INVALID_EVENT_ID
        event.usedAtEpochMs > event.atEpochMs -> InjectionSiteCodes.USED_AFTER_NOTE
        else -> null
    }
}

/** What the log holds: every event in the order it was appended. */
data class SiteLogState(val events: List<SiteEvent>) {
    /**
     * The last site of [kind]: the one noted last, as Legacy keeps the last site written (`last_used_id`), whether it
     * came with a dose or from the body map. Null when none was ever noted.
     */
    fun last(kind: InsulinKind): SiteEvent? = events.lastOrNull { it.kind == kind }

    /** The suggested next site of [kind] (Legacy `get_next_site`). */
    fun next(kind: InsulinKind): InjectionSite = InjectionSites.next(kind, last(kind)?.site)

    /** The sites of [kind], newest noted first. */
    fun history(kind: InsulinKind): List<SiteEvent> = events.filter { it.kind == kind }.asReversed()

    /** The site noted with the dose [doseEventId], if any. */
    fun ofDose(doseEventId: String): SiteEvent? = events.firstOrNull { it.doseEventId == doseEventId }

    companion object {
        val EMPTY = SiteLogState(emptyList())

        /** Folds events in append order. Returns null when they are inconsistent, which the store reports as corrupt. */
        fun fold(events: List<SiteEvent>): SiteLogState? {
            val ids = HashSet<String>()
            val doses = HashSet<String>()
            for (event in events) {
                if (SiteEvents.defect(event) != null || !ids.add(event.eventId)) return null
                if (event.doseEventId != null && !doses.add(event.doseEventId)) return null
            }
            return SiteLogState(events.toList())
        }
    }
}

sealed interface SiteLogRead {
    data class Available(val state: SiteLogState) : SiteLogRead

    /** The log could not be read. An unknown log is never an empty one. */
    data class Failed(val code: String) : SiteLogRead
}

sealed interface SiteAppendOutcome {
    data object Appended : SiteAppendOutcome

    /** The same event was already stored: a retry, not a second site. */
    data object Replayed : SiteAppendOutcome
    data class Rejected(val code: String) : SiteAppendOutcome
}

/**
 * Storage port. [append] stores the event durably and atomically and is idempotent on [SiteEvent.eventId]: an identical
 * event is [SiteAppendOutcome.Replayed], a different one with the same id [InjectionSiteCodes.EVENT_ID_CONFLICT]. A dose
 * has at most one site.
 */
interface SiteLogStore {
    fun read(): SiteLogRead
    fun append(event: SiteEvent): SiteAppendOutcome
}

fun interface SiteClock {
    fun nowEpochMs(): Long
}

object SiteLogRules {
    /** A retry carries the instant of its own attempt: the intent is everything but the instant. */
    fun check(state: SiteLogState, event: SiteEvent): SiteAppendOutcome {
        SiteEvents.defect(event)?.let { return SiteAppendOutcome.Rejected(it) }
        state.events.firstOrNull { it.eventId == event.eventId }?.let { stored ->
            return if (stored.copy(atEpochMs = event.atEpochMs) == event) SiteAppendOutcome.Replayed
            else SiteAppendOutcome.Rejected(InjectionSiteCodes.EVENT_ID_CONFLICT)
        }
        if (event.doseEventId != null && state.ofDose(event.doseEventId) != null) {
            return SiteAppendOutcome.Rejected(InjectionSiteCodes.DOSE_ALREADY_HAS_SITE)
        }
        return SiteAppendOutcome.Appended
    }
}

/** Use cases. The caller passes one [eventId] per user intent and keeps it across retries. */
class InjectionSiteLog(private val store: SiteLogStore, private val clock: SiteClock, private val writer: String) {
    fun read(): SiteLogRead = store.read()

    /** The site of the dose [doseEventId], injected at [usedAtEpochMs]. */
    fun noteWithDose(eventId: String, kind: InsulinKind, site: InjectionSite, usedAtEpochMs: Long, doseEventId: String):
        SiteAppendOutcome = store.append(SiteEvent(eventId, clock.nowEpochMs(), writer, kind, site.id, usedAtEpochMs,
            doseEventId))

    /** Marks [site] as the last one used, from the body map (Legacy `/injection/manual`), at the instant of now. */
    fun markLast(eventId: String, kind: InsulinKind, site: InjectionSite): SiteAppendOutcome {
        val now = clock.nowEpochMs()
        return store.append(SiteEvent(eventId, now, writer, kind, site.id, now))
    }
}

/** In-memory log for tests and previews. Not durable. */
class InMemorySiteLog : SiteLogStore {
    private val events = mutableListOf<SiteEvent>()

    override fun read(): SiteLogRead =
        SiteLogState.fold(events)?.let { SiteLogRead.Available(it) } ?: SiteLogRead.Failed(InjectionSiteCodes.CORRUPT_ROW)

    override fun append(event: SiteEvent): SiteAppendOutcome {
        val state = SiteLogState.fold(events) ?: return SiteAppendOutcome.Rejected(InjectionSiteCodes.CORRUPT_ROW)
        val outcome = SiteLogRules.check(state, event)
        if (outcome == SiteAppendOutcome.Appended) events += event
        return outcome
    }
}
