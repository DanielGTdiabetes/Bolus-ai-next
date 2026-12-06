package org.bolusai.externalsync

/**
 * External writes of Next (ADR 0092): the notes of the local ledgers are copied to the Dexcom app on this phone and to
 * the user's Nightscout, as bolus_ai did, once the owner stops bolus_ai and turns the switches on. Nothing here is a
 * clinical rule: a delivery copies what the user noted, with its own instant, and never computes, fills or rounds a
 * dose. A glucose sent with a Dexcom note is always a real stored reading; without one nothing is sent.
 *
 * Deliveries are derived from the append-only ledgers on every pass ([ExternalSyncPlanner]); the local path never
 * waits for them and a failure here never changes a ledger.
 */
object ExternalSyncCodes {
    const val SWITCH_OFF = "external_sync.switch_off"
    const val ENTRY_VOIDED = "external_sync.entry_voided"
    const val ENTRY_REPLACED = "external_sync.entry_replaced"
    const val ENTRY_NOT_FOUND = "external_sync.entry_not_found"
    const val BEFORE_ACTIVATION = "external_sync.before_activation"
    const val ALREADY_REQUESTED = "external_sync.already_requested"
    const val NOT_RETRYABLE = "external_sync.not_retryable"
    const val UNITS_UNKNOWN = "external_sync.units_unknown"
    const val CARBS_UNKNOWN = "external_sync.carbs_unknown"
    const val CARBS_NOT_POSITIVE = "external_sync.carbs_not_positive"

    const val DEXCOM_NO_GLUCOSE = "external_sync.dexcom.no_glucose_within_15_min"
    const val DEXCOM_GLUCOSE_UNREADABLE = "external_sync.dexcom.glucose_unreadable"
    const val DEXCOM_WINDOW_PASSED = "external_sync.dexcom.older_than_48_h"
    const val DEXCOM_RECEIVER_UNAVAILABLE = "external_sync.dexcom.receiver_unavailable"
    const val DEXCOM_BROADCAST_FAILED = "external_sync.dexcom.broadcast_failed"
    const val DEXCOM_OUTCOME_UNKNOWN = "external_sync.dexcom.outcome_unknown_after_restart"
    const val DEXCOM_ORIGINAL_SENT = "external_sync.dexcom.original_already_sent"

    const val NS_NOT_CONFIGURED = "external_sync.nightscout.not_configured"
    const val NS_URL_INVALID = "external_sync.nightscout.url_invalid"
    const val NS_UNAUTHORIZED = "external_sync.nightscout.unauthorized"
    const val NS_HTTP_STATUS = "external_sync.nightscout.http_status"
    const val NS_SERVER_ERROR = "external_sync.nightscout.server_error"
    const val NS_TIMEOUT = "external_sync.nightscout.timeout"
    const val NS_UNREACHABLE = "external_sync.nightscout.unreachable"
    const val NS_RESPONSE_LOST = "external_sync.nightscout.response_lost_after_restart"
    const val NS_REFUSED = "external_sync.nightscout.refused"
    const val NS_NO_REMOTE_ID = "external_sync.nightscout.no_remote_id"
    const val NS_BAD_ANSWER = "external_sync.nightscout.bad_answer"

    /** The retried or requested entry is no longer in force (voided or corrected). */
    const val ENTRY_NOT_IN_FORCE = "external_sync.entry_not_in_force"

    /**
     * The delivery may already be at its destination (an unknown outcome, a lost answer, a restored copy): sending it
     * again may leave it twice, so only an explicit «Enviar otra vez aunque pueda quedar repetido» does.
     */
    const val DUPLICATE_NEEDS_CONFIRMATION = "external_sync.may_duplicate_needs_confirmation"

    /** A copy of the phone was restored: this delivery may have been sent after the copy was made (ADR 0092). */
    const val RESTORED_MAYBE_SENT = "external_sync.restored_may_have_been_sent"

    /** A restore is running or was not settled yet: nothing is sent until the outbox is made safe. */
    const val RESTORE_PENDING = "external_sync.restore_pending"
    const val RESTORE_MARK_FAILED = "external_sync.restore_mark_failed"
    const val RESTORE_BUSY = "external_sync.restore_busy"

    /** A correction whose original may already be in Dexcom (unknown outcome): never sent on its own. */
    const val DEXCOM_ORIGINAL_MAYBE_SENT = "external_sync.dexcom.original_may_have_been_sent"

    /** Voided or corrected after a send of unknown outcome: it may be in Dexcom, and Dexcom cannot delete it. */
    const val DEXCOM_MAYBE_SENT_ENDED = "external_sync.dexcom.entry_ended_may_be_in_dexcom"

