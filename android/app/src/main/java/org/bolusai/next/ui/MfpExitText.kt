package org.bolusai.next.ui

import org.bolusai.mfp.MfpAmount
import org.bolusai.mfp.MfpImportKind
import org.bolusai.mfp.MfpMeal
import org.bolusai.mfp.MfpNutrient
import org.bolusai.next.application.MfpDraftImport
import org.bolusai.next.application.MfpExitRead
import org.bolusai.next.mfp.MfpExitNote
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Texts of the reading started by leaving MyFitnessPal (ADR 0035): its block of the screen and its notices. Pure, so
 * every state has a tested, specific message.
 */
internal object MfpExitText {
    const val TITLE = "Leer al salir de MyFitnessPal"
    const val OFF = "Apagado. Next solo lee el diario cuando pulsas «Leer el diario de ese día»."
    const val ON = "Encendido. Al salir de la app de MyFitnessPal, Next lee el diario de hoy, guarda cada comida en " +
        "su borrador y te avisa para revisarla."
    const val ABOUT = "Para saber que has salido, Next usa un servicio de accesibilidad que solo recibe qué app pasa " +
        "a primer plano; no lee el contenido de ninguna pantalla. Mientras bolus_ai siga en marcha, Hermes lee el " +
        "diario en ese mismo momento: son dos lecturas seguidas de tu cuenta."
    const val TURN_ON = "Encender la lectura al salir"
    const val TURN_OFF = "Apagar la lectura al salir"
    const val WATCH_ON = "Servicio de accesibilidad: activado."
    const val WATCH_OFF = "Servicio de accesibilidad: sin activar. Sin él Next no sabe cuándo sales de MyFitnessPal " +
        "y no lee nada por su cuenta."
    const val WATCH_NOT_RUNNING = "Servicio de accesibilidad: activado, pero el sistema no lo tiene en marcha " +
        "(mfp.exit.watch_not_running). Ahora Next no lee nada al salir de MyFitnessPal. Apágalo y vuelve a " +
        "encenderlo en los ajustes de accesibilidad."

    /**
     * What to say about the exit service. [enabledBySystem] is the user's setting; [connected] is whether Android has
     * the service bound in this process right now. Enabled is not running: after the app is stopped or reinstalled
     * the system may leave an enabled service unbound, and then nothing is read on exit.
     */
    fun watch(enabledBySystem: Boolean, connected: Boolean): String = when {
        !enabledBySystem -> WATCH_OFF
        !connected -> WATCH_NOT_RUNNING
        else -> WATCH_ON
    }
    const val OPEN_WATCH_SETTINGS = "Abrir los ajustes de accesibilidad"
    const val NOTICES_ON = "Avisos: permitidos."
    const val NOTICES_OFF = "Avisos: sin permitir. La comida se guarda igual en su borrador, pero no recibes el aviso."
    const val ALLOW_NOTICES = "Permitir los avisos"
    const val NEVER_READ = "Todavía no ha habido ninguna lectura al salir."
    const val SWITCH_NOT_STORED = "mfp.exit.switch_not_stored"

    const val CHANNEL_NAME = "Comidas de MyFitnessPal"
    const val CHANNEL_ABOUT = "Aviso para revisar una comida leída al salir de MyFitnessPal."
    const val NOT_READ_TITLE = "MyFitnessPal: no se ha leído el diario"
    const val INCOMPLETE_TITLE = "MyFitnessPal: lectura incompleta"
    const val DAY_UNKNOWN = "No se pudo determinar el día de hoy en este móvil; no se ha leído nada (mfp.exit.day_unknown)."
    const val REVIEW = "Toca para revisarla."

    private val TIME = DateTimeFormatter.ofPattern("dd/MM HH:mm:ss")

    fun notice(code: String): String = when (code) {
        SWITCH_NOT_STORED -> "No se pudo guardar el interruptor; sigue como estaba ($code)."
        else -> code
    }

    fun last(note: MfpExitNote, zone: ZoneId): String =
        "Última lectura al salir, ${TIME.format(Instant.ofEpochMilli(note.atEpochMs).atZone(zone))}: ${note.text}"

    fun mealTitle(meal: MfpMeal, kind: MfpImportKind): String =
        if (kind == MfpImportKind.NEW_MEAL) "MyFitnessPal · ${meal.name}" else "MyFitnessPal · ${meal.name} ha cambiado"

    /** The four macros of the draft. An unknown value says so; it is never shown as a number. */
    fun mealBody(meal: MfpMeal): String =
        listOf(MfpNutrient.CARBOHYDRATES to "Hidratos", MfpNutrient.FAT to "Grasa", MfpNutrient.PROTEIN to "Proteína",
            MfpNutrient.FIBER to "Fibra").joinToString(" · ") { (nutrient, label) ->
            when (val amount = meal.totals[nutrient]) {
                is MfpAmount.Known -> "$label ${MfpDraftImport.decimal(amount).replace('.', ',')} g"
                is MfpAmount.Unknown -> "$label sin dato"
            }
        } + ". $REVIEW"

    /** What was read but is not in a draft, or `null` when everything read was saved. */
    fun incomplete(read: MfpExitRead.Read): String? = buildList {
        read.notSaved.forEach { add("${it.meal.name} no se pudo guardar (${it.code}).") }
        if (read.changed.isNotEmpty()) {
            add("Seguían cambiando y no se han importado: ${read.changed.joinToString(", ") { it.text }}. " +
                "Vuelve a leer el diario desde Next.")
        }
    }.joinToString(" ").ifEmpty { null }

    /** One line for the screen: what the reading did, without any nutrition value. */
    fun summary(outcome: MfpExitRead): String = when (outcome) {
        MfpExitRead.DayUnknown -> DAY_UNKNOWN
        is MfpExitRead.NotRead -> "no se leyó el diario (${outcome.failure.code})."
        is MfpExitRead.Read -> buildList {
            add(when (outcome.saved.size) {
                0 -> "ninguna comida nueva ni cambiada."
                1 -> "1 comida guardada en su borrador (${outcome.saved.single().meal.name})."
                else -> "${outcome.saved.size} comidas guardadas en sus borradores " +
                    "(${outcome.saved.joinToString(", ") { it.meal.name }})."
            })
            incomplete(outcome)?.let { add(it) }
        }.joinToString(" ")
    }
}
