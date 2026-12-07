"""Capture the carb-curve COB vectors from Legacy `compute_cob_from_sources` with `COB_MODEL=carbcurves` (ADR 0095).

Read-only audit tool. It loads `backend/app/services/math/curves.py` and `backend/app/services/iob.py` from a local,
detached checkout of `DanielGTdiabetes/bolus_ai` pinned to an exact SHA, with the same inert stubs as
`capture_cob_vectors.py`. `COB_MODEL` is set to `carbcurves` only inside this process. Every synthetic entry declares
its fibre, fat and protein, so Legacy never falls back to its linear model (`COB_DEFAULT_DURATION_USED`), and no two
consecutive entries are close enough for Legacy's merge of duplicated sources, which Next does not port. Besides the
total, it records per entry the parameters of `CarbCurves.get_biexponential_params` and the grams that
`_carbcurves_remaining` leaves. Nothing touches Legacy settings, databases, networks or files.

Usage (run with `python3 -I` from outside the checkout):
    python3 -I capture_cob_curve_vectors.py <legacy-checkout> <expected-sha> > CandidateCobCurveLegacyVectors.kt
"""
import asyncio
import os
import struct
import subprocess
import sys
import types
from datetime import datetime, timedelta, timezone

NOW = datetime(2026, 10, 12, 10, 0, 0, tzinfo=timezone.utc)

# name, entries in the order given to Legacy: (id, seconds before NOW, carbs, fibre, fat, protein), grams
CASES = [
    ("no_fibre_fat_or_protein", [("m1", 90 * 60, 60.0, 0.0, 0.0, 0.0)]),
    ("fibre_just_below_five", [("m1", 60 * 60, 60.0, 4.9, 0.0, 0.0)]),
    ("fibre_at_five", [("m1", 45 * 60, 50.0, 5.0, 0.0, 0.0)]),
    ("fibre_high", [("m1", 120 * 60, 30.0, 12.0, 0.0, 0.0)]),
    ("fibre_equal_to_carbs_floor", [("m1", 30 * 60, 20.0, 20.0, 0.0, 0.0)]),
    ("fat_and_protein_at_ten", [("m1", 100 * 60, 45.0, 0.0, 6.0, 8.0)]),
    ("fat_and_protein_above_ten", [("m1", 150 * 60, 60.0, 0.0, 20.0, 20.0)]),
    ("fat_and_protein_heavy_clamped", [("m1", 200 * 60, 80.0, 3.0, 80.0, 60.0)]),
    ("fibre_fat_and_protein", [("m1", 75 * 60, 55.0, 8.0, 15.0, 25.0)]),
    ("entry_at_now", [("m1", 0, 30.0, 0.0, 0.0, 0.0)]),
    ("entry_exactly_at_the_end", [("m1", 270 * 60, 50.0, 0.0, 0.0, 0.0)]),
    ("one_second_before_the_end", [("m1", 270 * 60 - 1, 40.0, 0.0, 0.0, 0.0)]),
    ("long_tail_at_five_hours", [("m1", 300 * 60, 60.0, 0.0, 40.0, 40.0)]),
    ("fractional_grams_and_seconds", [("m1", 123 * 60 + 20, 7.25, 1.5, 3.2, 11.4)]),
    ("three_meals_given_out_of_time_order", [
        ("m1", 10 * 60, 12.0, 0.0, 2.0, 3.0),
        ("m2", 200 * 60, 70.0, 6.0, 30.0, 25.0),
        ("m3", 95 * 60, 33.5, 2.5, 9.0, 4.0),
    ]),
]


def install_stubs():
    for name in ("app", "app.core", "app.models", "app.services", "app.services.math"):
        sys.modules.setdefault(name, types.ModuleType(name))
    sqlalchemy = types.ModuleType("sqlalchemy")
    sqlalchemy.text = lambda sql: sql
    sys.modules["sqlalchemy"] = sqlalchemy
    db = types.ModuleType("app.core.db")
    db.get_engine = lambda: None
    db.AsyncSession = type("AsyncSession", (), {})
    sys.modules["app.core.db"] = db
    settings = types.ModuleType("app.models.settings")
    settings.UserSettings = type("UserSettings", (), {})
    sys.modules["app.models.settings"] = settings
    store = types.ModuleType("app.services.store")
    store.DataStore = type("DataStore", (), {})
    sys.modules["app.services.store"] = store

    class Record:
        def __init__(self, **kwargs):
            self.__dict__.update(kwargs)

    iob_models = types.ModuleType("app.models.iob")
    iob_models.IOBInfo = Record
    iob_models.SourceStatus = Record
    iob_models.COBInfo = Record
    iob_models.IOBStatus = str
    iob_models.COBStatus = str
    sys.modules["app.models.iob"] = iob_models


