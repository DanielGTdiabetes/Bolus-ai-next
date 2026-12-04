"""Capture basal change-evaluation and night-scan vectors from Legacy `basal_engine.py` (ADR 0049).

Read-only audit tool. It loads `backend/app/services/basal_engine.py` from a local, detached checkout of
`DanielGTdiabetes/bolus_ai` pinned to an exact SHA and runs `evaluate_change_service` and `scan_night_service` on
synthetic rows. The database session is an in-memory fake that evaluates the `select(...).where(...)` filters of the
function over the given rows and records what it would add; the Nightscout client returns the given entries;
`scan_night_service` runs with `write_enabled=False`, so it writes nothing. SQLAlchemy and the models are inert
stubs: nothing touches Legacy settings, databases, networks or files.

Usage (run with `python3 -I` from outside the checkout):
    python3 -I capture_basal_change_vectors.py <legacy-checkout> <expected-sha> > BasalChangeLegacyVectors.kt
"""
import asyncio
import datetime as dt
import struct
import subprocess
import sys
import types


def day(n):
    """Synthetic calendar: day 1 is 2026-01-01."""
    return dt.date(2026, 1, 1) + dt.timedelta(days=n - 1)


def run(first, values):
    """Consecutive check-ins from day `first`, one per value."""
    return [(day(first + i), v) for i, v in enumerate(values)]


HIGH_7 = [150, 145, 160, 120, 155, 140, 135]
GOOD_7 = [110, 105, 120, 100, 115, 98, 125]

# name, days, doses (day, units), check-ins (day, mg/dL), nights (day, had hypo)
EVALUATION_CASES = [
    ("one_dated_dose", 7, [(day(10), 18.0)], run(3, GOOD_7), []),
    ("stable_dose", 7, [(day(1), 18.0), (day(5), 18.0), (day(9), 18.0)], run(3, GOOD_7), []),
    ("change_of_half_a_unit_is_stable", 7, [(day(1), 20.0), (day(8), 20.5)], run(1, GOOD_7), []),
    ("tenths_change_of_exactly_half_is_stable", 7, [(day(1), 9.8), (day(8), 10.3)],
     run(1, HIGH_7) + run(8, GOOD_7), []),
    ("change_of_six_tenths", 7, [(day(1), 20.0), (day(8), 20.6)], run(1, HIGH_7) + run(8, GOOD_7), []),
    ("improved_by_score", 7, [(day(1), 18.0), (day(8), 20.0)], run(1, HIGH_7) + run(8, GOOD_7), []),
    ("worse_by_score", 7, [(day(1), 20.0), (day(8), 18.0)], run(1, GOOD_7) + run(8, HIGH_7), []),
    ("no_significant_change", 7, [(day(1), 18.0), (day(8), 19.0)], run(1, GOOD_7) + run(8, GOOD_7), []),
    ("improved_by_mean_wake", 7, [(day(1), 18.0), (day(8), 19.0)],
     run(1, [125, 128, 126, 129, 124, 127, 128]) + run(8, [110, 112, 108, 111, 109, 113, 110]), []),
    ("mean_wake_down_but_more_night_hypos", 7, [(day(1), 18.0), (day(8), 19.0)],
     run(1, [125, 128, 126, 129, 124, 127, 128]) + run(8, [110, 112, 108, 111, 109, 113, 110]),
     [(day(9), True)]),
    ("two_night_hypos_add_a_point", 7, [(day(1), 20.0), (day(8), 22.0)], run(1, GOOD_7) + run(8, GOOD_7),
     [(day(9), True), (day(11), True), (day(12), False), (day(3), False)]),
    ("low_wakes_count", 7, [(day(1), 22.0), (day(8), 20.0)],
     run(1, [70, 75, 79, 80, 90, 72, 100]) + run(8, GOOD_7), []),
    ("too_few_before", 7, [(day(1), 18.0), (day(8), 20.0)], run(5, [110, 120, 130]) + run(8, GOOD_7), []),
    ("none_before", 7, [(day(1), 18.0), (day(8), 20.0)], run(8, GOOD_7), []),
    ("none_after", 7, [(day(1), 18.0), (day(8), 20.0)], run(1, GOOD_7), []),
    ("too_few_after", 7, [(day(1), 18.0), (day(8), 20.0)], run(1, GOOD_7) + run(8, [110, 112]), []),
    ("window_edges", 7, [(day(1), 18.0), (day(15), 20.0)],
     [(day(7), 300), (day(8), 150), (day(10), 150), (day(12), 150), (day(14), 150),
      (day(15), 110), (day(17), 110), (day(19), 110), (day(21), 110), (day(22), 300)],
     [(day(7), True), (day(8), True), (day(22), True), (day(15), True), (day(21), True)]),
    ("fourteen_days", 14, [(day(1), 18.0), (day(15), 16.0)],
     run(1, HIGH_7 + HIGH_7) + run(15, GOOD_7 + GOOD_7), []),
    ("doses_of_one_day_are_summed", 7, [(day(1), 10.0), (day(1), 8.0), (day(8), 18.0)],
     run(1, GOOD_7), []),
    ("daily_logging_takes_the_last_day", 7,
     [(day(n), 18.0) for n in range(1, 8)] + [(day(n), 20.0) for n in range(8, 15)],
     run(1, HIGH_7) + run(8, GOOD_7), []),
]

