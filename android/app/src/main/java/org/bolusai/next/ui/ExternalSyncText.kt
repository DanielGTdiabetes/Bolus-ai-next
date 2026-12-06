package org.bolusai.next.ui

import org.bolusai.externalsync.ConnectionCheck
import org.bolusai.externalsync.Delivery
import org.bolusai.externalsync.DeliveryKind
import org.bolusai.externalsync.DeliveryState
import org.bolusai.externalsync.Destination
import org.bolusai.externalsync.ExternalSyncCodes
import org.bolusai.externalsync.ExternalSyncPlanner
import org.bolusai.externalsync.ExternalSyncSettings
import org.bolusai.externalsync.WriteSwitch
import org.bolusai.next.externalsync.AndroidNightscoutTransport
import org.bolusai.next.externalsync.ExternalSettingsCodes
import org.bolusai.next.externalsync.ExternalSyncSnapshot
import org.bolusai.status.StatusFact
import org.bolusai.status.StatusGroup
import org.bolusai.status.StatusItem
import org.bolusai.status.StatusLevel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What a tap on an entry asks for: send it now to one destination, or send again a delivery that is stuck. */
internal sealed interface EntryAction {
    data class Send(val kind: DeliveryKind, val eventId: String) : EntryAction
    /** [acceptDuplicate]: the delivery may already be at its destination and the user accepts it may be left twice. */
    data class Retry(val key: String, val acceptDuplicate: Boolean = false) : EntryAction
}

/** One line under an entry of Historial or Basal: where it went and, when there is something to do, its button. */
internal data class EntrySyncLine(val text: String, val tag: String, val button: String?, val action: EntryAction?)

/**
 * Pure text of the external writes (ADR 0092), in Spanish and testable without Android. Every line says the real state
 * and cause of a delivery; no text names the app this replaces (ADR 0078), and the secret never appears.
 */
internal object ExternalSyncText {
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")
    private val DAY_CLOCK = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")

    // Ajustes → Nightscout
    const val NS_TITLE = "Nightscout"
    const val NS_ABOUT = "Envía a tu Nightscout las dosis y comidas anotadas en Next y la glucosa de Dexcom. Cada " +
        "interruptor envía solo lo anotado desde que lo enciendes y guardas; lo anterior se envía a mano desde Historial."
    const val ADDRESS = "Dirección de Nightscout"
    const val ADDRESS_HELP = "La dirección completa, empezando por https. Una dirección http solo vale para un servidor " +
        "de tu red local."
    const val SECRET_NEW = "API secret nuevo"
    const val SECRET_SAVED = "API secret guardado. No se vuelve a mostrar: escribe uno solo para cambiarlo."
    const val SECRET_NONE = "Sin API secret guardado."
    const val SECRET_WILL_REMOVE = "El API secret se borrará al guardar."
    const val REMOVE_SECRET = "Borrar el API secret"
    const val KEEP_SECRET = "No borrar el API secret"
    const val TREATMENTS = "Enviar bolos y comidas"
    const val GLUCOSE = "Enviar glucosa"
    const val SAVE = "Guardar"
    const val SAVED = "Guardado."
    const val TEST = "Probar conexión"
    const val TESTING = "Probando la conexión…"
    const val LOADING = "Leyendo los ajustes…"

    // Ajustes → Dexcom
    const val DEXCOM_TITLE = "Anotar en Dexcom"
    const val DEXCOM_ABOUT = "Anota en la app de Dexcom de este móvil la insulina y los hidratos anotados en Next, con " +
        "la lectura del sensor más cercana a cada anotación (15 minutos como mucho). Solo lo anotado desde que lo " +
        "enciendes y guardas; lo anterior, de las últimas 48 horas, se anota a mano desde Historial o Basal."
    const val DEXCOM = "Anotar en Dexcom"
    const val RAPID = "Insulina rápida"
    const val BASAL = "Insulina lenta"
    const val CARBS = "Hidratos"
    const val RECEIVER_CHECKING = "Comprobando la app de Dexcom…"
    const val RECEIVER_READY = "La app de Dexcom de este móvil puede recibir anotaciones."
    const val RECEIVER_MISSING = "La app de Dexcom de este móvil no puede recibir anotaciones: hace falta la versión que " +
        "las acepta. Lo que haya que anotar espera hasta que pueda."

    const val RETRY = "Reintentar"
    /** The only way to send again what may already be at its destination: the words say what may happen. */
    const val RETRY_DUPLICATE = "Enviar otra vez aunque pueda quedar repetido"
    const val SENDING = "Enviando…"

