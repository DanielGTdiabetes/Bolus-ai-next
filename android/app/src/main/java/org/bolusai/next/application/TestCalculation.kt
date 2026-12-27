package org.bolusai.next.application

import org.bolusai.dexcomg7.ApprovedPermissionSet
import org.bolusai.dexcomg7.AuthenticatedSender
import org.bolusai.dexcomg7.DexcomReadingValidity
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.ReadingFreshness
import org.bolusai.engine.candidate.CandidateEngine
import org.bolusai.engine.candidate.CandidateRequest
import org.bolusai.engine.candidate.CandidateResult
import org.bolusai.engine.candidate.CarbsOrigin
import org.bolusai.engine.candidate.CarbsValue
import org.bolusai.engine.candidate.ExerciseIntensity
import org.bolusai.engine.candidate.ExercisePlan
import org.bolusai.engine.candidate.GlucoseCauses
import org.bolusai.engine.candidate.GlucoseOrigin
import org.bolusai.engine.candidate.GlucoseUnitCode
import org.bolusai.engine.candidate.GlucoseValue
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.candidate.LastBolus
import org.bolusai.engine.candidate.MealNutrition
import org.bolusai.engine.candidate.NutritionRules
import org.bolusai.engine.candidate.WarsawStrategy
import org.bolusai.engine.candidate.ProfileSnapshot
import org.bolusai.engine.candidate.Quantity
import org.bolusai.engine.candidate.SegmentValue
import org.bolusai.engine.candidate.SensitivityAdjustment
import org.bolusai.engine.candidate.SickDayTdd
import org.bolusai.engine.candidate.TemporaryModes
import org.bolusai.engine.candidate.SensorTrend
import org.bolusai.engine.candidate.SensorTrends
import org.bolusai.engine.candidate.TrendRounding
import org.bolusai.engine.iob.CandidateIob
import org.bolusai.engine.iob.DoseHistory
import org.bolusai.engine.iob.InsulinAction
import org.bolusai.engine.iob.InsulinCurve
import org.bolusai.engine.iob.InsulinDose
import org.bolusai.engine.iob.IobOutcome
import org.bolusai.engine.iob.IobRequest
import org.bolusai.engine.iob.IobResult
import org.bolusai.engine.candidate.DeliveryOutcome
import org.bolusai.engine.prebolus.CandidatePreBolusWait
import org.bolusai.engine.prebolus.PreBolusRequest
import org.bolusai.engine.prebolus.PreBolusResult
import org.bolusai.engine.prebolus.PreBolusSettings
import org.bolusai.insulin.LedgerRead
import org.bolusai.meals.DraftField
import org.bolusai.meals.MealSelection
import org.bolusai.meals.NutritionBasis
import org.bolusai.profile.DecimalInput
import org.bolusai.profile.DecimalInputs
import org.bolusai.profile.GlucoseUnit
import org.bolusai.profile.ParameterSchedule
import org.bolusai.profile.ProfileContent
import org.bolusai.profile.ProfileGateState
import org.bolusai.profile.ProfileLimit
import org.bolusai.profile.ProfileParameter
import org.bolusai.profile.ProfileValue
import org.bolusai.profile.Setting
import org.bolusai.profile.TrendRoundingProfile
import org.bolusai.profile.TrendRoundingSettings
import org.bolusai.profile.VersionConfirmation
import org.bolusai.engine.candidate.IobValue
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId

/**
 * External inputs a result depends on; equality decides whether a stored result is still current. The profile
 * snapshot carries version, fingerprint, confirmation and the limits of that version, so a new version, a revocation
 * or another limit discards the result.
 */
internal data class TestCalculationDependencies(
    val profile: Input<ProfileSnapshot>,
    /** Null when the form does not take carbohydrates from the meal selection. */
    val meal: Input<CarbsValue>?,
    /** Null when the form does not take glucose from Dexcom. */
    val dexcom: Input<GlucoseValue>?,
    /** Null when the form does not take fibre, fat and protein from the meal selection. */
    val mealNutrition: MealNutrition? = null,
    /**
     * The local dose ledger as read. The IOB from the history and the stacking warning (ADR 0033) both read it, so a
     * new dose discards the result wherever the IOB came from; a ledger that starts or stops computing the IOB moves
     * Bolo between the ledger and the typed fallback (ADR 0088).
     */
    val doses: LedgerRead? = null,
    /**
     * ADR 0064: what the doses noted for an imported meal already cover. A dose is noted only while it is still this
     * one, so a meal or a dose that changed after the calculation is never noted against it.
     */
    val coverage: MealCoverageState = MealCoverageState.NotApplicable,
    /**
     * ADR 0074: with Autosens on, the other registers it reads: a new meal or basal dose discards the result as a new
     * dose does. Null with Autosens off or unknown, so those results depend on exactly what they did before. Readings
     * are not here: as for the glucose of the form, a new reading discards the result only when Bolo takes the glucose
     * from Dexcom, never every five minutes behind a typed glucose.
     */
    val autosens: AutosensDependencies? = null,
    /**
     * ADR 0079: the modes on at the calculation (alcohol only while it lasts), null with both off, so those results
     * depend on exactly what they did before. Switching a mode on or off, or alcohol mode ending, calculates again.
     */
    val modes: TemporaryModeState? = null,
    /** ADR 0079: with sick mode on, the TDD of the supplement as resolved; a new dose or basal changes it. */
    val sickTdd: Input<SickDayTdd>? = null,
    /**
     * ADR 0082: whether the typed glucose is still usable at the instant the screen was painted; null when the form
     * does not take a typed glucose or the caller gave no instant. A typed glucose that expires discards the result,
     * as a Dexcom reading that expires does.
     */
    val manualGlucoseUsable: Boolean? = null,
)

/** Where the test calculation takes glucose from. Nothing is chosen automatically. */
internal enum class GlucoseChoice { MANUAL, DEXCOM }

