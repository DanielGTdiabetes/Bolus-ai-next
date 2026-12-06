package org.bolusai.next.application

import org.bolusai.engine.candidate.AlcoholMode
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.KetoneMeasure
import org.bolusai.engine.candidate.KetoneReading
import org.bolusai.engine.candidate.LastSupplement
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.candidate.SickDayMode
import org.bolusai.engine.candidate.SickDayTdd
import org.bolusai.engine.candidate.TemporaryModeCodes
import org.bolusai.engine.candidate.TemporaryModeRules
import org.bolusai.engine.candidate.TemporaryModes
import org.bolusai.insulin.DoseMode
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealMode
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs
import java.io.Closeable

/**
 * The two temporary modes as the user switched them on (ADR 0079): the instant each was switched on, null when it is
 * off. Sick mode stays on until switched off; alcohol mode ends 24 hours after it was switched on.
 */
internal data class TemporaryModeState(val sickSinceEpochMs: Long?, val alcoholSinceEpochMs: Long?) {
    val sickOn: Boolean get() = sickSinceEpochMs != null

    fun alcoholOnAt(nowEpochMs: Long): Boolean =
        alcoholSinceEpochMs?.let { TemporaryModeRules.alcoholActiveAt(it, nowEpochMs) } == true

    /** The modes still on at [nowEpochMs] (an ended alcohol mode is off), or null when none is. */
    fun activeAt(nowEpochMs: Long): TemporaryModeState? =
        TemporaryModeState(sickSinceEpochMs, alcoholSinceEpochMs?.takeIf { alcoholOnAt(nowEpochMs) })
            .takeIf { it.sickSinceEpochMs != null || it.alcoholSinceEpochMs != null }

    /** When alcohol mode ends, or null when it is off. */
    val alcoholUntilEpochMs: Long? get() = alcoholSinceEpochMs?.let { it + TemporaryModeRules.ALCOHOL_DURATION_MS }

    companion object {
        val OFF = TemporaryModeState(null, null)
    }
}

/** ADR 0079: the external ketone test of Bolo. Next has no ketone meter of its own. */
internal enum class KetoneTest { NOT_MEASURED, BLOOD, URINE }

internal sealed interface TemporaryModeRead {
    data class Available(val state: TemporaryModeState) : TemporaryModeRead

    /** The store could not be read: the modes are unknown, never «off». */
    data class Failed(val code: String) : TemporaryModeRead
}

/** Storage port of the modes: only the current state, as every setting (ADR 0034). */
internal interface TemporaryModeStore : Closeable {
    fun read(): TemporaryModeRead

    /** Stores [state]; null when stored, else a stable code. */
    fun save(state: TemporaryModeState): String?
}

internal object TemporaryModeStoreCodes {
    const val READ_PENDING = "temporary_modes.read_pending"
    const val READ_FAILED = "temporary_modes.read_failed"
    const val WRITE_FAILED = "temporary_modes.write_failed"
    const val UNSUPPORTED_SCHEMA = "temporary_modes.unsupported_schema"
    const val UNAVAILABLE_IN_INSTRUMENTATION = "temporary_modes.unavailable_in_instrumentation"
}

/** In-memory store for JVM tests. Not durable. */
internal class InMemoryTemporaryModeStore(private var state: TemporaryModeState = TemporaryModeState.OFF) : TemporaryModeStore {
    override fun read(): TemporaryModeRead = TemporaryModeRead.Available(state)
    override fun save(state: TemporaryModeState): String? { this.state = state; return null }
    override fun close() = Unit
}

/** ADR 0079: the reminder of sick mode every two hours from the instant it was switched on. */
internal object SickReminderRules {
    const val INTERVAL_MS: Long = TemporaryModeRules.KETONES_RECHECK_MINUTES * 60_000L

    /** The first reminder instant strictly after [nowEpochMs]: `since + n × 2 h`, n ≥ 1. */
    fun nextAfter(sinceEpochMs: Long, nowEpochMs: Long): Long {
        if (nowEpochMs < sinceEpochMs) return sinceEpochMs + INTERVAL_MS
        return sinceEpochMs + ((nowEpochMs - sinceEpochMs) / INTERVAL_MS + 1) * INTERVAL_MS
    }
}

/**
 * ADR 0079: what the engine receives of the temporary modes and what the registers keep of them. It only translates:
 * the rules live in the single engine. A blank ketone field is «not measured», never 0; an unreadable one is
 * unavailable with its cause and the engine blocks the correction; an unknown TDD or last supplement stays unknown.
 */
internal object TemporaryModeInputs {
    const val KETONES_INVALID = "sick.ketones.invalid"
    const val KETONES_TIME_UNKNOWN = "sick.ketones.entry_time_unknown"
    const val LAST_SUPPLEMENT_PENDING = "sick.last_supplement.read_pending"
    const val LAST_SUPPLEMENT_UNREADABLE = "sick.last_supplement.unreadable"
    const val LAST_SUPPLEMENT_NOT_STARTED = "sick.last_supplement.tracking_not_started"
    const val LAST_SUPPLEMENT_IN_THE_FUTURE = "sick.last_supplement.in_the_future"

