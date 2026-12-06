package org.bolusai.next.application

import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.IobValue
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.iob.IobOutcome
import org.bolusai.engine.iob.IobRequest
import org.bolusai.engine.iob.IobResult
import org.bolusai.insulin.LedgerRead
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs
import org.bolusai.profile.ProfileGateState

/**
 * ADR 0088, owner decision of 2026-12-06 («Solo como respaldo»): where Bolo takes the IOB from. The IOB of the local
 * dose ledger, computed by the single engine, whenever it can be computed; a typed IOB only when it cannot, as
 * `bolus_ai` accepts a manual IOB only while its own is unavailable (`backend/app/services/bolus_calc_service.py:399-455`
 * at `e48c4ab896751091f323379b17c6211aff793487`). Nothing is chosen by the person and nothing is assumed: a blank
 * fallback keeps the cause of the ledger and blocks, never `0 U`.
 *
 * A ledger younger than the insulin action computes (ADR 0055): it is a ledger IOB and offers no fallback.
 */
internal object FallbackIob {
    /** The IOB of the calculation was typed because the ledger could not compute it. */
    const val TYPED = "iob.typed_fallback"

    /** The ledger answer at one instant, with the exact request it was computed from (ADR 0034, audit). */
    sealed interface Source {
        val request: IobRequest
        val result: IobResult

        /** The ledger computes the IOB: there is nothing to type. */
        data class Ledger(override val request: IobRequest, override val result: IobResult) : Source

        /** The ledger cannot compute it, for [causes] (never empty): a typed IOB is the fallback. */
        data class Unavailable(override val request: IobRequest, override val result: IobResult, val causes: List<String>) :
            Source
    }

    /** The typed fallback a calculation used: its canonical value and why the ledger could not answer. */
    data class Typed(val unitsText: String, val causes: List<String>)

    fun source(atEpochMs: Long, profile: ProfileGateState?, doses: LedgerRead?): Source {
        val request = TestCalculation.iobRequest(atEpochMs, profile, doses)
        val result = TestCalculation.iob(request)
        return when (val outcome = result.outcome) {
            is IobOutcome.Computed -> Source.Ledger(request, result)
            is IobOutcome.Blocked -> Source.Unavailable(request, result, outcome.causes)
        }
    }

    /**
     * The IOB input of the request. From the ledger, exactly as before (ADR 0028). Without it, the typed text: blank
     * keeps the first cause of the ledger, unreadable is `iob.manual.invalid`, and a number, `0` included, is a
     * declaration of the person, sent as the manual IOB of before.
     */
    fun input(source: Source, typed: String): Input<IobValue> = when (source) {
        is Source.Ledger -> source.result.asCandidateInput()
        is Source.Unavailable -> when (val parsed = DecimalInputs.parse(typed)) {
            DecimalInput.Blank -> Input.Unavailable(source.causes.first())
            is DecimalInput.Invalid -> Input.Unavailable("iob.manual.invalid")
            is DecimalInput.Valid -> Input.Provided(IobValue(Quantity(parsed.value.text)))
        }
    }

    /** The typed IOB [input] used, or null when the IOB came from the ledger or nothing usable was typed. */
    fun typed(source: Source, typed: String): Typed? {
        if (source !is Source.Unavailable) return null
        val value = (DecimalInputs.parse(typed) as? DecimalInput.Valid)?.value?.text ?: return null
        return Typed(value, source.causes)
    }
}
