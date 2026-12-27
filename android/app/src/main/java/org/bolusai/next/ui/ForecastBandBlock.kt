package org.bolusai.next.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.lifecycle.ViewModel
import org.bolusai.dexcomg7.GlucoseChartPresentation
import org.bolusai.dexcomg7.LatestReadingPresentation
import org.bolusai.dexcomg7.NoReadingCause
import org.bolusai.dexcomg7.ReadingFreshness
import org.bolusai.engine.candidate.Input
import org.bolusai.engine.forecast.BandOutcome
import org.bolusai.engine.forecast.BandRequest
import org.bolusai.engine.forecast.BenchOutcome
import org.bolusai.engine.forecast.BenchRow
import org.bolusai.engine.forecast.EventLog
import org.bolusai.engine.forecast.ForecastBench
import org.bolusai.engine.forecast.FormulaCandidate
import org.bolusai.engine.forecast.FormulaCandidateRules
import org.bolusai.engine.forecast.FormulaCandidates
import org.bolusai.engine.forecast.FormulaInputs
import org.bolusai.engine.forecast.FormulaTerms
import org.bolusai.engine.forecast.BandPoint
import org.bolusai.engine.forecast.GlucoseBand
import org.bolusai.engine.forecast.GlucoseOutcomeCauses
import org.bolusai.engine.forecast.GlucoseOutcomeRules
import org.bolusai.engine.forecast.GlucoseOutcomes
import org.bolusai.engine.forecast.GlucoseSample
import org.bolusai.engine.forecast.GlucoseTrend
import org.bolusai.engine.forecast.GlucoseTrendCauses
import org.bolusai.engine.forecast.GlucoseTrendLine
import org.bolusai.engine.forecast.GlucoseTrendRules
import org.bolusai.engine.forecast.MealCarbs
import org.bolusai.engine.forecast.MealCarbsLog
import org.bolusai.engine.forecast.MealPath
import org.bolusai.engine.forecast.MealPathApplied
import org.bolusai.engine.forecast.MealPathCauses
import org.bolusai.engine.forecast.MealPathInput
import org.bolusai.engine.forecast.MealPathRecords
import org.bolusai.engine.forecast.MealPathRules
import org.bolusai.engine.forecast.MealPathSeedInput
import org.bolusai.engine.forecast.MealPathStatistics
import org.bolusai.engine.forecast.MealSlot
import org.bolusai.engine.forecast.OutcomeContext
import org.bolusai.engine.forecast.OutcomePercentiles
import org.bolusai.engine.forecast.OutcomePeriod
import org.bolusai.engine.forecast.OutcomeRecords
import org.bolusai.engine.forecast.OutcomeSeed
import org.bolusai.engine.forecast.OutcomeStatistics
import org.bolusai.engine.forecast.SeedInput
import org.bolusai.engine.forecast.TrendFit
import org.bolusai.engine.forecast.TrendHorizon
import org.bolusai.engine.forecast.TrendOutcome
import org.bolusai.engine.forecast.TrendRequest
import org.bolusai.insulin.LedgerRead
import org.bolusai.meallog.MealLogRead
import org.bolusai.next.application.MealActivity
import org.bolusai.next.application.TestCalculation
import org.bolusai.next.forecast.MealPathSeedCodes
import org.bolusai.next.forecast.MealPathSeedIntake
import org.bolusai.next.forecast.MealPathSeedRead
import org.bolusai.next.forecast.OutcomeSeedCodes
import org.bolusai.profile.ProfileGateState
import org.bolusai.next.forecast.SeedIntake
import org.bolusai.next.forecast.SeedRead
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One read of what the band needs (ADR 0057): every stored reading that the chart would draw, and the seed; and the seed
 * of the meal path (ADR 0093).
 */
internal data class OutcomeHistoryRead(val series: GlucoseChartPresentation, val seed: SeedIntake,
                                       val mealPathSeed: MealPathSeedIntake)

/**
 * The formula candidates as the bench measured them (ADR 0063). [unavailable] is why there is none; [profileCause] why
 * the settings of now give them no sensitivity or ratio, or null.
 */
internal class FormulaBenches(val measured: List<Pair<FormulaCandidate, ForecastBench>>, val unavailable: String?,
                              val profileCause: String?)

/**
 * The trend line as Diagnóstico shows it (ADR 0076): its fit over every reading of the window and the bench of the
 * same line fitted without the last quarter, measured on that quarter.
 */
internal class TrendBench(val fit: TrendFit, val holdout: ForecastBench)

/**
 * ADR 0093: the cells of the meal path as Diagnóstico shows them and the line with the path fitted without the last
 * quarter of the window, measured on that quarter.
 */
internal class MealPathBench(val statistics: MealPathStatistics, val holdout: ForecastBench)

/** Everything the bench of Diagnóstico shows, computed once off the main thread. */
internal class BenchSet(val persistence: ForecastBench, val median: ForecastBench?, val formulas: FormulaBenches,
                        val trend: TrendBench, val mealPath: MealPathBench? = null)

/**
 * The local records as the inputs of the single engine (ADR 0057). It only translates: an unread or unreadable source
 * is [Input.Unavailable] with a stable cause, never an empty list, and an expired reading is never the current glucose.
 * The dose and meal causes are the ones the IOB and the COB of Inicio use, so every screen names them alike.
 */
internal object OutcomeInputs {
    const val READINGS_PENDING = "glucose_history.read_pending"
    const val READINGS_UNREADABLE = "glucose_history.unreadable"
    const val SEED_PENDING = "forecast_seed.read_pending"
    const val CURRENT_PENDING = "glucose.read_pending"
    const val CURRENT_EXPIRED = "glucose.expired"
    const val CURRENT_WITHHELD = "glucose.withheld"
    const val CURRENT_MISSING = "glucose.no_reading"
    /** The fit of the trend line is computed off the main thread; until the first one lands there is none. */
    const val TREND_PENDING = "trend.fit.read_pending"
    /** ADR 0093: the cells of the meal path are computed off the main thread too. */
    const val MEAL_PATH_PENDING = "meal_path.read_pending"
    /** ADR 0093: carbohydrates of a meal that are not a non-negative decimal. Never 0 g, never the usual ones. */
    const val MEAL_CARBS_UNREADABLE = "meal_path.meal_carbs_unreadable"

    fun samples(series: GlucoseChartPresentation?): Input<List<GlucoseSample>> = when (series) {
        null -> Input.Unavailable(READINGS_PENDING)
        is GlucoseChartPresentation.Unavailable -> Input.Unavailable(READINGS_UNREADABLE)
        is GlucoseChartPresentation.Series -> Input.Provided(series.points.map { GlucoseSample(it.measuredAtEpochMs, it.valueMgDl) })
    }

    /** Every dose in force is an event; the ledger vouches from the instant the user started it. */
    fun doseEvents(doses: LedgerRead?): Input<EventLog> = when (doses) {
        null -> Input.Unavailable("iob.history.read_pending")
        is LedgerRead.Failed -> Input.Unavailable("iob.history.unreadable")
        is LedgerRead.Available -> when (val since = doses.state.trackingSinceEpochMs) {
            null -> Input.Unavailable("iob.history.tracking_not_started")
            else -> Input.Provided(EventLog(since, doses.state.doses.map { it.takenAtEpochMs }))
        }
    }