# name, entries (sgv or None)
NIGHT_CASES = [
    ("no_entries", []),
    ("no_values", [None, None]),
    ("stable_night", [110, 105, 98, 101, 120]),
    ("one_value_below_seventy", [110, 85, 69, 72, 90]),
    ("seventy_is_not_below", [70, 71, 80]),
    ("zero_values_are_dropped", [0, 95, 0, 88]),
    ("several_below", [65, 60, 75, 55]),
]


class Record:
    def __init__(self, **kwargs):
        self.__dict__.update(kwargs)


class Condition:
    def __init__(self, test):
        self.test = test


class Column:
    def __init__(self, name):
        self.name = name

    def _compare(self, other, op):
        return Condition(lambda row: op(getattr(row, self.name), other))

    def __eq__(self, other):
        return self._compare(other, lambda a, b: a == b)

    def __ge__(self, other):
        return self._compare(other, lambda a, b: a >= b)

    def __lt__(self, other):
        return self._compare(other, lambda a, b: a < b)

    def __hash__(self):
        return hash(self.name)

    def desc(self):
        return (self.name, True)

    def asc(self):
        return (self.name, False)


def model(name, columns):
    attributes = {column: Column(column) for column in columns}
    attributes["__init__"] = lambda self, **kwargs: self.__dict__.update(kwargs)
    return type(name, (), attributes)


class Query:
    def __init__(self, entity):
        self.entity, self.conditions, self.order = entity, [], []

    def where(self, *conditions):
        self.conditions.extend(conditions)
        return self

    def order_by(self, *keys):
        self.order.extend(keys)
        return self


class Result:
    def __init__(self, rows):
        self.rows = rows

    def scalars(self):
        return self

    def all(self):
        return list(self.rows)


class Session:
    def __init__(self, tables):
        self.tables, self.added = tables, []

    async def execute(self, query):
        rows = [row for row in self.tables.get(query.entity.__name__, []) if all(c.test(row) for c in query.conditions)]
        for name, descending in reversed(query.order):
            rows.sort(key=lambda row: getattr(row, name), reverse=descending)
        return Result(rows)

    def add(self, row):
        self.added.append(row)

    async def commit(self):
        return None


class Entry:
    def __init__(self, sgv):
        self.sgv = sgv


class Client:
    def __init__(self, values):
        self.values = values

    async def get_sgv_range(self, start_dt, end_dt, count=288):
        assert (start_dt.time(), end_dt.time(), count) == (dt.time(0, 0), dt.time(6, 0), 288)
        return [Entry(value) for value in self.values]


def load(checkout):
    for name in ("app", "app.models", "app.services", "sqlalchemy", "sqlalchemy.ext", "sqlalchemy.dialects"):
        sys.modules.setdefault(name, types.ModuleType(name))
    session = types.ModuleType("sqlalchemy.ext.asyncio")
    session.AsyncSession = type("AsyncSession", (), {})
    sys.modules["sqlalchemy.ext.asyncio"] = session
    sqlalchemy = sys.modules["sqlalchemy"]
    sqlalchemy.select = Query
    sqlalchemy.and_ = sqlalchemy.desc = sqlalchemy.func = None
    postgresql = types.ModuleType("sqlalchemy.dialects.postgresql")
    postgresql.insert = None
    sys.modules["sqlalchemy.dialects.postgresql"] = postgresql
    models = types.ModuleType("app.models.basal")
    models.BasalEntry = model("BasalEntry", ["user_id", "effective_from", "created_at"])
    models.BasalCheckin = model("BasalCheckin", ["user_id", "checkin_date"])
    models.BasalNightSummary = model("BasalNightSummary", ["user_id", "night_date"])
    models.BasalAdviceDaily = model("BasalAdviceDaily", [])
    models.BasalChangeEvaluation = model("BasalChangeEvaluation", [])
    sys.modules["app.models.basal"] = models
    client = types.ModuleType("app.services.nightscout_client")
    client.NightscoutClient = type("NightscoutClient", (), {})
    sys.modules["app.services.nightscout_client"] = client
    module = types.ModuleType("app.services.basal_engine")
    relative = "backend/app/services/basal_engine.py"
    exec(compile(open(f"{checkout}/{relative}", encoding="utf-8").read(), relative, "exec"), module.__dict__)
    return module, models


def kotlin_double(value):
    bits = int.from_bytes(struct.pack(">d", value), "big")
    return f"Double.fromBits(0x{bits:016x}uL.toLong()) /* {value!r} */"


def kotlin_string(value):
    return '"' + value.replace("\\", "\\\\").replace('"', '\\"').replace("$", "\\$") + '"'


