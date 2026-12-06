package org.bolusai.next.navigation

/** UI destinations only. No clinical state, URL loading or provider actions. */
internal enum class Destination(val route: String) {
    HOME("/"), COMPANION("/notifications"), SCAN("/scan"), BOLUS("/bolus"), MORE("/menu"),
    // ADR 0080: «¿Y si…?» is gone (owner decision 2026-12-06); a saved route of it restores Inicio.
    BASAL("/basal"), FOODS("/food-db"), FAVORITES("/favorites"),
    // LF-018 not ported (owner decision 2026-12-06): «Aprendizaje» and «Sugerencias» only said «no disponible» and
    // are gone; a saved route of one of them restores Inicio. The ISF suggestions live in Ajustes → Análisis.
    HISTORY("/history"), BODY_MAP("/bodymap"),
    PROFILE("/profile"), SUPPLIES("/supplies"), STATUS("/status"), SETTINGS("/settings"),
    MANUAL("/manual"), SCALE("/scale"),
    // ADR 0077: the screens that only repeated or linked others are gone (the hub «Centro móvil», «Sin conexión»,
    // the Nightscout page that repeated its settings tab). A saved route of one of them restores Inicio.
    MEALS("native/meals"), DIAGNOSTICS("native/diagnostics"), MOBILE_SETTINGS("native/settings"),
    /** ADR 0060: bolus_ai's `/stats` over the local Dexcom readings. */
    STATISTICS("native/stats"),
    /** ADR 0061: the summary of the night, bolus_ai's `/morning`, which has no page in Legacy's web. */
    MORNING("native/morning");

    val tab: Destination
        get() = when (this) {
            HOME -> HOME
            COMPANION -> COMPANION
            SCAN, SCALE -> SCAN
            BOLUS -> BOLUS
            else -> MORE
        }

    companion object {
        val primary = listOf(HOME, COMPANION, SCAN, BOLUS, MORE)
    }
}

/** Selecting a main tab resets its path; child links retain their actual caller. */
internal class AppNavigation(savedRoutes: List<String> = emptyList()) {
    private val stack = mutableListOf(Destination.HOME)

    init {
        val restored = savedRoutes.map { route -> Destination.entries.find { it.route == route } }
        if (restored.isNotEmpty() && restored.first() == Destination.HOME && restored.all { it != null }) {
            stack.clear()
            stack.addAll(restored.filterNotNull())
        }
    }

    val current: Destination get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1
    fun save(): List<String> = stack.map { it.route }

    fun selectTab(destination: Destination) {
        require(destination in Destination.primary)
        stack.clear()
        stack.add(Destination.HOME)
        if (destination != Destination.HOME) stack.add(destination)
    }

    fun open(destination: Destination) {
        if (destination == Destination.HOME) selectTab(destination)
        else if (current != destination) stack.add(destination)
    }

    fun back(): Boolean {
        if (!canGoBack) return false
        stack.removeAt(stack.lastIndex)
        return true
    }
}
