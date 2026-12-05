"""Capture «Comprobar ISF» vectors from Legacy `isf_analysis_service.py` (ADR 0059).

Read-only audit tool. It loads `backend/app/services/math/curves.py`, `backend/app/services/iob.py` and
`backend/app/services/isf_analysis_service.py` from a local, detached checkout of `DanielGTdiabetes/bolus_ai` pinned to
an exact SHA and runs `IsfAnalysisService.run_analysis` on synthetic treatments and readings. The Nightscout client is
an in-memory fake that returns the given lists; there is no database session, so nothing is recorded; the clock of the
service is fixed at `NOW`; the compression filter is off, as by default. SQLAlchemy, the settings model, the data store
and the response models are inert stubs: nothing touches Legacy settings, databases, networks or files.

Usage (run with `python3 -I` from outside the checkout):
    python3 -I capture_isf_check_vectors.py <legacy-checkout> <expected-sha> > IsfCheckLegacyVectors.kt
"""
import asyncio
import subprocess
import sys
import types
from datetime import datetime, timedelta, timezone

NOW = datetime(2026, 1, 20, 12, 0, 0, tzinfo=timezone.utc)
WALSH = (4.0, "walsh", 75)
CF = (50.0, 50.0, 50.0)


def at(day, hour, minute=0, second=0):
    """An instant `day` days before NOW's day, at the given UTC time. The service runs with the zone UTC."""
    return datetime(2026, 1, 20, hour, minute, second, tzinfo=timezone.utc) - timedelta(days=day)


def ramp(start, minutes, first, last, step=5):
    """Readings every `step` minutes from `start` for `minutes`, linear from `first` to `last`."""
    steps = minutes // step
    values = [int(round(first + (last - first) * i / steps)) for i in range(steps + 1)]
    return (start, step * 60, values)


def correction(name, when, units, first, last, hours=4.0, notes=None, carbs=None):
    return (name, when, units, carbs, notes), ramp(when, int(hours * 60), first, last)


def repeated(count, hour, units, first, last, hours=4.0, first_day=1, prefix="c"):
    """One correction a day at the same hour, newest first as Nightscout lists them."""
    pairs = [correction(f"{prefix}{d}", at(d, hour), units, first, last, hours) for d in range(first_day, first_day + count)]
    return [p[0] for p in pairs], [p[1] for p in pairs]


def one(units=2.0, first=200, last=100, hour=7, day=1, **kwargs):
    treatment, series = correction("c1", at(day, hour), units, first, last, **kwargs)
    return [treatment], [series]


def case(name, treatments, series, days=14, profile=WALSH, cf=CF):
    return name, days, profile, cf, treatments, series


