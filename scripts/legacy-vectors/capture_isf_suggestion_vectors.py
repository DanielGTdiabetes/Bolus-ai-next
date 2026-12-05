"""Capture «Sugerencias de ISF» vectors from Legacy `suggestion_engine.py::generate_isf_suggestions` (ADR 0073).

Read-only audit tool. It loads `backend/app/services/suggestion_engine.py` from a local, detached checkout of
`DanielGTdiabetes/bolus_ai` pinned to an exact SHA and runs the real `generate_isf_suggestions` on synthetic results of
«Comprobar ISF». The analysis service is an in-memory fake that returns the given stretches; the Nightscout client and
its configuration are inert fakes; the database session is an in-memory list of suggestions that `select(...).where(...)`
filters by equality and `add` appends to, so nothing is recorded anywhere. The labels of the stretches are read from
`BUCKET_LABELS` of `isf_analysis_service.py` without running that module.

Every case runs twice:
- as Legacy is at the SHA: the stretches have the fields of Legacy's `IsfBucketStat`, which has `bucket` and no
  `bucket_name`, so the function stops at the first stretch it would store and returns an error (ADR 0073);
- with `bucket_name` read as `bucket`, the evident intent, which is the rule Next implements.

Usage (run with `python3 -I` from outside the checkout):
    python3 -I capture_isf_suggestion_vectors.py <legacy-checkout> <expected-sha> > IsfSuggestionLegacyVectors.kt
"""
import ast
import asyncio
import logging
import subprocess
import sys
import types

LEGACY_BUCKETS = ["madrugada", "morn", "afternoon", "night"]


def stat(key, status, confidence, current, suggested=None, suggestion=None, ratio=0.0, median=None):
    return dict(bucket=key, status=status, confidence=confidence, current_isf=current, suggested_isf=suggested,
                suggestion_type=suggestion, change_ratio=ratio, median_isf=median)


def quiet(key, current=50.0):
    return stat(key, "insufficient_data", "low", current)


def day(**overrides):
    """The four stretches in Legacy's order; [overrides] replaces some of them by key."""
    return [overrides.get(key, quiet(key)) for key in LEGACY_BUCKETS]


def up(key, current, suggested, confidence="high", ratio=0.35, median=70.0):
    return stat(key, "strong_drop", confidence, current, suggested, "increase", ratio, median)


def down(key, current, suggested, confidence="high", ratio=-0.4, median=30.0):
    return stat(key, "weak_drop", confidence, current, suggested, "decrease", ratio, median)


