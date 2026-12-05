"""Capture local Autosens vectors from Legacy `autosens_service.py` (ADR 0071).

Read-only audit tool. It loads `backend/app/services/math/curves.py` and `backend/app/services/autosens_service.py`
from a local, detached checkout of `DanielGTdiabetes/bolus_ai` pinned to an exact SHA and runs
`AutosensService.calculate_autosens` on synthetic readings and treatments, with `record_run=False` and no compression
filter (as Next, which has no detector). The clock of the service is fixed at `NOW` and its local zone is UTC (the
timezone helper is replaced by a UTC conversion: the slots are tested through the explicit meal schedule). In-memory
fakes stand in for the Nightscout client (it applies the `$gte`/`$lte` bounds of the request, as the server does), the
Nightscout configuration and the database session (it applies the `where` and `order_by` that the service builds on
the treatment model). SQLAlchemy, models and other services are inert stubs: nothing touches Legacy settings,
databases, networks or files.

The Autosens settings that Legacy's screen does not expose (`recent_hypo_hours`, `min_cgm_points`,
`min_deviation_points`) are read from the `AutosensConfig` defaults of `backend/app/models/settings.py` with `ast` and
written to the vectors, so the engine constants are checked against them. Every other setting is passed explicitly.

Usage (run with `python3 -I` from outside the checkout):
    python3 -I capture_autosens_vectors.py <legacy-checkout> <expected-sha> > LocalAutosensLegacyVectors.kt
"""
import ast
import asyncio
import subprocess
import sys
import types
from datetime import datetime, timedelta, timezone

NOW = datetime(2026, 1, 20, 12, 0, 0, tzinfo=timezone.utc)
DAY_START = NOW - timedelta(hours=24)
# Legacy defaults of the screen, passed explicitly: the engine has no default for them.
SCHEDULE = (5, 13, 20)
CF = (50.0, 50.0, 50.0)
CR = (10.0, 10.0, 10.0)
ACTION = ("4", "walsh", 75)
ABSORPTION = 180
BOUNDS = (0.7, 1.2)


def series(first, segments, start=DAY_START, step=300):
    """One reading every `step` seconds from `start`; `segments` are (count, repeating deltas)."""
    values = [first]
    for count, pattern in segments:
        for i in range(count):
            values.append(values[-1] + pattern[i % len(pattern)])
    return (start, step, values)