def build_cases():
    cases = []

    t, s = repeated(5, 7, 2.0, 200, 100)
    cases.append(case("five_clean_match_the_setting", t, s))
    t, s = repeated(5, 7, 2.0, 220, 100)
    cases.append(case("observed_higher_small_step", t, s))
    t, s = repeated(5, 7, 2.0, 260, 100)
    cases.append(case("observed_higher_large_step", t, s))
    t, s = repeated(5, 7, 2.0, 180, 100)
    cases.append(case("observed_lower_small_step", t, s))
    t, s = repeated(5, 7, 2.0, 160, 100)
    cases.append(case("observed_lower_large_step", t, s))
    t, s = repeated(5, 7, 2.0, 180, 100)
    cases.append(case("observed_lower_blocked_by_recent_hypo", t, s + [(NOW - timedelta(hours=2), 300, [65])]))
    t, s = repeated(5, 7, 2.0, 220, 100)
    cases.append(case("recent_hypo_does_not_block_a_higher_one", t, s + [(NOW - timedelta(hours=11, minutes=59), 300, [69])]))
    t, s = repeated(5, 7, 2.0, 180, 100)
    cases.append(case("hypo_of_twelve_hours_ago_counts", t, s + [(NOW - timedelta(hours=12), 300, [69])]))
    t, s = repeated(5, 7, 2.0, 180, 100)
    cases.append(case("seventy_is_not_a_hypo", t, s + [(NOW - timedelta(hours=2), 300, [70])]))
    t, s = repeated(10, 7, 2.0, 220, 100)
    cases.append(case("ten_events_high_confidence", t, s))
    t, s = repeated(4, 7, 2.0, 220, 100)
    cases.append(case("four_events_are_not_enough", t, s))
    t, s = repeated(5, 7, 2.0, 192, 100)
    cases.append(case("ratio_of_fifteen_hundredths", t, s, cf=(40.0, 40.0, 40.0)))
    t, s = repeated(5, 7, 2.0, 216, 100)
    cases.append(case("ratio_just_above_thirty", t, s, cf=(44.0, 44.0, 44.0)))
    t, s = repeated(5, 7, 2.0, 220, 100)
    cases.append(case("thirty_days", t, s, days=30))

    # One correction and one reason each.
    cases.append(case("newer_than_four_hours", *correction_at(NOW - timedelta(hours=3, minutes=59), 2.0)))
    cases.append(case("exactly_four_hours_old", *correction_at(NOW - timedelta(hours=4), 2.0)))
    cases.append(case("dose_below_half_a_unit", *one(units=0.4)))
    cases.append(case("dose_of_half_a_unit", *one(units=0.5, first=150, last=120)))
    cases.append(case("meal_bolus", *one(carbs=30.0)))
    cases.append(case("zero_carbs_is_a_correction", *one(carbs=0.0)))
    cases.append(case("note_of_exercise", *one(notes="Ejercicio suave por la tarde")))
    cases.append(case("note_of_rescue_inside_a_word", *one(notes="tras el rescate")))
    cases.append(case("note_without_context", *one(notes="corrección de la mañana")))
    t, s = one()
    cases.append(case("carbs_alone_count_as_discarded", t + [("m1", at(3, 13), None, 40.0, None)], s))
    cases.append(case("insulin_inside_the_window", t + [("x", at(1, 8), 0.2, None, None)], s))
    cases.append(case("a_tenth_inside_the_window_is_not_overlap", t + [("x", at(1, 8), 0.1, None, None)], s))
    cases.append(case("carbs_inside_the_window", t + [("x", at(1, 10, 59), None, 10.0, None)], s))
    cases.append(case("something_at_the_end_of_the_window", t + [("x", at(1, 11), 3.0, 20.0, None)], s))
    cases.append(case("carbs_two_hours_before", t + [("x", at(1, 5), None, 15.0, None)], s))
    cases.append(case("carbs_exactly_three_hours_before", t + [("x", at(1, 4), None, 15.0, None)], s))
    cases.append(case("insulin_one_hour_before_is_stacking", t + [("x", at(1, 6), 2.0, None, None)], s))
    cases.append(case("one_unit_one_hour_before_is_not", t + [("x", at(1, 6), 1.0, None, None)], s))
    cases.append(case("small_insulin_before_is_not", t + [("x", at(1, 4, 30), 0.6, None, None)], s))
    cases.append(case("insulin_at_the_same_instant_counts_as_iob", t + [("x", at(1, 7), 0.6, None, None)], s))
    t, s = one(first=119, last=80)
    cases.append(case("start_below_one_hundred_and_twenty", t, s))
    t, s = one(first=120, last=90)
    cases.append(case("start_of_one_hundred_and_twenty", t, s))
    t, s = one(first=150, last=170)
    cases.append(case("glucose_rose", t, s))
    t, s = one(first=150, last=150)
    cases.append(case("glucose_did_not_move", t, s))
    t, s = one(units=0.5, first=250, last=149)
    cases.append(case("observed_above_two_hundred", t, s))
    t, s = one(units=0.5, first=250, last=150)
    cases.append(case("observed_of_two_hundred", t, s))
    t, s = one(first=200, last=60)
    cases.append(case("hypo_inside_the_window", t, s))

    t, _ = one()
    start = at(1, 7)
    cases.append(case("no_reading_at_the_end", t, [ramp(start, 180, 200, 120)]))
    cases.append(case("no_reading_at_the_start", t, [ramp(start + timedelta(minutes=30), 210, 190, 100)]))
    cases.append(case("reading_ten_minutes_away_is_too_far", t, [
        (start - timedelta(minutes=10), 300, [200]), ramp(start + timedelta(minutes=15), 225, 190, 100)]))
    cases.append(case("reading_almost_ten_minutes_away", t, [
        (start - timedelta(minutes=9, seconds=59), 300, [200]), ramp(start + timedelta(minutes=15), 225, 190, 100)]))
    cases.append(case("the_earlier_of_two_equally_close", t, [
        (start - timedelta(minutes=2), 240, [210, 190]), ramp(start + timedelta(minutes=5), 235, 188, 100)]))
    cases.append(case("gap_of_thirty_minutes", t, [
        ramp(start, 60, 200, 175), ramp(start + timedelta(minutes=90), 150, 160, 100)]))
    cases.append(case("gap_of_twenty_five_minutes_is_not_one", t, [
        ramp(start, 60, 200, 175), ramp(start + timedelta(minutes=85), 155, 165, 100)]))
    cases.append(case("gap_before_the_first_reading", t, [
        (start - timedelta(minutes=5), 300, [200]), ramp(start + timedelta(minutes=30), 210, 190, 100)]))
    cases.append(case("two_steep_steps", t, [
        (start, 300, [200, 198, 170, 140, 138]), ramp(start + timedelta(minutes=25), 215, 136, 100)]))
    cases.append(case("one_steep_step_is_not_enough", t, [
        (start, 300, [200, 198, 170, 168, 140]), ramp(start + timedelta(minutes=25), 215, 138, 100)]))

    # Rounding and statistics.
    pairs = [correction(f"c{d}", at(d, 7), units, first, 100) for d, (units, first) in enumerate(
        [(1.5, 181), (0.7, 133), (2.3, 215), (1.1, 163), (1.9, 199), (0.9, 151)], start=1)]
    cases.append(case("six_events_median_and_quartiles", [p[0] for p in pairs], [p[1] for p in pairs]))
    pairs = [correction(f"c{d}", at(d, 7), units, first, 101) for d, (units, first) in enumerate(
        [(1.2, 140), (0.8, 127), (2.4, 174), (1.6, 149), (0.6, 124), (1.8, 160), (2.2, 171)], start=1)]
    cases.append(case("seven_events_halves_round_as_python", [p[0] for p in pairs], [p[1] for p in pairs], cf=(27.5, 27.5, 27.5)))
    flagged = correction("flagged", at(6, 7), 2.0, 200, 60)
    t, s = repeated(5, 7, 2.0, 200, 100)
    cases.append(case("a_flagged_event_is_listed_but_not_counted", t + [flagged[0]], s + [flagged[1]]))

    # Buckets, curves and the stored recommendation.
    t, s = [], []
    for hour, prefix, first in [(1, "n", 260), (7, "m", 200), (13, "a", 180), (19, "e", 160)]:
        tt, ss = repeated(5, hour, 2.0, first, 100, prefix=prefix)
        t, s = t + tt, s + ss
    cases.append(case("four_buckets_and_the_largest_difference", sorted(t, key=lambda x: x[1], reverse=True), s,
                      cf=(50.0, 60.0, 40.0)))
    cases.append(case("blocked_bucket_wins_the_recommendation", sorted(t, key=lambda x: x[1], reverse=True),
                      s + [(NOW - timedelta(hours=1), 300, [60])], cf=(50.0, 60.0, 40.0)))
    t, s = one(hour=6)
    cases.append(case("six_o_clock_is_morning", t, s))
    t, s = correction_at(at(1, 5, 59, 59), 2.0)
    cases.append(case("a_second_before_six_is_night", t, s))
    t, s = repeated(5, 7, 2.0, 200, 100, hours=5.0)
    cases.append(case("fiasp_five_hours", t + [("x", at(1, 3), 2.0, None, None)], s, profile=(5.0, "fiasp", 75)))
    t, s = repeated(5, 7, 2.0, 220, 100, hours=3.5)
    cases.append(case("bilinear_three_and_a_half_hours", t + [("x", at(2, 4, 40), 1.5, None, None)], s,
                      profile=(3.5, "bilinear", 90)))
    t, s = repeated(5, 7, 2.0, 180, 100, hours=6.0)
    cases.append(case("novorapid_six_hours", t + [("x", at(3, 2), 2.5, None, None)], s, profile=(6.0, "novorapid", 75)))
    t, s = repeated(5, 7, 2.0, 200, 100, hours=3.0)
    cases.append(case("linear_three_hours", t + [("x", at(4, 5), 1.2, None, None)], s, profile=(3.0, "linear", 75)))
    cases.append(case("nothing_noted", [], []))
    return cases


