"""Capture candidate pre-bolus wait vectors from Legacy's bot meal card (ADR 0066).

Read-only audit tool. The rule is not a function in Legacy: it is a run of statements inside the async
`on_new_meal_received` of `backend/app/bot/service.py`. This script parses that file from a local, detached checkout of
`DanielGTdiabetes/bolus_ai` pinned to an exact SHA and executes, unchanged and in source order, exactly the statements
that decide the notice: the reading age (`if bg_datetime: bg_age = ...`), the staleness flag (`is_stale_reading`), the
delivery split (`_resolve_bolus_delivery(rec)`), `downward_trends`, `configured_wait` and the `wait_message` chain, plus
the `wait_minutes` expression the bot stores with the episode. The trend goes first through Legacy's own normalisation of
the G7 broadcast literal, `DEXCOM_TO_NIGHTSCOUT_TREND` and `_nightscout_direction` of `backend/app/api/integrations.py`,
taken from the same checkout the same way. Inputs are synthetic: glucose, G7 trend literal, reading age, the bolus
response fields `_resolve_bolus_delivery` reads and `insulin.pre_bolus_min`. Nothing touches Legacy settings, databases,
networks or files, and nothing of the bot runs besides those statements.

Usage (run with `python3 -I` from outside the checkout):
    python3 -I capture_pre_bolus_vectors.py <legacy-checkout> <expected-sha> > PreBolusLegacyVectors.kt
"""
import ast
import subprocess
import sys
import types
from datetime import datetime, timedelta, timezone

T0 = datetime(2026, 10, 12, 10, 0, 0, tzinfo=timezone.utc)


def rec(total, later=0.0, kind="normal", upfront=None, duration=0):
    return dict(total_u_final=total, later_u=later, kind=kind, upfront_u=upfront, duration_min=duration)


# name, glucose mg/dL (None: no glucose), G7 trend literal, reading age in seconds (None: no reading time),
# bolus response, insulin.pre_bolus_min.
CASES = [
    ("advised_flat", 120, "FLAT", 300, rec(4.0), 15),
    ("advised_rising_slowly", 150, "RISING_SLOWLY", 300, rec(3.5), 15),
    ("advised_nightscout_spelling", 140, "SingleUp", 60, rec(2.0), 15),
    ("advised_spaces_and_hyphens", 130, "rising-quickly", 60, rec(2.0), 15),
    ("advised_declared_five", 110, "STEADY", 120, rec(1.5), 5),
    ("advised_declared_zero", 110, "FLAT", 120, rec(1.5), 0),
    ("no_glucose", None, "FLAT", None, rec(3.0), 15),
    ("age_exactly_twenty_minutes", 120, "FLAT", 1200, rec(3.0), 15),
    ("age_twenty_minutes_one_second", 120, "FLAT", 1201, rec(3.0), 15),
    ("age_twenty_one_minutes", 120, "FLAT", 1260, rec(3.0), 15),
    ("glucose_89_is_low", 89, "FLAT", 300, rec(3.0), 15),
    ("glucose_exactly_90_is_not_low", 90, "FLAT", 300, rec(3.0), 15),
    ("falling_slowly", 150, "FALLING_SLOWLY", 300, rec(3.0), 15),
    ("falling", 150, "FALLING", 300, rec(3.0), 15),
    ("falling_quickly", 150, "FALLING_QUICKLY", 300, rec(3.0), 15),
    ("forty_five_down_nightscout_spelling", 150, "FortyFiveDown", 300, rec(3.0), 15),
    ("double_down_snake_case", 150, "DOUBLE_DOWN", 300, rec(3.0), 15),
    ("low_and_falling", 80, "SINGLEDOWN", 300, rec(3.0), 15),
    ("stale_and_low_is_unreliable_first", 70, "FLAT", 1500, rec(3.0), 15),
    ("low_without_dose_is_low_first", 85, "FLAT", 300, rec(0.0), 15),
    ("no_dose", 140, "FLAT", 300, rec(0.0), 15),
    ("dual_gives_part_now", 160, "FLAT", 300, rec(4.0, later=1.5, kind="dual", upfront=2.5, duration=240), 15),
    ("dual_with_nothing_now", 160, "FLAT", 300, rec(2.0, later=2.0, kind="dual", upfront=0.0, duration=240), 15),
    # Legacy reads these as "not falling" and advises the wait; Next does not (ADR 0066, fail closed).
    ("divergence_not_computable", 120, "NOT_COMPUTABLE", 300, rec(3.0), 15),
    ("divergence_none", 120, "NONE", 300, rec(3.0), 15),
    ("divergence_unrecognized_literal", 120, "SIDEWAYS", 300, rec(3.0), 15),
]


def parse(checkout, relative):
    return ast.parse(open(f"{checkout}/{relative}", encoding="utf-8").read(), relative)


def only(items, what):
    if len(items) != 1:
        raise SystemExit(f"expected exactly one {what}, found {len(items)}")
    return items[0]


def assigned(node, name):
    return isinstance(node, ast.Assign) and any(
        (isinstance(t, ast.Name) and t.id == name) or
        (isinstance(t, ast.Tuple) and any(isinstance(e, ast.Name) and e.id == name for e in t.elts))
        for t in node.targets)


def tested(node, text):
    return isinstance(node, ast.If) and ast.unparse(node.test) == text


