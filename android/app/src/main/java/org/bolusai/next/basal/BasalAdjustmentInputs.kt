package org.bolusai.next.basal

import org.bolusai.basal.BasalAdjustment
import org.bolusai.basal.BasalAdjustmentRules
import org.bolusai.basal.BasalChangeRules
import org.bolusai.basal.BasalHoldReason
import org.bolusai.basal.BasalLogRead
import org.bolusai.basal.BasalLowerReason
import org.bolusai.basal.BasalNightRises
import org.bolusai.basal.EvaluateBasalChange
import org.bolusai.basal.SuggestBasalAdjustment
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.PresentGlucoseChart
import org.bolusai.next.morning.MorningNightWindow
import org.bolusai.next.ui.BasalImpactReader
import org.bolusai.next.ui.BasalText
import org.bolusai.next.zone.PhoneZoneCodes
import org.bolusai.next.zone.PhoneZoneRead
import org.bolusai.profile.BasalAdjustmentProfile
import org.bolusai.profile.BasalAdjustmentSettings
import org.bolusai.profile.ProfileGateState
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The suggestion of a basal change on Android (ADR 0096, part 2), without Android views: what Basal and its notice
 * show. The day evaluated is the one of the last ended night, as the notice of «Estado basal».
 */
internal object BasalAdjustmentInputs {
    const val NIGHTS_UNREADABLE = "basal_adjust.nights_unreadable"

    /** The switch of Ajustes → Cálculo; an unread profile is unknown, never «off» nor «on». */
    fun settings(profile: ProfileGateState?): BasalAdjustmentProfile = when (profile) {
        null, ProfileGateState.ReadPending -> BasalAdjustmentProfile.Unavailable("profile.read.pending")
        is ProfileGateState.Unreadable -> BasalAdjustmentProfile.Unavailable("profile.unreadable")
        is ProfileGateState.Missing -> BasalAdjustmentProfile.Unavailable("profile.missing")
        is ProfileGateState.Evaluated -> BasalAdjustmentSettings.read(profile.latest.content)
    }

    /** [zones] is the record of the zones of the phone, already with the one of now (ADR 0123). */
    fun suggest(nowEpochMs: Long, zone: ZoneId, basal: BasalLogRead, chart: GlucoseChartPresentation,
                zones: PhoneZoneRead): BasalAdjustment {
        val state = when (basal) {
            is BasalLogRead.Failed -> return BasalAdjustment.Unknown(basal.code)
            is BasalLogRead.Available -> basal.state
        }
        val points = when (chart) {
            is GlucoseChartPresentation.Unavailable -> return BasalAdjustment.Unknown(NIGHTS_UNREADABLE)
            is GlucoseChartPresentation.Series -> chart.points
        }
        val known = when (zones) {
            is PhoneZoneRead.Failed -> return BasalAdjustment.Unknown(zones.code)
            is PhoneZoneRead.Available -> zones
        }
        val day = LocalDate.parse(MorningNightWindow.lastEnded(nowEpochMs, zone).date)
        val first = day.minusDays(BasalAdjustmentRules.PATTERN_DAYS - 1L)
        val nights = BasalImpactReader.nights(first.toString(), day.toString(), points, nowEpochMs, zone)
        val readings = points.map { it.measuredAtEpochMs to it.valueMgDl }
        val rises = (0 until BasalAdjustmentRules.PATTERN_DAYS).mapNotNull { back ->
            val date = day.minusDays(back.toLong())
            fun at(hour: Int) = date.atTime(LocalTime.of(hour, 0)).atZone(zone).toInstant().toEpochMilli()
            BasalNightRises.of(date.toString(), at(BasalChangeRules.NIGHT_FROM_HOUR), at(BasalChangeRules.NIGHT_TO_HOUR),
                readings, PresentGlucoseChart.GAP_THRESHOLD_MS)
        }
        return SuggestBasalAdjustment.suggest(day.toString(), EvaluateBasalChange.dailyTotals(state.doses),
            state.wakeByDate.mapValues { it.value.mgDlText.toDouble() }, nights, rises, NightZones.uncounted(nights, zone, known))
    }

    /** The first instant whose readings the [BasalAdjustmentRules.PATTERN_DAYS] nights need. */
    fun windowStart(nowEpochMs: Long, zone: ZoneId): Long {
        val day = LocalDate.parse(MorningNightWindow.lastEnded(nowEpochMs, zone).date)
        return day.minusDays(BasalAdjustmentRules.PATTERN_DAYS - 1L).atStartOfDay(zone).toInstant().toEpochMilli()
    }
}

/** Pure text of the suggestion, in Spanish. It says a figure for the person to decide; it never fills a dose in. */
internal object BasalAdjustmentText {
    const val TITLE = "Ajuste de la basal"
    private val DAY = DateTimeFormatter.ofPattern("d/M")

    private fun units(value: Double): String =
        BigDecimal.valueOf(value).stripTrailingZeros().toPlainString().replace('.', ',') + " U"

