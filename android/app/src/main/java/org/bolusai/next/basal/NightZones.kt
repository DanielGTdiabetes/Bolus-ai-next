package org.bolusai.next.basal

import org.bolusai.basal.BasalChangeRules
import org.bolusai.basal.BasalNight
import org.bolusai.basal.BasalNightZones
import org.bolusai.next.zone.AndroidZoneOffsets
import org.bolusai.next.zone.PhoneZoneRead
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** The nights read with readings that do not count because of a change of time zone (ADR 0123), without Android views. */
internal object NightZones {
    /** The dates of [nights] that the phone did not spend, whole, in a zone with the clock of [zone]. */
    fun uncounted(nights: List<BasalNight>, zone: ZoneId, zones: PhoneZoneRead.Available): Set<String> =
        nights.map { it.date }.filterNot { date ->
            fun at(hour: Int) = LocalDate.parse(date).atTime(LocalTime.of(hour, 0)).atZone(zone).toInstant().toEpochMilli()
            BasalNightZones.counts(at(BasalChangeRules.NIGHT_FROM_HOUR), at(BasalChangeRules.NIGHT_TO_HOUR), zone.id,
                zones.stays, AndroidZoneOffsets::secondsAt)
        }.toSet()
}

/** Pure text of a night function left uncalculated by a change of time zone, in Spanish. */
internal object NightZoneText {
    const val TITLE = "Sin calcular por cambio de zona"
    const val WHY = "Las noches pasadas en otra zona horaria y la del viaje no cuentan."

    fun unreadable(code: String) = "No se puede leer el registro de cambios de zona horaria ($code)."
}