def day(first, pattern, hours=24, end=NOW, step=300):
    return series(first, [(hours * 3600 // step, pattern)], start=end - timedelta(hours=hours), step=step)


def tr(name, hours_ago, insulin=None, carbs=None, notes=None, minutes=0):
    return (name, NOW - timedelta(hours=hours_ago, minutes=minutes), insulin, carbs, notes)


def case(name, readings, treatments=(), schedule=SCHEDULE, cf=CF, cr=CR, action=ACTION, absorption=ABSORPTION,
         bounds=BOUNDS):
    return dict(name=name, readings=list(readings), treatments=list(treatments), schedule=schedule, cf=cf, cr=cr,
                action=action, absorption=absorption, bounds=bounds)


def build_cases():
    flat = [day(120, [0])]
    rising = [day(90, [2, 1, -2])]
    falling = [day(220, [-2, -1, 2])]
    alternating = [day(90, [2, -1])]
    every_three_hours = [tr(f"b{i}", 23 - 3 * i, insulin=1.0) for i in range(8)]
    c = []
    c.append(case("no_readings", []))
    c.append(case("eleven_readings", [series(120, [(10, [0])], start=NOW - timedelta(minutes=50))]))
    c.append(case("twelve_readings", [series(120, [(11, [0])], start=NOW - timedelta(minutes=55))]))
    c.append(case("flat_day", flat))
    c.append(case("rising_both_windows", rising))
    c.append(case("falling_both_windows", falling))
    c.append(case("alternating_odd_short_window", alternating))
    c.append(case("recent_hypo", [day(120, [0], hours=24)] + [(NOW - timedelta(hours=3, minutes=2), 300, [69])]))
    c.append(case("hypo_exactly_twelve_hours_ago", [(NOW - timedelta(hours=12), 300, [69])] + rising))
    c.append(case("hypo_older_than_twelve_hours", [(NOW - timedelta(hours=12, seconds=1), 300, [69])] + rising))
    c.append(case("seventy_is_not_a_hypo", [day(70, [0])]))
    c.append(case("eight_hours_rise_sixteen_fall", [series(200, [(192, [-2, -1, 2]), (96, [2, 1, -2])])]))
    c.append(case("eight_hours_fall_sixteen_rise", [series(100, [(192, [2, 1, -2]), (96, [-2, -1, 2])])]))
    c.append(case("nothing_in_the_last_eight_hours", [series(90, [(180, [2, -1])])]))
    c.append(case("rising_steep_unclamped", [day(80, [3, -1], hours=12)]))
    c.append(case("clamped_high", [day(100, [7, 6, -7], hours=6)], bounds=(0.9, 1.1)))
    c.append(case("clamped_low", [day(240, [-7, -6, 7], hours=6)], bounds=(0.9, 1.1)))
    c.append(case("short_window_clamped_final_neutral", [day(80, [3, -1], hours=12)], bounds=(0.7, 1.03)))
    c.append(case("final_clamped_by_the_maximum", rising, bounds=(0.7, 1.03)))
    c.append(case("final_clamped_by_the_minimum", falling, bounds=(0.97, 1.2)))
    c.append(case("bounds_equal", rising, bounds=(1.0, 1.0)))
    c.append(case("normal_slightly_above_one", [day(120, [1, 0, -1, 0, 1, -1, 0, 1, 0, -1, 1, 0, 0], hours=24)]))
    # Gaps and pair spacing.
    c.append(case("every_ten_minutes", [day(100, [2, -1], step=600)]))
    c.append(case("every_three_minutes", [day(100, [1, -1], hours=4, step=180)]))
    c.append(case("two_hundred_seconds", [day(100, [2, -1], hours=4, step=200)]))
    c.append(case("four_hundred_seconds", [day(100, [2, -1], hours=8, step=400)]))
    c.append(case("four_hundred_and_one_seconds", [day(100, [2, -1], hours=8, step=401)]))
    c.append(case("readings_before_the_window", [series(100, [(300, [1, -1])], start=NOW - timedelta(hours=30))]))
    c.append(case("first_reading_fifteen_minutes_before", [series(100, [(291, [2, -1])],
                                                                  start=DAY_START - timedelta(minutes=15))]))
    c.append(case("unsorted_readings", [day(150, [2, -1], hours=12, end=NOW), day(140, [-1, 2], hours=10,
                                                                                        end=NOW - timedelta(hours=12))]))
    # Noise filters.
    c.append(case("jumps_above_fifteen", [day(120, [16, -16, 1, -1])]))
    c.append(case("jumps_of_fifteen", [day(120, [15, -15, 1, 0])]))
    c.append(case("previous_above_two_hundred_fifty", [day(251, [1, -1])]))
    c.append(case("previous_of_two_hundred_fifty", [day(250, [-1, 1])]))
    c.append(case("previous_below_seventy_long_ago", [series(69, [(100, [0])], start=DAY_START), day(120, [2, -1], hours=15)]))
    # Treatments.
    c.append(case("bolus_three_hours_ago_flat", flat, [tr("b1", 3, insulin=2.0)]))
    c.append(case("boluses_every_three_hours_flat", flat, every_three_hours))
    c.append(case("small_boluses_normal_band", flat, [tr(f"s{i}", 23 - 3 * i, insulin=0.25) for i in range(8)]))
    c.append(case("small_boluses_falling_normal_band", [day(160, [-1, 0, 0, 0, 0, 0, 0, 0])],
                  [tr(f"s{i}", 23 - 3 * i, insulin=0.5) for i in range(8)]))
    c.append(case("boluses_every_three_hours_falling", [day(200, [-1, 0, 0, 0])], every_three_hours))
    c.append(case("bolus_with_basal_note", flat, [tr("b1", 3, insulin=2.0, notes="Tresiba 20")]))
    c.append(case("long_acting_word_inside_a_note", flat, [tr("b1", 3, insulin=2.0, notes="antes del LANTUS")]))
    for curve, dia, peak in [("bilinear", "3.5", 90), ("fiasp", "5", 75), ("novorapid", "4.5", 75), ("linear", "4", 60),
                             ("fiasp", "5.01", 75), ("walsh", "6", 55)]:
        c.append(case(f"boluses_{curve}_{dia}", flat, every_three_hours, action=(dia, curve, peak)))
    c.append(case("basal_word_on_every_bolus", flat, [(n, w, u, None, "basal") for n, w, u, _, _ in every_three_hours]))
    c.append(case("meal_two_hours_ago", flat, every_three_hours + [tr("m1", 2, carbs=50.0, insulin=5.0)]))
    c.append(case("meals_without_insulin_flat", flat, [tr(f"m{i}", 23 - 3 * i, carbs=12.0) for i in range(8)]))
    c.append(case("meal_four_hours_ago", flat, every_three_hours + [tr("m1", 4, carbs=50.0, insulin=5.0)]))
    c.append(case("meal_with_dual_note", flat, every_three_hours + [tr("m1", 5, carbs=60.0, insulin=6.0, notes="Pizza dual")]))
    c.append(case("meal_with_alcohol_note", flat, every_three_hours + [tr("m1", 9, carbs=30.0, notes="cena con alcohol")]))
    c.append(case("sick_note_without_amounts", flat, every_three_hours + [tr("n1", 6, notes="Enfermedad")]))
    c.append(case("sick_note_eleven_hours_ago", flat, every_three_hours + [tr("n1", 11, notes="sick day")]))
    c.append(case("absorption_of_two_hundred_forty", flat, every_three_hours + [tr("m1", 3, carbs=40.0, insulin=4.0)], absorption=240))
    c.append(case("treatments_older_than_thirty_two_hours", flat,
                  [tr("old", 33, insulin=4.0, carbs=40.0), tr("edge", 32, insulin=1.0), tr("b1", 10, insulin=1.0)]))
    c.append(case("treatment_inside_the_extra_eight_hours", flat,
                  [tr("early", 26, insulin=4.0), tr("b1", 22, insulin=2.0)] + every_three_hours[3:]))
    c.append(case("same_instant_kept_in_order", flat, every_three_hours + [tr("x", 8, insulin=0.7, carbs=5.0)]))
    c.append(case("future_treatment", flat, every_three_hours + [tr("f1", -1, insulin=3.0, carbs=30.0)]))
    c.append(case("zero_insulin_and_carbs", flat, every_three_hours + [tr("z1", 3, insulin=0.0, carbs=0.0)]))
    # Slots: each slot with its own ISF and carb ratio.
    c.append(case("slots_with_their_own_factors", flat, every_three_hours +
                  [tr("b1", 17, insulin=2.0, carbs=20.0), tr("b2", 12, insulin=2.0), tr("b3", 1, insulin=1.0)],
                  cf=(40.0, 55.0, 70.0), cr=(8.0, 12.0, 15.0)))
    c.append(case("schedule_moved", flat, every_three_hours + [tr("b1", 17, insulin=2.0), tr("b2", 12, insulin=2.0), tr("b3", 1, insulin=1.0)],
                  schedule=(7, 11, 22), cf=(40.0, 55.0, 70.0), cr=(8.0, 12.0, 15.0)))
    c.append(case("hypo_guard_with_treatments", [day(120, [0], hours=24)] + [(NOW - timedelta(hours=1, minutes=1), 300, [60])],
                  [tr("b1", 5, insulin=1.0), tr("old", 40, insulin=1.0)]))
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

    def __init__(self, name, when, insulin, carbs, notes):
        self.id, self.user_id = name, "synthetic"
        self.created_at = when.astimezone(timezone.utc).replace(tzinfo=None)
        self.insulin, self.carbs, self.notes, self.duration = insulin, carbs, notes, 0


class Query:
    def __init__(self, model):
        assert model is Treatment
        self.predicates, self.order = [], None

    def where(self, predicate):
        self.predicates.append(predicate)
        return self

    def order_by(self, column):
        self.order = column.name
        return self


class Scalars:
    def __init__(self, rows):
        self.rows = rows

    def scalars(self):
        return self

    def all(self):
        return list(self.rows)


class Session:
    def __init__(self, rows):
        self.rows = rows

    async def execute(self, query):
        def keep(row):
            for op, name, value in query.predicates:
                if op == "eq" and getattr(row, name) != value:
                    return False
                if op == "ge" and not getattr(row, name) >= value:
                    return False
            return True
        rows = [r for r in self.rows if keep(r)]
        if query.order:
            rows.sort(key=lambda r: getattr(r, query.order))
        return Scalars(rows)


class Sgv:
    def __init__(self, date, sgv):
        self.date, self.sgv = date, sgv


class Client:
    readings = []

    def __init__(self, url, secret):
        pass

    async def get_sgv_range(self, start_dt, end_dt, count=288):
        assert count == 2000 and end_dt == NOW
        start_ms, end_ms = int(start_dt.timestamp() * 1000), int(end_dt.timestamp() * 1000)
        found = [r for r in Client.readings if start_ms <= r.date <= end_ms]
        return sorted(found, key=lambda r: r.date, reverse=True)

    async def aclose(self):
        pass


class FixedClock(datetime):
    @classmethod
    def now(cls, tz=None):
        return NOW


def stub(name, **attributes):
    module = types.ModuleType(name)
    module.__dict__.update(attributes)
    sys.modules[name] = module
    return module


def load(checkout, relative, name):
    module = types.ModuleType(name)
    sys.modules[name] = module
    exec(compile(open(f"{checkout}/{relative}", encoding="utf-8").read(), relative, "exec"), module.__dict__)
    return module


def load_service(checkout):
    for name in ("app", "app.core", "app.models", "app.services", "app.services.math", "app.utils"):
        sys.modules.setdefault(name, types.ModuleType(name))
    stub("sqlalchemy")
    stub("sqlalchemy.future", select=Query)
    stub("app.models.autosens", AutosensRun=type("AutosensRun", (), {}))
    stub("app.models.treatment", Treatment=Treatment)
    stub("app.models.settings", UserSettings=type("UserSettings", (), {}))
    stub("app.services.math.basal", BasalModels=type("BasalModels", (), {}))
    stub("app.services.nightscout_client", NightscoutClient=Client)

    async def get_ns_config(session, username):
        return types.SimpleNamespace(enabled=True, url="https://nightscout.invalid", api_secret=None)

    stub("app.services.nightscout_secrets_service", get_ns_config=get_ns_config)
    stub("app.services.smart_filter", CompressionDetector=None, FilterConfig=None)
    stub("app.core.db", get_db_session=None)
    stub("app.utils.timezone", to_local=lambda dt, tz=None: dt.astimezone(timezone.utc))
    load(checkout, "backend/app/services/math/curves.py", "app.services.math.curves")
    service = load(checkout, "backend/app/services/autosens_service.py", "app.services.autosens_service")
    service.datetime = FixedClock
    return service


def legacy_defaults(checkout):
    tree = ast.parse(open(f"{checkout}/backend/app/models/settings.py", encoding="utf-8").read())
    config = next(n for n in ast.walk(tree) if isinstance(n, ast.ClassDef) and n.name == "AutosensConfig")
    defaults = {}
    for item in config.body:
        if isinstance(item, ast.AnnAssign) and isinstance(item.target, ast.Name):
            value = item.value
            if isinstance(value, ast.Call):
                value = next(k.value for k in value.keywords if k.arg == "default")
            defaults[item.target.id] = ast.literal_eval(value)
    return defaults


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
    if value is None:
        return "null"
    return '"' + value.replace("\\", "\\\\").replace('"', '\\"').replace("$", "\\$") + '"'


def run_case(service, defaults, c):
    Client.readings = [Sgv(epoch_ms(start) + i * step * 1000, value) for start, step, values in c["readings"]
                       for i, value in enumerate(values)]
    b, l, d = c["schedule"]
    dia, curve, peak = c["action"]
    settings = types.SimpleNamespace(
        autosens=types.SimpleNamespace(enabled=True, min_ratio=c["bounds"][0], max_ratio=c["bounds"][1],
                                       recent_hypo_hours=defaults["recent_hypo_hours"],
                                       min_cgm_points=defaults["min_cgm_points"],
                                       min_deviation_points=defaults["min_deviation_points"]),
        schedule=types.SimpleNamespace(breakfast_start_hour=b, lunch_start_hour=l, dinner_start_hour=d),
        cf=types.SimpleNamespace(breakfast=c["cf"][0], lunch=c["cf"][1], dinner=c["cf"][2]),
        cr=types.SimpleNamespace(breakfast=c["cr"][0], lunch=c["cr"][1], dinner=c["cr"][2]),
        iob=types.SimpleNamespace(dia_hours=float(dia), curve=curve, peak_minutes=peak),
        absorption=types.SimpleNamespace(lunch=c["absorption"]),
    )
    session = Session([Treatment(*t) for t in c["treatments"]])
    return asyncio.run(service.AutosensService.calculate_autosens("synthetic", session, settings, record_run=False,
                                                                  compression_config=None))


def main():
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    checkout, expected_sha = sys.argv[1], sys.argv[2]
    sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
    if sha != expected_sha:
        raise SystemExit(f"Legacy checkout is at {sha}, expected {expected_sha}")
    defaults = legacy_defaults(checkout)
    service = load_service(checkout)
    out = print
    out("package org.bolusai.engine.autosens")
    out()
    out("// GENERATED by scripts/legacy-vectors/capture_autosens_vectors.py. Do not edit by hand.")
    out(f"// Source: DanielGTdiabetes/bolus_ai@{sha} backend/app/services/autosens_service.py::AutosensService.calculate_autosens")
    out("// Synthetic readings and treatments; the service ran with the zone UTC and its clock fixed at `now`.")
    out("// Observed behaviour, not clinical approval.")
    out()
    out("internal class AutosensLegacyTreatment(")
    out("    val id: String, val atEpochMs: Long, val insulin: Double?, val carbs: Double?, val notes: String?,")
    out(")")
    out()
    out("/** Readings every [stepMs] from [startEpochMs], one per value. */")
    out("internal class AutosensLegacySeries(val startEpochMs: Long, val stepMs: Long, val values: List<Int>)")
    out()
    out("internal class LocalAutosensVector(")
    out("    val name: String, val nowEpochMs: Long, val breakfastHour: Int, val lunchHour: Int, val dinnerHour: Int,")
    out("    val cf: List<Double>, val cr: List<Double>, val curve: String, val diaHours: String, val peakMinutes: Int,")
    out("    val absorptionMinutes: Double, val minRatio: Double, val maxRatio: Double,")
    out("    val readings: List<AutosensLegacySeries>, val treatments: List<AutosensLegacyTreatment>,")
    out("    val ratio: Double, val reason: String, val flags: List<String>, val clampApplied: Boolean,")
    out("    val numCgmPoints: Int, val numTreatments: Int, val bgMin: Double?, val bgMax: Double?, val bgAvg: Double?,")
    out(")")
    out()
    out(f"internal const val LOCAL_AUTOSENS_VECTORS_SHA: String = \"{sha}\"")
    out(f"internal const val LEGACY_DEFAULT_RECENT_HYPO_HOURS: Int = {defaults['recent_hypo_hours']}")
    out(f"internal const val LEGACY_DEFAULT_MIN_CGM_POINTS: Int = {defaults['min_cgm_points']}")
    out(f"internal const val LEGACY_DEFAULT_MIN_DEVIATION_POINTS: Int = {defaults['min_deviation_points']}")
    out()
    cases = build_cases()
    tables = {}
    for c in cases:
        for _, _, values in c["readings"]:
            tables.setdefault(tuple(values), f"R{len(tables)}")
    out("/** Values written as text: a list literal of this size would exceed the JVM method size limit. */")
    out("private fun ints(text: String): List<Int> = text.split(' ').map { it.toInt() }")
    out()
    for values, table in tables.items():
        out(f"private val {table}: List<Int> = ints(\"{' '.join(str(v) for v in values)}\")")
    out()
    out("internal val LOCAL_AUTOSENS_VECTORS: List<LocalAutosensVector> = listOf(")
    names = set()
    for c in cases:
        assert c["name"] not in names
        names.add(c["name"])
        result = run_case(service, defaults, c)
        s = result.input_summary
        b, l, d = c["schedule"]
        dia, curve, peak = c["action"]
        out(f"    LocalAutosensVector(\"{c['name']}\", {epoch_ms(NOW)}L, {b}, {l}, {d},")
        out(f"        listOf({', '.join(kotlin_double(v) for v in c['cf'])}), "
            f"listOf({', '.join(kotlin_double(v) for v in c['cr'])}), \"{curve}\", \"{dia}\", {peak},")
        out(f"        {kotlin_double(c['absorption'])}, {kotlin_double(c['bounds'][0])}, {kotlin_double(c['bounds'][1])},")
        out("        listOf(")
        for start, step, values in c["readings"]:
            out(f"            AutosensLegacySeries({epoch_ms(start)}L, {step * 1000}L, {tables[tuple(values)]}),")
        out("        ),")
        out("        listOf(")
        for name, when, insulin, carbs, notes in c["treatments"]:
            out(f"            AutosensLegacyTreatment(\"{name}\", {epoch_ms(when)}L, {kotlin_double(insulin)}, "
                f"{kotlin_double(carbs)}, {kotlin_string(notes)}),")
        out("        ),")
        flags = ", ".join(f'"{f}"' for f in result.reason_flags)
        out(f"        {kotlin_double(result.ratio)}, {kotlin_string(result.reason)}, listOf({flags}), "
            f"{str(result.clamp_applied).lower()},")
        out(f"        {s['num_cgm_points']}, {s['num_treatments']}, {kotlin_double(s['bg_min'])}, {kotlin_double(s['bg_max'])}, "
            f"{kotlin_double(s['bg_avg'])}),")
    out(")")


if __name__ == "__main__":
    main()