/**
 * Where the test calculation takes carbohydrates from. [CORRECTION] is a correction bolus: the person declares no
 * meal, so carbohydrates, fibre, fat and protein are none (ADR 0056), as the blank manual form of ADR 0039.
 */
internal enum class CarbsChoice { MANUAL, MEAL_SELECTION, CORRECTION }

/** Raw text typed in the form. Blank means absent, never zero. */
internal data class TestCalculationForm(
    val carbsChoice: CarbsChoice = CarbsChoice.MANUAL,
    val carbs: String = "",
    /** Fibre, fat and protein typed with manual carbohydrates. Blank means unknown, never zero (ADR 0029). */
    val fiber: String = "",
    val fat: String = "",
    val protein: String = "",
    /** Exercise (ADR 0031). Not planned is a declaration; planned needs whole minutes and an intensity. */
    val exercisePlanned: Boolean = false,
    val exerciseMinutes: String = "",
    val exerciseIntensity: ExerciseIntensity? = null,
    val glucoseChoice: GlucoseChoice = GlucoseChoice.MANUAL,
    val glucoseMgDl: String = "",
    /** When the manual glucose text was last edited; part of the input, never replaced by the calculation time. */
    val glucoseEnteredAtEpochMs: Long? = null,
    /**
     * ADR 0088: the IOB typed as a fallback. Used only while the dose ledger cannot compute the IOB ([FallbackIob]);
     * blank keeps it unknown, never `0`.
     */
    val iobUnits: String = "",
    /**
     * Dual delivery (ADR 0038). Null follows what Bolo preselects from the profile and the meal (ADR 0089); the user's
     * choice overrides it and is kept until the form is emptied.
     */
    val dual: Boolean? = null,
    /**
     * ADR 0066: the hour the meal is for, when it is not the hour of the calculation. Declared by the person, as the
     * meal slot of bolus_ai's form; it chooses the ratio, sensitivity and target segments and nothing else.
     */
    val mealTimeDeclared: Boolean = false,
    /** The declared hour as typed, `hh:mm`. Blank or unreadable blocks the segments; it never falls back to now. */
    val mealTime: String = "",
    /** ADR 0079: which external ketone test, only with sick mode on. «Not measured» by default, never 0. */
    val ketoneTest: KetoneTest = KetoneTest.NOT_MEASURED,
    /** Blood ketones in mmol/L (the unit of blood ketone meters). Blank means not measured. */
    val ketones: String = "",
    /** The urine strip reading; null means not read yet, as not measured. */
    val urineKetones: org.bolusai.engine.candidate.UrineKetoneLevel? = null,
    /** When the ketone test was last entered: the instant it counts as measured, as the typed glucose. */
    val ketonesEnteredAtEpochMs: Long? = null,
    /**
     * ADR 0107: the person declares that what is dosed now is added to a meal that already has its dose. Never
     * preselected; a correction bolus ([CarbsChoice.CORRECTION]) is never an addition.
     */
    val mealAddition: Boolean = false,
)

/**
 * Builds the explicit engine request of a test calculation (ADR 0024) from the local profile, the meal selection, the
 * latest Dexcom presentation and the form. Rounding step and both maximums come from the profile version used
 * (ADR 0025); they are never typed per calculation. It only translates: every absent or invalid input becomes
 * [Input.Unavailable] with a stable cause, and the engine blocks what depends on it. Nothing here calculates: the
 * bolus and, since ADR 0028, the IOB from the local dose ledger are computed by the single engine.
 */
internal object TestCalculation {
    /** None, declared by the person who chose a correction bolus (ADR 0056). */
    private val NONE: Input<Quantity> = Input.Provided(Quantity("0"))

    fun request(
        atEpochMs: Long,
        profile: ProfileGateState?,
        meal: MealSelection?,
        dexcom: LatestReadingPresentation?,
        form: TestCalculationForm,
        doses: LedgerRead? = null,
        /** ADR 0074: the hybrid Autosens with the switch on ([AutosensInputs.adjustment]); off or unknown is [Off]. */
        autosens: SensitivityAdjustment = SensitivityAdjustment.Off,
        /** ADR 0079: [TemporaryModeInputs.modes]; both off is [TemporaryModes.OFF], the request of before. */
        modes: TemporaryModes = TemporaryModes.OFF,
    ): CandidateRequest =
        request(atEpochMs, profile, meal, dexcom, form, doses, nutrition(form, meal, doses), autosens, modes)

    /** Fibre, fat and protein of the request, from the source the form chose. */
    private fun nutrition(form: TestCalculationForm, meal: MealSelection?, doses: LedgerRead?): MealNutrition =
        when (form.carbsChoice) {
            // ADR 0039, as Legacy defaults them: an amount left blank in the manual form is none, a declaration of the
            // person typing. An invalid amount still blocks, and a chosen meal keeps its unknown amounts unknown.
            CarbsChoice.MANUAL -> MealNutrition(quantity(form.fiber, "meal.fiber", blankIsZero = true),
                quantity(form.fat, "meal.fat", blankIsZero = true), quantity(form.protein, "meal.protein", blankIsZero = true))
            CarbsChoice.MEAL_SELECTION -> mealNutrition(meal, doses)
            CarbsChoice.CORRECTION -> MealNutrition(NONE, NONE, NONE)
        }

    /** Carbohydrates of the request, from the source the form chose. */
    private fun carbs(form: TestCalculationForm, meal: MealSelection?, doses: LedgerRead?): Input<CarbsValue> =
        when (form.carbsChoice) {
            CarbsChoice.MANUAL -> quantity(form.carbs, "meal.carbs", blankIsZero = true).map { CarbsValue(it, CarbsOrigin.MANUAL_ENTRY) }
            CarbsChoice.MEAL_SELECTION -> mealCarbs(meal, doses)
            CarbsChoice.CORRECTION -> Input.Provided(CarbsValue(Quantity("0"), CarbsOrigin.MANUAL_ENTRY))
        }