    /** Every meal in force is an event, whatever it had: the measurement counted every noted treatment. */
    fun mealEvents(meals: MealLogRead?): Input<EventLog> = when (meals) {
        null -> Input.Unavailable("cob.history.read_pending")
        is MealLogRead.Failed -> Input.Unavailable("cob.history.unreadable")
        is MealLogRead.Available -> when (val since = meals.state.trackingSinceEpochMs) {
            null -> Input.Unavailable("cob.history.tracking_not_started")
            else -> Input.Provided(EventLog(since, meals.state.meals.map { it.takenAtEpochMs }))
        }
    }

    /**
     * ADR 0093: every meal in force with its carbohydrates, as the meal log states them (the same log COB and the band
     * read). Carbohydrates that are not a non-negative decimal stay unknown for that meal; the log vouches from the
     * instant the user started it.
     */
    fun mealCarbs(meals: MealLogRead?): Input<MealCarbsLog> = when (meals) {
        null -> Input.Unavailable("cob.history.read_pending")
        is MealLogRead.Failed -> Input.Unavailable("cob.history.unreadable")
        is MealLogRead.Available -> when (val since = meals.state.trackingSinceEpochMs) {
            null -> Input.Unavailable("cob.history.tracking_not_started")
            else -> Input.Provided(MealCarbsLog(since, meals.state.meals.map { MealCarbs(it.takenAtEpochMs, grams(it.carbsText)) }))
        }
    }

    private fun grams(text: String): Double? = try {
        BigDecimal(text).takeIf { it.signum() >= 0 }?.toDouble()?.takeIf { it.isFinite() }
    } catch (_: NumberFormatException) {
        null
    }

    fun mealPathSeed(read: MealPathSeedRead?): MealPathSeedInput = when (read) {
        null -> MealPathSeedInput.Unavailable(MealPathSeedCodes.READ_PENDING)
        MealPathSeedRead.None -> MealPathSeedInput.None
        is MealPathSeedRead.Loaded -> MealPathSeedInput.Loaded(read.seed)
        is MealPathSeedRead.Failed -> MealPathSeedInput.Unavailable(read.code)
    }

    /**
     * ADR 0093: the local hour of an instant in the time zone declared in the settings, the one the bolus engine uses.
     * Without it the slot of a meal is unknown, never the phone's zone by default.
     */
    fun localHour(profile: ProfileGateState?, atEpochMs: Long): Input<Int> = when (val minute = TestCalculation.localMinute(profile, atEpochMs)) {
        is Input.Unavailable -> minute
        is Input.Provided -> Input.Provided(minute.value / 60)
    }

    fun mealPathRecords(read: OutcomeHistoryRead?, atEpochMs: Long, meals: MealLogRead?, profile: ProfileGateState?): MealPathRecords =
        MealPathRecords(atEpochMs, samples(read?.series), mealCarbs(meals)) { localHour(profile, it) }

    /** What the trend line needs to add the path of the last meal (ADR 0093). */
    fun mealPathInput(statistics: MealPathStatistics, meals: MealLogRead?, profile: ProfileGateState?): MealPathInput =
        MealPathInput(statistics, mealCarbs(meals)) { localHour(profile, it) }

    fun seed(read: SeedRead?): SeedInput = when (read) {
        null -> SeedInput.Unavailable(SEED_PENDING)
        SeedRead.None -> SeedInput.None
        is SeedRead.Loaded -> SeedInput.Loaded(read.seed)
        is SeedRead.Failed -> SeedInput.Unavailable(read.code)
    }

    /** The current glucose: only a reading that is current at [nowEpochMs] under the approved validity (ADR 0023, C5). */
    fun current(latest: LatestReadingPresentation?, nowEpochMs: Long): Input<GlucoseSample> = when (latest) {
        null -> Input.Unavailable(CURRENT_PENDING)
        is LatestReadingPresentation.Withheld -> Input.Unavailable(CURRENT_WITHHELD)
        is LatestReadingPresentation.NoReading -> Input.Unavailable(CURRENT_MISSING)
        is LatestReadingPresentation.Reading -> if (latest.freshnessAt(nowEpochMs) == ReadingFreshness.CURRENT) {
            Input.Provided(GlucoseSample(latest.measuredAtEpochMs, latest.valueMgDl))
        } else Input.Unavailable(CURRENT_EXPIRED)
    }

    fun bandRequest(latest: LatestReadingPresentation?, nowEpochMs: Long, doses: LedgerRead?, meals: MealLogRead?): BandRequest =
        BandRequest(nowEpochMs, current(latest, nowEpochMs), doseEvents(doses), mealEvents(meals))

    /** What the trend line reads at its instant (ADR 0076): the current glucose, the stored readings and the two logs. */
    fun trendRequest(latest: LatestReadingPresentation?, read: OutcomeHistoryRead?, nowEpochMs: Long, doses: LedgerRead?,
                     meals: MealLogRead?): TrendRequest =
        TrendRequest(nowEpochMs, current(latest, nowEpochMs), samples(read?.series), doseEvents(doses), mealEvents(meals))

    fun records(read: OutcomeHistoryRead?, atEpochMs: Long, doses: LedgerRead?, meals: MealLogRead?): OutcomeRecords =
        OutcomeRecords(atEpochMs, samples(read?.series), doseEvents(doses), mealEvents(meals))

    /**
     * What the formula candidates read (ADR 0063): the insulin action, sensitivity and ratio of the settings of now and
     * the two local logs, as the IOB and the COB of Inicio get them. Nothing is filled in.
     */
    fun formula(profile: ProfileGateState?, atEpochMs: Long, doses: LedgerRead?, meals: MealLogRead?): FormulaInputs =
        FormulaInputs(TestCalculation.insulinAction(profile), TestCalculation.doseHistory(atEpochMs, doses, TestCalculation.novoRapidPeak(profile)),
            MealActivity.carbHistory(atEpochMs, meals), TestCalculation.profile(profile)) { TestCalculation.localMinute(profile, it) }

    /**
     * «Stays as it is», the median of the band where there is one, every formula candidate and the trend line, over the
     * same records; with [mealPath] and its [mealPathSeed], the line with the path of the meals too (ADR 0093).
     */
    fun benches(records: OutcomeRecords, statistics: OutcomeStatistics, formula: FormulaInputs, mealPath: MealPathRecords? = null,
                mealPathSeed: MealPathSeedInput? = null): BenchSet = BenchSet(
        GlucoseOutcomes.bench(records, GlucoseOutcomes.PERSISTENCE),
        (statistics as? OutcomeStatistics.Computed)?.let { GlucoseOutcomes.bench(records, GlucoseOutcomes.bandMedian(it)) },
        FormulaBenches(FormulaCandidates.build(formula).map { it to GlucoseOutcomes.bench(records, it.candidate) },
            FormulaCandidates.unavailable(formula), FormulaCandidates.profileCause(formula, records.nowEpochMs)),
        TrendBench(GlucoseTrend.fit(records), GlucoseOutcomes.bench(records, GlucoseTrend.holdout(records))),
        if (mealPath == null || mealPathSeed == null) null else MealPathBench(MealPath.collect(mealPath, mealPathSeed),
            GlucoseOutcomes.bench(records, MealPath.holdout(mealPath, mealPathSeed))))
}

/**
 * Read-only access to the history the band and the bench are computed from. The read runs off the main thread with the
 * injected clock; the statistics are computed by the single engine once per read and per state of the two logs.
 */