    fun destination(destination: Destination) = when (destination) {
        Destination.DEXCOM -> "Dexcom"
        Destination.NIGHTSCOUT -> "Nightscout"
    }

    fun sendTo(destination: Destination) = "Enviar a ${destination(destination)}"

    /** «Activo desde …» says the instant that bounds what is sent on its own; an unsaved change says nothing yet. */
    fun since(switch: WriteSwitch, zone: ZoneId): String? = switch.sinceEpochMs?.takeIf { switch.on }?.let {
        "Encendido desde el ${DAY_CLOCK.format(Instant.ofEpochMilli(it).atZone(zone))}: lo anotado antes solo se envía a mano."
    }

    fun receiver(available: Boolean?): String = when (available) {
        null -> RECEIVER_CHECKING
        true -> RECEIVER_READY
        false -> RECEIVER_MISSING
    }

    fun check(result: ConnectionCheck): String = when (result) {
        ConnectionCheck.Reachable -> "Nightscout responde y acepta el API secret."
        is ConnectionCheck.Failed -> "No se pudo comprobar: ${cause(result.code, result.detail)}."
    }

    /** A settings or store failure in plain words, with its code. */
    fun notice(code: String): String = when (code) {
        ExternalSettingsCodes.ADDRESS_INVALID -> "La dirección no es válida: escribe la dirección completa, sin usuario ni ?"
        ExternalSettingsCodes.NEEDS_ADDRESS_AND_SECRET -> "Para enviar hace falta la dirección y el API secret"
        ExternalSettingsCodes.KEYSTORE -> "No se pudo cifrar o leer el API secret en este móvil"
        ExternalSettingsCodes.UNREADABLE -> "No se pudieron leer los ajustes guardados"
        ExternalSettingsCodes.NOT_STORED -> "No se ha guardado"
        else -> cause(code, null).replaceFirstChar { it.uppercase() }
    } + " ($code)."