def load(checkout, relative, module_name):
    module = types.ModuleType(module_name)
    module.__dict__["__name__"] = module_name
    sys.modules[module_name] = module
    path = f"{checkout}/{relative}"
    exec(compile(open(path, encoding="utf-8").read(), relative, "exec"), module.__dict__)
    return module


class InertStore:
    """No local events: the synthetic entries are the only source."""

    def load_events(self):
        return []


def as_entry(seconds, carbs, fibre, fat, protein):
    return {"ts": (NOW - timedelta(seconds=seconds)).isoformat(), "carbs": carbs, "fiber": fibre, "fat": fat,
            "protein": protein}


def capture(iob, entries):
    extra = [as_entry(*entry[1:]) for entry in entries]
    total, info, _ = asyncio.run(iob.compute_cob_from_sources(NOW, None, InertStore(), extra_entries=extra,
                                                              user_id="synthetic"))
    assert info.status == "ok" and info.model == "carbcurves" and not info.assumptions, (info.status, info.model)
    return total


def kotlin_double(value):
    bits = int.from_bytes(struct.pack(">d", value), "big")
    return f"Double.fromBits(0x{bits:016x}uL.toLong()) /* {value!r} */"


def text(value):
    return repr(value)[:-2] if repr(value).endswith(".0") else repr(value)


def main():
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    checkout, expected_sha = sys.argv[1], sys.argv[2]
    sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
    if sha != expected_sha:
        raise SystemExit(f"Legacy checkout is at {sha}, expected {expected_sha}")
    os.environ["COB_MODEL"] = "carbcurves"
    install_stubs()
    curves = load(checkout, "backend/app/services/math/curves.py", "app.services.math.curves")
    iob = load(checkout, "backend/app/services/iob.py", "app.services.iob")
    now_ms = int(NOW.timestamp() * 1000)
    print("package org.bolusai.engine.cob")
    print()
    print("// GENERATED by scripts/legacy-vectors/capture_cob_curve_vectors.py. Do not edit by hand.")
    print(f"// Source: DanielGTdiabetes/bolus_ai@{sha} backend/app/services/iob.py::compute_cob_from_sources")
    print("// with COB_MODEL=carbcurves (_carbcurves_remaining, CarbCurves.get_biexponential_params). Synthetic entries")
    print("// with fibre, fat and protein as the only source, none merged as duplicates.")
    print("// Observed behaviour, not clinical approval.")
    print()
    print("internal class LegacyCobCurveEntry(")
    print("    val id: String, val secondsBefore: Long, val carbs: String, val fibre: String, val fat: String,")
    print("    val protein: String, val f: Double, val tMaxR: Double, val tMaxL: Double, val remainingG: Double,")
    print(")")
    print()
    print("internal class LegacyCobCurveVector(val name: String, val entries: List<LegacyCobCurveEntry>, val totalG: Double)")
    print()
    print(f"internal const val LEGACY_COB_CURVE_VECTORS_SHA: String = \"{sha}\"")
    print(f"internal const val LEGACY_COB_CURVE_NOW_MS: Long = {now_ms}L")
    print()
    print("internal val LEGACY_COB_CURVE_VECTORS: List<LegacyCobCurveVector> = listOf(")
    for name, entries in CASES:
        total = capture(iob, entries)
        print(f"    LegacyCobCurveVector(\"{name}\", listOf(")
        for entry_id, seconds, carbs, fibre, fat, protein in entries:
            params = curves.CarbCurves.get_biexponential_params(carbs, fibre, fat, protein)
            remaining = iob._carbcurves_remaining(NOW, as_entry(seconds, carbs, fibre, fat, protein))
            print(f"        LegacyCobCurveEntry(\"{entry_id}\", {seconds}L, \"{text(carbs)}\", \"{text(fibre)}\", "
                  f"\"{text(fat)}\", \"{text(protein)}\",")
            print(f"            {kotlin_double(params['f'])},")
            print(f"            {kotlin_double(float(params['t_max_r']))},")
            print(f"            {kotlin_double(float(params['t_max_l']))},")
            print(f"            {kotlin_double(remaining)}),")
        print(f"    ), {kotlin_double(total)}),")
    print(")")


if __name__ == "__main__":
    main()