def service_statements(tree):
    """The deciding statements of on_new_meal_received, in source order, and the stored wait_minutes expression."""
    function = only([n for n in ast.walk(tree) if isinstance(n, ast.AsyncFunctionDef) and n.name == "on_new_meal_received"],
                    "on_new_meal_received")
    body = function.body
    picks = [
        only([n for n in body if tested(n, "bg_datetime")], "bg_age statement"),
        only([n for n in body if assigned(n, "is_stale_reading")], "is_stale_reading"),
        only([n for n in body if tested(n, "bg_datetime and bg_age > 20")], "staleness check"),
        only([n for n in body if assigned(n, "rec_u")], "delivery split"),
        only([n for n in body if assigned(n, "downward_trends")], "downward_trends"),
        only([n for n in body if assigned(n, "configured_wait")], "configured_wait"),
        only([n for n in body if isinstance(n, ast.If) and ast.unparse(n.test).startswith("bg_val is None")],
             "wait_message chain"),
    ]
    picks.sort(key=lambda n: n.lineno)
    stored = only([value for node in ast.walk(function) if isinstance(node, ast.Dict)
                   for key, value in zip(node.keys, node.values)
                   if isinstance(key, ast.Constant) and key.value == "wait_minutes"], "wait_minutes")
    module = ast.Module(body=picks, type_ignores=[])
    return compile(module, "bot/service.py", "exec"), compile(ast.Expression(stored), "bot/service.py", "eval")


def module_definitions(tree, names, filename):
    nodes = [n for n in tree.body if (isinstance(n, (ast.FunctionDef, ast.Assign)) and
                                      (getattr(n, "name", None) in names or any(assigned(n, x) for x in names)))]
    if len(nodes) != len(names):
        raise SystemExit(f"expected {names} in {filename}, found {len(nodes)}")
    return compile(ast.Module(body=nodes, type_ignores=[]), filename, "exec")


class Logger:
    def warning(self, *args, **kwargs):
        pass


def run(statements, stored, resolve, direction, case):
    name, bg, trend, age, response, pre_bolus = case
    namespace = {
        "datetime": datetime, "timezone": timezone, "logger": Logger(), "now_utc": T0,
        "_resolve_bolus_delivery": resolve,
        "bg_val": None if bg is None else float(bg),
        "bg_trend": direction(trend),
        "bg_datetime": None if age is None else T0 - timedelta(seconds=age),
        "bg_age": 0.0,
        "rec": types.SimpleNamespace(**response),
        "user_settings": types.SimpleNamespace(insulin=types.SimpleNamespace(pre_bolus_min=pre_bolus)),
    }
    exec(statements, namespace)
    return namespace["rec_u"], namespace["wait_message"], eval(stored, namespace)


def k_str(value):
    return "null" if value is None else '"' + value.replace("\\", "\\\\").replace('"', '\\"') + '"'


def main():
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    checkout, expected_sha = sys.argv[1], sys.argv[2]
    sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
    if sha != expected_sha:
        raise SystemExit(f"Legacy checkout is at {sha}, expected {expected_sha}")
    service = parse(checkout, "backend/app/bot/service.py")
    statements, stored = service_statements(service)
    helpers = {"Optional": None, "BolusResponseV2": object}
    exec(module_definitions(service, ["_resolve_bolus_delivery"], "bot/service.py"), helpers)
    integrations = {}
    exec(module_definitions(parse(checkout, "backend/app/api/integrations.py"),
                            ["DEXCOM_TO_NIGHTSCOUT_TREND", "_nightscout_direction"], "api/integrations.py"), integrations)
    print("package org.bolusai.engine.prebolus")
    print()
    print("// GENERATED by scripts/legacy-vectors/capture_pre_bolus_vectors.py. Do not edit by hand.")
    print(f"// Source: DanielGTdiabetes/bolus_ai@{sha} backend/app/bot/service.py::on_new_meal_received (wait_message)")
    print("// and backend/app/api/integrations.py::_nightscout_direction. Legacy statements executed unchanged with synthetic")
    print("// glucose, G7 trend literal, reading age, bolus response and pre_bolus_min; its 90 mg/dL and 20 min are literals of")
    print("// the bot. Observed behaviour, not clinical approval.")
    print()
    print("/** [ageSeconds] null: no reading time. [immediateDose] is Legacy `rec_u` as Python prints it. */")
    print("internal class PreBolusLegacyVector(val name: String, val glucoseMgDl: Int?, val trend: String, val ageSeconds: Long?,")
    print("    val preBolusMin: Int, val immediateDose: String, val message: String, val waitMinutes: Int?)")
    print()
    print(f"internal const val PRE_BOLUS_LEGACY_VECTORS_SHA: String = \"{sha}\"")
    print()
    print("internal val PRE_BOLUS_LEGACY_VECTORS: List<PreBolusLegacyVector> = listOf(")
    for case in CASES:
        name, bg, trend, age, _, pre_bolus = case
        rec_u, message, wait = run(statements, stored, helpers["_resolve_bolus_delivery"],
                                   integrations["_nightscout_direction"], case)
        print(f"    PreBolusLegacyVector({k_str(name)}, {'null' if bg is None else bg}, {k_str(trend)}, "
              f"{'null' if age is None else f'{age}L'}, {pre_bolus}, {k_str(repr(float(rec_u)))},")
        print(f"        {k_str(message)}, {'null' if wait is None else wait}),")
    print(")")


if __name__ == "__main__":
    main()