    /** A POST of unknown outcome whose entry was voided or changed: it may exist in Nightscout without an `_id`. */
    const val NS_MAYBE_EXISTS = "external_sync.nightscout.may_exist_check_it"

    /** Sent without an `_id`: the treatment stays in Nightscout and only the user can delete it. */
    const val NS_OLD_STAYS = "external_sync.nightscout.old_treatment_stays"

    /** A replacement waits until the treatment it replaces is deleted (ADR 0092, deletion barrier). */
    const val NS_AFTER_DELETION = "external_sync.nightscout.waits_for_deletion"

    /** A replacement of a treatment that may still be in Nightscout: only the user decides to send it. */
    const val NS_REPLACES_UNCERTAIN = "external_sync.nightscout.replaces_one_that_may_exist"

    const val STORE_READ_FAILED = "external_sync.store.read_failed"
    const val STORE_WRITE_FAILED = "external_sync.store.write_failed"
    const val STORE_UNSUPPORTED_SCHEMA = "external_sync.store.unsupported_schema"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "external_sync.unavailable_in_instrumentation"
}

enum class Destination(val code: String) {
    DEXCOM("dexcom"),
    NIGHTSCOUT("nightscout"),
    ;

    companion object {
        fun fromCode(code: String): Destination? = entries.firstOrNull { it.code == code }
    }
}

/** What a delivery copies. The Dexcom kinds are bolus_ai's three event kinds; Nightscout gets one treatment per entry. */
enum class DeliveryKind(val code: String, val destination: Destination) {
    /** A rapid dose: Dexcom `FAST_ACTING`. */
    DEXCOM_RAPID("rapid", Destination.DEXCOM),

    /** A basal dose: Dexcom `LONG_ACTING`. */
    DEXCOM_BASAL("basal", Destination.DEXCOM),

    /** A meal with carbohydrates: Dexcom carbs. */
    DEXCOM_CARBS("carbs", Destination.DEXCOM),

    /** A rapid dose with its meal, a meal without dose or the second part of a dual plan. */
    NIGHTSCOUT_TREATMENT("treatment", Destination.NIGHTSCOUT),
    ;

    companion object {
        fun fromCode(code: String): DeliveryKind? = entries.firstOrNull { it.code == code }
    }
}

/**
 * State of a delivery. [SENDING] is written before the send and replaced by its outcome; one found at the start of a
 * pass is a send whose outcome was lost (the process died).
 */
enum class DeliveryState(val code: String) {
    /** Ready to send at the next pass. */
    PENDING("pending"),

    /** Not sendable yet for a stable reason ([Delivery.code]); the pass looks again. */
    WAITING("waiting"),
    SENDING("sending"),
    SENT("sent"),

    /** The send failed for a reason that may pass; retried with the same key after [Delivery.nextAttemptAtEpochMs]. */
    RETRY("retry"),

    /** The send failed for a reason only the user can solve (credentials, address, an unknown outcome). */
    ATTENTION("attention"),

    /** Its window passed before it could be sent; never sent. */
    EXPIRED("expired"),

    /** Never sent: the entry was voided or corrected first, the switch was turned off, or its original was sent. */
    CANCELLED("cancelled"),

    /** Nightscout: a sent treatment must be deleted (its entry was voided) or deleted and sent again (corrected). */
    WITHDRAWING("withdrawing"),

    /** Nightscout: the treatment was deleted because its entry was voided. */
    WITHDRAWN("withdrawn"),
    ;

    val open: Boolean get() = this == PENDING || this == WAITING || this == RETRY || this == ATTENTION

    companion object {
        fun fromCode(code: String): DeliveryState? = entries.firstOrNull { it.code == code }
    }
}

/**
 * One delivery. [key] is the idempotency key (destination, ledger event id and kind): a retry, a second pass or a
 * second tap never creates a second delivery of the same entry. [payload] is the canonical text to send now (the
 * Nightscout JSON body, or the Dexcom extras); [sentPayload] what was sent, and [remoteId] Nightscout's `_id`.
 */
data class Delivery(
    val key: String,
    val kind: DeliveryKind,
    val sourceEventId: String,
    val occurredAtEpochMs: Long,
    val state: DeliveryState,
    val code: String? = null,
    val detail: String? = null,
    val payload: String? = null,
    val sentPayload: String? = null,
    val remoteId: String? = null,
    val attempts: Int = 0,
    val nextAttemptAtEpochMs: Long? = null,
    val manual: Boolean = false,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
) {
    companion object {
        fun key(kind: DeliveryKind, sourceEventId: String): String = "${kind.destination.code}:$sourceEventId:${kind.code}"
    }
}

/**
 * A switch of a write and the instant it was last turned on. Only entries that occurred at or after [sinceEpochMs]
 * are sent on their own (ADR 0092, exclusion with bolus_ai); an earlier one only by an explicit tap.
 */
