package org.bolusai.next.ui

import android.os.Handler
import org.bolusai.next.application.TestCalculationDependencies

/** Something scheduled that has not run yet; [cancel] makes sure it never runs. */
internal fun interface Cancellable {
    fun cancel()
}

/**
 * Runs an action once after a delay (ADR 0084). Injected so a test fires the ticks of a [ScreenTicker] with its own
 * clock instead of waiting; production uses [HandlerTickScheduler] on the main thread.
 */
internal fun interface TickScheduler {
    fun schedule(delayMs: Long, action: Runnable): Cancellable
}

/** [TickScheduler] on an Android [Handler]: one posted runnable per tick, removed on cancel. */
internal class HandlerTickScheduler(private val handler: Handler) : TickScheduler {
    override fun schedule(delayMs: Long, action: Runnable): Cancellable {
        handler.postDelayed(action, delayMs)
        return Cancellable { handler.removeCallbacks(action) }
    }
}

/**
 * Calls [onTick] every [intervalMs] while it runs (ADR 0084). At most one tick is pending at any time: [start] while
 * running does nothing, [stop] cancels the pending tick, and a tick that belongs to a stopped run never fires nor arms
 * another one, also when [onTick] itself stops or restarts the ticker. Nothing outlives [stop].
 */
internal class ScreenTicker(
    private val scheduler: TickScheduler,
    private val intervalMs: Long,
    private val onTick: () -> Unit,
) {
    init {
        require(intervalMs > 0) { "intervalMs must be positive" }
    }

    private var pending: Cancellable? = null
    private var run = 0

    val running: Boolean get() = pending != null

    fun start() {
        if (pending == null) arm(run)
    }

    fun stop() {
        run++
        pending?.cancel()
        pending = null
    }

    private fun arm(owner: Int) {
        pending = scheduler.schedule(intervalMs) {
            if (owner != run) return@schedule
            pending = null
            onTick()
            // onTick may have stopped this run, or started a new tick already.
            if (owner == run && pending == null) arm(owner)
        }
    }
}

/**
 * One tick of Bolo while it is in view (ADR 0084): the age of the glucose is said at the new instant and a result
 * whose inputs are no longer current, a Dexcom reading or a typed glucose that expired, stops being shown as current.
 * The rule is [TestCalculationModel.invalidateIfChanged], the same one every repaint applies; this only runs it
 * without a touch. [dependencies] are the inputs of Bolo as they are at an instant, built exactly as the repaint and
 * the calculation build them.
 *
 * A tick never takes the keyboard away for an age alone: while [typing], it waits for the next one. A result that is no
 * longer current is removed at once, even while typing (safety before comfort, AGENTS.md §1).
 */
internal class BolusRefresh(
    private val model: TestCalculationModel,
    private val now: () -> Long,
    private val dependencies: (Long) -> TestCalculationDependencies,
    private val typing: () -> Boolean,
    /** Reads the latest Dexcom reading again, so a new one appears; its own repaint follows when it lands. */
    private val reread: () -> Unit,
    /** Calculates again with the current inputs, as Bolo does when an input changed (owner decision 2026-12-05). */
    private val recalculate: () -> Unit,
    private val repaint: () -> Unit,
) {
    enum class Tick {
        /** The result on screen was no longer current: discarded, calculated again and painted. */
        RECALCULATED,

        /** Painted again at the new instant: ages and freshness are those of now. */
        REPAINTED,

        /** A field has the keyboard and nothing on screen stopped being current: the next tick catches up. */
        SKIPPED_WHILE_TYPING,
    }

    fun tick(): Tick {
        if (model.invalidateIfChanged(dependencies(now()))) {
            recalculate()
            reread()
            repaint()
            return Tick.RECALCULATED
        }
        if (typing()) return Tick.SKIPPED_WHILE_TYPING
        reread()
        repaint()
        return Tick.REPAINTED
    }

    companion object {
        /**
         * How often Bolo repaints while in view; the age is said in whole minutes and the readings arrive every five.
         * The re-read interval of Inicio and Basal. Technical, not clinical: validity is the 10 minutes of ADR 0023 C5.
         */
        const val INTERVAL_MS: Long = DexcomReadingModel.REFRESH_INTERVAL_MS
    }
}
