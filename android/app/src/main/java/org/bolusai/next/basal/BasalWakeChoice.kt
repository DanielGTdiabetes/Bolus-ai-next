package org.bolusai.next.basal

import android.annotation.SuppressLint
import android.content.Context

/**
 * Whether «Anotar basal» also notes the waking glucose with its «Guardar» (ADR 0104). It is the last choice of the
 * box of the form, kept on this phone; absent or unreadable is "not chosen", which notes nothing: never on by default.
 */
internal interface BasalWakeChoice {
    fun read(): Boolean

    /** Returns false when the choice could not be stored; the form still follows what the box shows. */
    fun save(withWake: Boolean): Boolean
}

/** The choice of the installed app, in its private preferences (a form preference, not clinical history). */
internal class StoredBasalWakeChoice(context: Context) : BasalWakeChoice {
    private val preferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun read(): Boolean = try {
        preferences.getBoolean(KEY, false)
    } catch (_: ClassCastException) {
        false
    }

    @SuppressLint("UseKtx") // The KTX form drops the result of commit().
    override fun save(withWake: Boolean): Boolean = preferences.edit().putBoolean(KEY, withWake).commit()

    companion object {
        const val FILE = "basal-form"
        const val KEY = "note_wake_with_dose"
    }
}

/** A choice that forgets: what instrumentation gets, so no test reads or changes the one of the installed app. */
internal class VolatileBasalWakeChoice(@Volatile private var withWake: Boolean = false) : BasalWakeChoice {
    override fun read(): Boolean = withWake
    override fun save(withWake: Boolean): Boolean { this.withWake = withWake; return true }
}
