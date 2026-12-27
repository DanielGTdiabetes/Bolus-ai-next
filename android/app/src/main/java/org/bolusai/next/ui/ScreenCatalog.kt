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

internal data class MenuLink(val destination: Destination, val icon: Int, val tone: DuoTone, val detail: Int,
                             val label: Int = destination.title)

internal data class MenuSection(val title: Int, val links: List<MenuLink>)

/**
 * The groups of «Más» (ADR 0058, ADR 0126): entries that a tab already opens are left out (Notificaciones, Escanear and
 * Bolo are tabs; Báscula, Alimentos and Mis platos are on Inicio). Historial is on Inicio and here, with the rest of the
 * register, as the redesign places it. «Comprobar ISF» lives in Ajustes → Análisis (ADR 0059) and is not listed twice.
 * Every destination stays reachable: NavigationDeviceTest walks them all from Inicio.
 */
internal val menuSections = listOf(
    MenuSection(R.string.group_history, listOf(
        // ADR 0060: «Estadísticas» (bolus_ai's `/stats`) is reached only from here; so is «Resumen de la noche» (ADR 0061).
        MenuLink(Destination.STATISTICS, R.drawable.ic_chart, DuoTone.VIOLET, R.string.menu_detail_statistics),
        MenuLink(Destination.MORNING, R.drawable.ic_moon, DuoTone.VIOLET, R.string.menu_detail_morning),
        MenuLink(Destination.BODY_MAP, R.drawable.ic_body, DuoTone.VIOLET, R.string.menu_detail_body_map),
        MenuLink(Destination.HISTORY, R.drawable.ic_clock, DuoTone.VIOLET, R.string.menu_detail_history),
    )),
    MenuSection(R.string.group_account, listOf(
        MenuLink(Destination.BASAL, R.drawable.ic_pen, DuoTone.GREEN, R.string.menu_detail_basal),
        MenuLink(Destination.SUPPLIES, R.drawable.ic_box, DuoTone.AMBER, R.string.menu_detail_supplies),
        MenuLink(Destination.PROFILE, R.drawable.ic_person, DuoTone.AMBER, R.string.menu_detail_profile),
        MenuLink(Destination.SETTINGS, R.drawable.ic_sliders, DuoTone.AMBER, R.string.menu_detail_settings),
        MenuLink(Destination.STATUS, R.drawable.ic_shield, DuoTone.AMBER, R.string.menu_detail_status),
        MenuLink(Destination.MANUAL, R.drawable.ic_calculator, DuoTone.AMBER, R.string.menu_detail_manual),
    )),
    // ADR 0077: one entry per thing. «Centro móvil» only linked the other two and is gone.
    MenuSection(R.string.group_android, listOf(
        MenuLink(Destination.MOBILE_SETTINGS, R.drawable.ic_link, DuoTone.TEAL, R.string.menu_detail_mfp),
        MenuLink(Destination.DIAGNOSTICS, R.drawable.ic_pulse, DuoTone.TEAL, R.string.menu_detail_diagnostics),
    )),
)

/** Each section of Ajustes with its icon, its tone and one line of what is there (ADR 0126); presentation only. */
internal enum class SettingsSection(val title: Int, val icon: Int, val tone: DuoTone, val detail: Int) {
    CALCULATION(R.string.calc_settings, R.drawable.ic_calculator, DuoTone.BLUE, R.string.settings_detail_calculation),
    /** Owner decision 2026-12-05: the preferences of the glucose alerts (ADR 0053), out of Notificaciones. */
    ALERTS(R.string.alert_settings, R.drawable.ic_bell, DuoTone.AMBER, R.string.settings_detail_alerts),
    // «Fuentes glucosa» drew the same screen as «Dexcom», the only source of Next, and is gone (owner report 2026-12-06).
    DEXCOM(R.string.dexcom, R.drawable.ic_pulse, DuoTone.TEAL, R.string.settings_detail_dexcom),
    NIGHTSCOUT(R.string.nightscout, R.drawable.ic_cloud, DuoTone.TEAL, R.string.settings_detail_nightscout),
    VISION(R.string.vision, R.drawable.ic_camera, DuoTone.VIOLET, R.string.settings_detail_vision),
    ANALYSIS(R.string.analysis, R.drawable.ic_chart, DuoTone.VIOLET, R.string.settings_detail_analysis),
    // ADR 0077: «Logs» only linked Diagnóstico, which «Más» opens, and is gone. LF-018 not ported (owner decision
    // 2026-12-06): «Aprendizaje (ML)» is gone. ADR 0080: «Bot» too; Telegram is not part of Next.
    DATA(R.string.data, R.drawable.ic_box, DuoTone.AMBER, R.string.settings_detail_data),
    /** ADR 0058: «Sistema / Claro / Oscuro», a plain form with one «Guardar». */
    APPEARANCE(R.string.appearance, R.drawable.ic_sun, DuoTone.AMBER, R.string.settings_detail_appearance),
    /** ADR 0132: the glucose as the wallpaper of the lock screen. */
    LOCK_SCREEN(R.string.lock_screen, R.drawable.ic_moon, DuoTone.VIOLET, R.string.settings_detail_lock_screen),
}
