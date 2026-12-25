package org.bolusai.next.ui

import android.content.Context
import android.widget.LinearLayout
import androidx.lifecycle.ViewModel
import org.bolusai.injection.InjectionSite
import org.bolusai.injection.InjectionSiteCodes
import org.bolusai.injection.InjectionSiteLog
import org.bolusai.injection.InjectionSites
import org.bolusai.injection.InjectionZones
import org.bolusai.injection.InsulinKind
import org.bolusai.injection.SiteAppendOutcome
import org.bolusai.injection.SiteEvent
import org.bolusai.injection.SiteLogRead
import org.bolusai.injection.SiteLogState
import org.bolusai.next.R
import org.bolusai.next.injection.ClosableSiteLog
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Pure text of the injection sites (ADR 0050), with bolus_ai's labels: the last site, the suggested next one and the
 * history. A site is a note of where the needle went; it never changes a dose.
 */
internal object SiteText {
    const val NONE = "none"
    const val PICKER_TITLE = "Punto de inyección"
    const val NO_SITE = "Sin anotar punto"
    const val LAST_MARK = "último"
    const val NEXT_MARK = "sugerido"
    const val SAVE = "Guardar"
    const val SAVED = "Punto guardado como el último usado."
    /** ADR 0103: the legend of the drawing; the points are chosen on it. */
    const val MAP_HELP = "Rojo, el último usado; verde, el sugerido. Para corregir el último, toca su punto en el " +
        "dibujo y Guardar."
    const val FROM_MAP = "marcado en el mapa"
    const val WITH_DOSE = "Se anota con la dosis y la rotación sigue desde él."
    private val WHEN = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")

    fun title(kind: InsulinKind) = when (kind) {
        InsulinKind.RAPID -> "Rápida (abdomen)"
        InsulinKind.BASAL -> "Basal (piernas y glúteos)"
    }

    fun unavailable(code: String) = "Puntos de inyección no disponibles ($code)"

    fun last(kind: InsulinKind, event: SiteEvent?, zone: ZoneId): String = event?.site?.let {
        "Último: ${InjectionSites.label(kind, it)} · ${WHEN.format(Instant.ofEpochMilli(event.usedAtEpochMs).atZone(zone))}"
    } ?: "Último: sin punto anotado"

    fun next(kind: InsulinKind, site: InjectionSite) = "Siguiente sugerido: ${InjectionSites.label(kind, site)}"

    /** The point of the rotation that is due now, above the map of a dose form (ADR 0056). */
    fun due(kind: InsulinKind, site: InjectionSite) = "Toca: ${InjectionSites.label(kind, site)}"

    fun entry(kind: InsulinKind, event: SiteEvent, zone: ZoneId): String =
        "${WHEN.format(Instant.ofEpochMilli(event.usedAtEpochMs).atZone(zone))} · " +
            (event.site?.let { InjectionSites.label(kind, it) } ?: event.siteId) +
            if (event.doseEventId == null) " · $FROM_MAP" else ""

    /** What the form of a dose will note: the chosen site, or that none will be noted. */
    fun chosen(kind: InsulinKind, choice: String?): String =
        choice?.let { InjectionSites.parse(kind, it) }?.let { InjectionSites.label(kind, it) } ?: NO_SITE

    /** What the picture says to a screen reader: the last, suggested and chosen sites in words. */
    fun mapDescription(kind: InsulinKind, last: String?, next: String?, chosen: String?): String {
        fun name(id: String?) = id?.let { InjectionSites.parse(kind, it) }?.let { InjectionSites.label(kind, it) }
        return listOfNotNull("Mapa de ${title(kind)}", name(last)?.let { "último: $it" }, name(next)?.let { "sugerido: $it" },
            name(chosen)?.let { "elegido: $it" }).joinToString(", ")
    }

