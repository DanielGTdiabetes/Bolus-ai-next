"""Capture «Estado basal», timeline, wake-signal and late-dose vectors from Legacy (ADR 0054).

Read-only audit tool. From a local, detached checkout of `DanielGTdiabetes/bolus_ai` pinned to an exact SHA it runs:

- `backend/app/services/basal_engine.py::get_timeline_service` and `::get_advice_service` on synthetic rows, with the
  in-memory session of `capture_basal_change_vectors.py` and `date.today()` fixed to a synthetic day;
- `backend/app/services/basal_engine.py::calculate_late_basal`;
- `backend/app/api/basal.py::create_checkin` with manual values, over the in-memory branch of Legacy's own
  `basal_repo.py` (`get_engine()` returns nothing), to capture the «BG matinal elevada» signal.

FastAPI, pydantic, httpx, SQLAlchemy and the models are inert stubs: nothing touches Legacy settings, databases,
networks or files.

Usage (run with `python3 -I` from outside the checkout):
    python3 -I capture_basal_status_vectors.py <legacy-checkout> <expected-sha> > BasalStatusLegacyVectors.kt
"""
import asyncio
import datetime as dt
import importlib.util
import pathlib
import subprocess
import sys
import types

_spec = importlib.util.spec_from_file_location(
    "basal_change_capture", pathlib.Path(__file__).resolve().parent / "capture_basal_change_vectors.py")
base = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(base)

day = base.day
TODAY = day(30)

HIGH_3 = [(day(28), 140), (day(29), 150), (day(30), 135)]
GOOD_3 = [(day(28), 110), (day(29), 120), (day(30), 100)]


def night(n, minimum, below):
    return (day(n), minimum, below)


# name, doses (day, units) in the order they were created, check-ins (day, mg/dL), nights (day, min mg/dL, below 70)
STATUS_CASES = [
    ("no_data", [], [], []),
    ("one_wake_no_nights", [], [(day(30), 110)], []),
    ("one_wake_one_night", [], [(day(30), 110)], [night(29, 92, 0)]),
    ("three_wakes_two_nights_ok", [], GOOD_3, [night(29, 88, 0), night(30, 95, 0)]),
    ("two_nights_with_hypo", [], HIGH_3, [night(29, 61, 2), night(30, 66, 1)]),
    ("three_nights_with_hypo", [], GOOD_3, [night(28, 55, 4), night(29, 61, 2), night(30, 66, 1)]),
    ("one_night_with_hypo", [], GOOD_3, [night(29, 61, 2), night(30, 95, 0)]),
    ("night_hypo_comes_before_high_wakes", [], HIGH_3, [night(30, 68, 1)]),
    ("wake_mean_above_130", [], [(day(29), 140), (day(30), 125)], []),
    ("wake_mean_of_exactly_130_is_ok", [], [(day(29), 120), (day(30), 140)], [night(30, 90, 0)]),
    ("wake_mean_below_80", [], [(day(29), 70), (day(30), 85)], [night(30, 71, 0)]),
    ("wake_mean_of_exactly_80_is_ok", [], [(day(29), 75), (day(30), 85)], []),
    ("one_high_wake_is_not_enough", [], [(day(30), 200)], [night(30, 110, 0)]),
    ("nights_without_wakes", [], [], [night(29, 90, 0), night(30, 85, 0)]),
    ("data_older_than_three_days_is_ignored", [], [(day(26), 200), (day(27), 210)], [night(26, 50, 3), night(27, 52, 2)]),
    ("mean_of_110_5_rounds_to_even", [], [(day(29), 110), (day(30), 111)], []),
    ("mean_of_111_5_rounds_to_even", [], [(day(29), 111), (day(30), 112)], []),
    ("timeline_sums_the_doses_of_a_day",
     [(day(17), 18.0), (day(20), 10.0), (day(20), 8.5), (day(29), 20.0), (day(30), 0.1), (day(30), 0.2)],
     [(day(17), 98.5), (day(25), 141), (day(30), 104)],
     [night(17, 80, 0), night(22, 58, 3), night(30, 69, 1)]),
    ("counters_reach_one_day_before_the_rows",
     [(day(16), 18.0), (day(17), 18.0)], [(day(16), 120), (day(18), 118)], [night(16, 77, 0), night(19, 81, 0)]),
    ("counters_include_future_days",
     [(day(30), 18.0), (day(31), 18.0)], [(day(30), 120), (day(31), 118)], [night(30, 77, 0), night(31, 81, 0)]),
]

# hours late, scheduled units
LATE_CASES = [
    (-3.0, 16.0), (0.0, 16.0), (1.0, 16.0), (2.0, 16.0), (2.0, 16.5), (2.1, 16.5), (2.5, 16.0), (3.0, 16.0),
    (4.0, 16.0), (4.0, 10.0), (4.0, 15.0), (4.0, 25.0), (6.0, 16.0), (8.25, 22.0), (11.9, 16.0), (12.0, 16.0),
    (12.0, 17.0), (13.0, 16.0), (24.0, 16.0), (12.0, 1.0), (12.0, 0.5), (5.0, 3.0), (3.5, 40.0),
]

