package org.bolusai.scale

/**
 * The Prozis kitchen scale as bolus_ai talks to it (ADR 0075), observed at
 * e48c4ab896751091f323379b17c6211aff793487 in `android-companion/.../scale/ProzisScaleManager.kt`,
 * `ScalePayloadParser.kt` and `frontend/src/lib/bleScale.js`. Every literal here is the device's contract as Legacy
 * holds it, not a clinical value: a weight is a measurement of food, never a dose or a carbohydrate amount.
 *
 * Platform free: Android and a future iOS client drive the same rules through their own Bluetooth adapter.
 */
object ProzisScale {
    const val LEGACY_SHA = "e48c4ab896751091f323379b17c6211aff793487"

    /** The scale advertises a name that starts with this, compared without case. */
    const val NAME_PREFIX = "PROZIS"

    /** Nordic UART service of the scale; [WRITE_UUID] takes commands and [NOTIFY_UUID] streams the weight. */
    const val SERVICE_UUID = "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
    const val WRITE_UUID = "6e400002-b5a3-f393-e0a9-e50e24dcca9e"
    const val NOTIFY_UUID = "6e400003-b5a3-f393-e0a9-e50e24dcca9e"

    /** Commands, sent as their UTF-8 bytes. Legacy tares on connecting and then starts the weight stream. */
    const val COMMAND_TARE = "st"
    const val COMMAND_START = "gwc"

    /** Legacy gives up the search after this long. */
    const val SCAN_TIMEOUT_MS = 15_000L

    /** Legacy takes a weight outside this range as not a weight. */
    const val MIN_GRAMS = 0
    const val MAX_GRAMS = 2_000

    fun named(deviceName: String?): Boolean = deviceName?.startsWith(NAME_PREFIX, ignoreCase = true) == true

    /**
     * The weight of a notification: its last two bytes as a signed big-endian integer of whole grams. A payload of
     * fewer than four bytes carries no weight.
     */
    fun read(payload: ByteArray): ScaleFrame {
        if (payload.size < 4) return ScaleFrame.TooShort
        val raw = ((payload[payload.size - 2].toInt() and 0xFF) shl 8) or (payload[payload.size - 1].toInt() and 0xFF)
        val grams = if (raw and 0x8000 != 0) raw - 0x10000 else raw
        return if (grams in MIN_GRAMS..MAX_GRAMS) ScaleFrame.Weight(grams) else ScaleFrame.OutOfRange
    }

    /**
     * The battery of a weight frame: its second byte as a percentage, as `bleScale.js::handleNotifications` reads it.
     * Seen on the real scale on 2026-12-05 (`06 5C …`, `06 5B …`: 92 and 91). A value over 100 is not a percentage.
     */
    fun battery(payload: ByteArray): Int? =
        if (payload.size < 4) null else (payload[1].toInt() and 0xFF).takeIf { it <= 100 }
}

sealed interface ScaleFrame {
    data class Weight(val grams: Int) : ScaleFrame
    data object OutOfRange : ScaleFrame
    data object TooShort : ScaleFrame
}

/**
 * Legacy's «peso estable»: more than [MIN_SAMPLES] weights within the last [WINDOW_MS] whose spread is at most
 * [MAX_SPREAD_GRAMS]. Instants come from a monotonic clock given by the caller.
 */
class WeightStability {
    private val samples = ArrayDeque<Pair<Long, Int>>()

    fun add(atMs: Long, grams: Int): Boolean {
        if (samples.isNotEmpty() && atMs < samples.last().first) samples.clear()
        samples.addLast(atMs to grams)
        while (atMs - samples.first().first > WINDOW_MS) samples.removeFirst()
        return samples.size > MIN_SAMPLES && samples.maxOf { it.second } - samples.minOf { it.second } <= MAX_SPREAD_GRAMS
    }

    fun clear() = samples.clear()

    companion object {
        const val WINDOW_MS = 1_000L
        const val MIN_SAMPLES = 5
        const val MAX_SPREAD_GRAMS = 3
    }
}

enum class ScalePhase { IDLE, SCANNING, CONNECTING, CONNECTED }

/** The last thing the connected scale said, with the instant it arrived. */
sealed interface ScaleReading {
    data object None : ScaleReading
    data class Weight(val grams: Int, val stable: Boolean, val atMs: Long) : ScaleReading
    data class OutOfRange(val atMs: Long) : ScaleReading
}

/** [notice] is the stable code of why the scale is not connected, or of an order it did not take. */
data class ScaleState(
    val phase: ScalePhase = ScalePhase.IDLE,
    val deviceName: String? = null,
    val reading: ScaleReading = ScaleReading.None,
    val notice: String? = null,
    /** The battery of the scale as its last weight frame gave it, or null when it gave none. */
    val batteryPercent: Int? = null,
)