    /** The real cause of a state, in plain words. */
    fun cause(code: String?, detail: String?): String = when (code) {
        null -> "sin causa registrada"
        ExternalSyncCodes.SWITCH_OFF -> "el interruptor está apagado"
        ExternalSyncCodes.ENTRY_VOIDED -> "la anotación se anuló antes de enviarla"
        ExternalSyncCodes.ENTRY_REPLACED -> "la anotación se corrigió antes de enviarla; se envía la corregida"
        ExternalSyncCodes.ENTRY_NOT_FOUND -> "la anotación ya no está en el registro"
        ExternalSyncCodes.BEFORE_ACTIVATION -> "es anterior al momento en que se encendió el envío"
        ExternalSyncCodes.NOT_RETRYABLE -> "no hay nada que reintentar"
        ExternalSyncCodes.UNITS_UNKNOWN -> "la insulina anotada no es un número válido"
        ExternalSyncCodes.CARBS_UNKNOWN -> "los hidratos anotados no se conocen"
        ExternalSyncCodes.CARBS_NOT_POSITIVE -> "no hay hidratos que anotar"
        ExternalSyncCodes.DEXCOM_NO_GLUCOSE -> "no hay ninguna lectura del sensor a 15 minutos o menos de la anotación"
        ExternalSyncCodes.DEXCOM_GLUCOSE_UNREADABLE -> "no se pudieron leer las lecturas del sensor" + detail(detail)
        ExternalSyncCodes.DEXCOM_WINDOW_PASSED -> "han pasado más de 48 horas desde la anotación"
        ExternalSyncCodes.DEXCOM_RECEIVER_UNAVAILABLE -> "la app de Dexcom de este móvil no puede recibir anotaciones"
        ExternalSyncCodes.DEXCOM_BROADCAST_FAILED -> "el sistema no entregó la anotación" + detail(detail)
        ExternalSyncCodes.DEXCOM_OUTCOME_UNKNOWN -> "Next se cerró mientras la enviaba y no se sabe si llegó; " +
            "compruébalo en la app de Dexcom antes de reintentar"
        ExternalSyncCodes.DEXCOM_ORIGINAL_SENT -> "la anotación original ya se envió y Dexcom no permite cambiarla"
        ExternalSyncCodes.DEXCOM_ORIGINAL_MAYBE_SENT -> "puede que la anotación original ya esté en Dexcom, que no permite " +
            "cambiarla; compruébalo en la app de Dexcom"
        ExternalSyncCodes.DEXCOM_MAYBE_SENT_ENDED -> "la anotación se anuló o se corrigió, pero puede estar ya en Dexcom; " +
            "compruébalo en la app de Dexcom y bórrala allí si está"
        ExternalSyncCodes.RESTORED_MAYBE_SENT -> "se restauró una copia de seguridad y no se sabe si se envió después de " +
            "hacerla; compruébalo antes de enviarlo otra vez"
        ExternalSyncCodes.NS_MAYBE_EXISTS -> "no se supo si llegó, así que puede estar en Nightscout; compruébalo y " +
            "bórralo allí si sobra"
        ExternalSyncCodes.NS_OLD_STAYS -> "Nightscout no devolvió su identificador: el valor anterior sigue en Nightscout " +
            "y hay que borrarlo allí a mano"
        ExternalSyncCodes.NS_AFTER_DELETION -> "espera a que se borre de Nightscout el valor al que sustituye"
        ExternalSyncCodes.NS_REPLACES_UNCERTAIN -> "sustituye a uno que puede seguir en Nightscout; compruébalo antes de enviarlo"
        ExternalSyncCodes.DUPLICATE_NEEDS_CONFIRMATION -> "puede quedar repetido; solo se envía con «$RETRY_DUPLICATE»"
        ExternalSyncCodes.ENTRY_NOT_IN_FORCE -> "la anotación se anuló o se corrigió"
        ExternalSyncCodes.RESTORE_PENDING -> "se está restaurando una copia de seguridad; los envíos siguen apagados"
        ExternalSyncCodes.RESTORE_MARK_FAILED -> "no se pudieron apagar los envíos antes de restaurar"
        ExternalSyncCodes.RESTORE_BUSY -> "había un envío en curso; prueba a restaurar otra vez en un momento"
        ExternalSyncCodes.NS_NOT_CONFIGURED -> "falta la dirección o el API secret de Nightscout"
        ExternalSyncCodes.NS_URL_INVALID -> "la dirección de Nightscout no es válida"
        ExternalSyncCodes.NS_UNAUTHORIZED -> "Nightscout no acepta el API secret" + detail(detail)
        ExternalSyncCodes.NS_HTTP_STATUS -> "Nightscout lo rechazó" + detail(detail)
        ExternalSyncCodes.NS_SERVER_ERROR -> "Nightscout falló" + detail(detail)
        ExternalSyncCodes.NS_TIMEOUT -> "Nightscout no respondió a tiempo"
        ExternalSyncCodes.NS_UNREACHABLE -> "no se pudo llegar a Nightscout" + detail(detail)
        ExternalSyncCodes.NS_RESPONSE_LOST -> "Next se cerró mientras lo enviaba; se envía otra vez igual"
        ExternalSyncCodes.NS_NO_REMOTE_ID -> "Nightscout no devolvió su identificador, así que no se puede borrar ni cambiar desde Next"
        ExternalSyncCodes.NS_BAD_ANSWER -> "Nightscout respondió algo que no se entiende"
        ExternalSyncCodes.NS_REFUSED -> "este móvil no permitió la conexión" + detail(detail)
        ExternalSyncCodes.ALREADY_REQUESTED -> "ya se pidió antes; es el mismo envío"
        ExternalSyncCodes.STORE_READ_FAILED -> "no se pudo leer lo enviado en este móvil"
        ExternalSyncCodes.STORE_WRITE_FAILED -> "no se pudo guardar el estado del envío en este móvil"
        ExternalSyncCodes.STORE_UNSUPPORTED_SCHEMA -> "el archivo de envíos de este móvil es de otra versión"
        "external_sync.pass_failed" -> "falló la comprobación de envíos; se repite en la siguiente"
        ExternalSyncCodes.UNAVAILABLE_IN_INSTRUMENTATION -> "no disponible en pruebas"
        AndroidNightscoutTransport.ADDRESS_NOT_LOCAL -> "una dirección http solo vale para la red local"
        else -> "código $code"
    }

    private fun detail(detail: String?) = detail?.let { " ($it)" }.orEmpty()