    /** The modes of the store at [atEpochMs]; null when the store is not read or unreadable: then nothing is calculated. */
    fun state(read: TemporaryModeRead?): TemporaryModeState? = (read as? TemporaryModeRead.Available)?.state

    /** Why the modes are unknown, or null when they are read. */
    fun unknownCause(read: TemporaryModeRead?): String? = when (read) {
        null -> TemporaryModeStoreCodes.READ_PENDING
        is TemporaryModeRead.Failed -> read.code
        is TemporaryModeRead.Available -> null
    }

    /**
     * The engine's modes at [atEpochMs]. With both modes off it is exactly [TemporaryModes.OFF], so the request, its
     * fingerprint and its result are those of a phone without modes. [tdd] is read only with sick mode on.
     */
    fun modes(atEpochMs: Long, state: TemporaryModeState, form: TestCalculationForm, tdd: () -> Input<SickDayTdd>,
              doses: LedgerRead?): TemporaryModes = TemporaryModes(
        sick = state.sickSinceEpochMs?.let { SickDayMode.On(it, ketones(form), tdd(), lastSupplement(atEpochMs, doses)) }
            ?: SickDayMode.Off,
        alcohol = if (state.alcoholOnAt(atEpochMs)) AlcoholMode.On(state.alcoholSinceEpochMs!!) else AlcoholMode.Off,
    )

    /**
     * The ketone test: «not measured», a blank blood value or an unread strip are not measured; its instant is when it
     * was entered, as the typed glucose (ADR 0024).
     */
    fun ketones(form: TestCalculationForm): Input<KetoneReading> {
        val notMeasured = Input.Unavailable(TemporaryModeCodes.KETONES_NOT_MEASURED)
        val measure: KetoneMeasure = when (form.ketoneTest) {
            KetoneTest.NOT_MEASURED -> return notMeasured
            KetoneTest.URINE -> KetoneMeasure.Urine(form.urineKetones ?: return notMeasured)
            KetoneTest.BLOOD -> when (val parsed = DecimalInputs.parse(form.ketones)) {
                DecimalInput.Blank -> return notMeasured
                is DecimalInput.Invalid -> return Input.Unavailable(KETONES_INVALID)
                is DecimalInput.Valid -> KetoneMeasure.Blood(Quantity(parsed.value.text))
            }
        }
        return form.ketonesEnteredAtEpochMs?.let { Input.Provided(KetoneReading(measure, it)) }
            ?: Input.Unavailable(KETONES_TIME_UNKNOWN)
    }

    /**
     * The last sick-day supplement of the dose ledger, as [TestCalculation.lastBolus] for any bolus: a dose in force that
     * carries one. An unread, failed or not started ledger says nothing; one without supplements vouches only for the
     * time since it was started.
     */
    fun lastSupplement(atEpochMs: Long, doses: LedgerRead?): Input<LastSupplement> = when (doses) {
        null -> Input.Unavailable(LAST_SUPPLEMENT_PENDING)
        is LedgerRead.Failed -> Input.Unavailable(LAST_SUPPLEMENT_UNREADABLE)
        is LedgerRead.Available -> run {
            val since = doses.state.trackingSinceEpochMs ?: return@run Input.Unavailable(LAST_SUPPLEMENT_NOT_STARTED)
            fun minutes(fromEpochMs: Long): Int? = (atEpochMs - fromEpochMs).takeIf { it >= 0 }
                ?.let { (it / 60_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }
            when (val newest = doses.state.doses.filter { it.sickSupplementUnitsText != null }.maxOfOrNull { it.takenAtEpochMs }) {
                null -> minutes(since)?.let { Input.Provided(LastSupplement.NoneInLast(it)) }
                    ?: Input.Unavailable(LAST_SUPPLEMENT_IN_THE_FUTURE)
                else -> minutes(newest)?.let { Input.Provided(LastSupplement.MinutesAgo(it)) }
                    ?: Input.Unavailable(LAST_SUPPLEMENT_IN_THE_FUTURE)
            }
        }
    }

    /** The modes a dose noted at [nowEpochMs] carries. */
    fun doseModes(state: TemporaryModeState?, nowEpochMs: Long): Set<DoseMode> = buildSet {
        if (state?.sickOn == true) add(DoseMode.SICK)
        if (state?.alcoholOnAt(nowEpochMs) == true) add(DoseMode.ALCOHOL)
    }

    /** The modes a meal noted at [nowEpochMs] carries. */
    fun mealModes(state: TemporaryModeState?, nowEpochMs: Long): Set<MealMode> = buildSet {
        if (state?.sickOn == true) add(MealMode.SICK)
        if (state?.alcoholOnAt(nowEpochMs) == true) add(MealMode.ALCOHOL)
    }

    /**
     * The canonical text of the supplement a result added, for the dose ledger, or null when it added none. The ledger
     * marks with it the dose that counts for the two-hour interval.
     */
    fun supplementText(units: Double?): String? = units?.takeIf { it > 0.0 }?.let { canonical(it) }

    /** At most three decimals, without trailing zeros: the canonical unit text of the ledger. */
    fun canonical(units: Double): String = java.math.BigDecimal(units).setScale(3, java.math.RoundingMode.HALF_UP)
        .stripTrailingZeros().toPlainString().let { if (it == "-0") "0" else it }
}
