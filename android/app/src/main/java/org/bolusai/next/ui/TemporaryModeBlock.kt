package org.bolusai.next.ui

import androidx.lifecycle.ViewModel
import org.bolusai.engine.candidate.CandidateResult
import org.bolusai.engine.candidate.SickDayTdd
import org.bolusai.engine.candidate.TemporaryModeCodes
import org.bolusai.next.application.TemporaryModeInputs
import org.bolusai.next.application.TemporaryModeRead
import org.bolusai.next.application.TemporaryModeState
import org.bolusai.next.application.TemporaryModeStore
import org.bolusai.next.application.TemporaryModeStoreCodes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** ADR 0079: the modes as stored and the cause of a switch that could not be saved, shown next to the switches. */
internal class TemporaryModeModel(val store: TemporaryModeStore) : ViewModel() {
    var state: TemporaryModeRead? = null
        private set
    var rejection: String? = null

    fun load() {
        state = store.read()
    }

    /** Switches sick mode on at [now] or off; the current alcohol mode is kept. Returns whether it was stored. */
    fun setSick(on: Boolean, now: Long): Boolean = save { it.copy(sickSinceEpochMs = if (on) now else null) }

    /** Switches alcohol mode on at [now] (for 24 hours) or off; sick mode is kept. */
    fun setAlcohol(on: Boolean, now: Long): Boolean = save { it.copy(alcoholSinceEpochMs = if (on) now else null) }

    private fun save(change: (TemporaryModeState) -> TemporaryModeState): Boolean {
        load()
        val current = TemporaryModeInputs.state(state) ?: run {
            rejection = TemporaryModeInputs.unknownCause(state)
            return false
        }
        rejection = store.save(change(current))
        load()
        return rejection == null
    }

    override fun onCleared() = store.close()
}

/** Spanish text of the temporary modes (ADR 0079). No screen text names another app; codes stay visible. */
internal object TemporaryModeText {
    const val TITLE = "Modo enfermo y alcohol"
    const val SICK_OFF = "Sin modo enfermo"
    const val SICK_ON = "Modo enfermo"
    const val ALCOHOL_OFF = "Sin alcohol"
    const val ALCOHOL_ON = "Alcohol"
    const val KETONES_HINT = "Cetonas en sangre (mmol/L)"
    const val KETONES_HELP = "En blanco = sin medir. Se toman como medidas al escribirlas y valen 2 horas."

    /** Advice only: none of these lines changes a dose. Sources in ADR 0079. */
    val SICK_ADVICE = listOf(
        "Nunca dejes la insulina basal, aunque no comas.",
        "Si sigues enfermo más de un día, valora con tu equipo subir la basal 1–2 U.",
        "Mide glucosa y cetonas cada 2 horas; cada 4–6 horas si las cetonas están por debajo de 1,5.",
        "Bebe al menos 100 ml de líquido cada hora.",
        "Si vomitas o no puedes beber, ve al hospital.",
    )
    val ALCOHOL_ADVICE = listOf(
        "El alcohol puede bajarte la glucosa hasta 24 horas después de beber.",
        "Mientras dure el modo alcohol no se suma corrección por glucosa alta; la de glucosa baja sí se aplica.",
        "Come algo con hidratos al beber y mide la glucosa antes de dormir.",
        "Con basal una vez al día: antes de dormir toma 20–30 g de hidratos sin ponerte insulina por ellos.",
        "Con basal dos veces al día: baja la siguiente dosis de basal un 10–20 %.",
        "El glucagón funciona peor después de beber alcohol.",
    )

    private val warnings = mapOf(
        TemporaryModeCodes.SICK_ACTIVE to "Modo enfermo activado",
        TemporaryModeCodes.ALCOHOL_ACTIVE to "Modo alcohol activado",
        TemporaryModeCodes.MEASURE_KETONES to "Glucosa por encima de 11 mmol/L (198 mg/dL): mide las cetonas en sangre",
        TemporaryModeCodes.CARBS_AND_FLUIDS to "Cetonas altas sin glucosa alta: toma hidratos y líquidos para poder " +
            "ponerte insulina. No se añade suplemento",
        TemporaryModeCodes.CONTACT_TEAM to "Cetonas de 1,5 a menos de 3,0 mmol/L: contacta con tu equipo",
        TemporaryModeCodes.URGENT_HELP to "Riesgo alto de cetoacidosis: busca ayuda urgente",
        TemporaryModeCodes.TDD_ABOVE_TREND_TABLE to "Dosis diaria por encima de 54 U: confirma el suplemento con tu equipo",
        TemporaryModeCodes.SUPPLEMENT_APPLIED to "Suplemento por cetonas en lugar de la corrección; el IOB no lo reduce",
        TemporaryModeCodes.SUPPLEMENT_INTERVAL to "Sin suplemento: el anterior fue hace menos de 2 horas",
        TemporaryModeCodes.SUPPLEMENT_LAST_UNKNOWN to "Sin suplemento: no se sabe cuándo fue el anterior",
        TemporaryModeCodes.SUPPLEMENT_WITHHELD_BY_ALCOHOL to "Sin suplemento por cetonas con el modo alcohol activado",
        TemporaryModeCodes.ALCOHOL_CORRECTION_WITHHELD to "Modo alcohol: no se suma corrección por glucosa alta",
    )