data class WriteSwitch(val on: Boolean, val sinceEpochMs: Long?) {
    /** The switch after a «Guardar» that sets it to [on] at [nowEpochMs]: turning it on starts a new instant. */
    fun saved(on: Boolean, nowEpochMs: Long): WriteSwitch = when {
        on && this.on && sinceEpochMs != null -> this
        on -> WriteSwitch(true, nowEpochMs)
        else -> OFF
    }

    companion object {
        val OFF = WriteSwitch(false, null)
    }
}

/**
 * The write settings. Every switch is off until the owner turns it on in Ajustes (ADR 0092): nothing is sent by
 * default. [nightscoutConfigured] is true when an address and a secret are stored.
 */
data class ExternalSyncSettings(
    val dexcom: WriteSwitch = WriteSwitch.OFF,
    val dexcomRapid: WriteSwitch = WriteSwitch.OFF,
    val dexcomBasal: WriteSwitch = WriteSwitch.OFF,
    val dexcomCarbs: WriteSwitch = WriteSwitch.OFF,
    val nightscoutTreatments: WriteSwitch = WriteSwitch.OFF,
    val nightscoutGlucose: WriteSwitch = WriteSwitch.OFF,
    val nightscoutConfigured: Boolean = false,
) {
    /** Whether [kind] may be sent, and since when on its own; null when its switch (or the Dexcom one) is off. */
    fun activation(kind: DeliveryKind): Long? {
        val sub = when (kind) {
            DeliveryKind.DEXCOM_RAPID -> dexcomRapid
            DeliveryKind.DEXCOM_BASAL -> dexcomBasal
            DeliveryKind.DEXCOM_CARBS -> dexcomCarbs
            DeliveryKind.NIGHTSCOUT_TREATMENT -> return nightscoutTreatments.since()
        }
        val master = dexcom.since() ?: return null
        val own = sub.since() ?: return null
        return maxOf(master, own)
    }

    fun enabled(kind: DeliveryKind): Boolean = activation(kind) != null

    /** Whether a delivery of [kind] may go out now: its switch on and, for Nightscout, an address and a secret. */
    fun canSend(kind: DeliveryKind): Boolean =
        enabled(kind) && (kind.destination != Destination.NIGHTSCOUT || nightscoutConfigured)

    val glucoseActivation: Long? get() = nightscoutGlucose.since()

    private fun WriteSwitch.since(): Long? = if (on) sinceEpochMs else null

    companion object {
        val DEFAULT = ExternalSyncSettings()
    }
}

/** A stored reading as the observation log presents it: mg/dL stated by the producer, measured at its own instant. */
data class GlucoseReading(val measuredAtEpochMs: Long, val mgDl: Int)

sealed interface GlucoseRead {
    data class Available(val readings: List<GlucoseReading>) : GlucoseRead

    /** The log could not be read: unknown, never «no reading». */
    data class Unavailable(val code: String) : GlucoseRead
}

/** A basal dose as the app translates it from the basal log: the module never imports that log (ADR 0046). */
data class BasalEntry(val eventId: String, val unitsText: String, val takenAtEpochMs: Long, val replacesEventId: String?)

sealed interface BasalEntriesRead {
    data class Available(
        val inForce: List<BasalEntry>,
        val voided: List<BasalEntry>,
        val replaced: List<BasalEntry>,
    ) : BasalEntriesRead

    data class Failed(val code: String) : BasalEntriesRead
}

/** Technical constants of the writes. The two Dexcom ones are bolus_ai's (ADR 0092 cites them); none is clinical. */
object ExternalSyncLimits {
    /** A Dexcom note needs a reading within this distance of the entry (`DEXCOM_EVENT_GLUCOSE_WINDOW_MS`). */
    const val DEXCOM_GLUCOSE_WINDOW_MS = 15 * 60_000L

    /** A Dexcom note older than this is not sent (`DEXCOM_EVENT_LOOKBACK_MS` of the companion). */
    const val DEXCOM_LOOKBACK_MS = 48 * 3_600_000L

    /** Glucose the Dexcom app accepts with a note (`putGlucose`, 1..400). */
    val DEXCOM_GLUCOSE_RANGE = 1..400

    /** Waits between Nightscout retries: 1, 2, 4… minutes, at most one hour. */
    const val RETRY_BASE_MS = 60_000L
    const val RETRY_MAX_MS = 3_600_000L

    fun retryAt(nowEpochMs: Long, attempts: Int): Long {
        val shift = (attempts - 1).coerceIn(0, 10)
        return nowEpochMs + minOf(RETRY_MAX_MS, RETRY_BASE_MS shl shift)
    }
}
