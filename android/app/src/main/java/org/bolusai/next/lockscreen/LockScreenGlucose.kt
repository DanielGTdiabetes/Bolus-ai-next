package org.bolusai.next.lockscreen

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.next.MainActivity
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.glucose.dexcom.DexcomScreenRead
import org.bolusai.next.glucose.dexcom.readDexcomScreen
import org.bolusai.next.profile.AndroidTimeZoneRules
import org.bolusai.next.ui.DexcomReadingBlock
import org.bolusai.profile.ProfileGateState
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * What the wallpapers of this process share (ADR 0132). Read-only: the reading and the chart exactly as Inicio reads
 * them and, only when asked for, the active insulin of the single engine as the glucose alerts read it. It writes in no
 * store, sends nothing and logs nothing.
 */
internal object LockScreenGlucose {
    /** The last reading and the active insulin already seen on the lock screen; lost with the process, on purpose. */
    var seenAtMs: Long? = null
    var seenInsulin: Double? = null

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val shown = CopyOnWriteArraySet<() -> Unit>()

    /** [changed] runs on the main thread after a new reading or a change of its settings, until [unfollow]. */
    fun follow(changed: () -> Unit) { shown.add(changed) }

    fun unfollow(changed: () -> Unit) { shown.remove(changed) }

    /** A new reading was stored, or the settings changed. Without the wallpaper it does nothing. Never throws. */
    fun refresh() {
        shown.forEach { main.post(it) }
    }

    /** Reads off the main thread and gives the result on it. */
    fun load(context: Context, showInsulin: Boolean, done: (LockView) -> Unit) {
        val app = context.applicationContext
        worker.execute {
            val view = read(app, System.currentTimeMillis(), showInsulin)
            main.post { done(view) }
        }
    }

    private fun read(app: Context, now: Long, showInsulin: Boolean): LockView {
        val screen = try {
            readDexcomScreen(app, now)
        } catch (_: Exception) {
            DexcomScreenRead(LatestReadingPresentation.NoReading(NoReadingCause.LOG_UNREADABLE, READ_FAILED),
                GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, READ_FAILED))
        }
        val status = DexcomReadingBlock.view(screen.latest, ZoneId.systemDefault(), now).current.status
        return LockView(screen.latest, screen.chart, if (showInsulin) insulin(app, now) else null,
            app.getString(status.id, *status.args.toTypedArray()), now)
    }

    /** The IOB of Inicio at [now]; anything that blocks it leaves the line without insulin, never with 0. */
    private fun insulin(app: Context, now: Long): Double? = try {
        val profile = MainActivity.profileRepository(app).use {
            ProfileGateState.of(it.readRecord(), AndroidTimeZoneRules)
        }
        val doses = MainActivity.doseLedger(app).use { it.read() }
        LockView.insulin(TestCalculation.alertIob(TestCalculation.iob(now, profile, doses)))
    } catch (_: RuntimeException) {
        null
    }

    private const val READ_FAILED = "dexcom_presentation.read_failed"
}