    private fun clock(epochMs: Long, zone: ZoneId) = CLOCK.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    /** The state of one delivery, after the destination's name. */
    fun state(delivery: Delivery, zone: ZoneId): String {
        val dexcom = delivery.kind.destination == Destination.DEXCOM
        return when (delivery.state) {
            DeliveryState.PENDING -> "pendiente de enviar"
            DeliveryState.WAITING -> "en espera: ${cause(delivery.code, delivery.detail)}"
            DeliveryState.SENDING -> "enviando"
            DeliveryState.SENT -> (if (dexcom) "anotado a las " else "enviado a las ") + clock(delivery.updatedAtEpochMs, zone) +
                (if (delivery.code == ExternalSyncCodes.NS_NO_REMOTE_ID) " (${cause(delivery.code, null)})" else "")
            DeliveryState.RETRY -> "no se pudo enviar (${cause(delivery.code, delivery.detail)})" +
                (delivery.nextAttemptAtEpochMs?.let { "; se reintenta desde las ${clock(it, zone)}" }.orEmpty())
            DeliveryState.ATTENTION -> "sin enviar: ${cause(delivery.code, delivery.detail)}"
            DeliveryState.EXPIRED -> "sin enviar: ${cause(ExternalSyncCodes.DEXCOM_WINDOW_PASSED, null)}"
            DeliveryState.CANCELLED -> "sin enviar: ${cause(delivery.code, delivery.detail)}"
            DeliveryState.WITHDRAWING -> if (delivery.payload != null) "pendiente de cambiar en Nightscout" +
                (delivery.code?.let { " (${cause(it, delivery.detail)})" }.orEmpty())
                else "pendiente de borrar de Nightscout" + (delivery.code?.let { " (${cause(it, delivery.detail)})" }.orEmpty())
            DeliveryState.WITHDRAWN -> "borrado de Nightscout"
        }
    }

    /**
     * The lines under an entry. [targets] are the kinds this entry can go as, each with the keys its delivery may have
     * (a meal noted with its dose goes to Nightscout as the dose's treatment). A delivery shows its state and, when it is
     * stuck, «Reintentar»; an entry without one, in force and with its switch on, offers «Enviar a …».
     */
    fun entry(eventId: String, targets: List<Pair<DeliveryKind, List<String>>>, settings: ExternalSyncSettings,
              snapshot: ExternalSyncSnapshot?, inForce: Boolean, zone: ZoneId, results: Map<String, String>): List<EntrySyncLine> {
        if (snapshot == null) return emptyList()
        return targets.mapNotNull { (kind, keys) ->
            val name = destination(kind.destination)
            val tag = "sync:${kind.destination.code}:$eventId"
            val result = results["$eventId:${kind.code}"]
            val delivery = keys.firstNotNullOfOrNull { snapshot.deliveries[it] }
            when {
                delivery != null -> {
                    val withdrawing = delivery.state == DeliveryState.WITHDRAWING
                    val stuck = delivery.state == DeliveryState.WAITING || delivery.state == DeliveryState.RETRY ||
                        delivery.state == DeliveryState.ATTENTION || (withdrawing && delivery.code != null)
                    val canSend = settings.canSend(kind)
                    // Something to send or delete waits while its switch is off: the line says so (review S2).
                    val held = (stuck || withdrawing || delivery.state == DeliveryState.PENDING) && !canSend
                    val retry = stuck && canSend && (inForce || withdrawing)
                    val duplicate = retry && !withdrawing && (ExternalSyncPlanner.possiblySent(delivery) ||
                        delivery.code == ExternalSyncCodes.NS_REPLACES_UNCERTAIN)
                    EntrySyncLine("$name: ${state(delivery, zone)}" +
                        (if (held) " · no se envía: ${cause(offCause(settings, kind), null)}" else "") +
                        (result?.let { " · $it" }.orEmpty()), tag,
                        if (!retry) null else if (duplicate) RETRY_DUPLICATE else RETRY,
                        if (retry) EntryAction.Retry(delivery.key, duplicate) else null)
                }
                inForce && settings.enabled(kind) -> EntrySyncLine("$name: sin enviar" + (result?.let { " · $it" }.orEmpty()), tag,
                    sendTo(kind.destination), EntryAction.Send(kind, eventId))
                result != null -> EntrySyncLine("$name: $result", tag, null, null)
                else -> null
            }
        }
    }

    /** Why a destination does not send now: its switch, or the Nightscout address and secret. */
    private fun offCause(settings: ExternalSyncSettings, kind: DeliveryKind): String =
        if (!settings.enabled(kind)) ExternalSyncCodes.SWITCH_OFF else ExternalSyncCodes.NS_NOT_CONFIGURED

    /** What a tap answered when nothing was created: the cause, or that it is the same delivery as before. */
    fun refused(code: String): String = "no se envió: ${cause(code, null)}"

    // «Estado» and Diagnóstico

    const val STATUS_ID = "sources.external_sync"
    const val STATUS_TITLE = "Envíos a Dexcom y Nightscout"

    private fun counts(deliveries: Collection<Delivery>): String {
        val sent = deliveries.count { it.state == DeliveryState.SENT || it.state == DeliveryState.WITHDRAWN }
        val waiting = deliveries.count { it.state == DeliveryState.PENDING || it.state == DeliveryState.WAITING ||
            it.state == DeliveryState.RETRY || it.state == DeliveryState.SENDING || it.state == DeliveryState.WITHDRAWING }
        val attention = deliveries.count { it.state == DeliveryState.ATTENTION }
        return "$sent enviados, $waiting pendientes o en espera, $attention sin enviar que necesitan revisión"
    }