    /** The label of one point button, with the marks of bolus_ai's map in words. */
    fun point(text: String, last: Boolean, next: Boolean) =
        text + listOfNotNull(LAST_MARK.takeIf { last }, NEXT_MARK.takeIf { next }).joinToString("") { " · $it" }

    fun rejected(code: String): String = when (code) {
        InjectionSiteCodes.INVALID_SITE -> "Elige un punto de la lista"
        InjectionSiteCodes.DOSE_ALREADY_HAS_SITE -> "Esa dosis ya tiene su punto anotado"
        else -> "El punto no se ha guardado"
    } + " ($code)."

    /** The site a form of [kind] notes when the user did not choose: bolus_ai's suggestion, or none when unknown. */
    fun formChoice(kind: InsulinKind, chosen: Map<InsulinKind, String>, read: SiteLogRead?): String? = when {
        chosen.containsKey(kind) -> chosen.getValue(kind).takeIf { it != NONE }
        read is SiteLogRead.Available -> read.state.next(kind).id
        // Unknown history: no suggestion, so nothing is noted unless the user picks a point.
        else -> null
    }
}

/**
 * What the sites keep while the activity lives: the log, the choice of each dose form (absent = bolus_ai's suggestion,
 * [SiteText.NONE] = no site), the point chosen on the body map, and the last message. Only appends reach the disk.
 */
internal class InjectionSiteModel(private val store: ClosableSiteLog, val log: InjectionSiteLog) : ViewModel() {
    var state: SiteLogRead? = null
        private set
    val formChoice = mutableMapOf<InsulinKind, String>()
    val mapChoice = mutableMapOf<InsulinKind, String>()
    var rejection: String? = null
    var saved: InsulinKind? = null

    fun load() {
        state = log.read()
    }

    fun applied(outcome: SiteAppendOutcome): Boolean {
        rejection = (outcome as? SiteAppendOutcome.Rejected)?.code
        load()
        return outcome !is SiteAppendOutcome.Rejected
    }

    /** Leaving a screen forgets its choices: the next dose starts again from the suggestion. */
    fun reset() {
        formChoice.clear()
        mapChoice.clear()
        rejection = null
        saved = null
    }

    override fun onCleared() = store.close()
}

/** The points of one kind on the drawing (and as buttons for a screen reader), with bolus_ai's marks. Views only. */
internal object SitePicker {

    fun render(kit: FormKit, parent: LinearLayout, kind: InsulinKind, state: SiteLogState?, chosen: String?,
               tag: String, allowNone: Boolean, choose: (String) -> Unit) {
        val last = state?.last(kind)?.siteId
        val next = state?.next(kind)?.id
        val zones = InjectionZones.of(kind)
        // bolus_ai's picture with its points; touching one chooses it, as the buttons below.
        parent.addView(BodyMapView(parent.context, kind, last, next, chosen?.takeIf { it != SiteText.NONE }, choose).apply {
            this.tag = "$tag:picture"
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = kit.dp(8)
            bottomMargin = kit.dp(12)
        })
        // ADR 0103: the points are chosen on the drawing; as a list only for a screen reader that explores by touch,
        // where a drawn point cannot be found by sight.
        val listed = parent.context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
            ?.isTouchExplorationEnabled == true
        if (listed && zones.all { it.points == 1 }) {
            kit.choices(parent, zones.map { zone ->
                val id = InjectionSite(zone.id, 1).id
                FormKit.Option(SiteText.point(zone.label, id == last, id == next), "$tag:$id", id == chosen) { choose(id) }
            })
        } else if (listed) zones.forEach { zone ->
            kit.views.help(parent, zone.label, "$tag:zone:${zone.id}")
            kit.choices(parent, (1..zone.points).map { point ->
                val id = InjectionSite(zone.id, point).id
                FormKit.Option(SiteText.point("$point", id == last, id == next), "$tag:$id", id == chosen) { choose(id) }
            })
        }
        if (allowNone) kit.choices(parent, listOf(FormKit.Option(SiteText.NO_SITE, "$tag:none", chosen == null) {
            choose(SiteText.NONE)
        }))
    }