    private fun mgDl(value: Double): String = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString().replace('.', ',')

    private fun day(date: String): String = DAY.format(LocalDate.parse(date))

    private fun list(values: List<String>): String =
        if (values.size < 2) values.joinToString() else values.dropLast(1).joinToString(", ") + " y " + values.last()

    /** The headline and its reason, or the cause of having none. */
    fun lines(adjustment: BasalAdjustment): List<String> = when (adjustment) {
        is BasalAdjustment.Lower -> listOf(
            "Sugerencia: bajar la basal de ${units(adjustment.fromU)} a ${units(adjustment.toU)}",
            when (adjustment.reason) {
                BasalLowerReason.NIGHT_HYPO -> "Por la hipoglucemia de la noche del ${day(adjustment.day)}."
                BasalLowerReason.WAKE_LOW ->
                    "Por la glucosa al levantarte del ${day(adjustment.day)}: ${mgDl(adjustment.wakeMgDl!!)} mg/dL."
            },
        )
        is BasalAdjustment.Raise -> listOf(
            "Sugerencia: subir la basal de ${units(adjustment.fromU)} a ${units(adjustment.toU)}",
            "${BasalAdjustmentRules.PATTERN_DAYS} mañanas seguidas por encima de " +
                "${mgDl(BasalAdjustmentRules.WAKE_HIGH_ABOVE_MG_DL)} mg/dL (${list(adjustment.wakesMgDl.map(::mgDl))}) " +
                "y la glucosa subió de noche (${list(adjustment.rises.map { "+${it.riseMgDl}" })} mg/dL).",
        )
        is BasalAdjustment.AlreadyChanged -> listOf("Sin cambio sugerido",
            "La dosis ya cambió el ${day(adjustment.changeDay)}, después de la glucosa baja.")
        is BasalAdjustment.Waiting -> listOf("Sin cambio sugerido todavía",
            "Las mañanas siguen altas, pero la dosis de ${units(adjustment.doseU)} es del ${day(adjustment.changeDay)}: " +
                "se esperan ${BasalAdjustmentRules.WAIT_DAYS} días entre cambios, hasta el ${day(adjustment.fromDay)}.")
        is BasalAdjustment.Hold -> listOf("Sin cambio sugerido", when (adjustment.reason) {
            BasalHoldReason.WAKES_MISSING ->
                "Falta la glucosa al levantarte de alguno de los últimos ${BasalAdjustmentRules.PATTERN_DAYS} días."
            BasalHoldReason.WAKES_NOT_ALL_HIGH -> "La glucosa al levantarte no pasa de " +
                "${mgDl(BasalAdjustmentRules.WAKE_HIGH_ABOVE_MG_DL)} mg/dL los ${BasalAdjustmentRules.PATTERN_DAYS} días."
            BasalHoldReason.NIGHT_MISSING -> "Falta alguna de las últimas ${BasalAdjustmentRules.PATTERN_DAYS} noches de Dexcom."
            BasalHoldReason.RECENT_LOW -> "Hubo una glucosa baja en los últimos ${BasalAdjustmentRules.PATTERN_DAYS} días: " +
                "no se sube con una baja reciente."
            BasalHoldReason.NIGHT_RISE_UNKNOWN -> "No se ve el principio o el final de alguna noche en Dexcom."
            BasalHoldReason.NIGHT_DID_NOT_RISE -> "La glucosa no subió más de " +
                "${mgDl(BasalAdjustmentRules.NIGHT_RISE_ABOVE_MG_DL)} mg/dL de noche: ya estaba alta al empezar la noche."
        })
        is BasalAdjustment.Unknown -> if (adjustment.cause == SuggestBasalAdjustment.NIGHT_OTHER_ZONE)
            listOf(NightZoneText.TITLE, NightZoneText.WHY)
        else listOf("Sin sugerencia", when (adjustment.cause) {
            SuggestBasalAdjustment.NO_DOSE -> "No hay ninguna dosis de basal anotada."
            SuggestBasalAdjustment.LOWER_NOT_POSSIBLE ->
                "Bajar ${units(BasalAdjustmentRules.LOWER_U)} dejaría la dosis en 0 o menos."
            BasalAdjustmentInputs.NIGHTS_UNREADABLE -> "No se pueden leer las noches de Dexcom."
            else -> if (adjustment.cause.startsWith(PhoneZoneCodes.PREFIX)) NightZoneText.unreadable(adjustment.cause)
                else BasalText.unavailable(adjustment.cause)
        })
    }

    /** A switch that cannot be read, or a profile not read: its cause. */
    fun unavailable(cause: String): List<String> = listOf("Sin sugerencia", "No se pueden leer los ajustes ($cause).")

    const val HELP = "Solo es texto: la dosis la cambias tú en la pluma y la anotas en Basal. Valora la última noche " +
        "terminada; se activa en Ajustes → Cálculo."
}