    /**
     * Whether the calculation runs with dual delivery: the choice of the form, or what Bolo preselects (ADR 0038,
     * ADR 0089) from the profile and the same meal the request uses. Once the user chooses, a repaint never changes it.
     */
    fun dual(profile: ProfileGateState?, form: TestCalculationForm, meal: MealSelection?, doses: LedgerRead?): Boolean =
        dual(profile, form, carbs(form, meal, doses), nutrition(form, meal, doses))

    private fun dual(profile: ProfileGateState?, form: TestCalculationForm, carbs: Input<CarbsValue>,
                     nutrition: MealNutrition): Boolean = form.dual ?: DualDelivery.preselected(DualDelivery.settings(profile),
        DualDelivery.autoAmounts(profile), warsawStrategy(profile), carbs, nutrition)

    private fun request(atEpochMs: Long, profile: ProfileGateState?, meal: MealSelection?, dexcom: LatestReadingPresentation?,
                        form: TestCalculationForm, doses: LedgerRead?, nutrition: MealNutrition,
                        autosens: SensitivityAdjustment, modes: TemporaryModes): CandidateRequest {
        val glucose = when (form.glucoseChoice) {
            GlucoseChoice.MANUAL -> manualGlucose(form, atEpochMs)
            GlucoseChoice.DEXCOM -> dexcomGlucose(dexcom, atEpochMs)
        }
        return CandidateRequest(
            calculationAtEpochMs = atEpochMs,
            localMinuteOfDay = segmentMinute(profile, atEpochMs, form),
            profile = profile(profile),
            carbs = carbs(form, meal, doses),
            glucose = glucose,
            // ADR 0088: the ledger IOB whenever it computes; the typed one only as its fallback.
            iob = FallbackIob.input(FallbackIob.source(atEpochMs, profile, doses), form.iobUnits),
            nutrition = nutrition,
            warsawStrategy = warsawStrategy(profile),
            exercise = exercise(form),
            lastBolus = lastBolus(atEpochMs, doses),
            // ADR 0089: the same carbohydrates and nutrients as this request, so the preselection never reads another meal.
            dualDelivery = dual(profile, form, carbs(form, meal, doses), nutrition),
            sensitivityAdjustment = autosens,
            modes = modes,
            // ADR 0090: off or never chosen is [TrendRounding.Off], the request of before, byte for byte.
            trendRounding = trendRounding(profile, sensorTrend(dexcom, form, glucose)),
            // ADR 0107: not declared is the request of before, byte for byte.
            mealAddition = mealAddition(form),
        )
    }

    /** ADR 0107: whether the calculation is declared as an addition to a meal already dosed. */
    fun mealAddition(form: TestCalculationForm): Boolean = form.mealAddition && form.carbsChoice != CarbsChoice.CORRECTION

    /**
     * ADR 0090: the rounding by the arrow of the latest profile version, with the trend of the very reading the glucose
     * came from. Off, never chosen, an unreadable profile or a version before content schema 11 round as before
     * ([TrendRounding.Off]); a switch on whose maximum cannot be read rounds to the nearest with its cause. Nothing is
     * filled in.
     */
    fun trendRounding(profile: ProfileGateState?, trend: Input<SensorTrend>): TrendRounding {
        val content = (profile as? ProfileGateState.Evaluated)?.latest?.content ?: return TrendRounding.Off
        return when (val read = TrendRoundingSettings.read(content)) {
            TrendRoundingProfile.Off -> TrendRounding.Off
            is TrendRoundingProfile.Unavailable -> TrendRounding.SettingsUnavailable(read.cause)
            is TrendRoundingProfile.On -> TrendRounding.On(Quantity(read.maxChange.text), trend)
        }
    }

    /**
     * ADR 0090: the trend of the reading the glucose came from, normalised once by the single engine
     * ([SensorTrends.fromLiteral]). A typed, absent or changed reading has none, with its cause; a literal without a
     * direction or outside the table is unavailable, never a direction.
     */
    fun sensorTrend(dexcom: LatestReadingPresentation?, form: TestCalculationForm, glucose: Input<GlucoseValue>): Input<SensorTrend> =
        when (val literal = trend(dexcom, form, glucose)) {
            is Input.Unavailable -> literal
            is Input.Provided -> SensorTrends.fromLiteral(literal.value)
        }