def stats(value):
    if value is None:
        return "null"
    return (f"BasalLegacyStats({value['n']}, {kotlin_double(float(value['mean_wake']))}, "
            f"{kotlin_double(float(value['pct_over_130']))}, {kotlin_double(float(value['pct_under_80']))}, "
            f"{value['night_hypos']})")


def evaluate(module, models, days, doses, checkins, nights):
    user = "synthetic"
    tables = {
        "BasalEntry": [models.BasalEntry(user_id=user, effective_from=d, dose_u=u) for d, u in doses],
        "BasalCheckin": [models.BasalCheckin(user_id=user, checkin_date=d, bg_mgdl=float(v)) for d, v in checkins],
        "BasalNightSummary": [models.BasalNightSummary(user_id=user, night_date=d, had_hypo=h) for d, h in nights],
    }
    db = Session(tables)
    result = asyncio.run(module.evaluate_change_service(user, days, db))
    stored = db.added[0] if db.added else None
    return result, stored


def main():
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    checkout, expected_sha = sys.argv[1], sys.argv[2]
    sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
    if sha != expected_sha:
        raise SystemExit(f"Legacy checkout is at {sha}, expected {expected_sha}")
    module, models = load(checkout)
    print("package org.bolusai.basal")
    print()
    print("// GENERATED by scripts/legacy-vectors/capture_basal_change_vectors.py. Do not edit by hand.")
    print(f"// Source: DanielGTdiabetes/bolus_ai@{sha} backend/app/services/basal_engine.py::evaluate_change_service")
    print("// and ::scan_night_service. Synthetic doses, check-ins, nights and readings; day 1 is 2026-01-01.")
    print("// Observed behaviour, not clinical approval.")
    print()
    print("internal class BasalLegacyStats(")
    print("    val n: Int, val meanWake: Double, val pctOver130: Double, val pctUnder80: Double, val nightHypos: Int,")
    print(")")
    print()
    print("internal class BasalChangeVector(")
    print("    val name: String, val days: Int,")
    print("    val doses: List<Pair<String, Double>>, val checkIns: List<Pair<String, Double>>,")
    print("    val nights: List<Pair<String, Boolean>>,")
    print("    val result: String, val summary: String, val before: BasalLegacyStats?, val after: BasalLegacyStats?,")
    print("    /** What Legacy stores with an evaluated result: the change day and the totals; null when insufficient. */")
    print("    val changeDay: String?, val fromDose: Double?, val toDose: Double?,")
    print("    val scoreBefore: Double?, val scoreAfter: Double?,")
    print(")")
    print()
    print("internal class BasalNightVector(")
    print("    val name: String, val values: List<Int?>, val status: String, val hadHypo: Boolean?, val minMgDl: Int?,")
    print(")")
    print()
    print(f"internal const val BASAL_CHANGE_VECTORS_SHA: String = \"{sha}\"")
    print()
    print("internal val BASAL_CHANGE_VECTORS: List<BasalChangeVector> = listOf(")
    for name, days, doses, checkins, nights in EVALUATION_CASES:
        result, stored = evaluate(module, models, days, doses, checkins, nights)
        evidence = result["evidence"]
        print(f"    BasalChangeVector(\"{name}\", {days},")
        print("        listOf(" + ", ".join(f"\"{d.isoformat()}\" to {kotlin_double(float(u))}" for d, u in doses) + "),")
        print("        listOf(" + ", ".join(f"\"{d.isoformat()}\" to {kotlin_double(float(v))}" for d, v in checkins) + "),")
        print("        listOf(" + ", ".join(f"\"{d.isoformat()}\" to {str(h).lower()}" for d, h in nights) + "),")
        print(f"        \"{result['result']}\", {kotlin_string(result['summary'])},")
        print(f"        {stats(evidence.get('before'))},")
        print(f"        {stats(evidence.get('after'))},")
        if stored is None:
            print("        null, null, null, null, null),")
        else:
            assert stored.days == days and stored.result == result["result"]
            change = stored.change_at.date().isoformat()
            source = stored.evidence
            print(f"        \"{change}\", {kotlin_double(float(stored.from_dose_u))}, {kotlin_double(float(stored.to_dose_u))},")
            print(f"        {kotlin_double(float(source['score_before']))}, {kotlin_double(float(source['score_after']))}),")
    print(")")
    print()
    print("internal val BASAL_NIGHT_VECTORS: List<BasalNightVector> = listOf(")
    for name, values in NIGHT_CASES:
        db = Session({})
        result = asyncio.run(module.scan_night_service("synthetic", day(10), Client(values), db, write_enabled=False))
        assert not db.added
        hypo = result.get("had_hypo")
        minimum = result.get("min")
        rendered = "listOf(" + ", ".join("null" if v is None else str(v) for v in values) + ")"
        print(f"    BasalNightVector(\"{name}\", {rendered}, \"{result['status']}\", "
              f"{'null' if hypo is None else str(hypo).lower()}, {'null' if minimum is None else int(minimum)}),")
    print(")")


if __name__ == "__main__":
    main()