internal class GlucoseOutcomeModel(private val reader: (Long) -> OutcomeHistoryRead, private val clock: () -> Long) : ViewModel() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val disposed = AtomicBoolean(false)
    private var token = 0
    private var readAtEpochMs = 0L
    private var cached: Cached? = null

    private class Cached(val read: OutcomeHistoryRead?, val doses: LedgerRead?, val meals: MealLogRead?,
                         val records: OutcomeRecords, val statistics: OutcomeStatistics)

    /** Null while the first read runs. */
    var state: OutcomeHistoryRead? = null
        private set
    var changed: (() -> Unit)? = null

    /** Entry and resume. The previous read stays until the new one lands: a history does not go stale in seconds. */
    fun load() {
        if (disposed.get()) return
        val current = ++token
        worker.execute {
            val at = clock()
            val next = try {
                reader(at)
            } catch (_: Exception) {
                OutcomeHistoryRead(GlucoseChartPresentation.Unavailable(NoReadingCause.LOG_UNREADABLE, "glucose_history.read_failed"),
                    SeedIntake(SeedRead.Failed(OutcomeSeedCodes.READ_FAILED)),
                    MealPathSeedIntake(MealPathSeedRead.Failed(MealPathSeedCodes.READ_FAILED)))
            }
            main.post {
                if (disposed.get() || current != token) return@post
                state = next
                readAtEpochMs = at
                changed?.invoke()
            }
        }
    }

    private fun cached(doses: LedgerRead?, meals: MealLogRead?): Cached {
        cached?.let { if (it.read === state && it.doses === doses && it.meals === meals) return it }
        val records = OutcomeInputs.records(state, readAtEpochMs, doses, meals)
        return Cached(state, doses, meals, records, GlucoseOutcomes.collect(records, OutcomeInputs.seed(state?.seed?.read)))
            .also { cached = it }
    }

    fun statistics(doses: LedgerRead?, meals: MealLogRead?): OutcomeStatistics = cached(doses, meals).statistics

    private var trendRunning: Cached? = null
    private var trendDone: Pair<Cached, TrendFit>? = null

    /**
     * The fit of the trend line (ADR 0076). Going through up to ninety days of readings takes too long for the main
     * thread: it runs once per read and per state of the two logs and [changed] is called when it lands. Until then
     * the previous fit stays, since one more reading barely moves it; before the first one there is none.
     */
    fun trend(doses: LedgerRead?, meals: MealLogRead?): TrendFit {
        val key = cached(doses, meals)
        trendDone?.let { if (it.first === key) return it.second }
        if (trendRunning !== key && !disposed.get()) {
            trendRunning = key
            worker.execute {
                val fit = GlucoseTrend.fit(key.records)
                main.post {
                    if (disposed.get() || trendRunning !== key) return@post
                    trendDone = key to fit
                    changed?.invoke()
                }
            }
        }
        return trendDone?.second ?: TrendFit.Blocked(listOf(OutcomeInputs.TREND_PENDING))
    }

    private class PathKey(val cached: Cached, val profile: ProfileGateState?) {
        fun same(other: PathKey?) = other != null && other.cached === cached && other.profile == profile
    }

    private var pathRunning: PathKey? = null
    private var pathDone: Pair<PathKey, MealPathStatistics>? = null

    /**
     * ADR 0093: the cells of the meal path, from the same read and logs as the fit and the local hour of the settings.
     * Like the fit it goes through up to ninety days of readings: it runs off the main thread once per read, per state
     * of the two logs and per settings, and [changed] is called when it lands. The previous cells stay until then;
     * before the first there are none, and the line is the one without the path.
     */
    fun mealPath(doses: LedgerRead?, meals: MealLogRead?, profile: ProfileGateState?): MealPathStatistics {
        val key = PathKey(cached(doses, meals), profile)
        pathDone?.let { if (key.same(it.first)) return it.second }
        if (!key.same(pathRunning) && !disposed.get()) {
            pathRunning = key
            worker.execute {
                val statistics = MealPath.collect(OutcomeInputs.mealPathRecords(key.cached.read, key.cached.records.nowEpochMs,
                    meals, profile), OutcomeInputs.mealPathSeed(key.cached.read?.mealPathSeed?.read))
                main.post {
                    if (disposed.get() || pathRunning !== key) return@post
                    pathDone = key to statistics
                    changed?.invoke()
                }
            }
        }
        return pathDone?.second ?: MealPathStatistics.Blocked(listOf(OutcomeInputs.MEAL_PATH_PENDING))
    }

    private class BenchKey(val cached: Cached, val profile: ProfileGateState?) {
        fun same(other: BenchKey?) = other != null && other.cached === cached && other.profile == profile
    }

    private var benchRunning: BenchKey? = null
    private var benchDone: Pair<BenchKey, BenchSet>? = null

    /**
     * The bench of Diagnóstico (ADR 0057, phase 2; ADR 0063). Measuring every formula candidate over every stored
     * reading takes too long for the main thread: it runs once per read, per state of the two logs and per settings, and
     * this is null until it lands, when [changed] is called.
     */
    fun benches(doses: LedgerRead?, meals: MealLogRead?, profile: ProfileGateState?): BenchSet? {
        val key = BenchKey(cached(doses, meals), profile)
        benchDone?.let { if (key.same(it.first)) return it.second }
        if (key.same(benchRunning) || disposed.get()) return null
        benchRunning = key
        val at = readAtEpochMs
        worker.execute {
            val set = OutcomeInputs.benches(key.cached.records, key.cached.statistics, OutcomeInputs.formula(profile, at, doses, meals),
                OutcomeInputs.mealPathRecords(key.cached.read, at, meals, profile),
                OutcomeInputs.mealPathSeed(key.cached.read?.mealPathSeed?.read))
            main.post {
                if (disposed.get() || benchRunning !== key) return@post
                benchDone = key to set
                changed?.invoke()
            }
        }
        return null
    }

    override fun onCleared() {
        disposed.set(true)
        worker.shutdown()
    }
}

/**
 * What the drawn band needs, everything in 0..1: [area] is the closed outline of the shaded zone already cut to the
 * scale, [median] the pieces of the median inside it, [start] the current glucose or null when it is off the scale.
 * [cutHigh] and [cutLow] are where the zone was cut, or null.
 */
internal data class ForecastBandPlot(
    val area: List<ChartDot>,
    val median: List<List<ChartDot>>,
    val start: ChartDot?,
    val valueTicks: List<ChartTick>,
    val timeTicks: List<ChartTick>,
    val cutHigh: Float?,
    val cutLow: Float?,
    /** ADR 0126: the glucose and the time the 0..1 of this plot stand for, to draw it after the readings of Inicio. */
    val frame: PlotFrame? = null,
)

/**
 * The card «Glucosa futura»: [plot] is null when there is no band; [lines] always say what is shown or why not.
 * [heading] says whether the estimate goes towards a low or a high (ADR 0080): its first line is then shown in red.
 */
internal data class ForecastBandData(val plot: ForecastBandPlot?, val lines: List<String>,
                                     val heading: GlucoseHeading = GlucoseHeading.IN_RANGE)

/**
 * ADR 0080: where a glucose stands against the limits the glucose alerts already use (`CandidateGlucoseAlertRules`,
 * traced from Legacy `e48c4ab`): out of range below 70 or from 180 mg/dL, in red; near them from 70 to 90 or from 160
 * to 179 mg/dL, in orange. No new limit is made up. Colour only: it changes no dose and raises no alert.
 */
internal enum class GlucoseHeading(val ink: Int?) {
    IN_RANGE(null), NEAR_LIMIT(org.bolusai.next.R.color.glucose_near), OUT_OF_RANGE(org.bolusai.next.R.color.glucose_out);

