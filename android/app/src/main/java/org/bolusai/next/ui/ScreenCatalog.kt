package org.bolusai.next.ui

import org.bolusai.next.R
import org.bolusai.next.navigation.Destination

internal val Destination.title: Int
    get() = when (this) {
        Destination.HOME -> R.string.home
        Destination.COMPANION -> R.string.companion
        Destination.SCAN -> R.string.scan_title
        Destination.BOLUS -> R.string.bolus_title
        Destination.MORE -> R.string.more
        Destination.BASAL -> R.string.basal
        Destination.FOODS -> R.string.foods
        Destination.FAVORITES -> R.string.favorites
        Destination.HISTORY -> R.string.history
        Destination.BODY_MAP -> R.string.body_map
        Destination.PROFILE -> R.string.profile
        Destination.SUPPLIES -> R.string.supplies
        Destination.STATUS -> R.string.status
        Destination.SETTINGS -> R.string.settings
        Destination.MANUAL -> R.string.manual
        Destination.SCALE -> R.string.scale
        Destination.MEALS -> R.string.meals
        Destination.DIAGNOSTICS -> R.string.diagnostics
        Destination.MOBILE_SETTINGS -> R.string.mobile_settings
        Destination.STATISTICS -> R.string.statistics
        Destination.MORNING -> R.string.morning_summary
    }

internal data class MenuLink(val destination: Destination, val icon: Int, val detail: Int, val label: Int = destination.title)

/** [tone] is the colour of the group's heading and its row icons (ADR 0058, ADR 0101); presentation only. */
internal data class MenuSection(val title: Int, val tone: Int, val links: List<MenuLink>)

/**
 * Groups observed in Legacy MenuPage at the audited SHA, keeping only the entries that «Más» is the only way, or the
 * natural way, to reach (ADR 0058). Entries that a tab or a tab's screen already opens are left out: Compañero,
 * Escanear and Bolo are tabs; Báscula, Alimentos, Favoritos and Historial are on Inicio. Owner decision 2026-12-05
 * (ADR 0058, «Compañero solo con avisos»): Compañero holds the pending alerts only, so Predicción (Inicio already
 * draws it), Basal, Suministros and Perfil are opened from here, the last three next to Ajustes.
 * «Comprobar ISF» only opened Ajustes: it lives in Ajustes →
 * Análisis (ADR 0059) and is not listed twice. Every destination stays reachable: NavigationDeviceTest walks them all from Inicio.
 */
internal val menuSections = listOf(
    MenuSection(R.string.group_android, R.color.tone_teal, listOf(
        // ADR 0077: one entry per thing. «Centro móvil» only linked the other two and is gone.
        MenuLink(Destination.MOBILE_SETTINGS, R.drawable.ic_link, R.string.menu_detail_mfp), MenuLink(Destination.DIAGNOSTICS, R.drawable.ic_pulse, R.string.menu_detail_diagnostics),
    )),
    MenuSection(R.string.group_history, R.color.tone_violet, listOf(
        // ADR 0060: «Estadísticas» (bolus_ai's `/stats`) is reached only from here.
        // ADR 0061: «Resumen de la noche» was linked from Compañero, which now holds the alerts only.
        // LF-018 not ported (owner decision 2026-12-06): no «Aprendizaje» or «Sugerencias» placeholder.
        // ADR 0080: «¿Y si…?» only told what would be left to act, not a glucose; Bolo («Con este bolo») and Inicio
        // already show that, so it is gone (owner decision 2026-12-06).
        MenuLink(Destination.MORNING, R.drawable.ic_moon, R.string.menu_detail_morning),
        MenuLink(Destination.BODY_MAP, R.drawable.ic_body, R.string.menu_detail_body_map), MenuLink(Destination.STATISTICS, R.drawable.ic_chart, R.string.menu_detail_statistics),
    )),
    MenuSection(R.string.group_account, R.color.tone_amber, listOf(
        MenuLink(Destination.SETTINGS, R.drawable.ic_sliders, R.string.menu_detail_settings), MenuLink(Destination.BASAL, R.drawable.ic_pen, R.string.menu_detail_basal), MenuLink(Destination.SUPPLIES, R.drawable.ic_box, R.string.menu_detail_supplies),
        MenuLink(Destination.PROFILE, R.drawable.ic_person, R.string.menu_detail_profile), MenuLink(Destination.STATUS, R.drawable.ic_shield, R.string.menu_detail_status), MenuLink(Destination.MANUAL, R.drawable.ic_calculator, R.string.menu_detail_manual),
    )),
)

/** ADR 0103: each section carries its icon and the colour of its group in Ajustes; presentation only. */
internal enum class SettingsSection(val title: Int, val icon: Int, val tone: Int) {
    // «Fuentes glucosa» drew the same screen as «Dexcom», the only source of Next, and is gone (owner report 2026-12-06).
    NIGHTSCOUT(R.string.nightscout, R.drawable.ic_link, R.color.tone_teal),
    DEXCOM(R.string.dexcom, R.drawable.ic_pulse, R.color.tone_teal),
    CALCULATION(R.string.calc_settings, R.drawable.ic_calculator, R.color.accent),
    VISION(R.string.vision, R.drawable.ic_tab_scan, R.color.tone_violet),
    ANALYSIS(R.string.analysis, R.drawable.ic_chart, R.color.tone_violet),
    // ADR 0077: «Logs» only linked Diagnóstico, which «Más» opens, and is gone.
    // LF-018 not ported (owner decision 2026-12-06): «Aprendizaje (ML)» only said «no disponible» and is gone.
    // ADR 0080: «Bot» only said «sin conectar»; Telegram is not part of Next (owner decision 2026-12-06).
    DATA(R.string.data, R.drawable.ic_box, R.color.tone_amber),
    /** ADR 0058: «Sistema / Claro / Oscuro», a plain form with one «Guardar». */
    APPEARANCE(R.string.appearance, R.drawable.ic_sun, R.color.tone_amber),
    /** Owner decision 2026-12-05: the preferences of the glucose alerts (ADR 0053), out of Compañero. */
    ALERTS(R.string.alert_settings, R.drawable.ic_bell, R.color.tone_amber),
}
