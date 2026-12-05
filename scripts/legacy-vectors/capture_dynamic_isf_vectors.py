"""Capture dynamic ISF (TDD) vectors from Legacy `dynamic_isf_service.py` (ADR 0071).

Read-only audit tool. It loads `backend/app/services/dynamic_isf_service.py` from a local, detached checkout of
`DanielGTdiabetes/bolus_ai` pinned to an exact SHA and runs `DynamicISFService.calculate_dynamic_ratio` with
`return_debug=True` on synthetic treatments and basal doses. The clock (`datetime.now` and `date.today`) is fixed at
`NOW`. An in-memory database session stands in for PostgreSQL: it applies the `where` clauses the service builds on the
treatment model and, for the `basal_dose` query, its `effective_from >= :start_date` filter and its
`ORDER BY effective_from DESC, created_at DESC`. SQLAlchemy and the models are inert stubs: nothing touches Legacy
settings, databases, networks or files.

Insulin amounts are dyadic (multiples of 1/4) so every sum is exact: Legacy runs on Python 3.11, whose `sum()` adds
left to right, while Python 3.12 and later compensate rounding errors; with exact sums both give the same doubles.

Next receives the real basal dose per `days_ago` already resolved by its caller; the vectors carry the dictionary that
Legacy's own `_get_real_basal_doses` resolves from the rows, turned into `days_ago` by `today - date`.

Usage (run with `python3 -I` from outside the checkout):
    python3 -I capture_dynamic_isf_vectors.py <legacy-checkout> <expected-sha> > DynamicIsfLegacyVectors.kt
"""
import asyncio
import subprocess
import sys
import types
from datetime import date, datetime, timedelta, timezone

NOW = datetime(2026, 1, 20, 12, 0, 0, tzinfo=timezone.utc)
TODAY = NOW.date()
BOUNDS = (0.7, 1.2)


def b(hours_ago, units, minutes=0, ms=0):
    return (NOW - timedelta(hours=hours_ago, minutes=minutes, milliseconds=ms), units)


def daily(units_per_bolus, per_day=4, days=7, first_hour=1):
    """`per_day` boluses a day, `first_hour` hours ago and every 6 hours back, for `days` 24-hour periods."""
    return [b(first_hour + 24 * d + 6 * i, units_per_bolus) for d in range(days) for i in range(per_day)]


def basal(days_ago, dose, created_minutes=0):
    """A `basal_dose` row effective on the calendar day `days_ago` days before today."""
    return (TODAY - timedelta(days=days_ago), dose, datetime(2026, 1, 1) + timedelta(minutes=created_minutes))


def case(name, boluses=(), basal_rows=(), schedule=(), tdd=None, bounds=BOUNDS):
    return dict(name=name, boluses=list(boluses), basal=list(basal_rows), schedule=list(schedule), tdd=tdd, bounds=bounds)


def build_cases():
    week18 = [basal(d, 18.0) for d in range(7)]
    c = []
    c.append(case("no_history"))
    c.append(case("only_the_tdd_heuristic", tdd=40.0))
    c.append(case("only_the_schedule", schedule=[10.0, 6.0]))
    c.append(case("schedule_and_steady_boluses", daily(5.0), schedule=[10.0, 6.0]))
    c.append(case("real_doses_every_day", daily(5.0), week18))
    c.append(case("real_doses_some_days_schedule_others", daily(5.0), [basal(2, 20.0), basal(4, 14.0)], schedule=[16.0]))
    c.append(case("real_dose_only_three_days_ago_tdd_others", daily(5.0), [basal(3, 21.0)], tdd=38.0))
    c.append(case("latest_row_of_a_day_wins", daily(5.0),
                  week18 + [basal(0, 22.0, created_minutes=5), basal(1, 12.0, created_minutes=-5)]))
    c.append(case("real_dose_of_zero", daily(5.0), [basal(0, 0.0)] + [basal(d, 18.0) for d in range(1, 7)]))
    c.append(case("dose_seven_days_ago_is_fetched_not_used", daily(5.0), week18 + [basal(7, 40.0)]))
    c.append(case("tdd_present_overrides_the_week", daily(5.0), week18, tdd=36.0))
    c.append(case("tdd_present_clamps_high", daily(5.0), week18, tdd=30.0))
    c.append(case("tdd_present_clamps_low", daily(5.0), week18, tdd=60.0))
    c.append(case("narrow_bounds", daily(5.0), week18, tdd=37.0, bounds=(0.99, 1.01)))
    c.append(case("recent_day_thirty_percent_higher_is_not_above", daily(5.0) + [b(2, 10.0), b(3, 4.0)], week18))
    c.append(case("recent_day_higher_safety_trigger", daily(5.0) + [b(2, 10.0), b(3, 4.5)], week18))
    c.append(case("recent_day_lower_safety_trigger", daily(5.0, days=6, first_hour=25), week18))
    c.append(case("recent_day_a_bit_higher", daily(5.0) + [b(2, 2.5)], week18))
    c.append(case("week_average_at_most_five_skips_the_guard", [b(1, 4.0)] + [b(30, 0.5)]))
    c.append(case("baseline_too_low", daily(1.0)))
    c.append(case("baseline_too_low_with_tdd", daily(1.0), tdd=5.0))
    c.append(case("rounds_to_two_decimals", daily(5.0) + [b(2, 0.25)], week18, tdd=38.25))
    c.append(case("one_bolus_exactly_seven_days_ago", daily(5.0) + [b(168, 3.0)], week18))
    c.append(case("one_bolus_just_older_than_seven_days", daily(5.0) + [b(168, 3.0, ms=1)], week18))
    c.append(case("bolus_in_the_future", daily(5.0) + [b(-1, 2.0)], week18))
    c.append(case("bolus_exactly_twenty_four_hours_ago", daily(5.0) + [b(24, 2.0)], week18))
    c.append(case("bolus_just_older_than_twenty_four_hours", daily(5.0) + [b(24, 2.0, ms=1)], week18))
    c.append(case("unequal_days", [b(1, 6.0), b(5, 4.5), b(26, 7.25), b(30, 3.0), b(52, 8.0), b(77, 2.75), b(100, 5.5),
                                   b(125, 6.0), b(150, 4.0)], week18))
    c.append(case("days_without_insulin_are_left_out", [b(1, 6.0), b(5, 4.5), b(100, 5.5)], [basal(0, 18.0), basal(4, 18.0)]))
    c.append(case("schedule_with_tdd_prefers_schedule", daily(5.0), schedule=[8.0, 8.0], tdd=40.0))
    return c