    /**
     * The row of a dose form: where this dose goes, bolus_ai's suggestion until the user picks another point or none.
     * Owner decision of 2026-12-05 (ADR 0056): it starts open, so the body map with the point that is due is in view
     * after a calculation and in Basal. [folds] keeps it open or folded while the screen repaints.
     */
    fun formRow(context: Context, parent: LinearLayout, kind: InsulinKind, model: InjectionSiteModel, tag: String,
                folds: MutableMap<String, Boolean>, repaint: () -> Unit) {
        val kit = FormKit(context)
        val choice = SiteText.formChoice(kind, model.formChoice, model.state)
        val group = kit.group(parent, tag)
        val body = kit.foldRow(group, SiteText.PICKER_TITLE, SiteText.chosen(kind, choice), "$tag:fold",
            folds[tag] ?: true) { folds[tag] = it }
        when (val read = model.state) {
            is SiteLogRead.Failed -> kit.views.text(body, SiteText.unavailable(read.code), "$tag:state", 14f, false,
                R.color.error_text)
            null -> kit.views.text(body, SiteText.unavailable("injection_sites.read_pending"), "$tag:state", 14f, false,
                R.color.error_text)
            is SiteLogRead.Available -> {
                kit.views.text(body, SiteText.due(kind, read.state.next(kind)), "$tag:due", 17f, true)
                kit.views.help(body, SiteText.WITH_DOSE, "$tag:help")
            }
        }
        render(kit, body, kind, (model.state as? SiteLogRead.Available)?.state, choice, tag, allowNone = true) {
            model.formChoice[kind] = it
            repaint()
        }
    }
}

/**
 * «Mapa corporal» (ADR 0050), bolus_ai's `BodyMapPage`: for rapid and basal insulin, the last site, the suggested
 * next one and the drawing to correct the last one with one «Guardar» (ADR 0103: no history list). Views only; the activity appends.
 */
internal class BodyMapScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val model: InjectionSiteModel,
    private val zone: ZoneId,
    private val save: (InsulinKind) -> Unit,
    private val repaint: () -> Unit,
) {
    private val kit = FormKit(context)

    fun render() {
        val read = model.state
        if (read !is SiteLogRead.Available) {
            kit.views.text(content, SiteText.unavailable((read as? SiteLogRead.Failed)?.code ?: "injection_sites.read_pending"),
                "bodymap:state", 15f, false, R.color.error_text)
            return
        }
        kit.views.help(content, SiteText.MAP_HELP, "bodymap:help")
        InsulinKind.entries.forEach { kind -> card(kind, read.state) }
    }

    private fun card(kind: InsulinKind, state: SiteLogState) {
        val tag = "bodymap:${kind.code}"
        // ADR 0126: the drawing is the card; its words go over it.
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            this.tag = tag
            content.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = kit.dp(16) })
        }
        kit.views.title(box, SiteText.title(kind))
        kit.views.text(box, SiteText.last(kind, state.last(kind), zone), "$tag:last", 15f, true)
        kit.views.text(box, SiteText.next(kind, state.next(kind)), "$tag:next", 15f, false)
        if (model.saved == kind) kit.views.text(box, SiteText.SAVED, "$tag:saved", 14f, false)
        model.rejection?.takeIf { model.saved == null }?.let {
            kit.views.text(box, SiteText.rejected(it), "$tag:rejected", 14f, false, R.color.error_text)
        }
        val chosen = model.mapChoice[kind]
        SitePicker.render(kit, box, kind, state, chosen, "$tag:point", allowNone = false) {
            model.mapChoice[kind] = it
            model.saved = null
            repaint()
        }
        // ADR 0103, owner decision of 2026-12-07: the last point is enough; no history list here.
        kit.views.primary(box, SiteText.SAVE, "$tag:save", chosen != null) { save(kind) }
    }
}
