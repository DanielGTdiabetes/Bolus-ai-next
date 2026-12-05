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
        Destination.FORECAST -> R.string.forecast
        Destination.BASAL -> R.string.basal
        Destination.FOODS -> R.string.foods
        Destination.FAVORITES -> R.string.favorites
        Destination.HISTORY -> R.string.history
        Destination.LEARNING -> R.string.learning
        Destination.SUGGESTIONS -> R.string.suggestions
        Destination.BODY_MAP -> R.string.body_map
        Destination.PROFILE -> R.string.profile
        Destination.SUPPLIES -> R.string.supplies
        Destination.STATUS -> R.string.status
        Destination.SETTINGS -> R.string.settings
        Destination.MANUAL -> R.string.manual
        Destination.SCALE -> R.string.scale
        Destination.NIGHTSCOUT -> R.string.nightscout
        Destination.MOBILE -> R.string.mobile
        Destination.MEALS -> R.string.meals
        Destination.DIAGNOSTICS -> R.string.diagnostics
        Destination.MOBILE_SETTINGS -> R.string.mobile_settings
        Destination.OFFLINE_BOLUS -> R.string.offline_bolus
        Destination.STATISTICS -> R.string.statistics
        Destination.MORNING -> R.string.morning_summary
    }

internal data class MenuLink(val destination: Destination, val label: Int = destination.title)

/** [tone] is the colour of the group's heading and its bar (ADR 0058); presentation only. */
internal data class MenuSection(val title: Int, val tone: Int, val links: List<MenuLink>)

/**
 * Groups observed in Legacy MenuPage at the audited SHA, keeping only the entries that «Más» is the only way, or the
 * natural way, to reach (ADR 0058). Entries that a tab or a tab's screen already opens are left out: Compañero,
 * Escanear and Bolo are tabs; Báscula, Alimentos, Favoritos and Historial are on Inicio. Owner decision 2026-12-05
 * (ADR 0058, «Compañero solo con avisos»): Compañero holds the pending alerts only, so Predicción (Inicio already
 * draws it), Sugerencias, Basal, Suministros and Perfil are opened from here, the last three next to Ajustes.
 * «Comprobar ISF» only opened Ajustes: it lives in Ajustes →
 * Análisis (ADR 0059) and is not listed twice. Every destination stays reachable: NavigationDeviceTest walks them all from Inicio.
 */
internal val menuSections = listOf(
    MenuSection(R.string.group_android, R.color.tone_teal, listOf(
        MenuLink(Destination.MOBILE), MenuLink(Destination.MOBILE_SETTINGS), MenuLink(Destination.DIAGNOSTICS),
    )),
    MenuSection(R.string.group_history, R.color.tone_violet, listOf(
        // ADR 0060: «Estadísticas» (bolus_ai's `/stats`) is reached only from here.
        // ADR 0061: «Resumen de la noche» was linked from Compañero, which now holds the alerts only.
        MenuLink(Destination.FORECAST), MenuLink(Destination.MORNING), MenuLink(Destination.LEARNING),
        MenuLink(Destination.SUGGESTIONS),
        MenuLink(Destination.BODY_MAP), MenuLink(Destination.STATISTICS),
    )),
    MenuSection(R.string.group_account, R.color.tone_amber, listOf(
        MenuLink(Destination.SETTINGS), MenuLink(Destination.BASAL), MenuLink(Destination.SUPPLIES),
        MenuLink(Destination.PROFILE), MenuLink(Destination.STATUS), MenuLink(Destination.MANUAL),
    )),
)

internal enum class SettingsSection(val title: Int) {
    NIGHTSCOUT(R.string.nightscout), GLUCOSE(R.string.glucose_sources), DEXCOM(R.string.dexcom),
    CALCULATION(R.string.calc_settings), VISION(R.string.vision), ANALYSIS(R.string.analysis),
    LEARNING(R.string.learning_ml), DATA(R.string.data), BOT(R.string.bot), LOGS(R.string.logs),
    /** ADR 0058: «Sistema / Claro / Oscuro», a plain form with one «Guardar». */
    APPEARANCE(R.string.appearance),
    /** Owner decision 2026-12-05: the preferences of the glucose alerts (ADR 0053), out of Compañero. */
    ALERTS(R.string.alert_settings),
}