/** Whether there is a weight to use right now and, if not, why. */
sealed interface ScaleUse {
    data class Grams(val grams: Int) : ScaleUse
    data class Unavailable(val code: String) : ScaleUse
}

object ScaleCodes {
    const val ANDROID_UNSUPPORTED = "scale.android.unsupported"
    const val PERMISSION_MISSING = "scale.permission.missing"
    const val BLUETOOTH_UNAVAILABLE = "scale.bluetooth.unavailable"
    const val BLUETOOTH_OFF = "scale.bluetooth.off"
    const val NOT_FOUND = "scale.not_found"
    const val SCAN_FAILED = "scale.scan.failed"
    const val CONNECT_FAILED = "scale.connect.failed"
    const val SERVICE_MISSING = "scale.service.missing"
    const val CHANNEL_MISSING = "scale.channel.missing"
    const val NOTIFICATIONS_FAILED = "scale.notifications.failed"
    const val DISCONNECTED = "scale.disconnected"
    const val COMMAND_REJECTED = "scale.command.rejected"
    const val NOT_CONNECTED = "scale.not_connected"
    const val NO_READING = "scale.reading.none"
    const val OUT_OF_RANGE = "scale.reading.out_of_range"
    const val ZERO = "scale.weight.zero"
}

/**
 * State of one use of the scale, fed by the platform adapter. It keeps no weight beyond the connection: a scale that
 * stops, fails or goes out of range has no weight, never the last one it gave.
 *
 * The real scale (Pixel, 2026-12-05) notifies only when the weight changes and is silent while it rests, so the last
 * weight of a live connection is the current one, as on the scale's own display; the end of the connection is what
 * invalidates it.
 */
class ScaleSession {
    var state: ScaleState = ScaleState()
        private set
    private val stability = WeightStability()

    /** The search could not start; [code] says why. */
    fun refused(code: String) = stopped(code)

    fun scanning() {
        stability.clear()
        state = ScaleState(phase = ScalePhase.SCANNING)
    }

    fun found(deviceName: String) {
        if (state.phase == ScalePhase.SCANNING) state = ScaleState(ScalePhase.CONNECTING, deviceName)
    }

    /** The weight channel is open. */
    fun ready() {
        if (state.phase == ScalePhase.CONNECTING) state = ScaleState(ScalePhase.CONNECTED, state.deviceName)
    }

    fun payload(atMs: Long, payload: ByteArray) {
        if (state.phase != ScalePhase.CONNECTED) return
        when (val frame = ProzisScale.read(payload)) {
            is ScaleFrame.Weight -> state = state.copy(
                reading = ScaleReading.Weight(frame.grams, stability.add(atMs, frame.grams), atMs),
                batteryPercent = ProzisScale.battery(payload))
            ScaleFrame.OutOfRange -> {
                stability.clear()
                state = state.copy(reading = ScaleReading.OutOfRange(atMs), batteryPercent = ProzisScale.battery(payload))
            }
            // Not a weight frame: it says nothing.
            ScaleFrame.TooShort -> Unit
        }
    }

    /**
     * The scale accepted a tare order. A tared scale reads zero, and a scale already at zero sends nothing (it only
     * notifies a change), so the zero is taken from the accepted order. Zero is never a usable weight, and the next
     * frame replaces it.
     */
    fun tared(atMs: Long) {
        if (state.phase != ScalePhase.CONNECTED) return
        stability.clear()
        state = state.copy(reading = ScaleReading.Weight(0, false, atMs))
    }

    /** The connection ended; [code] is the cause, or null when the user asked for it. */
    fun stopped(code: String?) {
        stability.clear()
        state = ScaleState(notice = code)
    }

    fun commandRejected() {
        if (state.phase == ScalePhase.CONNECTED) state = state.copy(notice = ScaleCodes.COMMAND_REJECTED)
    }

    /** The weight to use now. As Legacy: connected, with a weight other than zero. */
    fun use(): ScaleUse {
        if (state.phase != ScalePhase.CONNECTED) return ScaleUse.Unavailable(ScaleCodes.NOT_CONNECTED)
        return when (val reading = state.reading) {
            ScaleReading.None -> ScaleUse.Unavailable(ScaleCodes.NO_READING)
            is ScaleReading.OutOfRange -> ScaleUse.Unavailable(ScaleCodes.OUT_OF_RANGE)
            is ScaleReading.Weight ->
                if (reading.grams == 0) ScaleUse.Unavailable(ScaleCodes.ZERO) else ScaleUse.Grams(reading.grams)
        }
    }
}