    companion object {
        private val rules = org.bolusai.engine.alerts.CandidateGlucoseAlertRules

        fun of(mgDl: Double): GlucoseHeading = when {
            mgDl < rules.PREDICTED_LOW_BELOW_MGDL || mgDl >= rules.HIGH_AT_OR_ABOVE_MGDL -> OUT_OF_RANGE
            mgDl <= rules.DROP_PREDICTED_AT_OR_BELOW_MGDL || mgDl >= rules.RISE_PREDICTED_AT_OR_ABOVE_MGDL -> NEAR_LIMIT
            else -> IN_RANGE
        }

        /** The furthest any of [values] goes. */
        fun worst(values: List<Double>): GlucoseHeading = values.map(::of).maxByOrNull { it.ordinal } ?: IN_RANGE
    }
}

/**
 * Pure text and geometry of the band «lo que suele pasar» (ADR 0057, phase 3 of the forecast chart plan). It only
 * places what the single engine computed. No line of a formula is drawn, nothing is labelled as confidence or as a
 * prediction, and a band that leaves 40-400 mg/dL is cut there and marked, never flattened.
 */
internal object ForecastBandBlock {
    const val EXPLANATION = "Es el margen en el que ha caído 8 de cada 10 veces, no una predicción de una cifra."
    const val CUT = "Fuera de escala: la banda se corta en 40–400 mg/dL."
    /** The mark drawn on the edge where the zone was cut. */
    const val CUT_LABEL = "fuera de escala"
    const val NEXT = "Next"
    /** ADR 0078: the cases of the seed are named for what they are; the origin of the file is in Diagnóstico. */
    const val IMPORTED = "datos importados"

    /** Spacing of the value scale and its least span, mg/dL. Technical presentation constants, as in the glucose chart. */
    const val VALUE_STEP = 50
    const val MIN_VALUE_SPAN = 100

    private val clock = DateTimeFormatter.ofPattern("HH:mm")
    private val day = DateTimeFormatter.ofPattern("dd/MM/yyyy")
    private val LOW = GlucoseOutcomeRules.SCALE_MIN_MG_DL.toDouble()
    private val HIGH = GlucoseOutcomeRules.SCALE_MAX_MG_DL.toDouble()

    fun label(context: OutcomeContext): String = when (context) {
        OutcomeContext.JUST_AFTER_EVENT -> "justo después de una dosis o una comida"
        OutcomeContext.EVENT_WITHIN_3H -> "con una dosis o una comida en las últimas 3 h"
        OutcomeContext.QUIET -> "en un tramo tranquilo, sin dosis ni comidas en 3 h"
    }

    /**
     * [glucoseCause] is what «Glucosa actual» says when there is no current glucose (its status and the age of the last
     * reading), so the band names the same real cause.
     */
    fun view(band: GlucoseBand, glucoseCause: String?, doses: LedgerRead?, meals: MealLogRead?, zone: ZoneId): ForecastBandData =
        when (val outcome = band.outcome) {
            is BandOutcome.Blocked ->
                ForecastBandData(null, listOf("Sin banda: ${cause(outcome.causes.first(), glucoseCause, doses, meals)}."))
            is BandOutcome.TooFewCases -> ForecastBandData(null, listOf(
                "Sin banda: faltan ${outcome.missing} situaciones parecidas ${label(outcome.context)}.",
                having(outcome.ownCases, outcome.seededCases)))
            is BandOutcome.Drawn -> {
                val last = outcome.points.last()
                ForecastBandData(plot(outcome, zone), heading = heading(outcome.points), lines = buildList {
                    add("Lo que suele pasar ${label(outcome.context)}: a las 2 h, entre ${mgDl(last.lowMgDl)} y " +
                        "${mgDl(last.highMgDl)} mg/dL (mediana ${mgDl(last.medianMgDl)}).")
                    add(basedOn(outcome.ownCases, outcome.seededCases, band.seed, outcome.ownPeriod, zone))
                    add(EXPLANATION)
                    if (outcome.outOfScale) add(CUT)
                })
            }
        }

    /**
     * The card with the trend line (ADR 0076) when there is one; otherwise the band «lo que suele pasar» as before, with
     * the real cause there is no line. While the first fit is being computed, or when the band already names the same
     * cause, nothing is added.
     */
    fun view(trend: GlucoseTrendLine, band: GlucoseBand, glucoseCause: String?, doses: LedgerRead?, meals: MealLogRead?,
             zone: ZoneId): ForecastBandData {
        val fallback = view(band, glucoseCause, doses, meals, zone)
        return when (val outcome = trend.outcome) {
            is TrendOutcome.Drawn -> trendView(outcome, zone)
            is TrendOutcome.TooFewCases -> fallback.copy(lines = fallback.lines +
                ("Sin línea de tendencia: se ajusta con ${GlucoseTrendRules.MIN_CASES / 288} días de lecturas de este teléfono " +
                    "y hay ${days(outcome.cases)}."))
            is TrendOutcome.Blocked -> {
                val code = outcome.causes.first()
                val named = (band.outcome as? BandOutcome.Blocked)?.causes?.first() == code
                if (named || code.endsWith("read_pending")) fallback
                else fallback.copy(lines = fallback.lines + "Sin línea de tendencia: ${cause(code, glucoseCause, doses, meals)}.")
            }
        }
    }

    /**
     * Owner decision of 2026-12-05: under the plot the card says the estimate and nothing else. Which margin it is, the
     * readings it was fitted with and what the line does not do are in Diagnóstico; a cut is marked on the plot itself.
     * Owner decision of 2026-12-06 (ADR 0077): the figures of the margin are not said either; the plot draws it.
     */
    private fun trendView(line: TrendOutcome.Drawn, zone: ZoneId): ForecastBandData {
        val last = line.points.last()
        return ForecastBandData(plot(line.start, line.points, zone, clock.format(Instant.ofEpochMilli(line.start.atEpochMs).atZone(zone))),
            listOf("Hacia dónde va: a las 2 h, alrededor de ${mgDl(last.medianMgDl)} mg/dL."), heading(line.points))
    }

    /** ADR 0080: the colour of the estimate is the furthest its central line goes within its 2 h. */
    fun heading(points: List<BandPoint>): GlucoseHeading = GlucoseHeading.worst(points.map { it.medianMgDl })

    /** Cases as days of readings every five minutes, one decimal with a comma, cut so it never reads as reached. Display only. */
    private fun days(cases: Int): String =
        BigDecimal(cases).divide(BigDecimal(288), 1, RoundingMode.DOWN).toPlainString().replace('.', ',')

    /** «basado en N situaciones parecidas», with the cases of the seed and those of Next told apart. */
    fun basedOn(own: Int, seeded: Int, seed: OutcomeSeed?, ownPeriod: OutcomePeriod?, zone: ZoneId): String {
        val total = "Basado en ${own + seeded} situaciones parecidas"
        val fromSeed = seed?.let { "$IMPORTED (${period(it.periodFromEpochMs, it.periodToEpochMs, zone)})" }
        val fromNext = NEXT + (ownPeriod?.let { " (${period(it.fromEpochMs, it.toEpochMs, zone)})" } ?: "")
        return when {
            seeded > 0 && own > 0 -> "$total: $seeded de $fromSeed y $own de $fromNext."
            seeded > 0 -> "$total, todas de $fromSeed."
            else -> "$total, todas de $fromNext."
        }
    }

