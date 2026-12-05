package org.bolusai.engine.iob

/**
 * Carbohydrate absorption rate of Legacy `backend/app/services/math/curves.py::CarbCurves.variable_absorption` at
 * `e48c4ab896751091f323379b17c6211aff793487` (ADR 0071): a triangle of area 1 over [durationMinutes] with its top at
 * [peakMinutes]. Used by the local Autosens candidate rule. Candidate, not approved.
 */
internal object CarbCurves {
    /** Legacy default argument `peak_min: float = 60`, the only peak Legacy's Autosens ever passes. */
    const val LEGACY_VARIABLE_ABSORPTION_PEAK_MINUTES: Double = 60.0

    fun variableAbsorption(
        tMinutes: Double,
        durationMinutes: Double,
        peakMinutes: Double = LEGACY_VARIABLE_ABSORPTION_PEAK_MINUTES,
    ): Double {
        if (tMinutes <= 0 || tMinutes >= durationMinutes) return 0.0
        val h = 2.0 / durationMinutes
        return if (tMinutes < peakMinutes) h * (tMinutes / peakMinutes)
        else h * ((durationMinutes - tMinutes) / (durationMinutes - peakMinutes))
    }
}