def correction_at(when, units):
    treatment, series = correction("c1", when, units, 200, 100)
    return [treatment], [series]


class Record:
    suggestion_type = None
    suggested_isf = None

    def __init__(self, **kwargs):
        self.__dict__.update(kwargs)


class Treatment:
    def __init__(self, name, when, insulin, carbs, notes):
        self.id, self.created_at, self.insulin, self.carbs, self.notes = name, when, insulin, carbs, notes

    def model_dump(self):
        return dict(self.__dict__)


class Sgv:
    def __init__(self, date, sgv):
        self.date, self.sgv = date, sgv

    def model_dump(self):
        return {"sgv": self.sgv, "date": self.date, "direction": "Flat", "delta": None}


class Client:
    def __init__(self, treatments, readings):
        self.treatments, self.readings = treatments, readings

    async def get_recent_treatments(self, hours, limit=200):
        assert limit == 2000
        return list(self.treatments)

    async def get_sgv_range(self, start_dt, end_dt, count=288):
        assert count == 5000 and end_dt == NOW
        return list(self.readings)


class FixedClock(datetime):
    @classmethod
    def now(cls, tz=None):
        return NOW


def load(checkout, relative, name):
    module = types.ModuleType(name)
    module.__dict__["__name__"] = name
    sys.modules[name] = module
    exec(compile(open(f"{checkout}/{relative}", encoding="utf-8").read(), relative, "exec"), module.__dict__)
    return module