# name, check-ins saved one after another (day, mg/dL); the signal is the one returned by the last save
SIGNAL_CASES = [
    ("first_check_in", [(day(30), 150)]),
    ("two_high_check_ins", [(day(29), 150), (day(30), 150)]),
    ("three_days_in_a_row_high", [(day(28), 140), (day(29), 150), (day(30), 131)]),
    ("exactly_130_is_not_high", [(day(28), 140), (day(29), 150), (day(30), 130)]),
    ("one_of_the_three_is_not_high", [(day(28), 140), (day(29), 110), (day(30), 150)]),
    ("an_older_normal_check_in_does_not_count", [(day(27), 100), (day(28), 140), (day(29), 150), (day(30), 135)]),
    ("the_last_save_of_a_day_counts", [(day(28), 140), (day(29), 150), (day(30), 150), (day(30), 120)]),
    ("a_day_saved_high_again_counts", [(day(28), 140), (day(29), 150), (day(30), 120), (day(30), 150.5)]),
    ("three_high_with_a_day_missing", [(day(27), 140), (day(29), 150), (day(30), 150)]),
    ("three_high_weeks_apart", [(day(1), 140), (day(10), 150), (day(30), 150)]),
    ("a_past_day_saved_last", [(day(28), 140), (day(29), 150), (day(30), 150), (day(20), 100)]),
]


class FixedDate(dt.date):
    @classmethod
    def today(cls):
        return TODAY


class Model:
    """Stand-in for pydantic's BaseModel: class attributes are the defaults, keyword arguments the values."""

    def __init__(self, **kwargs):
        self.__dict__.update(kwargs)


def passthrough(*_args, **_kwargs):
    return lambda function: function


class Router:
    post = get = delete = staticmethod(passthrough)


def module(name, **attributes):
    created = types.ModuleType(name)
    created.__dict__.update(attributes)
    sys.modules[name] = created
    return created


def load_source(checkout, relative, name):
    loaded = types.ModuleType(name)
    exec(compile(open(f"{checkout}/{relative}", encoding="utf-8").read(), relative, "exec"), loaded.__dict__)
    sys.modules[name] = loaded
    return loaded


def load_api(checkout, engine):
    """Loads Legacy `basal_repo.py` in its in-memory branch and `api/basal.py` over inert web stubs."""
    sys.modules["sqlalchemy"].text = lambda sql: sql
    module("app.core")
    module("app.core.db", get_engine=lambda: None, get_db_session=None)
    module("app.core.security", auth_required=None, CurrentUser=object, get_current_user=None, require_admin=None)
    module("httpx")
    module("fastapi", APIRouter=Router, Depends=lambda *_a, **_k: None, Query=lambda default=None, **_k: default,
           HTTPException=type("HTTPException", (Exception,), {}), status=None)
    module("pydantic", BaseModel=Model, Field=lambda default=None, **_k: default, root_validator=passthrough,
           validator=passthrough)
    repo = load_source(checkout, "backend/app/services/basal_repo.py", "app.services.basal_repo")
    services = sys.modules["app.services"]
    services.basal_repo, services.basal_engine = repo, engine
    api = load_source(checkout, "backend/app/api/basal.py", "app.api.basal")
    return api, repo


def status(engine, models, doses, checkins, nights):
    user = "synthetic"
    created = dt.datetime(2026, 1, 1, 8, 0)
    tables = {
        "BasalEntry": [models.BasalEntry(user_id=user, effective_from=d, dose_u=u,
                                         created_at=created + dt.timedelta(minutes=i))
                       for i, (d, u) in enumerate(doses)],
        "BasalCheckin": [models.BasalCheckin(user_id=user, checkin_date=d, bg_mgdl=float(v), trend="Flat")
                         for d, v in checkins],
        "BasalNightSummary": [models.BasalNightSummary(user_id=user, night_date=d, had_hypo=below > 0,
                                                       min_bg_mgdl=minimum, events_below_70=below)
                              for d, minimum, below in nights],
    }
    timeline = asyncio.run(engine.get_timeline_service(user, 14, base.Session(tables)))
    db = base.Session(tables)
    advice = asyncio.run(engine.get_advice_service(user, 3, db))
    assert not db.added
    return timeline, advice


def signal(api, repo, saves):
    repo._mem_checkins.clear()
    response = None
    for d, value in saves:
        payload = api.CheckinRequest(manual_bg=float(value), manual_trend="Manual",
                                     created_at=dt.datetime.combine(d, dt.time(12, 0)))
        response = asyncio.run(api.create_checkin(payload, "synthetic", None))
    return response


def optional(value, render):
    return "null" if value is None else render(value)


def pairs(items):
    return "listOf(" + ", ".join(f"\"{d.isoformat()}\" to {base.kotlin_double(float(v))}" for d, v in items) + ")"


