package org.bolusai.next.mfp

import android.annotation.SuppressLint
import android.content.Context
import androidx.core.content.edit

/**
 * The switches of the MyFitnessPal link. Both are born off.
 *
 * - [enabled] (ADR 0032, "Interruptor"): while it is off Next builds no session and opens no connection; the Internet
 *   permission of the app is used by nothing else.
 * - [readOnExit] (ADR 0035): while it is off Next reads the diary only from its own button. It only counts while
 *   [enabled] is on, and switching the link off switches it off too.
 */
internal interface MfpLinkSwitch {
    val enabled: Boolean

    /** Returns false when the choice could not be stored; the switch then keeps its earlier value. */
    fun set(enabled: Boolean): Boolean

    val readOnExit: Boolean

    /** Returns false when the choice could not be stored; the switch then keeps its earlier value. */
    fun setReadOnExit(enabled: Boolean): Boolean

    /** What the last reading started by leaving MyFitnessPal did, for the screen. `null` before the first one. */
    val lastExitRead: MfpExitNote?

    fun noteExitRead(note: MfpExitNote)
}

/** When an automatic reading ended and its outcome as the text shown to the user. No nutrition value is kept here. */
internal data class MfpExitNote(val atEpochMs: Long, val text: String)

/** The switches of the installed app, kept in its private preferences and excluded from backups like all its data. */
internal class StoredMfpLinkSwitch(context: Context) : MfpLinkSwitch {
    private val preferences = context.applicationContext.getSharedPreferences("mfp-link", Context.MODE_PRIVATE)

    override val enabled: Boolean get() = preferences.getBoolean(KEY, false)

    @SuppressLint("UseKtx") // The KTX form drops the result of commit(); a switch that was not stored must say so.
    override fun set(enabled: Boolean): Boolean = preferences.edit().putBoolean(KEY, enabled)
        .apply { if (!enabled) putBoolean(READ_ON_EXIT_KEY, false) }.commit()

    override val readOnExit: Boolean get() = enabled && preferences.getBoolean(READ_ON_EXIT_KEY, false)

    @SuppressLint("UseKtx")
    override fun setReadOnExit(enabled: Boolean): Boolean =
        (!enabled || this.enabled) && preferences.edit().putBoolean(READ_ON_EXIT_KEY, enabled).commit()

    override val lastExitRead: MfpExitNote?
        get() {
            val text = preferences.getString(EXIT_TEXT_KEY, null) ?: return null
            return MfpExitNote(preferences.getLong(EXIT_AT_KEY, 0), text)
        }

    override fun noteExitRead(note: MfpExitNote) = preferences.edit {
        putLong(EXIT_AT_KEY, note.atEpochMs)
        putString(EXIT_TEXT_KEY, note.text)
    }

    private companion object {
        const val KEY = "enabled"
        const val READ_ON_EXIT_KEY = "read_on_exit"
        const val EXIT_AT_KEY = "exit_read_at"
        const val EXIT_TEXT_KEY = "exit_read_text"
    }
}

/** Switches that forget: what instrumentation gets, so no test changes the switches of the installed app. */
internal class VolatileMfpLinkSwitch(
    @Volatile private var value: Boolean = false,
    @Volatile private var onExit: Boolean = false,
) : MfpLinkSwitch {
    override val enabled: Boolean get() = value

    override fun set(enabled: Boolean): Boolean {
        value = enabled
        if (!enabled) onExit = false
        return true
    }

    override val readOnExit: Boolean get() = value && onExit

    override fun setReadOnExit(enabled: Boolean): Boolean {
        if (enabled && !value) return false
        onExit = enabled
        return true
    }

    @Volatile override var lastExitRead: MfpExitNote? = null
        private set

    override fun noteExitRead(note: MfpExitNote) {
        lastExitRead = note
    }
}