    /** One item per destination and one for the glucose upload, read from the stored settings and the outbox. */
    fun status(settings: ExternalSyncSettings, snapshot: ExternalSyncSnapshot?, readFailure: String?, zone: ZoneId): List<StatusItem> {
        fun item(id: String, title: String, on: WriteSwitch?, deliveries: Collection<Delivery>, extra: String? = null): StatusItem {
            val attention = deliveries.firstOrNull { it.state == DeliveryState.ATTENTION }
            val facts = listOf(StatusFact("sent", deliveries.count { it.state == DeliveryState.SENT }.toString()),
                StatusFact("attention", deliveries.count { it.state == DeliveryState.ATTENTION }.toString()))
            return when {
                readFailure != null -> StatusItem(id, StatusGroup.SOURCES, title, StatusLevel.ERROR,
                    "No se pudo leer lo enviado (${readFailure}).", readFailure)
                on == null && deliveries.none { it.state.open } -> StatusItem(id, StatusGroup.SOURCES, title, StatusLevel.OFF,
                    "Apagado.", facts = facts)
                attention != null -> StatusItem(id, StatusGroup.SOURCES, title, StatusLevel.WARNING,
                    (on?.let { since(it, zone) } ?: "Apagado.") + " " + counts(deliveries) + ".", attention.code ?: "external_sync.attention",
                    listOfNotNull(extra), facts)
                else -> StatusItem(id, StatusGroup.SOURCES, title, StatusLevel.OK,
                    (on?.let { since(it, zone) } ?: "Apagado.") + " " + counts(deliveries) + ".", lines = listOfNotNull(extra), facts = facts)
            }
        }
        val all = snapshot?.deliveries?.values.orEmpty()
        val dexcomOn = settings.dexcom.takeIf { it.on }
        val dexcom = item("$STATUS_ID.dexcom", "Anotaciones en Dexcom", dexcomOn, all.filter { it.kind.destination == Destination.DEXCOM })
        val nightscout = item("$STATUS_ID.nightscout", "Bolos y comidas en Nightscout",
            settings.nightscoutTreatments.takeIf { it.on }, all.filter { it.kind.destination == Destination.NIGHTSCOUT })
        return listOf(dexcom, nightscout, glucose(settings, snapshot, readFailure, zone))
    }

    /** The glucose upload: how many readings wait and since when, and how the last pass ended. */
    fun glucose(settings: ExternalSyncSettings, snapshot: ExternalSyncSnapshot?, readFailure: String?, zone: ZoneId): StatusItem {
        val id = "$STATUS_ID.glucose"
        val title = "Glucosa en Nightscout"
        val switch = settings.nightscoutGlucose
        if (readFailure != null) return StatusItem(id, StatusGroup.SOURCES, title, StatusLevel.ERROR,
            "No se pudo leer lo enviado ($readFailure).", readFailure)
        if (!switch.on) return StatusItem(id, StatusGroup.SOURCES, title, StatusLevel.OFF, "Apagado.")
        val since = since(switch, zone).orEmpty()
        val last = snapshot?.glucose ?: return StatusItem(id, StatusGroup.SOURCES, title, StatusLevel.ABSENT,
            "$since Todavía no se ha intentado ningún envío.".trim(), "external_sync.glucose.not_run")
        val facts = listOf(StatusFact("pending", last.pending.toString()), StatusFact("last_pass_ms", last.atEpochMs.toString())) +
            listOfNotNull(last.oldestPendingEpochMs?.let { StatusFact("oldest_pending_ms", it.toString()) })
        val pending = if (last.pending == 0) "Sin lecturas pendientes." else "${last.pending} lecturas pendientes" +
            (last.oldestPendingEpochMs?.let { " desde el ${DAY_CLOCK.format(Instant.ofEpochMilli(it).atZone(zone))}" }.orEmpty()) + "."
        val at = "Último intento: ${DAY_CLOCK.format(Instant.ofEpochMilli(last.atEpochMs).atZone(zone))}"
        return if (last.code == null) StatusItem(id, StatusGroup.SOURCES, title, StatusLevel.OK, "$since $pending".trim(),
            lines = listOf("$at."), facts = facts)
        else StatusItem(id, StatusGroup.SOURCES, title, StatusLevel.WARNING, "$since $pending".trim(), last.code,
            listOf("$at: ${cause(last.code, null)}."), facts)
    }
}
