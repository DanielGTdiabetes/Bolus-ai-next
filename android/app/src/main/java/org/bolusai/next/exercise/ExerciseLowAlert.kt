package org.bolusai.next.exercise

import android.annotation.SuppressLint
import android.content.Context
import org.bolusai.exercise.ExerciseAlertRules
import org.bolusai.exercise.ExerciseLogCodes
import org.bolusai.exercise.ExerciseLogRead
import org.bolusai.exercise.ExerciseMoment

/**
 * The switch «Avisar antes de una baja con ejercicio» (ADR 0115). Born off; a value that is absent is off. It is saved
 * with the one «Guardar» of Ajustes → Avisos and goes in the local backup.
 */
internal interface ExerciseLowAlertSwitch {
    val enabled: Boolean

    /** Returns false when the choice could not be stored; the switch then keeps its earlier value. */
    fun set(enabled: Boolean): Boolean
}

/** The switch of the installed app, in its private preferences. */
internal class StoredExerciseLowAlertSwitch(context: Context) : ExerciseLowAlertSwitch {
    private val preferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override val enabled: Boolean get() = preferences.getBoolean(KEY, false)

    @SuppressLint("UseKtx") // The KTX form drops the result of commit(); a switch that was not stored must say so.
    override fun set(enabled: Boolean): Boolean = preferences.edit().putBoolean(KEY, enabled).commit()

    companion object {
        const val FILE = "exercise-low-alert"
        const val KEY = "enabled"
    }
}

/** A switch that forgets: what instrumentation gets, so no test reads or changes the switch of the installed app. */
internal class VolatileExerciseLowAlertSwitch(@Volatile private var value: Boolean = false) : ExerciseLowAlertSwitch {
    override val enabled: Boolean get() = value

    override fun set(enabled: Boolean): Boolean {
        value = enabled
        return true
    }
}

/** What the switch and the exercise log say at one instant. */
internal sealed interface ExerciseLowRead {
    data object Off : ExerciseLowRead
    data class On(val moment: ExerciseMoment) : ExerciseLowRead

    /** The switch is on but the exercise is unknown: the alerts keep their fixed limit and «Estado» says [code]. */
    data class Failed(val code: String) : ExerciseLowRead
}

/** The raised low limit the glucose alerts are given (ADR 0115). It never silences one: any failure gives none. */
internal object ExerciseLowAlert {
    /** Process-local test seam for the switch; production uses the private preferences. */
    @Volatile var switchFactory: ((Context) -> ExerciseLowAlertSwitch)? = null

    fun switch(context: Context): ExerciseLowAlertSwitch = switchFactory?.invoke(context)
        ?: if (ExerciseStorageGuard.active) VolatileExerciseLowAlertSwitch() else StoredExerciseLowAlertSwitch(context)

    /** The log is read only with the switch on. */
    fun of(enabled: Boolean, nowEpochMs: Long, log: () -> ExerciseLogRead): ExerciseLowRead {
        if (!enabled) return ExerciseLowRead.Off
        return when (val read = log()) {
            is ExerciseLogRead.Failed -> ExerciseLowRead.Failed(read.code)
            is ExerciseLogRead.Available -> ExerciseLowRead.On(ExerciseAlertRules.moment(read.state, nowEpochMs))
        }
    }

    fun read(context: Context, nowEpochMs: Long): ExerciseLowRead = try {
        of(switch(context).enabled, nowEpochMs) { ExerciseLogs.open(context).use { it.read() } }
    } catch (_: RuntimeException) {
        ExerciseLowRead.Failed(ExerciseLogCodes.READ_FAILED)
    }

    /** Null keeps the fixed rules of the alerts exactly as they are. */
    fun raisedLowMgDl(read: ExerciseLowRead): Int? =
        (read as? ExerciseLowRead.On)?.let { ExerciseAlertRules.lowAtOrBelowMgDl(it.moment) }
}
