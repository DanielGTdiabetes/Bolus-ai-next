package org.bolusai.next.ui

import androidx.lifecycle.ViewModel
import org.bolusai.engine.candidate.CandidateResult
import org.bolusai.engine.candidate.SickDayTdd
import org.bolusai.engine.candidate.TemporaryModeCodes
import org.bolusai.engine.candidate.UrineKetoneLevel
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
    const val SICK_ON = "Modo enfermo"
    const val ALCOHOL_ON = "Alcohol"
    const val KETONES_HINT = "Cetonas en sangre (mmol/L)"
    const val KETONES_HELP = "Con un test externo de sangre o de orina. Sin medir no es 0. Se toman como medidas al " +
        "anotarlas y valen 2 horas."
    const val KETONES_NOT_MEASURED = "Sin medir"
    const val KETONES_BLOOD = "En sangre"
    const val KETONES_URINE = "En orina (tira)"

    /** The urine strip choices, as the strips print them (DAFNE 2018, NHS Scotland Table 1). */
    val URINE_LEVELS = listOf(
        UrineKetoneLevel.NEGATIVE_OR_TRACE to "Negativo o trazas", UrineKetoneLevel.PLUS_1 to "+",
        UrineKetoneLevel.PLUS_2 to "++", UrineKetoneLevel.PLUS_3 to "+++", UrineKetoneLevel.PLUS_4 to "++++",
    )

    /** NHS Scotland, no way to measure ketones: advice only. */
    val NO_METER_ADVICE = listOf(
        "Sin medir cetonas: mide la glucosa cada 2–4 horas.",
        "Pide consejo médico para que te midan las cetonas.",
        "Urgencias si vomitas, tienes dolor fuerte de barriga o estás deshidratado.",
    )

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
        TemporaryModeCodes.MEASURE_KETONES to "Glucosa por encima de 198 mg/dL: si tienes tiras o medidor, mide las cetonas",
        TemporaryModeCodes.CARBS_AND_FLUIDS to "Cetonas altas sin glucosa alta: toma hidratos y líquidos para poder " +
            "ponerte insulina. No se añade suplemento",
        TemporaryModeCodes.CONTACT_TEAM to "Cetonas moderadas (en sangre de 1,5 a menos de 3,0 mmol/L, en orina + o ++): " +
            "contacta con tu equipo",
        TemporaryModeCodes.URGENT_HELP to "Riesgo alto de cetoacidosis: busca ayuda urgente",
        TemporaryModeCodes.TDD_ABOVE_TREND_TABLE to "Dosis diaria por encima de 54 U: confirma el suplemento con tu equipo",
        TemporaryModeCodes.SUPPLEMENT_APPLIED to "Suplemento por cetonas en lugar de la corrección; el IOB no lo reduce",
        TemporaryModeCodes.SUPPLEMENT_INTERVAL to "Sin suplemento: el anterior fue hace menos de 2 horas",
        TemporaryModeCodes.SUPPLEMENT_LAST_UNKNOWN to "Sin suplemento: no se sabe cuándo fue el anterior",
        TemporaryModeCodes.SUPPLEMENT_WITHHELD_BY_ALCOHOL to "Sin suplemento por cetonas con el modo alcohol activado",
        TemporaryModeCodes.SUPPLEMENT_LAST_DOSE_TOO_RECENT to "Sin suplemento: la última insulina rápida fue hace menos " +
            "de 2 horas",
        TemporaryModeCodes.SUPPLEMENT_LAST_DOSE_UNKNOWN to "Sin suplemento: no se sabe cuándo fue la última insulina rápida",
        TemporaryModeCodes.ALCOHOL_CORRECTION_WITHHELD to "Modo alcohol: no se suma corrección por glucosa alta",
        TemporaryModeCodes.NO_METER_ADVICE to "Sin medir cetonas y glucosa por encima de 216 mg/dL: mide la glucosa " +
            "cada 2–4 horas y pide que te midan las cetonas. Urgencias si vomitas, tienes dolor fuerte de barriga o " +
            "estás deshidratado",
        TemporaryModeCodes.NO_METER_STAT_APPLIED to "Dosis extra del 10 % de la dosis diaria en lugar de la corrección, " +
            "una vez en este episodio; el IOB no la reduce",
        TemporaryModeCodes.NO_METER_STAT_ALREADY_GIVEN to "La dosis extra ya se puso en este episodio: corrección habitual",
        TemporaryModeCodes.NO_METER_LAST_DOSE_TOO_RECENT to "Sin dosis extra: la última insulina rápida fue hace menos de " +
            "2 horas",
        TemporaryModeCodes.NO_METER_LAST_DOSE_UNKNOWN to "Sin dosis extra: no se sabe cuándo fue la última insulina rápida",
        TemporaryModeCodes.GLUCOSE_UNIT_NOT_MG_DL to "Los ajustes están en mmol/L: el modo enfermo no convierte unidades",
    )

    /** The sentence of a mode warning, or null when [code] is not one. */
    fun warning(code: String): String? = warnings[code]

    /** Warnings shown in the alarm colour. */
    fun urgent(code: String): Boolean = code == TemporaryModeCodes.URGENT_HELP || code == TemporaryModeCodes.CONTACT_TEAM

    /** The cause of a blocked step or a store that could not be used, or null when [code] is not of the modes. */
    fun cause(code: String): String? = when {
        code == TemporaryModeCodes.GLUCOSE_UNIT_NOT_MG_DL -> "Los ajustes están en mmol/L: el modo enfermo no convierte unidades"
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
            val noMeter = sick.decision == TemporaryModeCodes.NO_METER_STAT_APPLIED ||
                sick.decision == TemporaryModeCodes.NO_METER_LAST_DOSE_TOO_RECENT
            sick.supplementUnits?.let { units ->
                add((if (noMeter) "Dosis extra sin medir cetonas: " else "Suplemento por cetonas: ") +
                    "${TestCalculationText.units(units)} U " +
                    "(${((sick.fraction ?: 0.0) * 100).toInt()} % de la dosis diaria) en lugar de la corrección")
            }
            sick.supplementPossibleAtEpochMs?.let {
                add((if (noMeter) "Dosis extra posible a las " else "Siguiente suplemento posible a las ") + time(it, zone))
            }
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

/**
 * ADR 0103: the sick and alcohol modes as two buttons that switch each mode on and off, filled while on, shared by
 * «Mi perfil» and Bolo. The tag says what a tap does (`$prefix:sick:on` turns it on, `$prefix:sick:off` off), and a
 * screen reader hears whether the mode is on.
 */
internal object ModeToggles {
    fun render(kit: FormKit, card: android.widget.LinearLayout, prefix: String, known: Boolean, sickOn: Boolean,
               alcoholOn: Boolean, setSick: (Boolean) -> Unit, setAlcohol: (Boolean) -> Unit) {
        val row = kit.columns(card)
        fun toggle(title: String, key: String, on: Boolean, set: (Boolean) -> Unit) {
            val cell = kit.cell(row)
            val tag = "$prefix:$key:${if (on) "off" else "on"}"
            (if (on) kit.views.primary(cell, title, tag, known) { set(false) }
            else kit.views.secondary(cell, title, tag, known) { set(true) }).apply {
                isSelected = on
                contentDescription = "$title, ${if (on) "activado" else "desactivado"}"
            }
        }
        toggle(TemporaryModeText.SICK_ON, "sick", sickOn, setSick)
        toggle(TemporaryModeText.ALCOHOL_ON, "alcohol", alcoholOn, setAlcohol)
    }
}

/**
 * ADR 0080: «Mi perfil» holds the sick and alcohol mode switches (ADR 0079). They write the same stored state Bolo
 * calculates with and Inicio shows; a switch is stored at once and the cause of one that could not be stored is shown
 * under it. The ketones are typed in Bolo, next to the calculation that uses them. Advice never changes a dose.
 */
internal class ProfileModesScreen(
    private val context: android.content.Context,
    private val content: android.widget.LinearLayout,
    private val section: ModesSection,
    private val now: Long,
) {
    fun render() {
        val kit = FormKit(context)
        val state = TemporaryModeInputs.state(section.state)
        val sickOn = state?.sickOn == true
        val alcoholOn = state?.alcoholOnAt(now) == true
        val sick = card(kit, TemporaryModeText.SICK_ON, "sick", org.bolusai.next.R.drawable.ic_thermo, DuoTone.RED, state != null, sickOn,
            "Modo enfermo desde ${state?.sickSinceEpochMs?.let { TemporaryModeText.dayTime(it, section.zone) }}", "since", section.setSick)
        if (sickOn) {
            kit.views.help(sick, PROFILE_KETONES, "profile_modes:ketones")
            kit.views.text(sick, TemporaryModeText.SICK_ADVICE.joinToString("\n") { "• $it" }, "profile_modes:sick:advice", 15f)
                .setLineSpacing(kit.dp(4).toFloat(), 1f)
        }
        val alcohol = card(kit, TemporaryModeText.ALCOHOL_ON, "alcohol", org.bolusai.next.R.drawable.ic_glass, DuoTone.AMBER, state != null,
            alcoholOn, "Modo alcohol hasta ${state?.alcoholUntilEpochMs?.let { TemporaryModeText.dayTime(it, section.zone) }}", "until",
            section.setAlcohol)
        if (alcoholOn) {
            kit.views.text(alcohol, TemporaryModeText.ALCOHOL_ADVICE.joinToString("\n") { "• $it" }, "profile_modes:alcohol:advice", 15f)
                .setLineSpacing(kit.dp(4).toFloat(), 1f)
        }
        val problem = section.rejection ?: TemporaryModeInputs.unknownCause(section.state)
        if (problem != null) {
            kit.views.text(content, TemporaryModeText.cause(problem) ?: problem, "profile_modes:error", 14f, false,
                org.bolusai.next.R.color.error_text)
        }
    }

    /**
     * ADR 0126: one mode in its card, tinted while it is on, with the switch of [ModeToggles]: the same tags and the same
     * words for a screen reader. Without a known state the switch does not answer and the cause goes under the cards.
     */
    private fun card(kit: FormKit, title: String, key: String, icon: Int, tone: DuoTone, known: Boolean, on: Boolean, detail: String,
                     detailKey: String, set: (Boolean) -> Unit): android.widget.LinearLayout {
        val pieces = Pieces(context)
        val fill = if (tone == DuoTone.RED) org.bolusai.next.R.color.danger_surface else org.bolusai.next.R.color.tile_amber
        val border = if (tone == DuoTone.RED) org.bolusai.next.R.color.danger_border else org.bolusai.next.R.color.notice_border
        val card = if (on) pieces.tinted(content, fill, border) else kit.card(content, null)
        val row = pieces.row(card, icon, tone, title, if (on) detail else if (known) "Desactivado" else null, 56,
            detailTag = "profile_modes:$key:$detailKey".takeIf { on })
        row.addView(android.widget.CheckBox(context).apply {
            tag = "profile_modes:$key:${if (on) "off" else "on"}"
            Surfaces.switch(this)
            isChecked = on
            isSelected = on
            isEnabled = known
            alpha = if (known) 1f else 0.5f
            contentDescription = "$title, ${if (on) "activado" else "desactivado"}"
            setOnClickListener { set(!on) }
        }, android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginStart = kit.dp(10) })
        return card
    }

    companion object {
        const val PROFILE_KETONES = "Las cetonas se anotan en Bolo, al calcular."
    }
}