class Column:
    def __init__(self, name):
        self.name = name

    def __ge__(self, other):
        return ("ge", self.name, other)

    def __eq__(self, other):
        return ("eq", self.name, other)

    __hash__ = object.__hash__


class Treatment:
    user_id = Column("user_id")
    created_at = Column("created_at")

    def __init__(self, when, insulin):
        self.user_id = "synthetic"
        self.created_at = when.astimezone(timezone.utc).replace(tzinfo=None)
        self.insulin = insulin


class Query:
    def __init__(self, model):
        assert model is Treatment
        self.predicates = []

    def where(self, predicate):
        self.predicates.append(predicate)
        return self


class Rows:
    def __init__(self, rows):
        self.rows = rows

    def scalars(self):
        return self

    def all(self):
        return list(self.rows)

    def fetchall(self):
        return list(self.rows)


class Session:
    def __init__(self, treatments, basal_rows):
        self.treatments, self.basal_rows = treatments, basal_rows

    async def execute(self, statement, params=None):
        if isinstance(statement, tuple):
            kind, sql = statement
            assert kind == "text" and "FROM basal_dose" in sql and "effective_from >= :start_date" in sql
            assert "ORDER BY effective_from DESC, created_at DESC" in sql
            rows = [types.SimpleNamespace(effective_from=d, dose_u=dose, created_at=created)
                    for d, dose, created in self.basal_rows if d >= params["start_date"]]
            rows.sort(key=lambda r: r.created_at, reverse=True)
            rows.sort(key=lambda r: r.effective_from, reverse=True)
            return Rows(rows)

        def keep(row):
            for op, name, value in statement.predicates:
                if op == "eq" and getattr(row, name) != value:
                    return False
                if op == "ge" and not getattr(row, name) >= value:
                    return False
            return True
        return Rows([r for r in self.treatments if keep(r)])


class FixedClock(datetime):
    @classmethod
    def now(cls, tz=None):
        return NOW


class FixedDate(date):
    @classmethod
    def today(cls):
        return TODAY


def stub(name, **attributes):
    module = types.ModuleType(name)
    module.__dict__.update(attributes)
    sys.modules[name] = module


def load_service(checkout):
    for name in ("app", "app.models", "app.services", "app.services.math", "sqlalchemy.ext"):
        sys.modules.setdefault(name, types.ModuleType(name))
    stub("sqlalchemy", select=Query, text=lambda sql: ("text", sql))
    stub("sqlalchemy.ext.asyncio", AsyncSession=type("AsyncSession", (), {}))
    stub("app.models.treatment", Treatment=Treatment)
    stub("app.models.settings", UserSettings=type("UserSettings", (), {}))
    stub("app.services.math.basal", BasalModels=type("BasalModels", (), {}))
    module = types.ModuleType("app.services.dynamic_isf_service")
    sys.modules[module.__name__] = module
    relative = "backend/app/services/dynamic_isf_service.py"
    exec(compile(open(f"{checkout}/{relative}", encoding="utf-8").read(), relative, "exec"), module.__dict__)
    module.datetime, module.date = FixedClock, FixedDate
    return module


