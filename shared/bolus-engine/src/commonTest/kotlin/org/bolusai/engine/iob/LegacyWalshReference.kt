package org.bolusai.engine.iob

import kotlin.math.exp

/**
 * Legacy's "walsh" curve (`backend/app/services/math/curves.py`, `exponential_iob` and `exponential_activity`, the
 * same code at `bcac891` and `e48c4ab8`), kept only in the tests since ADR 0097. The engine no longer uses it: its
 * activity `(1 − t/D)·e^(−t/tau)` lacks the factor `t` of the published model, so it acts most at injection.
 *
 * It is the code the engine had before ADR 0097, operation by operation, so the captured Legacy vectors still prove,
 * bit for bit, what Legacy computes; the tests then show that the engine diverges from it on purpose.
 */
internal object LegacyWalshReference {
    private fun tau(peak: Double, duration: Double): Double {
        if (duration <= 0.0) return 0.0
        val denom = 1 - 2 * peak / duration
        if (denom == 0.0) return 0.0
        return peak * (1 - peak / duration) / denom
    }

    private fun f(t: Double, duration: Double, tau: Double): Double {
        if (tau == 0.0) return 0.0
        val term = (tau / duration) - 1 + (t / duration)
        return tau * exp(-t / tau) * term
    }

    fun remaining(t: Double, peak: Double, duration: Double): Double {
        if (t <= 0) return 1.0
        if (t >= duration) return 0.0
        val tau = tau(peak, duration)
        val f0 = f(0.0, duration, tau)
        val fd = f(duration, duration, tau)
        val ft = f(t, duration, tau)
        return (fd - ft) / (fd - f0)
    }

    fun activity(t: Double, peak: Double, duration: Double): Double {
        if (t <= 0 || t >= duration) return 0.0
        val tau = tau(peak, duration)
        val area = f(duration, duration, tau) - f(0.0, duration, tau)
        if (area == 0.0) return 0.0
        return (1 - t / duration) * exp(-t / tau) / area
    }
}