    private fun having(own: Int, seeded: Int): String {
        val needed = GlucoseOutcomeRules.MIN_CASES
        return when {
            own + seeded == 0 -> "Todavía no hay ninguna de las $needed necesarias."
            seeded > 0 && own > 0 -> "Hay ${own + seeded} de $needed: $seeded de $IMPORTED y $own de $NEXT."
            seeded > 0 -> "Hay $seeded de $needed, todas de $IMPORTED."
            else -> "Hay $own de $needed, todas de $NEXT."
        }
    }

    /** The real cause in plain words. Codes without their own sentence are shown as they are, never hidden. */
    fun cause(code: String, glucoseCause: String?, doses: LedgerRead?, meals: MealLogRead?): String = when {
        code.endsWith("read_pending") -> "leyendo los datos"
        code.startsWith("glucose.") -> "no hay glucosa actual" + (glucoseCause?.let { " ($it)" } ?: " ($code)")
        code == OutcomeInputs.READINGS_UNREADABLE -> "no se pudieron leer las lecturas guardadas"
        code == GlucoseTrendCauses.EARLIER_READING_MISSING -> "falta la lectura de hace 15 o de hace 30 min"
        code == GlucoseTrendCauses.FIT_DEGENERATE -> "las lecturas guardadas no varían lo bastante para ajustarla"
        code == GlucoseOutcomeCauses.CONTEXT_HISTORY_SHORT ->
            "el registro de dosis o el de comidas lleva abierto menos de 3 h y aún no se sabe si es un tramo tranquilo"
        code.startsWith("iob.history") -> "no se sabe si hay dosis recientes, ${HomeSummaryText.cause(code, doses)}"
        code.startsWith("cob.history") -> "no se sabe si hay comidas recientes, ${HomeSummaryText.cobCause(code, meals)}"
        code.startsWith("forecast_seed.") -> "no se pudo leer la siembra ($code)"
        else -> "no se pudo calcular ($code)"
    }

    /** Whole mg/dL, half to even; a value off the scale is named as such, never as a figure. Display only. */
    fun mgDl(value: Double): String = when {
        value < LOW -> "menos de ${GlucoseOutcomeRules.SCALE_MIN_MG_DL}"
        value > HIGH -> "más de ${GlucoseOutcomeRules.SCALE_MAX_MG_DL}"
        else -> BigDecimal(value).setScale(0, RoundingMode.HALF_EVEN).toPlainString()
    }

    fun period(fromEpochMs: Long, toEpochMs: Long, zone: ZoneId): String {
        val from = day.format(Instant.ofEpochMilli(fromEpochMs).atZone(zone))
        val to = day.format(Instant.ofEpochMilli(toEpochMs).atZone(zone))
        return if (from == to) from else "$from–$to"
    }

    private data class P(val x: Double, val v: Double)

    private fun plot(band: BandOutcome.Drawn, zone: ZoneId): ForecastBandPlot = plot(band.start, band.points, zone, "Ahora")

    /** [startLabel] goes under [start]: «Ahora» for the band, the time of the reading for the trend line that starts at it. */
    private fun plot(start: GlucoseSample, points: List<BandPoint>, zone: ZoneId, startLabel: String): ForecastBandPlot {
        val span = (points.last().atEpochMs - start.atEpochMs).toDouble()
        fun across(epochMs: Long) = (epochMs - start.atEpochMs) / span
        val origin = P(0.0, start.mgDl.toDouble())
        val upper = listOf(origin) + points.map { P(across(it.atEpochMs), it.highMgDl) }
        val lower = listOf(origin) + points.map { P(across(it.atEpochMs), it.lowMgDl) }
        val median = listOf(origin) + points.map { P(across(it.atEpochMs), it.medianMgDl) }
        val all = (upper + lower).map { it.v }
        val floor = (kotlin.math.floor(all.min().coerceIn(LOW, HIGH) / VALUE_STEP) * VALUE_STEP).toInt()
        // The axis never goes above the scale: a narrow band near its top widens downwards instead.
        val top = minOf(maxOf((kotlin.math.ceil(all.max().coerceIn(LOW, HIGH) / VALUE_STEP) * VALUE_STEP).toInt(),
            floor + MIN_VALUE_SPAN), GlucoseOutcomeRules.SCALE_MAX_MG_DL)
        val bottom = minOf(floor, top - MIN_VALUE_SPAN)
        fun up(value: Double) = ((value - bottom) / (top - bottom)).toFloat()
        fun dot(p: P) = ChartDot(p.x.toFloat(), up(p.v))
        fun clamped(line: List<P>) = withCrossings(line).map { dot(P(it.x, it.v.coerceIn(LOW, HIGH))) }
        return ForecastBandPlot(
            area = clamped(upper) + clamped(lower).reversed(),
            median = inside(withCrossings(median)).map { piece -> piece.map(::dot) },
            start = if (origin.v in LOW..HIGH) dot(origin) else null,
            valueTicks = (bottom..top step VALUE_STEP).map { ChartTick(up(it.toDouble()), it.toString()) },
            timeTicks = listOf(ChartTick(0f, startLabel)) + points.map {
                // The clock time under the whole hours; the half hours keep their mark without a label.
                val whole = it.horizonMinutes % 60 == 0
                ChartTick(across(it.atEpochMs).toFloat(), if (whole) clock.format(Instant.ofEpochMilli(it.atEpochMs).atZone(zone)) else "")
            },
            cutHigh = if (all.any { it > HIGH }) up(HIGH) else null,
            cutLow = if (all.any { it < LOW }) up(LOW) else null,
            frame = PlotFrame(bottom, top, start.atEpochMs, points.last().atEpochMs),
        )
    }

    /** [line] with a point added wherever it crosses an edge of the scale, so a cut falls where the line really leaves. */
    private fun withCrossings(line: List<P>): List<P> = buildList {
        line.zipWithNext().forEach { (a, b) ->
            add(a)
            addAll(listOf(LOW, HIGH).filter { (a.v - it) * (b.v - it) < 0 }
                .map { edge -> P(a.x + (edge - a.v) / (b.v - a.v) * (b.x - a.x), edge) }
                .sortedBy { it.x })
        }
        add(line.last())
    }

    /** The stretches of [line] inside the scale; what lies outside is not drawn at all. */
    private fun inside(line: List<P>): List<List<P>> {
        val pieces = ArrayList<List<P>>()
        var piece = ArrayList<P>()
        for (p in line) {
            if (p.v in LOW..HIGH) piece.add(p) else {
                if (piece.size > 1) pieces += piece
                piece = ArrayList()
            }
        }
        if (piece.size > 1) pieces += piece
        return pieces
    }
}

/**
 * Pure text of the bench in Diagnóstico (ADR 0057, phase 2): the error of «stays as it is» and of the median of the
 * band against what happened, the cases of each context and the state of the seed. Technical lines; nothing is drawn.
 */
internal object ForecastBenchBlock {
    const val TITLE = "Banco de medida de la glucosa futura"
    private val stamp = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")

    fun short(context: OutcomeContext?): String = when (context) {
        null -> "todo"
        OutcomeContext.JUST_AFTER_EVENT -> "tras dosis o comida"
        OutcomeContext.EVENT_WITHIN_3H -> "con evento en 3 h"
        OutcomeContext.QUIET -> "tranquilo"
    }

