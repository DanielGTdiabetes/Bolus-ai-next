package org.bolusai.next.zone

import org.bolusai.profile.ZoneComparison
import kotlin.math.abs

/** Pure text of the difference between the phone's zone and the zone of the segments (ADR 0120). Spanish. */
internal object ZoneText {
    const val TITLE = "El móvil está en otra zona horaria"
    const val CHANNEL_NAME = "Zona horaria"
    /** Its name in Estado, where it is a notice of Next and not something that is happening. */
    const val STATUS_NAME = "Aviso de zona horaria"
    const val CHANNEL_ABOUT = "Aviso cuando la hora del móvil no es la de la zona guardada en Ajustes → Cálculo."
    const val STATUS = "una vez por zona, si la hora del móvil no es la de los tramos"
    const val NEXT_RUN = "con cada lectura de Dexcom y al abrir Next"

    /** Under a typed hour of the meal (ADR 0066), which chooses the segment as it is written. */
    const val DECLARED_HOUR = "La hora de la comida que escribes elige el tramo tal cual, sin pasarla de una zona a la otra."

    private fun clock(minute: Int) = "%02d:%02d".format(java.util.Locale.ROOT, minute / 60, minute % 60)

    /** The line of Ajustes → Cálculo and of Bolo; null when the hours agree or cannot be compared. */
    fun line(comparison: ZoneComparison): String? = (comparison as? ZoneComparison.Different)?.let {
        "El móvil está en ${it.phone.id}, ${clock(it.phone.minuteOfDay)}. Los tramos siguen la hora de ${it.saved.id}, " +
            "${clock(it.saved.minuteOfDay)}."
    }

    /** The line of Bolo: the same, and what a typed hour of the meal does while one is declared. */
    fun bolusLine(comparison: ZoneComparison, hourDeclared: Boolean): String? = line(comparison)?.let {
        if (hourDeclared) "$it $DECLARED_HOUR" else it
    }

    /** The notice names the difference and not the hours, which would be old as soon as it is read later. */
    fun notice(difference: ZoneComparison.Different, tripSaved: Boolean = false): String =
        "El móvil está en ${difference.phone.id}. Los tramos del bolo siguen la hora de ${difference.saved.id}, " +
            "${ahead(difference.savedAheadSeconds)}. Puedes cambiar la zona en Ajustes → Cálculo." +
            if (tripSaved) " ${org.bolusai.next.basal.BasalTripNoticeText.ZONE_NOTICE}" else ""

    private fun ahead(seconds: Int): String {
        val minutes = abs(seconds) / 60
        val amount = listOfNotNull((minutes / 60).takeIf { it > 0 }?.let { "$it h" },
            (minutes % 60).takeIf { it > 0 }?.let { "$it min" }).joinToString(" ")
        return "$amount ${if (seconds > 0) "más" else "menos"}"
    }
}