def build_cases():
    return [
        ("higher_observed_high_confidence", 14, day(morn=up("morn", 50.0, 55.0)), []),
        ("lower_observed_high_confidence", 14, day(afternoon=down("afternoon", 50.0, 45.0)), []),
        ("small_steps", 14, day(night=up("night", 60.0, 63.0, ratio=0.2, median=72.0),
                                madrugada=down("madrugada", 40.0, 38.0, ratio=-0.2, median=32.0)), []),
        ("medium_confidence_is_not_actionable", 14, day(morn=up("morn", 50.0, 55.0, confidence="medium")), []),
        ("ok_is_not_actionable", 14, day(morn=stat("morn", "ok", "high", 50.0, ratio=0.05, median=52.5)), []),
        ("blocked_recent_hypo_is_not_actionable", 14,
         day(morn=stat("morn", "blocked_recent_hypo", "low", 50.0, ratio=-0.4, median=30.0)), []),
        ("nothing_actionable", 14, day(), []),
        ("change_below_one_is_skipped", 14, day(morn=up("morn", 18.0, 18.9, ratio=0.2, median=21.6)), []),
        ("change_of_exactly_one_is_proposed", 14, day(morn=up("morn", 20.0, 21.0, ratio=0.2, median=24.0)), []),
        ("binary_difference_just_below_one_is_skipped", 14,
         day(morn=up("morn", 33.3, 34.3, ratio=0.2, median=40.0)), []),
        ("decrease_of_one_is_proposed", 14, day(night=down("night", 10.0, 9.0, ratio=-0.35, median=6.5)), []),
        ("pending_for_the_stretch_skips_it", 14, day(morn=up("morn", 50.0, 55.0)), [("morn", "isf", "pending")]),
        ("accepted_for_the_stretch_does_not", 14, day(morn=up("morn", 50.0, 55.0)), [("morn", "isf", "accepted")]),
        ("rejected_for_the_stretch_does_not", 14, day(morn=up("morn", 50.0, 55.0)), [("morn", "isf", "rejected")]),
        ("pending_of_another_parameter_does_not", 14, day(morn=up("morn", 50.0, 55.0)), [("morn", "icr", "pending")]),
        ("pending_of_another_stretch_does_not", 14, day(morn=up("morn", 50.0, 55.0)), [("night", "isf", "pending")]),
        ("trivial_and_pending_count_once_each", 14,
         day(madrugada=up("madrugada", 18.0, 18.9, ratio=0.2, median=21.6), morn=up("morn", 50.0, 55.0),
             afternoon=down("afternoon", 50.0, 45.0)),
         [("morn", "isf", "pending")]),
        ("trivial_and_pending_together_count_once", 14, day(morn=up("morn", 18.0, 18.9, ratio=0.2, median=21.6)),
         [("morn", "isf", "pending")]),
        ("four_stretches_in_order", 14,
         day(madrugada=up("madrugada", 40.0, 44.0, ratio=0.45, median=58.0), morn=down("morn", 60.0, 54.0),
             afternoon=up("afternoon", 45.0, 47.3, ratio=0.18, median=53.1),
             night=down("night", 55.0, 52.3, ratio=-0.17, median=45.6)), []),
        ("seven_days", 7, day(morn=up("morn", 50.0, 55.0)), []),
        ("thirty_days", 30, day(afternoon=down("afternoon", 50.0, 45.0)), []),
    ]


class Record:
    def __init__(self, **kwargs):
        self.__dict__.update(kwargs)


class Bucket:
    """The fields of Legacy's `IsfBucketStat` (`app/models/isf.py`); there is no `bucket_name`."""

    def __init__(self, labels, **fields):
        self.__dict__.update(fields)
        self.label = labels[fields["bucket"]]
        self.events_count = 10
        self.observed_range = None


class IntendedBucket(Bucket):
    @property
    def bucket_name(self):
        return self.bucket


class Column:
    def __init__(self, name):
        self.name = name

    def __eq__(self, other):
        return (self.name, other)

    __hash__ = object.__hash__


class Query:
    def __init__(self, conditions=()):
        self.conditions = conditions

    def where(self, *conditions):
        return Query(self.conditions + conditions)


class Scalars:
    def __init__(self, rows):
        self.rows = rows

    def first(self):
        return self.rows[0] if self.rows else None


class Result:
    def __init__(self, rows):
        self.rows = rows

    def scalars(self):
        return Scalars(self.rows)


class Session:
    """The suggestions already stored, and those `add`ed now; a query sees both, as with SQLAlchemy's autoflush."""

    def __init__(self, existing):
        self.rows = [Record(user_id="synthetic", meal_slot=slot, parameter=parameter, status=status)
                     for slot, parameter, status in existing]
        self.added = []

    async def execute(self, query):
        return Result([row for row in self.rows
                       if all(getattr(row, name) == value for name, value in query.conditions)])

    def add(self, row):
        self.rows.append(row)
        self.added.append(row)


def load(checkout, relative, name):
    module = types.ModuleType(name)
    module.__dict__["__name__"] = name
    sys.modules[name] = module
    exec(compile(open(f"{checkout}/{relative}", encoding="utf-8").read(), relative, "exec"), module.__dict__)
    return module