    fun lines(read: OutcomeHistoryRead?, statistics: OutcomeStatistics, persistence: ForecastBench, median: ForecastBench?,
              doses: LedgerRead?, meals: MealLogRead?, zone: ZoneId, formulas: FormulaBenches? = null,
              trend: TrendBench? = null, mealPath: MealPathBench? = null, line: GlucoseTrendLine? = null,
              mealSeed: MealPathSeedIntake? = null): List<String> = buildList {
        addAll(seed(read?.seed, zone))
        when (statistics) {
            is OutcomeStatistics.Blocked ->
                add("Banda: sin casos — ${ForecastBandBlock.cause(statistics.causes.first(), null, doses, meals)}.")
            is OutcomeStatistics.Computed -> OutcomeContext.entries.forEach { context ->
                val fewest = GlucoseOutcomeRules.BAND_HORIZONS_MINUTES.map { statistics.of(context, it) }.minBy { it.cases }
                val missing = (fewest.percentiles as? OutcomePercentiles.TooFew)?.let { ", faltan ${it.missing}" } ?: ""
                add("Banda · ${short(context)}: ${fewest.cases} casos (${fewest.seededCases} de la siembra, " +
                    "${fewest.ownCases} de Next)$missing")
            }
        }
        when (val outcome = persistence.outcome) {
            is BenchOutcome.Blocked ->
                add("Banco de medida: sin medir — ${ForecastBandBlock.cause(outcome.causes.first(), null, doses, meals)}.")
            is BenchOutcome.Measured -> {
                add(outcome.period?.let {
                    "Banco de medida con los registros de Next (${ForecastBandBlock.period(it.fromEpochMs, it.toEpochMs, zone)}). " +
                        "Error medio en mg/dL frente a lo que pasó."
                } ?: "Banco de medida: todavía no hay casos en los registros de Next.")
                val medians = (median?.outcome as? BenchOutcome.Measured)?.rows.orEmpty()
                outcome.rows.forEach { row ->
                    add(row(row, medians.firstOrNull { it.context == row.context && it.horizonMinutes == row.horizonMinutes }))
                }
                val out = outcome.exclusions
                add("Sin contar: ${out.duplicateSamples} lecturas con hora repetida, ${out.futureSamples} con hora futura, " +
                    "${out.anchorsWithoutContext} sin situación conocida y ${out.outcomesMissing} horizontes sin lectura.")
            }
        }
        val fingerprint = (statistics as? OutcomeStatistics.Computed)?.inputFingerprintSha256?.take(12)
        add("Motor ${persistence.engineVersion} · reglas ${persistence.ruleSetId}" + (fingerprint?.let { " · huella $it" } ?: ""))
        if (formulas != null) addAll(formulas(formulas, doses, meals))
        if (trend != null) addAll(trend(trend, doses, meals, zone))
        if (mealPath != null) addAll(mealPath(mealPath, line, mealSeed, doses, meals, zone))
    }

    /**
     * ADR 0093: the path of the last meal on the trend line. Whether it is added now and why not, the seed it starts
     * from, the meals behind it and the line with the path measured on the last quarter of the window.
     */
    private fun mealPath(bench: MealPathBench, line: GlucoseTrendLine?, intake: MealPathSeedIntake?, doses: LedgerRead?,
                         meals: MealLogRead?, zone: ZoneId): List<String> = buildList {
        add("Recorrido de la comida: tras una comida con hidratos anotados, la línea suma el recorrido habitual de su franja " +
            "(desayuno, comida o cena) y del tramo de 30 min desde la comida, movido por los hidratos de esa comida frente a " +
            "los habituales. No usa la dosis, la grasa ni la proteína y no anuncia hipoglucemias.")
        addAll(mealSeed(intake, zone))
        when (val statistics = bench.statistics) {
            is MealPathStatistics.Blocked ->
                add("Recorrido: sin calcular — ${mealCause(statistics.causes.first(), doses, meals)}.")
            is MealPathStatistics.Computed -> {
                val seeded = statistics.seed?.cells?.count { it.meals >= MealPathRules.MIN_MEALS } ?: 0
                val ready = statistics.cells.count { it.meals >= MealPathRules.MIN_MEALS }
                add("Recorrido · ${statistics.ownMeals} comidas de Next" +
                    (statistics.ownPeriod?.let { " (${ForecastBandBlock.period(it.fromEpochMs, it.toEpochMs, zone)})" } ?: "") +
                    " · $ready de ${statistics.cells.size} tramos con ${MealPathRules.MIN_MEALS} comidas o más" +
                    (if (statistics.seed != null) ", $seeded de ellos ya con la siembra sola" else "") + ".")
                val out = statistics.exclusions
                add("Recorrido · sin contar: ${out.withoutRecentMeal} lecturas sin comida en 3 h, ${out.insideSeedPeriod} dentro " +
                    "del periodo de la siembra, ${out.lastMealUnknown} con la última comida sin saber, ${out.mealCarbsUnknown} " +
                    "con hidratos ilegibles, ${out.mealWithoutCarbs} con 0 g, ${out.slotUnknown} sin hora local, " +
                    "${out.withoutEarlierReadings} sin lecturas de hace 15 y 30 min y ${out.outcomesMissing} horizontes sin lectura.")
            }
        }
        add("Recorrido ahora: " + now(line, doses, meals) + ".")
        when (val outcome = bench.holdout.outcome) {
            is BenchOutcome.Blocked ->
                add("Con recorrido: sin medir — ${mealCause(outcome.causes.first(), doses, meals)}.")
            is BenchOutcome.Measured -> {
                add("Línea con recorrido medida en el último cuarto del periodo, que su ajuste no ve:")
                GlucoseOutcomeRules.BENCH_HORIZONS_MINUTES.forEach { horizon ->
                    add("Con recorrido · " + formulaRow(outcome.rows.filter { it.horizonMinutes == horizon }))
                }
            }
        }
        add("Reglas ${MealPathRules.ID}" +
            ((bench.statistics as? MealPathStatistics.Computed)?.let { " · huella ${it.inputFingerprintSha256.take(12)}" } ?: ""))
    }

    private fun now(line: GlucoseTrendLine?, doses: LedgerRead?, meals: MealLogRead?): String {
        val drawn = line?.outcome as? TrendOutcome.Drawn ?: return "sin línea de tendencia"
        val applied = drawn.mealPath
        val cause = drawn.mealPathCause
        return when {
            applied != null -> "se suma, ${slot(applied.slot)} de ${applied.sinceMinutes} a " +
                "${applied.sinceMinutes + MealPathRules.STRETCH_MINUTES} min después · ${applied.meals} comidas " +
                "(${applied.ownMeals} de Next, ${applied.seededMeals} importadas) · comida de ${decimal(applied.carbsGrams)} g " +
                "frente a ${decimal(applied.usualCarbsGrams)} g habituales · a las 2 h ${signed(applied.addedMgDl.last())} mg/dL"
            cause != null -> "no se suma — ${mealCause(cause, doses, meals)}"
            else -> "no se suma — leyendo los datos"
        }
    }

    private fun slot(slot: MealSlot): String = when (slot) {
        MealSlot.BREAKFAST -> "desayuno"
        MealSlot.LUNCH -> "comida"
        MealSlot.DINNER -> "cena"
    }