def load_service(checkout):
    for name in ("app", "app.core", "app.models", "app.services", "app.services.math", "sqlalchemy.ext"):
        sys.modules.setdefault(name, types.ModuleType(name))
    sqlalchemy = types.ModuleType("sqlalchemy")
    sqlalchemy.text = lambda sql: sql
    sqlalchemy.select = None
    sys.modules["sqlalchemy"] = sqlalchemy
    session = types.ModuleType("sqlalchemy.ext.asyncio")
    session.AsyncSession = type("AsyncSession", (), {})
    sys.modules["sqlalchemy.ext.asyncio"] = session
    db = types.ModuleType("app.core.db")
    db.get_engine = lambda: None
    db.AsyncSession = session.AsyncSession
    sys.modules["app.core.db"] = db
    settings = types.ModuleType("app.models.settings")
    settings.UserSettings = type("UserSettings", (), {})
    sys.modules["app.models.settings"] = settings
    store = types.ModuleType("app.services.store")
    store.DataStore = type("DataStore", (), {})
    sys.modules["app.services.store"] = store
    iob_models = types.ModuleType("app.models.iob")
    iob_models.IOBInfo = iob_models.SourceStatus = iob_models.COBInfo = Record
    iob_models.IOBStatus = iob_models.COBStatus = str
    sys.modules["app.models.iob"] = iob_models
    isf = types.ModuleType("app.models.isf")
    isf.IsfAnalysisResponse = isf.IsfBucketStat = isf.IsfEvent = isf.IsfRunSummary = Record
    sys.modules["app.models.isf"] = isf
    run = types.ModuleType("app.models.isf_run")
    run.IsfRun = Record
    sys.modules["app.models.isf_run"] = run
    schemas = types.ModuleType("app.models.schemas")
    schemas.Treatment, schemas.NightscoutSGV = Treatment, Sgv
    sys.modules["app.models.schemas"] = schemas
    client = types.ModuleType("app.services.nightscout_client")
    client.NightscoutClient = Client
    sys.modules["app.services.nightscout_client"] = client
    smart_filter = types.ModuleType("app.services.smart_filter")
    smart_filter.CompressionDetector = smart_filter.FilterConfig = Record
    sys.modules["app.services.smart_filter"] = smart_filter
    load(checkout, "backend/app/services/math/curves.py", "app.services.math.curves")
    load(checkout, "backend/app/services/iob.py", "app.services.iob")
    service = load(checkout, "backend/app/services/isf_analysis_service.py", "app.services.isf_analysis_service")
    service.datetime = FixedClock
    return service