def bucket_labels(checkout):
    tree = ast.parse(open(f"{checkout}/backend/app/services/isf_analysis_service.py", encoding="utf-8").read())
    for node in tree.body:
        if isinstance(node, ast.Assign) and any(getattr(t, "id", None) == "BUCKET_LABELS" for t in node.targets):
            return ast.literal_eval(node.value)
    raise SystemExit("BUCKET_LABELS not found")


def load_engine(checkout, runs):
    for name in ("app", "app.models", "app.services", "sqlalchemy.ext"):
        sys.modules.setdefault(name, types.ModuleType(name))
    sqlalchemy = types.ModuleType("sqlalchemy")
    sqlalchemy.select = lambda model: Query()
    sqlalchemy.and_ = None
    sys.modules["sqlalchemy"] = sqlalchemy
    session = types.ModuleType("sqlalchemy.ext.asyncio")
    session.AsyncSession = type("AsyncSession", (), {})
    sys.modules["sqlalchemy.ext.asyncio"] = session
    suggestion = types.ModuleType("app.models.suggestion")

    class ParameterSuggestion(Record):
        pass

    for column in ("id", "user_id", "meal_slot", "parameter", "status"):
        setattr(ParameterSuggestion, column, Column(column))
    suggestion.ParameterSuggestion = ParameterSuggestion
    sys.modules["app.models.suggestion"] = suggestion
    pattern = types.ModuleType("app.services.pattern_analysis")
    pattern.get_summary_service = None
    sys.modules["app.services.pattern_analysis"] = pattern
    settings = types.ModuleType("app.models.settings")
    settings.UserSettings = type("UserSettings", (), {})
    sys.modules["app.models.settings"] = settings
    client = types.ModuleType("app.services.nightscout_client")

    class Client:
        def __init__(self, url, api_secret, timeout_seconds):
            assert timeout_seconds == 30

        async def aclose(self):
            return None

    client.NightscoutClient = Client
    sys.modules["app.services.nightscout_client"] = client
    secrets = types.ModuleType("app.services.nightscout_secrets_service")

    async def get_ns_config(db, user_id):
        return Record(url="synthetic://nightscout", api_secret=None)

    secrets.get_ns_config = get_ns_config
    sys.modules["app.services.nightscout_secrets_service"] = secrets
    analysis = types.ModuleType("app.services.isf_analysis_service")

    class IsfAnalysisService:
        def __init__(self, client, current_cf, profile_settings, db_session=None):
            pass

        async def run_analysis(self, user_id, days):
            return Record(buckets=runs[(user_id, days)])

    analysis.IsfAnalysisService = IsfAnalysisService
    sys.modules["app.services.isf_analysis_service"] = analysis
    return load(checkout, "backend/app/services/suggestion_engine.py", "app.services.suggestion_engine")


def run(engine, runs, kind, labels, days, stats, existing):
    runs[("synthetic", days)] = [kind(labels, **s) for s in stats]
    db = Session(existing)
    settings = Record(cf=Record(breakfast=50.0, lunch=50.0, dinner=50.0),
                      iob=Record(dia_hours=4.0, curve="walsh", peak_minutes=75))
    result = asyncio.run(engine.generate_isf_suggestions("synthetic", days, db, settings))
    return result, db.added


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