def epoch_ms(when):
    delta = when - datetime(1970, 1, 1, tzinfo=timezone.utc)
    return (delta.days * 86400 + delta.seconds) * 1000 + delta.microseconds // 1000


def kotlin_double(value):
    if value is None:
        return "null"
    text = repr(float(value))
    assert float(text) == float(value) and "inf" not in text and "nan" not in text
    return text


def kotlin_string(value):
    return "null" if value is None else '"' + value.replace("\\", "\\\\").replace('"', '\\"').replace("$", "\\$") + '"'


def pairs(mapping):
    return "listOf(" + ", ".join(f"{k} to {kotlin_double(v)}" for k, v in mapping.items()) + ")"


def run_case(service, c):
    session = Session([Treatment(when, units) for when, units in c["boluses"]], c["basal"])
    items = [types.SimpleNamespace(units=u) for u in c["schedule"]]
    settings = types.SimpleNamespace(
        tdd_u=c["tdd"],
        autosens=types.SimpleNamespace(min_ratio=c["bounds"][0], max_ratio=c["bounds"][1]),
        bot=types.SimpleNamespace(proactive=types.SimpleNamespace(basal=types.SimpleNamespace(schedule=items))),
    )
    ratio, debug = asyncio.run(service.DynamicISFService.calculate_dynamic_ratio("synthetic", session, settings,
                                                                               return_debug=True))
    real = asyncio.run(service.DynamicISFService._get_real_basal_doses("synthetic", session, days=7))
    schedule_sum = sum(item.units for item in items) if items else 0.0
    return ratio, debug, real, schedule_sum


def main():
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    checkout, expected_sha = sys.argv[1], sys.argv[2]
    sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
    if sha != expected_sha:
        raise SystemExit(f"Legacy checkout is at {sha}, expected {expected_sha}")
    service = load_service(checkout)
    out = print
    out("package org.bolusai.engine.autosens")
    out()
    out("// GENERATED by scripts/legacy-vectors/capture_dynamic_isf_vectors.py. Do not edit by hand.")
    out(f"// Source: DanielGTdiabetes/bolus_ai@{sha} backend/app/services/dynamic_isf_service.py::DynamicISFService.calculate_dynamic_ratio")
    out("// Synthetic treatments and basal doses; the clock of the service fixed at `now`. Observed behaviour, not clinical approval.")
    out()
    out("internal class DynamicIsfVector(")
    out("    val name: String, val nowEpochMs: Long, val boluses: List<Pair<Long, Double>>, val realBasal: List<Pair<Int, Double>>,")
    out("    val scheduleSum: Double, val tdd: Double?, val minRatio: Double, val maxRatio: Double,")
    out("    val ratio: Double, val bolusByDay: List<Pair<Int, Double>>, val basalByDay: List<Pair<Int, Double>>,")
    out("    val basalSource: String, val recentTdd: Double, val weekAvgTdd: Double, val weightedTdd: Double,")
    out("    val baselineTdd: Double, val finalRatio: Double, val safetyTriggered: Boolean, val safetyReason: String?,")
    out(")")
    out()
    out(f"internal const val DYNAMIC_ISF_VECTORS_SHA: String = \"{sha}\"")
    out()
    out("internal val DYNAMIC_ISF_VECTORS: List<DynamicIsfVector> = listOf(")
    for c in build_cases():
        ratio, debug, real, schedule_sum = run_case(service, c)
        real_by_day = {(TODAY - d).days: dose for d, dose in sorted(real.items(), reverse=True) if 0 <= (TODAY - d).days <= 6}
        boluses = ", ".join(f"{epoch_ms(when)}L to {kotlin_double(units)}" for when, units in c["boluses"])
        out(f"    DynamicIsfVector(\"{c['name']}\", {epoch_ms(NOW)}L,")
        out(f"        listOf({boluses}),")
        out(f"        {pairs(real_by_day)}, {kotlin_double(schedule_sum)}, {kotlin_double(c['tdd'])}, "
            f"{kotlin_double(c['bounds'][0])}, {kotlin_double(c['bounds'][1])},")
        out(f"        {kotlin_double(ratio)}, {pairs(debug.bolus_by_day)}, {pairs(debug.basal_by_day)},")
        out(f"        \"{debug.basal_source}\", {kotlin_double(debug.recent_tdd)}, {kotlin_double(debug.week_avg_tdd)}, "
            f"{kotlin_double(debug.weighted_tdd)},")
        out(f"        {kotlin_double(debug.baseline_tdd)}, {kotlin_double(debug.final_ratio)}, "
            f"{str(debug.safety_triggered).lower()}, {kotlin_string(debug.safety_reason)}),")
    out(")")


if __name__ == "__main__":
    main()