def epoch_ms(when):
    delta = when - datetime(1970, 1, 1, tzinfo=timezone.utc)
    return (delta.days * 86400 + delta.seconds) * 1000 + delta.microseconds // 1000


def kotlin_double(value):
    if value is None:
        return "null"
    # The shortest text that reads back as the same double; Kotlin parses it to that double too.
    text = repr(float(value))
    assert float(text) == float(value) and "inf" not in text and "nan" not in text
    return text


def kotlin_string(value):
    if value is None:
        return "null"
    return '"' + value.replace("\\", "\\\\").replace('"', '\\"').replace("$", "\\$") + '"'


def dia_text(hours):
    text = repr(float(hours))
    return text[:-2] if text.endswith(".0") else text


def run_case(service, days, profile, cf, treatments, series):
    readings = [Sgv(epoch_ms(start) + i * step * 1000, value) for start, step, values in series
                for i, value in enumerate(values)]
    dia, curve, peak = profile
    analysis = service.IsfAnalysisService(
        Client([Treatment(*t) for t in treatments], readings),
        {"breakfast": cf[0], "lunch": cf[1], "dinner": cf[2]},
        {"dia_hours": dia, "curve": curve, "peak_minutes": peak, "timezone": "UTC"},
    )
    stored = {}

    async def record(**kwargs):
        stored.update(kwargs)

    analysis._record_run = record
    result = asyncio.run(analysis.run_analysis("synthetic", days))
    assert result.auto_change_allowed is False and result.runs == []
    assert stored["n_events"] == len([e for e in result.clean_events if e.quality_ok])
    assert result.discarded_events_count == sum(result.discarded_reasons.values())
    return result, stored