    /**
     * ADR 0033: what the local dose ledger says about the last bolus, for the stacking warning only. Legacy takes it
     * from the newest dose of its IOB data, in whole minutes rounded down. A ledger that is unread, failed or not
     * started says nothing, and an empty one only vouches for the time since it was started.
     */
    fun lastBolus(atEpochMs: Long, doses: LedgerRead?): Input<LastBolus> = when (doses) {
        null -> Input.Unavailable("last_bolus.history.read_pending")
        is LedgerRead.Failed -> Input.Unavailable("last_bolus.history.unreadable")
        is LedgerRead.Available -> run {
            val since = doses.state.trackingSinceEpochMs ?: return@run Input.Unavailable("last_bolus.history.tracking_not_started")
            fun minutes(fromEpochMs: Long): Int? = (atEpochMs - fromEpochMs).takeIf { it >= 0 }
                ?.let { (it / 60_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }
            when (val newest = doses.state.doses.maxOfOrNull { it.takenAtEpochMs }) {
                null -> minutes(since)?.let { Input.Provided(LastBolus.NoneInLast(it)) }
                    ?: Input.Unavailable("last_bolus.history.starts_in_the_future")
                else -> minutes(newest)?.let { Input.Provided(LastBolus.MinutesAgo(it)) }
                    ?: Input.Unavailable("last_bolus.dose_in_the_future")
            }
        }
    }

    /** A planned exercise with blank or invalid minutes, or without intensity, is unknown: it blocks, never "none". */
    fun exercise(form: TestCalculationForm): Input<ExercisePlan> {
        if (!form.exercisePlanned) return Input.Provided(ExercisePlan.NotPlanned)
        val text = form.exerciseMinutes.trim()
        if (text.isEmpty()) return Input.Unavailable("exercise.minutes.missing")
        val minutes = text.takeIf { it.length <= 4 && it.all(Char::isDigit) }?.toInt()
            ?: return Input.Unavailable("exercise.minutes.invalid")
        val intensity = form.exerciseIntensity ?: return Input.Unavailable("exercise.intensity.missing")
        return Input.Provided(ExercisePlan.Planned(minutes, intensity))
    }

    /**
     * ADR 0028: the candidate IOB at [atEpochMs] from the insulin action of the profile version and the local dose
     * ledger. Deterministic: the same instant, profile and ledger give the same result and fingerprint, so the screen
     * can show the breakdown the request used. Anything absent blocks; it never becomes `0 U`.
     */
    fun iob(atEpochMs: Long, profile: ProfileGateState?, doses: LedgerRead?): IobResult =
        iob(iobRequest(atEpochMs, profile, doses))

    /**
     * The exact IOB request [iob] computes from. The screen keeps it next to its result so the audit record of a noted
     * dose names the insulin action used (ADR 0034, «Copias antiguas de los ajustes»).
     */
    fun iobRequest(atEpochMs: Long, profile: ProfileGateState?, doses: LedgerRead?): IobRequest =
        IobRequest(atEpochMs, insulinAction(profile), doseHistory(atEpochMs, doses, novoRapidPeak(profile)))

    fun iob(request: IobRequest): IobResult = CandidateIob.calculate(request)

    /**
     * ADR 0053: the IOB of [result] as the input of the glucose alerts. A blocked IOB stays unknown with its first
     * cause, never `0 U`. The alerts never call the IOB engine themselves.
     */
    fun alertIob(result: IobResult): org.bolusai.engine.alerts.AlertIob = when (val outcome = result.outcome) {
        is IobOutcome.Computed -> org.bolusai.engine.alerts.AlertIob.Known(outcome.units)
        is IobOutcome.Blocked -> org.bolusai.engine.alerts.AlertIob.Unknown(outcome.causes.first())
    }

    /**
     * The Warsaw strategy declared in the latest profile version (ADR 0048), copied without a default: a version saved
     * before content schema 7 does not have it, and the engine blocks only a meal that needs it.
     */
    fun warsawStrategy(state: ProfileGateState?): Input<WarsawStrategy> = when (state) {
        null, ProfileGateState.ReadPending -> Input.Unavailable("profile.read.pending")
        is ProfileGateState.Unreadable -> Input.Unavailable("profile.unreadable")
        is ProfileGateState.Missing -> Input.Unavailable("profile.missing")
        is ProfileGateState.Evaluated -> when (val declared = state.latest.content.warsawStrategy) {
            null -> Input.Unavailable("profile.warsaw_strategy.not_in_schema")
            Setting.NotConfigured -> Input.Unavailable("profile.warsaw_strategy.not_configured")
            is Setting.Declared -> WarsawStrategy.entries.firstOrNull { it.code == declared.value.code }
                ?.let { Input.Provided(it) } ?: Input.Unavailable("profile.warsaw_strategy.unrecognized")
        }
    }

    /**
     * ADR 0130, owner decision of 2026-12-27 («Sí, pico de 75 min»): the peak of a dose of NovoRapid while none is saved in
     * Ajustes → Cálculo. The figure the owner approved for this rule, not a default for any other value.
     */
    const val NOVORAPID_PEAK_MINUTES: Int = 75

    /** The peak saved for NovoRapid or, while empty, the approved one. One that cannot be read is 0, which the engine blocks. */
    fun novoRapidPeak(state: ProfileGateState?): Int {
        val content = (state as? ProfileGateState.Evaluated)?.latest?.content ?: return NOVORAPID_PEAK_MINUTES
        return when (val saved = limit(content, ProfileLimit.INSULIN_PEAK_NOVORAPID)) {
            is Input.Unavailable -> NOVORAPID_PEAK_MINUTES
            is Input.Provided -> saved.value.text.toIntOrNull() ?: 0
        }
    }

    /** The own peak of a dose of [insulin] for the engine: none for Fiasp, which acts as Ajustes says. */
    fun ownPeak(insulin: org.bolusai.insulin.RapidInsulin, novoRapidPeak: Int): Int? = when (insulin) {
        org.bolusai.insulin.RapidInsulin.FIASP -> null
        org.bolusai.insulin.RapidInsulin.NOVORAPID -> novoRapidPeak
    }

    /** DIA, curve and peak of the latest profile version (ADR 0027), copied without defaults. */
    fun insulinAction(state: ProfileGateState?): Input<InsulinAction> = when (state) {
        null, ProfileGateState.ReadPending -> Input.Unavailable("profile.read.pending")
        is ProfileGateState.Unreadable -> Input.Unavailable("profile.unreadable")
        is ProfileGateState.Missing -> Input.Unavailable("profile.missing")
        is ProfileGateState.Evaluated -> run {
            val latest = state.latest
            val curve = when (val declared = latest.content.insulinCurve) {
                null -> return@run Input.Unavailable("profile.insulin_curve.not_in_schema")
                Setting.NotConfigured -> return@run Input.Unavailable("profile.insulin_curve.not_configured")
                is Setting.Declared -> InsulinCurve.fromCode(declared.value.code)
                    ?: return@run Input.Unavailable("profile.insulin_curve.unrecognized")
            }
            val dia = when (val value = limit(latest.content, ProfileLimit.INSULIN_DIA)) {
                is Input.Unavailable -> return@run value
                is Input.Provided -> value.value
            }
            val peak: Input<Int> = when (val value = limit(latest.content, ProfileLimit.INSULIN_PEAK)) {
                is Input.Unavailable -> value
                is Input.Provided -> value.value.text.toIntOrNull()?.let { Input.Provided(it) }
                    ?: Input.Unavailable("profile.insulin_peak.invalid")
            }
            Input.Provided(InsulinAction(latest.version, latest.contentSha256,
                state.confirmation is VersionConfirmation.Active, curve, dia, peak))
        }
    }

    /**
     * The local ledger as the history the engine checks. It vouches from the instant the user started it until now and
     * records ordinary boluses only, so the declared maximum extended duration is 0. A ledger that is unread, failed or
     * not started is unavailable, never an empty history. ADR 0130: a dose of NovoRapid carries [novoRapidPeak].
     */
    fun doseHistory(atEpochMs: Long, doses: LedgerRead?, novoRapidPeak: Int): Input<DoseHistory> = when (doses) {
        null -> Input.Unavailable("iob.history.read_pending")
        is LedgerRead.Failed -> Input.Unavailable("iob.history.unreadable")
        is LedgerRead.Available -> when (val since = doses.state.trackingSinceEpochMs) {
            null -> Input.Unavailable("iob.history.tracking_not_started")
            else -> Input.Provided(DoseHistory(DOSE_LEDGER_SOURCE, since, atEpochMs, maxExtendedMinutes = 0,
                doses = doses.state.doses.map { InsulinDose(it.eventId, it.takenAtEpochMs, Quantity(it.unitsText), 0,
                    ownPeak(it.insulinUsed, novoRapidPeak)) }))
        }
    }

    const val DOSE_LEDGER_SOURCE = "next_local_dose_ledger_v1"

    /**
     * ADR 0069: the pre-bolus wait notice of the calculation [request] gave [result], by the single engine. It reads the
     * same glucose the bolus used, the literal trend of that same Dexcom reading (a typed glucose has none) and the dose
     * given now; the settings come from the latest profile version without defaults. It never changes the dose.
     */
    fun preBolus(profile: ProfileGateState?, dexcom: LatestReadingPresentation?, form: TestCalculationForm,
                 request: CandidateRequest, result: CandidateResult,
                 insulin: org.bolusai.insulin.RapidInsulin = org.bolusai.insulin.RapidInsulin.USUAL): PreBolusResult =
        CandidatePreBolusWait.calculate(PreBolusRequest(
            calculationAtEpochMs = request.calculationAtEpochMs,
            settings = preBolusSettings(profile, insulin),
            glucose = request.glucose,
            trend = trend(dexcom, form, request.glucose),
            immediateDoseUnits = when (val delivery = result.delivery) {
                is DeliveryOutcome.Split -> Input.Provided(delivery.upfrontUnits)
                is DeliveryOutcome.Blocked -> Input.Unavailable(delivery.causes.first())
            },
        ))

    /**
     * The literal trend of the Dexcom reading the glucose came from: same value and measurement instant, so never that
     * of a newer reading. A typed glucose has no trend, and none is ever assumed.
     */
    private fun trend(dexcom: LatestReadingPresentation?, form: TestCalculationForm, glucose: Input<GlucoseValue>): Input<String> {
        if (form.glucoseChoice == GlucoseChoice.MANUAL) return Input.Unavailable("trend.manual_entry")
        val used = (glucose as? Input.Provided)?.value ?: return Input.Unavailable("trend.reading_unavailable")
        return if (dexcom is LatestReadingPresentation.Reading && used.recordedAtEpochMs == dexcom.measuredAtEpochMs &&
            used.value.text == dexcom.valueMgDl.toString()) Input.Provided(dexcom.trendLiteral)
        else Input.Unavailable("trend.reading_changed")
    }

    /**
     * The settings of content schema 8 (ADR 0069) and the unit of the same version, copied without defaults. ADR 0129:
     * the minutes are those of the insulin in use; the wait of one insulin never stands in for the other's.
     */
    fun preBolusSettings(state: ProfileGateState?,
                         insulin: org.bolusai.insulin.RapidInsulin = org.bolusai.insulin.RapidInsulin.USUAL): PreBolusSettings {
        val absent: Input.Unavailable? = when (state) {
            null, ProfileGateState.ReadPending -> Input.Unavailable("profile.read.pending")
            is ProfileGateState.Unreadable -> Input.Unavailable("profile.unreadable")
            is ProfileGateState.Missing -> Input.Unavailable("profile.missing")
            is ProfileGateState.Evaluated -> null
        }
        if (absent != null || state !is ProfileGateState.Evaluated) {
            val cause = absent ?: Input.Unavailable("profile.read.pending")
            return PreBolusSettings(cause, cause, cause, cause)
        }
        val content = state.latest.content
        return PreBolusSettings(
            waitMinutes = limit(content, when (insulin) {
                org.bolusai.insulin.RapidInsulin.FIASP -> ProfileLimit.PRE_BOLUS_WAIT
                org.bolusai.insulin.RapidInsulin.NOVORAPID -> ProfileLimit.PRE_BOLUS_WAIT_NOVORAPID
            }),
            lowGlucose = limit(content, ProfileLimit.PRE_BOLUS_LOW_GLUCOSE),
            glucoseUnit = when (val unit = content.glucoseUnit) {
                Setting.NotConfigured -> Input.Unavailable("profile.glucose_unit.not_configured")
                is Setting.Declared -> Input.Provided(when (unit.value) {
                    GlucoseUnit.MG_DL -> GlucoseUnitCode.MG_DL
                    GlucoseUnit.MMOL_L -> GlucoseUnitCode.MMOL_L
                })
            },
            maxReadingAgeMinutes = limit(content, ProfileLimit.PRE_BOLUS_MAX_READING_AGE),
        )
    }

    fun calculate(request: CandidateRequest): CandidateResult = CandidateEngine.calculate(request)

    /**
     * The inputs that come from outside the form. A result is kept only while they stay equal, so a new reading,
     * another meal revision or another profile state never sits next to a result computed from the previous one.
     */
    fun dependencies(
        profile: ProfileGateState?,
        meal: MealSelection?,
        dexcom: LatestReadingPresentation?,
        form: TestCalculationForm,
        doses: LedgerRead? = null,
        /** ADR 0074: [AutosensInputs.dependencies], null with Autosens off or unknown. */
        autosens: AutosensDependencies? = null,
        /** ADR 0079: the modes on now ([TemporaryModeState.activeAt]), null with both off. */
        modes: TemporaryModeState? = null,
        sickTdd: Input<SickDayTdd>? = null,
        /**
         * ADR 0082: the instant of this paint or calculation, to know whether a typed glucose is still usable; ADR 0084:
         * also whether the Dexcom reading is still current.
         */
        atEpochMs: Long? = null,
    ) = TestCalculationDependencies(
        profile(profile),
        if (form.carbsChoice == CarbsChoice.MEAL_SELECTION) mealCarbs(meal, doses) else null,
        // ADR 0084: with an instant, the reading is current or expired at that instant, as the request sees it, so a
        // result whose reading expires while Bolo stays open is discarded by the next repaint.
        if (form.glucoseChoice == GlucoseChoice.DEXCOM) dexcomGlucose(dexcom, atEpochMs) else null,
        if (form.carbsChoice == CarbsChoice.MEAL_SELECTION) mealNutrition(meal, doses) else null,
        doses ?: LedgerRead.Failed("iob.history.read_pending"),
        if (form.carbsChoice == CarbsChoice.MEAL_SELECTION) MealCoverage.state(meal, doses) else MealCoverageState.NotApplicable,
        autosens,
        modes,
        sickTdd,
        if (form.glucoseChoice == GlucoseChoice.MANUAL && atEpochMs != null) manualGlucoseAge(form, atEpochMs)?.usable else null,
    )

    /**
     * ADR 0082, owner decision of 2026-12-06 («10 min, como Dexcom»): a typed glucose is usable up to this long after
     * it was typed, the validity the owner approved for a Dexcom reading (ADR 0023 C5). It is that very constant, so
     * both follow the same policy.
     */
    const val MANUAL_GLUCOSE_MAX_AGE_MS: Long = DexcomReadingValidity.MAX_AGE_MS

    /** The typed glucose has been there longer than [MANUAL_GLUCOSE_MAX_AGE_MS], or was typed after the calculation. */
    const val MANUAL_GLUCOSE_EXPIRED: String = "glucose.manual.expired"

    /**
     * ADR 0126: the shape of the saved insulin action, for the drawing of Ajustes → Cálculo: what the one IOB engine
     * says is left of a dose of one unit along its own duration, both from 0 to 1. Nothing is stored and it enters no
     * calculation. Without a valid action there is no curve.
     */
    fun actionCurve(profile: ProfileGateState?): List<Pair<Float, Float>> {
        val action = insulinAction(profile)
        val hours = (action as? Input.Provided)?.value?.diaHours?.text?.toDoubleOrNull() ?: return emptyList()
        val span = (hours * 3_600_000.0).toLong()
        if (span <= 0) return emptyList()
        val history = Input.Provided(DoseHistory("action-curve", 0, 2 * span, 0, listOf(InsulinDose("one", span, Quantity("1"), 0))))
        return (0..ACTION_CURVE_STEPS).map { step ->
            val at = span + span * step / ACTION_CURVE_STEPS
            val outcome = CandidateIob.calculate(IobRequest(at, action, history)).outcome as? IobOutcome.Computed ?: return emptyList()
            step / ACTION_CURVE_STEPS.toFloat() to outcome.units.toFloat()
        }
    }

    /** Points of [actionCurve]; drawing only. */
    private const val ACTION_CURVE_STEPS = 60

    /**
     * ADR 0084: the latest Dexcom reading as Bolo's glucose card says it at an instant: its value, how old it is and
     * whether it is still current (ADR 0023 C5). Null when there is no reading to age (still reading, withheld, none).
     * [trend] is its sensor arrow (ADR 0090), null when the reading carries no direction.
     */
    data class DexcomGlucoseAge(val valueMgDl: Int, val ageMs: Long, val current: Boolean, val trend: SensorTrend? = null)

    fun dexcomGlucoseAge(presentation: LatestReadingPresentation?, atEpochMs: Long): DexcomGlucoseAge? =
        (presentation as? LatestReadingPresentation.Reading)?.let {
            DexcomGlucoseAge(it.valueMgDl, atEpochMs - it.measuredAtEpochMs, it.freshnessAt(atEpochMs) == ReadingFreshness.CURRENT,
                (SensorTrends.fromLiteral(it.trendLiteral) as? Input.Provided)?.value)
        }

    /** How old a typed glucose is at an instant and whether it can still be used. */
    data class ManualGlucoseAge(val ageMs: Long, val usable: Boolean)

    /** Null when no glucose is typed or its entry instant is unknown: there is nothing whose age to tell. */
    fun manualGlucoseAge(form: TestCalculationForm, atEpochMs: Long): ManualGlucoseAge? {
        if (form.glucoseMgDl.isBlank()) return null
        val enteredAt = form.glucoseEnteredAtEpochMs ?: return null
        // Both instants are wall-clock milliseconds of this device; their difference cannot overflow.
        val age = atEpochMs - enteredAt
        return ManualGlucoseAge(age, age in 0..MANUAL_GLUCOSE_MAX_AGE_MS)
    }

    /**
     * The typed glucose at the calculation instant [atEpochMs]. An expired one is unavailable, never a value: the meal
     * is dosed without a correction and the result says so (ADR 0039), as with an expired Dexcom reading. One that is not
     * a number, or whose entry instant is unknown, blocks in the engine (ADR 0082).
     */
    private fun manualGlucose(form: TestCalculationForm, atEpochMs: Long): Input<GlucoseValue> =
        when (val value = quantity(form.glucoseMgDl, "glucose.manual")) {
            is Input.Unavailable -> value
            is Input.Provided -> {
                val enteredAt = form.glucoseEnteredAtEpochMs
                    ?: return Input.Unavailable(GlucoseCauses.MANUAL_ENTRY_TIME_UNKNOWN)
                if (manualGlucoseAge(form, atEpochMs)?.usable != true) return Input.Unavailable(MANUAL_GLUCOSE_EXPIRED)
                Input.Provided(GlucoseValue(value.value, GlucoseUnitCode.MG_DL, GlucoseOrigin.MANUAL_ENTRY, enteredAt,
                    measurementTimeVerified = false, sourceReference = "manual_entry"))
            }
        }

    fun profile(state: ProfileGateState?): Input<ProfileSnapshot> = when (state) {
        null, ProfileGateState.ReadPending -> Input.Unavailable("profile.read.pending")
        is ProfileGateState.Unreadable -> Input.Unavailable("profile.unreadable")
        is ProfileGateState.Missing -> Input.Unavailable("profile.missing")
        is ProfileGateState.Evaluated -> {
            val latest = state.latest
            val content = latest.content
            Input.Provided(ProfileSnapshot(
                version = latest.version,
                fingerprintSha256 = latest.contentSha256,
                dataConfirmed = state.confirmation is VersionConfirmation.Active,
                glucoseUnit = when (val unit = content.glucoseUnit) {
                    Setting.NotConfigured -> Input.Unavailable("profile.glucose_unit.not_configured")
                    is Setting.Declared -> Input.Provided(when (unit.value) {
                        GlucoseUnit.MG_DL -> GlucoseUnitCode.MG_DL
                        GlucoseUnit.MMOL_L -> GlucoseUnitCode.MMOL_L
                    })
                },
                timeZoneId = when (val zone = content.timeZone) {
                    Setting.NotConfigured -> Input.Unavailable("profile.time_zone.not_configured")
                    is Setting.Declared -> Input.Provided(zone.value.id)
                },
                carbRatio = segments(content.schedule(ProfileParameter.CARB_RATIO)),
                sensitivity = segments(content.schedule(ProfileParameter.INSULIN_SENSITIVITY)),
                target = segments(content.schedule(ProfileParameter.GLUCOSE_TARGET)),
                roundStep = limit(content, ProfileLimit.ROUND_STEP),
                maxBolus = limit(content, ProfileLimit.MAX_BOLUS),
                maxCorrection = limit(content, ProfileLimit.MAX_CORRECTION),
                nutritionRules = NutritionRules(
                    fiberFactor = limit(content, ProfileLimit.FIBER_FACTOR),
                    fiberThresholdG = limit(content, ProfileLimit.FIBER_THRESHOLD),
                    warsawFactorSimple = limit(content, ProfileLimit.WARSAW_FACTOR_SIMPLE),
                    warsawFactorDual = limit(content, ProfileLimit.WARSAW_FACTOR_DUAL),
                    warsawTriggerKcal = limit(content, ProfileLimit.WARSAW_TRIGGER),
                ),
                maxIob = limit(content, ProfileLimit.MAX_IOB),
                minBolusIntervalMin = limit(content, ProfileLimit.MIN_BOLUS_INTERVAL),
            ))
        }
    }

    /**
     * ADR 0066: the minute of the day that chooses the segments. The hour of the calculation, unless the person
     * declared the hour of the meal: then that wall-clock hour, and a blank or unreadable one blocks with its cause.
     */
    fun segmentMinute(state: ProfileGateState?, atEpochMs: Long, form: TestCalculationForm): Input<Int> {
        if (!form.mealTimeDeclared) return localMinute(state, atEpochMs)
        val text = form.mealTime.trim()
        if (text.isEmpty()) return Input.Unavailable("meal_time.missing")
        return declaredMinute(text)?.let { Input.Provided(it) } ?: Input.Unavailable("meal_time.invalid")
    }

    /** `h:mm` or `hh:mm`, 0:00 to 23:59; anything else is not an hour. */
    fun declaredMinute(text: String): Int? {
        val match = Regex("([0-9]{1,2}):([0-9]{2})").matchEntire(text.trim()) ?: return null
        val hour = match.groupValues[1].toInt()
        val minute = match.groupValues[2].toInt()
        return if (hour <= 23 && minute <= 59) hour * 60 + minute else null
    }

    /**
     * The carbohydrate-ratio segment [minute] falls in, as `(startMinute, endMinute)`, for showing which one a
     * calculation will use. Display only: the engine chooses the segment itself from the same minute.
     */
    fun ratioSegment(profile: Input<ProfileSnapshot>, minute: Input<Int>): Pair<Int, Int>? {
        val at = (minute as? Input.Provided)?.value ?: return null
        return (profile as? Input.Provided)?.value?.carbRatio?.firstOrNull { at >= it.startMinute && at < it.endMinute }
            ?.let { it.startMinute to it.endMinute }
    }

    /** The local wall-clock minute in the profile's own zone. A missing or unknown zone blocks segment selection. */
    fun localMinute(state: ProfileGateState?, atEpochMs: Long): Input<Int> {
        val evaluated = state as? ProfileGateState.Evaluated ?: return Input.Unavailable("profile.time_zone.unavailable")
        val zone = when (val declared = evaluated.latest.content.timeZone) {
            Setting.NotConfigured -> return Input.Unavailable("profile.time_zone.not_configured")
            is Setting.Declared -> try {
                ZoneId.of(declared.value.id)
            } catch (_: DateTimeException) {
                return Input.Unavailable("profile.time_zone.unrecognized")
            }
        }
        val local = Instant.ofEpochMilli(atEpochMs).atZone(zone)
        return Input.Provided(local.hour * 60 + local.minute)
    }

    /**
     * Only a reading that is current can be used (owner decision of 2026-11-28: up to 10 minutes after its measurement,
     * the producer timestamp). [atEpochMs] is the calculation instant: a reading that was current when the screen read
     * it and has expired since is not used. Without it, as in the dependencies of a stored result, the freshness is
     * that of the read. An expired reading is unavailable, never a value.
     */
    fun dexcomGlucose(presentation: LatestReadingPresentation?, atEpochMs: Long? = null): Input<GlucoseValue> = when (presentation) {
        null -> Input.Unavailable("glucose.dexcom.read_pending")
        is LatestReadingPresentation.Reading -> if ((atEpochMs?.let { presentation.freshnessAt(it) } ?: presentation.freshness) !=
            ReadingFreshness.CURRENT) {
            Input.Unavailable("glucose.${ReadingFreshness.EXPIRED.code}")
        } else Input.Provided(GlucoseValue(Quantity(presentation.valueMgDl.toString()),
            GlucoseUnitCode.MG_DL, GlucoseOrigin.DEXCOM_PERMISSION_SET, presentation.measuredAtEpochMs,
            measurementTimeVerified = presentation.measurementTimeVerified,
            sourceReference = when (val provenance = presentation.provenance) {
                is ApprovedPermissionSet -> "${provenance.code}:${provenance.policyVersion}:${provenance.holderSetSha256}"
                is AuthenticatedSender -> "${provenance.code}:${provenance.packageName}@${provenance.versionCode}"
            } + ":tx=${presentation.transmitterShort}:validity=${DexcomReadingValidity.POLICY_VERSION}"))
        is LatestReadingPresentation.Withheld -> Input.Unavailable("glucose.${presentation.cause.code}")
        is LatestReadingPresentation.NoReading -> Input.Unavailable("glucose.${presentation.cause.code}")
    }

    /**
     * Carbohydrates of the pinned meal revision, only when it is current and its basis is total grams. For an imported
     * meal (ADR 0064) they are the new grams only, what the doses noted for it do not cover yet, read from [doses].
     */
    fun mealCarbs(selection: MealSelection?, doses: LedgerRead? = null): Input<CarbsValue> = when (selection) {
        is MealSelection.Reviewed -> when {
            selection.obsolete -> Input.Unavailable("meal.selection.obsolete")
            selection.snapshot.content.basis != NutritionBasis.TOTAL_GRAMS -> Input.Unavailable("meal.basis.not_total_grams")
            else -> MealCoverage.input(MealCoverage.state(selection, doses)) { it.carbs }
                ?.map { CarbsValue(it, CarbsOrigin.MEAL_REVISION) } ?: when (val carbs = selection.snapshot.content.carbs) {
                DraftField.Missing -> Input.Unavailable("meal.carbs.missing")
                is DraftField.Entered -> quantity(carbs.text, "meal.carbs").map { CarbsValue(it, CarbsOrigin.MEAL_REVISION) }
            }
        }
        null -> Input.Unavailable("meal.selection.read_pending")
        MealSelection.Missing -> Input.Unavailable("meal.selection.missing")
        is MealSelection.Failed -> Input.Unavailable("meal.selection.unreadable")
    }

    /**
     * Fibre, fat and protein of the pinned meal revision, under the same conditions as its carbohydrates. A field the
     * revision does not have stays unknown: it is never read as zero. For an imported meal they are the new grams only
     * (ADR 0064), as its carbohydrates.
     */
    fun mealNutrition(selection: MealSelection?, doses: LedgerRead? = null): MealNutrition {
        val coverage = MealCoverage.state(selection, doses)
        fun field(name: String, read: (org.bolusai.meals.MealContent) -> DraftField,
                  pick: (org.bolusai.engine.coverage.MealNutrients) -> org.bolusai.engine.coverage.NutrientGrams):
            Input<Quantity> = when (selection) {
            is MealSelection.Reviewed -> when {
                selection.obsolete -> Input.Unavailable("meal.selection.obsolete")
                selection.snapshot.content.basis != NutritionBasis.TOTAL_GRAMS -> Input.Unavailable("meal.basis.not_total_grams")
                else -> MealCoverage.input(coverage, pick) ?: when (val value = read(selection.snapshot.content)) {
                    DraftField.Missing -> Input.Unavailable("meal.$name.missing")
                    is DraftField.Entered -> quantity(value.text, "meal.$name")
                }
            }
            null -> Input.Unavailable("meal.selection.read_pending")
            MealSelection.Missing -> Input.Unavailable("meal.selection.missing")
            is MealSelection.Failed -> Input.Unavailable("meal.selection.unreadable")
        }
        return MealNutrition(field("fiber", { it.fiber }) { it.fiber }, field("fat", { it.fat }) { it.fat },
            field("protein", { it.protein }) { it.protein })
    }

    /** A schema 1 version has no limits: unknown, never filled in from another version or a default. */
    private fun limit(content: ProfileContent, limit: ProfileLimit): Input<Quantity> = when (val value = content.limit(limit)) {
        null -> Input.Unavailable("profile.${limit.code}.not_in_schema")
        ProfileValue.NotConfigured -> Input.Unavailable("profile.${limit.code}.not_configured")
        is ProfileValue.Entered -> Input.Provided(Quantity(value.decimal.text))
    }

    fun segments(schedule: ParameterSchedule): List<SegmentValue> = schedule.segments.map {
        SegmentValue(it.startMinute, it.endMinute, when (val value = it.value) {
            ProfileValue.NotConfigured -> Input.Unavailable("profile.value.not_configured")
            is ProfileValue.Entered -> Input.Provided(Quantity(value.decimal.text))
        })
    }

    private fun quantity(text: String, field: String, absent: String = "$field.missing", blankIsZero: Boolean = false):
        Input<Quantity> = when (val parsed = DecimalInputs.parse(text)) {
            DecimalInput.Blank -> if (blankIsZero) Input.Provided(Quantity("0")) else Input.Unavailable(absent)
            is DecimalInput.Invalid -> Input.Unavailable("$field.invalid")
            is DecimalInput.Valid -> Input.Provided(Quantity(parsed.value.text))
        }

    private inline fun <T, R> Input<T>.map(transform: (T) -> R): Input<R> = when (this) {
        is Input.Unavailable -> this
        is Input.Provided -> Input.Provided(transform(value))
    }
}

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
        data class Ledger(override val request: IobRequest, override val result: IobResult) : Source {
            /** The IOB the ledger computed, for the header of the IOB card. */
            val units: Double get() = (result.outcome as IobOutcome.Computed).units
        }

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
