package org.bolusai.next.ui

import android.content.Context
import android.widget.LinearLayout
import org.bolusai.next.R
import org.bolusai.next.lockscreen.LockScreenChoice

/**
 * Ajustes → Pantalla de bloqueo (ADR 0132) as a form with one «Guardar» (ADR 0034). Putting the wallpaper is the
 * system's own screen: Next only opens it, and says whether the lock screen shows it now.
 */
internal class LockScreenScreen(
    private val context: Context,
    private val content: LinearLayout,
    private val saved: LockScreenChoice,
    private val editing: LockScreenChoice,
    private val on: Boolean,
    private val edit: (LockScreenChoice) -> Unit,
    private val save: (LockScreenChoice) -> Unit,
    private val openChooser: () -> Unit,
) {
    fun render() {
        val kit = FormKit(context)
        val box = kit.card(content, context.getString(R.string.lock_screen_title), "lock_screen")
        kit.views.help(box, context.getString(R.string.lock_screen_help))
        toggle(kit, box, R.string.lock_screen_number, "lock_screen:number", !editing.hideNumber) {
            edit(editing.copy(hideNumber = !it))
        }
        toggle(kit, box, R.string.lock_screen_insulin, "lock_screen:insulin", editing.showInsulin) {
            edit(editing.copy(showInsulin = it))
        }
        kit.views.help(box, context.getString(R.string.lock_screen_insulin_help))
        kit.views.primary(box, context.getString(R.string.lock_screen_save), "lock_screen:save", editing != saved) { save(editing) }
        kit.opener(content, R.drawable.ic_moon, DuoTone.VIOLET, context.getString(R.string.lock_screen_put),
            context.getString(if (on) R.string.lock_screen_on else R.string.lock_screen_off), "lock_screen:put", openChooser)
    }

    private fun toggle(kit: FormKit, box: LinearLayout, title: Int, tag: String, on: Boolean, set: (Boolean) -> Unit) {
        kit.views.text(box, context.getString(title), null, 15f, bold = true)
        kit.choices(box, listOf(
            FormKit.Option(context.getString(R.string.lock_screen_yes), "$tag:on", on) { set(true) },
            FormKit.Option(context.getString(R.string.lock_screen_no), "$tag:off", !on) { set(false) },
        ))
    }
}
