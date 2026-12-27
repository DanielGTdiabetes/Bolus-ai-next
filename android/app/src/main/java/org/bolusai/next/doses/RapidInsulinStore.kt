package org.bolusai.next.doses

import android.annotation.SuppressLint
import android.content.Context
import org.bolusai.insulin.RapidInsulin

/** ADR 0129: the rapid insulin the person uses, the one every new dose is noted with. No calculation reads it. */
internal interface RapidInsulinStore {
    /** The saved one or, while none was saved, the usual one; null when what is stored is neither of the two. */
    fun read(): RapidInsulin?

    /** Returns false when it could not be stored. */
    fun save(insulin: RapidInsulin): Boolean
}

internal class StoredRapidInsulin(context: Context) : RapidInsulinStore {
    private val preferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun read(): RapidInsulin? {
        if (!preferences.contains(KEY)) return RapidInsulin.USUAL
        return try {
            preferences.getString(KEY, null)?.let(RapidInsulin::fromCode)
        } catch (_: ClassCastException) {
            null
        }
    }

    @SuppressLint("UseKtx") // The KTX form drops the result of commit(); a choice that was not stored must say so.
    override fun save(insulin: RapidInsulin): Boolean = preferences.edit().putString(KEY, insulin.code).commit()

    companion object {
        const val FILE = "rapid-insulin"
        const val KEY = "insulin"
    }
}

/** A choice that forgets: what instrumentation gets, so no test reads or changes the one of the installed app. */
internal class VolatileRapidInsulin(@Volatile private var insulin: RapidInsulin? = RapidInsulin.USUAL) : RapidInsulinStore {
    override fun read(): RapidInsulin? = insulin

    override fun save(insulin: RapidInsulin): Boolean {
        this.insulin = insulin
        return true
    }
}