def main():
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    checkout, expected_sha = sys.argv[1], sys.argv[2]
    sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
    if sha != expected_sha:
        raise SystemExit(f"Legacy checkout is at {sha}, expected {expected_sha}")
    service = load_service(checkout)
    out = print
    out("package org.bolusai.engine.isfcheck")
    out()
    out("// GENERATED by scripts/legacy-vectors/capture_isf_check_vectors.py. Do not edit by hand.")
    out(f"// Source: DanielGTdiabetes/bolus_ai@{sha} backend/app/services/isf_analysis_service.py::IsfAnalysisService.run_analysis")
    out("// Synthetic treatments and readings; the service ran with the zone UTC and its clock fixed at `now`.")
    out("// Observed behaviour, not clinical approval.")
    out()
    out("internal class IsfLegacyTreatment(")
    out("    val id: String, val atEpochMs: Long, val insulin: Double?, val carbs: Double?, val notes: String?,")
    out(")")
    out()
    out("/** Readings every [stepMs] from [startEpochMs], one per value. Equal lists of values are written once. */")
    out("internal class IsfLegacySeries(val startEpochMs: Long, val stepMs: Long, val values: List<Int>)")
    out()
    out("internal class IsfLegacyBucket(")
    out("    val key: String, val events: Int, val current: Double, val median: Double?, val rangeLow: Double?,")
    out("    val rangeHigh: Double?, val changeRatio: Double, val status: String, val suggestion: String?,")
    out("    val suggested: Double?, val confidence: String,")
    out(")")
    out()
    out("internal class IsfLegacyEvent(")
    out("    val id: String, val atEpochMs: Long, val units: Double, val bgStart: Int, val bgEnd: Int, val delta: Int,")
    out("    val observed: Double, val iob: Double, val bucket: String, val qualityOk: Boolean, val flags: List<String>,")
    out(")")
    out()
    out("internal class IsfCheckVector(")
    out("    val name: String, val nowEpochMs: Long, val days: Int, val curve: String, val diaHours: String, val peakMinutes: Int,")
    out("    val breakfast: Double, val lunch: Double, val dinner: Double,")
    out("    val treatments: List<IsfLegacyTreatment>, val glucose: List<IsfLegacySeries>,")
    out("    val buckets: List<IsfLegacyBucket>, val events: List<IsfLegacyEvent>, val blockedRecentHypo: Boolean,")
    out("    val discardedCount: Int, val discardedReasons: List<Pair<String, Int>>,")
    out("    val recommendation: String, val diffPercent: Double?,")
    out(")")
    out()
    out(f"internal const val ISF_CHECK_VECTORS_SHA: String = \"{sha}\"")
    out()
    cases = build_cases()
    tables = {}
    for case_ in cases:
        for _, _, values in case_[5]:
            tables.setdefault(tuple(values), f"V{len(tables)}")
    for values, table in tables.items():
        out(f"private val {table}: List<Int> = listOf({', '.join(str(v) for v in values)})")
    out()
    out("/** A bucket without clean corrections. */")
    out("private fun empty(key: String, current: Double) =")
    out("    IsfLegacyBucket(key, 0, current, null, null, null, 0.0, \"insufficient_data\", null, null, \"low\")")
    out()
    out("internal val ISF_CHECK_VECTORS: List<IsfCheckVector> = listOf(")
    for name, days, profile, cf, treatments, series in cases:
        result, stored = run_case(service, days, profile, cf, treatments, series)
        dia, curve, peak = profile
        out(f"    IsfCheckVector(\"{name}\", {epoch_ms(NOW)}L, {days}, \"{curve}\", \"{dia_text(dia)}\", {peak},")
        out(f"        {kotlin_double(cf[0])}, {kotlin_double(cf[1])}, {kotlin_double(cf[2])},")
        out("        listOf(")
        for tid, when, insulin, carbs, notes in treatments:
            out(f"            IsfLegacyTreatment(\"{tid}\", {epoch_ms(when)}L, {kotlin_double(insulin)}, "
                f"{kotlin_double(carbs)}, {kotlin_string(notes)}),")
        out("        ),")
        out("        listOf(")
        for start, step, values in series:
            out(f"            IsfLegacySeries({epoch_ms(start)}L, {step * 1000}L, {tables[tuple(values)]}),")
        out("        ),")
        out("        listOf(")
        for b in result.buckets:
            low, high = b.observed_range if b.observed_range else (None, None)
            if b.events_count == 0:
                assert (b.median_isf, low, b.change_ratio, b.status, b.suggestion_type, b.suggested_isf, b.confidence) == (
                    None, None, 0.0, "insufficient_data", None, None, "low")
                out(f"            empty(\"{b.bucket}\", {kotlin_double(b.current_isf)}),")
                continue
            out(f"            IsfLegacyBucket(\"{b.bucket}\", {b.events_count}, {kotlin_double(b.current_isf)}, "
                f"{kotlin_double(b.median_isf)}, {kotlin_double(low)}, {kotlin_double(high)},")
            out(f"                {kotlin_double(b.change_ratio)}, \"{b.status}\", {kotlin_string(b.suggestion_type)}, "
                f"{kotlin_double(b.suggested_isf)}, \"{b.confidence}\"),")
        out("        ),")
        out("        listOf(")
        for e in result.clean_events:
            assert e.valid == e.quality_ok and e.reason is None
            flags = ", ".join(f'"{flag}"' for flag in e.reason_flags)
            out(f"            IsfLegacyEvent(\"{e.id}\", {epoch_ms(e.timestamp)}L, {kotlin_double(e.correction_units)}, "
                f"{e.bg_start}, {e.bg_end}, {e.bg_delta},")
            out(f"                {kotlin_double(e.isf_observed)}, {kotlin_double(e.iob)}, \"{e.bucket}\", "
                f"{str(e.quality_ok).lower()}, listOf({flags})),")
        out("        ),")
        reasons = ", ".join(f'"{reason}" to {count}' for reason, count in result.discarded_reasons.items())
        out(f"        {str(result.blocked_recent_hypo).lower()}, {result.discarded_events_count}, listOf({reasons}),")
        out(f"        \"{stored['recommendation']}\", {kotlin_double(stored['diff_percent'])}),")
    out(")")


if __name__ == "__main__":
    main()
