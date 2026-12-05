package org.bolusai.next.ui

import android.content.Context
import android.content.res.Configuration
import android.widget.LinearLayout
import androidx.core.content.edit
import org.bolusai.next.R

/** The theme the owner chose in Ajustes → Apariencia (ADR 0058). Presentation only: no clinical meaning. */
internal enum class ThemeChoice(val label: Int) {
    SYSTEM(R.string.theme_system), LIGHT(R.string.theme_light), DARK(R.string.theme_dark);

    /**
     * The `uiMode` the activity runs with: the system's own for [SYSTEM], otherwise the same mode with its night bits
     * replaced. Only the night bits change, so the UI type (normal, car, watch…) is kept.
     */
    fun uiMode(systemUiMode: Int): Int = when (this) {
        SYSTEM -> systemUiMode
        LIGHT -> (systemUiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_NO
        DARK -> (systemUiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
    }

    companion object {
        /** An absent or unknown stored value follows the system, which is how Next looked before the choice existed. */
        fun parse(stored: String?): ThemeChoice = entries.find { it.name == stored } ?: SYSTEM
    }
}

/** Local preference of the theme: one private key of this phone; never synchronised or backed up (allowBackup=false). */
internal object ThemePreference {
    private const val FILE = "appearance"
    private const val KEY = "theme"

    fun read(context: Context): ThemeChoice =
        ThemeChoice.parse(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null))

    /** Synchronous, so the activity recreated right after «Guardar» already reads the new value. */
    fun save(context: Context, choice: ThemeChoice): Boolean {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit(commit = true) { putString(KEY, choice.name) }
        return read(context) == choice
    }

    /** The configuration override for an activity, or null when it should follow the system unchanged. */
    fun override(base: Configuration, choice: ThemeChoice): Configuration? =
        if (choice == ThemeChoice.SYSTEM) null else Configuration().apply { uiMode = choice.uiMode(base.uiMode) }
}

/**
 * Ajustes → Apariencia as a form (ADR 0034): the three choices, the one being edited filled, and one «Guardar». Nothing
 * changes until «Guardar»; [save] stores the choice and repaints the app in it.
 */
internal class AppearanceScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val saved: ThemeChoice,
    private val editing: ThemeChoice,
    private val choose: (ThemeChoice) -> Unit,
    private val save: (ThemeChoice) -> Unit,
) {
    fun render() {
        val kit = FormKit(context)
        val box = kit.card(content, context.getString(R.string.appearance_title), "appearance")
        kit.views.help(box, context.getString(R.string.appearance_detail))
        kit.choices(box, ThemeChoice.entries.map { choice ->
            FormKit.Option(context.getString(choice.label), "appearance:${choice.name}", choice == editing) { choose(choice) }
        })
        kit.views.primary(box, context.getString(R.string.appearance_save), "appearance:save", editing != saved) {
            save(editing)
        }
    }
}