def main():
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    checkout, expected_sha = sys.argv[1], sys.argv[2]
    sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
    if sha != expected_sha:
        raise SystemExit(f"Legacy checkout is at {sha}, expected {expected_sha}")
    engine, models = base.load(checkout)
    engine.date = FixedDate
    api, repo = load_api(checkout, engine)
    double = base.kotlin_double
    print("package org.bolusai.basal")
    print()
    print("// GENERATED by scripts/legacy-vectors/capture_basal_status_vectors.py. Do not edit by hand.")
    print(f"// Source: DanielGTdiabetes/bolus_ai@{sha} backend/app/services/basal_engine.py::get_timeline_service,")
    print("// ::get_advice_service and ::calculate_late_basal, and backend/app/api/basal.py::create_checkin over the")
    print("// in-memory branch of backend/app/services/basal_repo.py. Synthetic doses, check-ins and nights; day 1 is")
    print(f"// 2026-01-01 and today is {TODAY.isoformat()}. Observed behaviour, not clinical approval.")
    print()
    print("internal class BasalLegacyNight(val date: String, val minMgDl: Int, val below70: Int)")
    print()
    print("internal class BasalLegacyTimelineItem(")
    print("    val date: String, val doseU: Double?, val wakeBg: Double?, val nightHadHypo: Boolean?, val nightMinBg: Int?,")
    print("    val nightEventsBelow70: Int,")
    print(")")
    print()
    print("internal class BasalStatusVector(")
    print("    val name: String,")
    print("    /** Doses in the order they were created. */")
    print("    val doses: List<Pair<String, Double>>, val checkIns: List<Pair<String, Double>>,")
    print("    val nights: List<BasalLegacyNight>,")
    print("    /** `get_timeline_service(days=14)`: the rows, newest first, and its `data_quality` counters. */")
    print("    val timeline: List<BasalLegacyTimelineItem>, val wakeDays: Int, val nightDays: Int, val doseDays: Int,")
    print("    /** `get_advice_service(days=3)`. */")
    print("    val message: String, val confidence: String, val avgWake: Double?, val nightHypos: Int,")
    print(")")
    print()
    print("internal class BasalLateVector(val hoursLate: Double, val scheduledU: Double, val result: Double)")
    print()
    print("internal class BasalSignalVector(")
    print("    val name: String, val saves: List<Pair<String, Double>>, val last3: List<Pair<String, Double>>,")
    print("    val signal: String?,")
    print(")")
    print()
    print(f"internal const val BASAL_STATUS_VECTORS_SHA: String = \"{sha}\"")
    print(f"internal const val BASAL_STATUS_VECTORS_TODAY: String = \"{TODAY.isoformat()}\"")
    print()
    print("internal val BASAL_STATUS_VECTORS: List<BasalStatusVector> = listOf(")
    for name, doses, checkins, nights in STATUS_CASES:
        timeline, advice = status(engine, models, doses, checkins, nights)
        assert timeline["days"] == 14 and len(timeline["items"]) == 14
        quality = timeline["data_quality"]
        print(f"    BasalStatusVector(\"{name}\",")
        print(f"        {pairs(doses)},")
        print(f"        {pairs(checkins)},")
        print("        listOf(" + ", ".join(f"BasalLegacyNight(\"{d.isoformat()}\", {minimum}, {below})"
                                           for d, minimum, below in nights) + "),")
        print("        listOf(")
        for item in timeline["items"]:
            print(f"            BasalLegacyTimelineItem(\"{item['date']}\", "
                  f"{optional(item['dose_u'], lambda v: double(float(v)))}, "
                  f"{optional(item['wake_bg'], lambda v: double(float(v)))}, "
                  f"{optional(item['night_had_hypo'], lambda v: str(v).lower())}, "
                  f"{optional(item['night_min_bg'], lambda v: str(int(v)))}, {item['night_events_below_70']}),")
        print("        ),")
        print(f"        {quality['wake_days']}, {quality['night_days']}, {quality['dose_days']},")
        stats = advice["stats"]
        print(f"        {base.kotlin_string(advice['message'])}, \"{advice['confidence']}\", "
              f"{optional(stats['avg_wake'], lambda v: double(float(v)))}, {stats['night_hypos']}),")
    print(")")
    print()
    print("internal val BASAL_LATE_VECTORS: List<BasalLateVector> = listOf(")
    for hours, scheduled in LATE_CASES:
        result = engine.calculate_late_basal(hours, scheduled)
        print(f"    BasalLateVector({double(hours)}, {double(scheduled)}, {double(float(result))}),")
    print(")")
    print()
    print("internal val BASAL_SIGNAL_VECTORS: List<BasalSignalVector> = listOf(")
    for name, saves in SIGNAL_CASES:
        response = signal(api, repo, saves)
        last3 = [(item.date, item.bg) for item in response.last3]
        print(f"    BasalSignalVector(\"{name}\", {pairs(saves)},")
        print(f"        {pairs(last3)},")
        print(f"        {optional(response.signal, base.kotlin_string)}),")
    print(")")


if __name__ == "__main__":
    main()