    /** The real cause the path is not added, in plain words; codes without their own sentence are shown as they are. */
    fun mealCause(code: String, doses: LedgerRead?, meals: MealLogRead?): String = when {
        code.endsWith("read_pending") -> "leyendo los datos"
        code == MealPathCauses.NO_RECENT_MEAL -> "no hay ninguna comida anotada en las últimas 3 h"
        code == MealPathCauses.MEAL_CARBS_UNKNOWN || code == OutcomeInputs.MEAL_CARBS_UNREADABLE ->
            "no se pueden leer los hidratos de la última comida"
        code == MealPathCauses.MEAL_WITHOUT_CARBS -> "la última comida tiene 0 g de hidratos"
        code == MealPathCauses.MEALS_AT_SAME_INSTANT -> "hay dos comidas anotadas a la misma hora"
        code == MealPathCauses.MEAL_LOG_SHORT -> "el registro de comidas lleva abierto menos de 3 h"
        code == MealPathCauses.LOCAL_HOUR_INVALID -> "no se sabe la hora local de la comida"
        code == MealPathCauses.TOO_FEW_MEALS -> "su tramo tiene menos de ${MealPathRules.MIN_MEALS} comidas"
        code == MealPathCauses.CARBS_DO_NOT_VARY -> "los hidratos de las comidas de sus tramos no varían lo bastante"
        code.startsWith("profile.time_zone") || code == "profile.read.pending" ->
            "no se sabe la zona horaria de los ajustes ($code)"
        code.startsWith("meal_path_seed.") -> "no se pudo leer la siembra del recorrido ($code)"
        else -> ForecastBandBlock.cause(code, null, doses, meals)
    }

    private fun mealSeed(intake: MealPathSeedIntake?, zone: ZoneId): List<String> = buildList {
        add(when (val read = intake?.read) {
            null -> "Siembra del recorrido: leyendo."
            MealPathSeedRead.None -> "Siembra del recorrido: no hay. El recorrido usa solo los registros de Next."
            is MealPathSeedRead.Failed -> "Siembra del recorrido: no se pudo leer (${read.code})."
            is MealPathSeedRead.Loaded -> "Siembra del recorrido: origen ${read.seed.origin} · ref. ${read.seed.sourceId.take(12)}, " +
                "${ForecastBandBlock.period(read.seed.periodFromEpochMs, read.seed.periodToEpochMs, zone)}, importada el " +
                "${stamp.format(Instant.ofEpochMilli(read.importedAtEpochMs).atZone(zone))}."
        })
        if (intake?.importedNow == true) add("Siembra del recorrido importada ahora desde el archivo.")
        when (val code = intake?.fileCode) {
            null -> Unit
            MealPathSeedCodes.ALREADY_SEEDED ->
                add("Hay un archivo de siembra del recorrido en espera que no se importa: ya hay una siembra.")
            else -> add("Archivo de siembra del recorrido rechazado ($code" + (intake.fileLine?.let { ", línea $it" } ?: "") + ").")
        }
    }

    /**
     * ADR 0076: the trend line. Its fit over the window, term by term, and the same line fitted without the last quarter
     * of the window and measured on that quarter, next to «stays as it is».
     */
    private fun trend(trend: TrendBench, doses: LedgerRead?, meals: MealLogRead?, zone: ZoneId): List<String> = buildList {
        add("Línea de tendencia: se ajusta con las lecturas de los últimos 90 días de este teléfono. No usa dosis, comidas ni " +
            "ajustes y no anuncia hipoglucemias.")
        when (val fit = trend.fit) {
            is TrendFit.Blocked -> add("Tendencia: sin ajustar — ${ForecastBandBlock.cause(fit.causes.first(), null, doses, meals)}.")
            is TrendFit.TooFewCases ->
                add("Tendencia: sin ajustar — hay ${fit.cases} situaciones de ${GlucoseTrendRules.MIN_CASES}, faltan ${fit.missing}.")
            is TrendFit.Fitted -> {
                add("Tendencia · ajuste del ${ForecastBandBlock.period(fit.period.fromEpochMs, fit.period.toEpochMs, zone)}. " +
                    "Cambio en mg/dL = constante + a × glucosa + b × cambio de 15 min + c × cambio de 30 min.")
                fit.horizons.forEach { add("Tendencia · ${term(it)}") }
                // The margin the card draws is the one of the situation of now when it has cases enough at every horizon.
                val last = fit.horizons.last()
                add("Tendencia · margen a ${last.horizonMinutes} min por situación: " + OutcomeContext.entries.joinToString(" · ") { context ->
                    val own = last.marginByContext[context]?.takeIf { fit.horizons.all { h -> context in h.marginByContext } }
                    "${short(context)} " + (own?.let { "${signed(it.lowMgDl)}…${signed(it.highMgDl)} (${it.cases} casos)" }
                        ?: "pocos casos, se usa el de todas")
                })
                // Without a fit there is nothing to measure: the line of above already says why.
                when (val outcome = trend.holdout.outcome) {
                    is BenchOutcome.Blocked ->
                        add("Tendencia: sin medir — ${ForecastBandBlock.cause(outcome.causes.first(), null, doses, meals)}.")
                    is BenchOutcome.Measured -> {
                        add("Tendencia medida en el último cuarto del periodo, que su ajuste no ve:")
                        GlucoseOutcomeRules.BENCH_HORIZONS_MINUTES.forEach { horizon ->
                            add("Tendencia · " + formulaRow(outcome.rows.filter { it.horizonMinutes == horizon }))
                        }
                    }
                }
            }
        }
        add("Reglas ${GlucoseTrendRules.ID}" +
            ((trend.fit as? TrendFit.Fitted)?.let { " · huella ${it.inputFingerprintSha256.take(12)}" } ?: ""))
    }

    private fun term(fit: TrendHorizon): String = "${fit.horizonMinutes} min: ${fit.cases} casos · constante ${signed(fit.intercept)} · " +
        "a ${signed3(fit.level)} · b ${signed3(fit.shortChange)} · c ${signed3(fit.longChange)} · margen " +
        "${signed(fit.margin.lowMgDl)}…${signed(fit.margin.highMgDl)}"

    /** What Diagnóstico shows while the bench is being measured: the seed, which is already read, and that it is measuring. */
    fun measuring(read: OutcomeHistoryRead?, zone: ZoneId): List<String> = seed(read?.seed, zone) + "Banco de medida: midiendo."

    /**
     * ADR 0063: the formula candidates, measured and never drawn. One line per candidate and horizon: the error over
     * every case next to «stays as it is», then each context, then the lows it announced.
     */
    private fun formulas(formulas: FormulaBenches, doses: LedgerRead?, meals: MealLogRead?): List<String> = buildList {
        add("Fórmulas candidatas: se miden y no se dibujan. Usan la sensibilidad, el ratio y la acción de la insulina de los " +
            "ajustes de ahora, también para los días pasados.")
        formulas.unavailable?.let { add("Fórmulas: sin medir — ${formulaCause(it, doses, meals)}.") }
        formulas.profileCause?.let { add("Con los ajustes de ahora las fórmulas no dicen nada — ${formulaCause(it, doses, meals)}.") }
        formulas.measured.forEach { (candidate, bench) ->
            val name = (if (candidate.terms == FormulaTerms.INSULIN_ONLY) "Solo insulina" else "Fórmula completa") +
                " · curva ${candidate.curve.code}" + (if (candidate.profileCurve) " (la de los ajustes)" else "")
            val measured = bench.outcome as? BenchOutcome.Measured
            when {
                candidate.blocked.isNotEmpty() -> add("$name: sin medir — ${formulaCause(candidate.blocked.first(), doses, meals)}.")
                measured == null -> add("$name: sin medir — " +
                    "${ForecastBandBlock.cause((bench.outcome as BenchOutcome.Blocked).causes.first(), null, doses, meals)}.")
                else -> GlucoseOutcomeRules.BENCH_HORIZONS_MINUTES.forEach { horizon ->
                    add("$name · " + formulaRow(measured.rows.filter { it.horizonMinutes == horizon }))
                }
            }
        }
        if (formulas.measured.isNotEmpty()) {
            add("Entre paréntesis, «se queda igual» en los mismos casos. Hipo: menos de " +
                "${GlucoseOutcomeRules.BENCH_LOW_BELOW_MG_DL} mg/dL. Reglas ${FormulaCandidateRules.ID}.")
        }
    }