def main():
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    logging.disable(logging.CRITICAL)
    checkout, expected_sha = sys.argv[1], sys.argv[2]
    sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
    if sha != expected_sha:
        raise SystemExit(f"Legacy checkout is at {sha}, expected {expected_sha}")
    labels = bucket_labels(checkout)
    assert list(labels) == LEGACY_BUCKETS
    runs = {}
    engine = load_engine(checkout, runs)
    out = print
    out("package org.bolusai.engine.isfcheck")
    out()
    out("// GENERATED by scripts/legacy-vectors/capture_isf_suggestion_vectors.py. Do not edit by hand.")
    out(f"// Source: DanielGTdiabetes/bolus_ai@{sha} backend/app/services/suggestion_engine.py::generate_isf_suggestions")
    out("// Synthetic results of «Comprobar ISF»; in-memory fakes for the analysis, Nightscout and the database session.")
    out("// `asIs*`: Legacy as it is at the SHA, whose stretches have no `bucket_name`; `created`/`skipped`: with")
    out("// `bucket_name` read as `bucket`. Observed behaviour, not clinical approval.")
    out()
    out("internal class IsfSuggestionLegacyBucket(")
    out("    val key: String, val label: String, val status: String, val confidence: String, val current: Double,")
    out("    val suggested: Double?, val suggestion: String?, val changeRatio: Double, val median: Double?,")
    out(")")
    out()
    out("/** A suggestion already in Legacy's table: its meal slot, parameter and status. */")
    out("internal class IsfSuggestionLegacyExisting(val slot: String, val parameter: String, val status: String)")
    out()
    out("internal class IsfSuggestionLegacyCreated(")
    out("    val slot: String, val parameter: String, val direction: String, val reason: String, val status: String,")
    out("    val source: String, val changeRatio: Double, val confidence: String, val oldIsf: Double, val newIsf: Double,")
    out("    val medianObserved: Double, val daysAnalyzed: Int,")
    out(")")
    out()
    out("internal class IsfSuggestionVector(")
    out("    val name: String, val days: Int, val buckets: List<IsfSuggestionLegacyBucket>,")
    out("    val existing: List<IsfSuggestionLegacyExisting>, val created: List<IsfSuggestionLegacyCreated>, val skipped: Int,")
    out("    val asIsCreated: Int, val asIsSkipped: Int, val asIsFailedOnBucketName: Boolean,")
    out(")")
    out()
    out(f"internal const val ISF_SUGGESTION_VECTORS_SHA: String = \"{sha}\"")
    out()
    out("internal val ISF_SUGGESTION_VECTORS: List<IsfSuggestionVector> = listOf(")
    for name, days, stats, existing in build_cases():
        as_is, as_is_added = run(engine, runs, Bucket, labels, days, stats, existing)
        failed = "error" in as_is
        if failed:
            assert "bucket_name" in as_is["error"], as_is
        assert as_is["created"] == len(as_is_added)
        intended, added = run(engine, runs, IntendedBucket, labels, days, stats, existing)
        assert "error" not in intended and intended["created"] == len(added), intended
        out(f"    IsfSuggestionVector(\"{name}\", {days},")
        out("        listOf(")
        for s in stats:
            out(f"            IsfSuggestionLegacyBucket(\"{s['bucket']}\", {kotlin_string(labels[s['bucket']])}, "
                f"\"{s['status']}\", \"{s['confidence']}\", {kotlin_double(s['current_isf'])},")
            out(f"                {kotlin_double(s['suggested_isf'])}, {kotlin_string(s['suggestion_type'])}, "
                f"{kotlin_double(s['change_ratio'])}, {kotlin_double(s['median_isf'])}),")
        out("        ),")
        out("        listOf(")
        for slot, parameter, status in existing:
            out(f"            IsfSuggestionLegacyExisting(\"{slot}\", \"{parameter}\", \"{status}\"),")
        out("        ),")
        out("        listOf(")
        for row in added:
            e = row.evidence
            assert set(e) == {"source", "change_ratio", "confidence", "old_isf", "new_isf", "median_observed",
                              "days_analyzed"}
            out(f"            IsfSuggestionLegacyCreated(\"{row.meal_slot}\", \"{row.parameter}\", \"{row.direction}\",")
            out(f"                {kotlin_string(row.reason)},")
            out(f"                \"{row.status}\", \"{e['source']}\", {kotlin_double(e['change_ratio'])}, "
                f"\"{e['confidence']}\", {kotlin_double(e['old_isf'])}, {kotlin_double(e['new_isf'])},")
            out(f"                {kotlin_double(e['median_observed'])}, {e['days_analyzed']}),")
        out("        ),")
        out(f"        {intended['skipped']}, {as_is['created']}, {as_is['skipped']}, "
            f"{str(failed).lower()}),")
    out(")")


if __name__ == "__main__":
    main()