    /** The sentence of a mode warning, or null when [code] is not one. */
    fun warning(code: String): String? = warnings[code]

    /** Warnings shown in the alarm colour. */
    fun urgent(code: String): Boolean = code == TemporaryModeCodes.URGENT_HELP || code == TemporaryModeCodes.CONTACT_TEAM

    /** The cause of a blocked step or a store that could not be used, or null when [code] is not of the modes. */
    fun cause(code: String): String? = when {
        code == TemporaryModeInputs.KETONES_INVALID -> "Las cetonas no son un número válido"
        code == TemporaryModeInputs.KETONES_TIME_UNKNOWN -> "No se sabe cuándo se midieron las cetonas: escríbelas de nuevo"
        code == TemporaryModeCodes.TDD_NO_HISTORY -> "Falta la dosis diaria para el suplemento: anota la dosis diaria " +
            "habitual en Ajustes → Cálculo o registra dosis y basal"
        code == TemporaryModeCodes.TDD_BASAL_MISSING -> "Falta la dosis diaria para el suplemento: hay días con dosis sin " +
            "basal anotada; anota la dosis diaria habitual en Ajustes → Cálculo"
        code.startsWith("sick.tdd.") -> "No se puede saber la dosis diaria para el suplemento ($code)"
        code.startsWith("sick.last_supplement.") -> "No se puede leer el registro de dosis para el suplemento ($code)"
        code.startsWith("temporary_modes.") -> "No se pueden leer ni guardar los modos ($code)"
        else -> null
    }

    private val clock = DateTimeFormatter.ofPattern("HH:mm", Locale.forLanguageTag("es-ES"))
    private val dayClock = DateTimeFormatter.ofPattern("EEE d, HH:mm", Locale.forLanguageTag("es-ES"))

    fun time(epochMs: Long, zone: ZoneId): String = clock.format(Instant.ofEpochMilli(epochMs).atZone(zone))
    fun dayTime(epochMs: Long, zone: ZoneId): String = dayClock.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    /** The header of the card in Bolo: what is on now. */
    fun summary(state: TemporaryModeRead?, now: Long, zone: ZoneId): String {
        val current = TemporaryModeInputs.state(state) ?: return "Sin leer"
        val on = listOfNotNull(if (current.sickOn) "Enfermo" else null,
            if (current.alcoholOnAt(now)) "Alcohol hasta ${time(current.alcoholUntilEpochMs!!, zone)}" else null)
        return if (on.isEmpty()) "Ninguno" else on.joinToString(" · ")
    }

    /** Inicio: one line per mode on, or nothing. */
    fun homeLines(state: TemporaryModeRead?, now: Long, zone: ZoneId): List<Pair<String, String>> {
        val failed = state as? TemporaryModeRead.Failed
        if (failed != null) {
            return if (failed.code == TemporaryModeStoreCodes.UNAVAILABLE_IN_INSTRUMENTATION) emptyList()
            else listOf("home:modes_unreadable" to (cause(failed.code) ?: failed.code))
        }
        val current = TemporaryModeInputs.state(state) ?: return emptyList()
        return listOfNotNull(
            current.sickSinceEpochMs?.let { "home:sick_mode" to "Modo enfermo activado desde ${dayTime(it, zone)}" },
            if (current.alcoholOnAt(now)) "home:alcohol_mode" to
                "Modo alcohol hasta ${dayTime(current.alcoholUntilEpochMs!!, zone)}" else null,
        )
    }

    /** The lines of the result card: the supplement or why there is none, and the correction alcohol withheld. */
    fun resultLines(result: CandidateResult, zone: ZoneId): List<String> = buildList {
        result.sickDay?.let { sick ->
            sick.supplementUnits?.let { units ->
                add("Suplemento por cetonas: ${TestCalculationText.units(units)} U " +
                    "(${((sick.fraction ?: 0.0) * 100).toInt()} % de la dosis diaria) en lugar de la corrección")
            }
            sick.supplementPossibleAtEpochMs?.let { add("Siguiente suplemento posible a las ${time(it, zone)}") }
        }
        result.alcoholWithheldCorrectionUnits?.let {
            add("Corrección no sumada por el modo alcohol: ${TestCalculationText.units(it)} U")
        }
    }

    /** The breakdown and Diagnóstico: the TDD a supplement used and where it comes from. */
    fun tddLine(result: CandidateResult): String? = result.sickDay?.tdd?.let { tdd(it) }

    fun tdd(tdd: SickDayTdd): String = "Dosis diaria total del suplemento: ${TestCalculationText.units(tdd.units)} U, " +
        when (tdd.origin) {
            SickDayTdd.USUAL -> "dosis diaria habitual de Ajustes → Cálculo"
            else -> "media de los últimos 7 días de bolos y basal (${tdd.daysCounted} días)"
        }
}