    private fun formulaRow(rows: List<BenchRow>): String {
        val all = rows.first { it.context == null }
        val head = "${all.horizonMinutes} min"
        val errors = all.errors ?: return "$head: sin casos" + (if (all.unpredicted > 0) " (${all.unpredicted} sin predecir)" else "")
        val contexts = rows.filter { it.context != null }.joinToString("") { row ->
            " · ${short(row.context)} " + (row.errors?.let { "${decimal(it.candidateMae)} (${decimal(it.persistenceMae)})" } ?: "sin casos")
        }
        return "$head: ${all.cases} casos · error ${decimal(errors.candidateMae)} (${decimal(errors.persistenceMae)}), sesgo " +
            "${signed(errors.candidateBias)}$contexts · hipos anunciadas ${errors.lows.announced}, sin ocurrir " +
            "${errors.lows.announcedNotHappened}, ocurridas ${errors.lows.happened}, sin anunciar ${errors.lows.happenedNotAnnounced}" +
            (if (all.unpredicted > 0) " · ${all.unpredicted} sin predecir" else "")
    }

    private fun formulaCause(code: String, doses: LedgerRead?, meals: MealLogRead?): String = when {
        code.endsWith("read_pending") || code == "profile.read.pending" -> "leyendo los datos"
        code.startsWith("iob.history") -> HomeSummaryText.cause(code, doses)
        code.startsWith("cob.history") -> HomeSummaryText.cobCause(code, meals)
        code == FormulaCandidateRules.UNIT_NOT_TRACED -> "los ajustes no están en mg/dL ($code)"
        else -> "falta o no vale un dato de los ajustes ($code)"
    }

    private fun row(row: BenchRow, median: BenchRow?): String {
        val head = "${row.horizonMinutes} min · ${short(row.context)}"
        val errors = row.errors ?: return "$head: sin casos"
        val band = median?.errors?.let {
            "mediana de la banda ${decimal(it.candidateMae)} (sesgo ${signed(it.candidateBias)}" +
                (if (median.cases < row.cases) ", en ${median.cases} casos" else "") + ")"
        } ?: "mediana de la banda: sin banda"
        return "$head: ${row.cases} casos · se queda igual ${decimal(errors.persistenceMae)} · $band"
    }

    private fun seed(intake: SeedIntake?, zone: ZoneId): List<String> = buildList {
        add(when (val read = intake?.read) {
            null -> "Siembra: leyendo."
            SeedRead.None -> "Siembra: no hay. La banda usa solo los registros de Next."
            is SeedRead.Failed -> "Siembra: no se pudo leer (${read.code})."
            is SeedRead.Loaded -> "Siembra: ${read.seed.origin} (${read.seed.sourceId.take(12)}), " +
                "${ForecastBandBlock.period(read.seed.periodFromEpochMs, read.seed.periodToEpochMs, zone)}, importada el " +
                "${stamp.format(Instant.ofEpochMilli(read.importedAtEpochMs).atZone(zone))}."
        })
        if (intake?.importedNow == true) add("Siembra importada ahora desde el archivo.")
        when (val code = intake?.fileCode) {
            null -> Unit
            OutcomeSeedCodes.ALREADY_SEEDED -> add("Hay un archivo de siembra en espera que no se importa: ya hay una siembra.")
            else -> add("Archivo de siembra rechazado ($code" + (intake.fileLine?.let { ", línea $it" } ?: "") + ").")
        }
    }

    /** One decimal, comma, half to even. Display only. */
    private fun decimal(value: Double): String = BigDecimal(value).setScale(1, RoundingMode.HALF_EVEN).toPlainString().replace('.', ',')

    private fun signed(value: Double): String = decimal(value).let { if (value > 0 && it != "0,0") "+$it" else it.replace('-', '−') }

    /** Three decimals for a coefficient, comma, half to even, with its sign. Display only. */
    private fun signed3(value: Double): String =
        BigDecimal(value).setScale(3, RoundingMode.HALF_EVEN).toPlainString().replace('.', ',').let {
            if (value > 0 && it != "0,000") "+$it" else it.replace('-', '−')
        }
}

/** Draws the band as composed: scale lines, the shaded zone, the thin median, the current glucose and where it was cut. */
internal class ForecastBandCanvas(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val zone = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val middle = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * density }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grid = Paint().apply { strokeWidth = density }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * resources.displayMetrics.scaledDensity }
    private val path = Path()
    private var plot: ForecastBandPlot? = null
    private var cutLabel = ""

    fun show(plot: ForecastBandPlot, bandColor: Int, gridColor: Int, labelColor: Int, cutLabel: String) {
        this.plot = plot
        this.cutLabel = cutLabel
        zone.color = bandColor
        zone.alpha = 0x40
        middle.color = bandColor
        edge.color = bandColor
        dot.color = bandColor
        grid.color = gridColor
        label.color = labelColor
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val plot = plot ?: return
        val gap = 6f * density
        val left = (plot.valueTicks.maxOfOrNull { label.measureText(it.label) } ?: 0f) + gap
        val right = width - 8f * density
        val top = label.textSize
        val bottom = height - label.textSize - gap
        if (right <= left || bottom <= top) return
        fun x(position: Float) = left + position * (right - left)
        fun y(position: Float) = bottom - position * (bottom - top)
        plot.valueTicks.forEach {
            canvas.drawLine(left, y(it.position), right, y(it.position), grid)
            canvas.drawText(it.label, left - gap - label.measureText(it.label), y(it.position) + label.textSize / 3f, label)
        }
        plot.timeTicks.forEach {
            canvas.drawLine(x(it.position), bottom, x(it.position), bottom + gap / 2f, grid)
            val width = label.measureText(it.label)
            canvas.drawText(it.label, (x(it.position) - width / 2f).coerceIn(left, right - width), height - gap / 2f, label)
        }
        path.reset()
        plot.area.forEachIndexed { index, point ->
            if (index == 0) path.moveTo(x(point.x), y(point.y)) else path.lineTo(x(point.x), y(point.y))
        }
        path.close()
        canvas.drawPath(path, zone)
        plot.median.forEach { piece ->
            path.reset()
            piece.forEachIndexed { index, point ->
                if (index == 0) path.moveTo(x(point.x), y(point.y)) else path.lineTo(x(point.x), y(point.y))
            }
            canvas.drawPath(path, middle)
        }
        listOfNotNull(plot.cutHigh?.let { it to label.textSize }, plot.cutLow?.let { it to -gap / 2f }).forEach { (position, offset) ->
            canvas.drawLine(left, y(position), right, y(position), edge)
            canvas.drawText(cutLabel, right - label.measureText(cutLabel), y(position) + offset, label)
        }
        plot.start?.let { canvas.drawCircle(x(it.x), y(it.y), 3.5f * density, dot) }
    }
}
