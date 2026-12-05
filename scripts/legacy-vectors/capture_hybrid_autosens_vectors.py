"""Capture hybrid Autosens vectors from Legacy `autosens_hybrid.py` and `bolus_calc_service.py` (ADR 0071).

Read-only audit tool. From a local, detached checkout of `DanielGTdiabetes/bolus_ai` pinned to an exact SHA it:

1. loads `backend/app/services/autosens_hybrid.py` and calls `combine_hybrid_autosens` directly on synthetic ratios,
   flags, local errors and bounds;
2. extracts with `ast` the Autosens block of `bolus_calc_service.py::calculate_bolus_stateless_service` (from
   `autosens_ratio = 1.0` to the end of `if should_run_autosens and session:`), compiles that exact source inside an
   async function and runs it with in-memory doubles of `DynamicISFService` and `AutosensService` that return the given
   results or raise, so the `[TDD: ...]` suffix and the outer `except` are Legacy's own code.

The settings model and the compression filter are inert stubs. Nothing touches Legacy settings, databases, networks or
files.

Usage (run with `python3 -I` from outside the checkout):
    python3 -I capture_hybrid_autosens_vectors.py <legacy-checkout> <expected-sha> > HybridAutosensLegacyVectors.kt
"""
import ast
import asyncio
import subprocess
import sys
import textwrap
import types

DIRECT = [
    # tdd, local, min, max, flags, local_error
    (1.05, 1.1, 0.7, 1.2, [], None),
    (1.2, 1.1, 0.7, 1.2, [], None),
    (0.8, 0.85, 0.7, 1.2, [], None),
    (1.0, 1.0, 0.7, 1.2, [], None),
    (1.005, 0.995, 0.7, 1.2, [], None),
    (0.98, 1.0135295432484932, 0.7, 1.2, ["insufficient_data"], None),
    (1.1, 1.0, 0.7, 1.2, ["recent_hypos"], None),
    (1.1, 1.0, 0.7, 1.2, ["recent_hypos", "insufficient_data", "recent_hypos"], None),
    (1.1, 1.05, 0.7, 1.2, [], "autosens.glucose.unavailable"),
    (0.9, 1.05, 0.7, 1.2, ["recent_hypos"], "autosens.sensitivity.not_configured, iob.action.not_configured"),
    (1.1, 1.05, 0.7, 1.2, [], ""),
    (1.1, 1.05, 1.0, 1.0, [], None),
    (1.1, 1.05, 1.3, 1.2, [], None),
    (1.1, 1.05, 0.0, 1.2, [], None),
    (1.1, 1.05, 0.7, -1.0, [], "autosens.glucose.unavailable"),
]


def debug(recent, baseline, source):
    return types.SimpleNamespace(recent_tdd=recent, baseline_tdd=baseline, basal_source=source)


BLOCK = [
    # name, tdd result (ratio, debug) or an exception, local result (ratio, flags) or None for an exception, bounds
    ("both_combined", (1.05, debug(40.5, 38.357142857142854, "real_doses")), (1.1, []), (0.7, 1.2)),
    ("clamped_high", (1.2, debug(52.0, 40.0, "real_doses")), (1.1, []), (0.7, 1.2)),
    ("clamped_low", (0.7, debug(18.0, 40.0, "tdd_heuristic")), (0.9, []), (0.7, 1.2)),
    ("recent_hypo_neutralises", (1.1, debug(44.0, 38.0, "schedule")), (1.0, ["recent_hypos"]), (0.7, 1.2)),
    ("insufficient_local_leaves_tdd", (0.98, debug(37.1, 37.65714285714286, "real_doses")), (1.0, ["insufficient_data"]),
     (0.7, 1.2)),
    ("tdd_without_history", (1.0, debug(0.0, 0.0, "none")), (1.05, []), (0.7, 1.2)),
    ("tdd_safety_fallback", (1.0, debug(18.0, 0.0, "real_doses")), (1.0732766676124, []), (0.7, 1.2)),
    ("neutral_product", (1.0, debug(36.0, 36.0, "schedule")), (1.0, []), (0.7, 1.2)),
    ("rounding_of_the_suffix", (1.03, debug(40.25, 38.35, "real_doses")), (0.95, []), (0.7, 1.2)),
    ("tdd_failed", RuntimeError("tdd failed"), (1.1, []), (0.7, 1.2)),
    ("bounds_inverted", (1.05, debug(40.0, 38.0, "real_doses")), (1.1, []), (1.3, 1.2)),
]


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


def extract_block(checkout):
    relative = "backend/app/services/bolus_calc_service.py"
    source = open(f"{checkout}/{relative}", encoding="utf-8").read()
    tree = ast.parse(source)
    function = next(n for n in ast.walk(tree) if isinstance(n, ast.AsyncFunctionDef)
                    and n.name == "calculate_bolus_stateless_service")
    body = function.body
    start = next(i for i, n in enumerate(body) if isinstance(n, ast.Assign) and len(n.targets) == 1
                 and isinstance(n.targets[0], ast.Name) and n.targets[0].id == "autosens_ratio")
    end = next(i for i, n in enumerate(body) if i > start and isinstance(n, ast.If)
               and "should_run_autosens" in ast.unparse(n.test))
    lines = source.splitlines()[body[start].lineno - 1:body[end].end_lineno]
    code = ("async def _autosens_block(user_settings, session, user, persist_autosens_run):\n" +
            textwrap.indent(textwrap.dedent("\n".join(lines)), "    ") +
            "\n    return autosens_ratio, autosens_reason\n")
    return compile(code, relative, "exec")


class Fakes:
    tdd = None
    local = None


class DynamicISFService:
    @staticmethod
    async def calculate_dynamic_ratio(username, session, settings, return_debug=False):
        assert return_debug is True
        if isinstance(Fakes.tdd, Exception):
            raise Fakes.tdd
        return Fakes.tdd


class AutosensService:
    @staticmethod
    async def calculate_autosens(username, session, settings, record_run=False, compression_config=None):
        if Fakes.local is None:
            raise RuntimeError("local failed")
        ratio, flags = Fakes.local
        return types.SimpleNamespace(ratio=ratio, reason_flags=flags)


def kotlin_double(value):
    if value is None:
        return "null"
    text = repr(float(value))
    assert float(text) == float(value) and "inf" not in text and "nan" not in text
    return text


def kotlin_string(value):
    return "null" if value is None else '"' + value.replace("\\", "\\\\").replace('"', '\\"').replace("$", "\\$") + '"'


def strings(values):
    return "listOf(" + ", ".join(kotlin_string(v) for v in values) + ")"


def main():
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    checkout, expected_sha = sys.argv[1], sys.argv[2]
    sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
    if sha != expected_sha:
        raise SystemExit(f"Legacy checkout is at {sha}, expected {expected_sha}")
    for name in ("app", "app.models", "app.services"):
        sys.modules.setdefault(name, types.ModuleType(name))
    stub("app.models.settings", UserSettings=type("UserSettings", (), {}))
    stub("app.services.smart_filter", FilterConfig=lambda **kwargs: types.SimpleNamespace(**kwargs))
    hybrid = load(checkout, "backend/app/services/autosens_hybrid.py", "app.services.autosens_hybrid")
    stub("app.services.dynamic_isf_service", DynamicISFService=DynamicISFService, TDDDebugInfo=object)
    namespace = {"AutosensService": AutosensService, "build_compression_config": hybrid.build_compression_config,
                 "combine_hybrid_autosens": hybrid.combine_hybrid_autosens,
                 "logger": types.SimpleNamespace(info=lambda *a, **k: None, error=lambda *a, **k: None,
                                                 exception=lambda *a, **k: None)}
    exec(extract_block(checkout), namespace)
    block = namespace["_autosens_block"]

    out = print
    out("package org.bolusai.engine.autosens")
    out()
    out("// GENERATED by scripts/legacy-vectors/capture_hybrid_autosens_vectors.py. Do not edit by hand.")
    out(f"// Source: DanielGTdiabetes/bolus_ai@{sha} backend/app/services/autosens_hybrid.py::combine_hybrid_autosens "
        "and the Autosens block of backend/app/services/bolus_calc_service.py")
    out("// Synthetic ratios, debug values and bounds. Observed behaviour, not clinical approval.")
    out()
    out("/** A direct call of `combine_hybrid_autosens`; [raises] when Legacy raised `ValueError`. */")
    out("internal class HybridCombineVector(")
    out("    val tdd: Double, val local: Double, val minRatio: Double, val maxRatio: Double, val flags: List<String>,")
    out("    val localError: String?, val raises: Boolean, val ratio: Double?, val rawRatio: Double?, val blocked: Boolean?,")
    out("    val reason: String?, val blockingFlags: List<String>,")
    out(")")
    out()
    out("/** The Autosens block of the bolus; [tddFailed] when the TDD service raised. */")
    out("internal class HybridBlockVector(")
    out("    val name: String, val tddFailed: Boolean, val tddRatio: Double, val recentTdd: Double, val baselineTdd: Double,")
    out("    val basalSource: String, val localRatio: Double, val localFlags: List<String>, val minRatio: Double,")
    out("    val maxRatio: Double, val ratio: Double, val reason: String,")
    out(")")
    out()
    out(f"internal const val HYBRID_AUTOSENS_VECTORS_SHA: String = \"{sha}\"")
    out()
    out("internal val HYBRID_COMBINE_VECTORS: List<HybridCombineVector> = listOf(")
    for tdd, local, low, high, flags, error in DIRECT:
        try:
            d = hybrid.combine_hybrid_autosens(tdd_ratio=tdd, local_ratio=local, min_ratio=low, max_ratio=high,
                                               local_reason_flags=flags, local_error=error)
            result = (f"false, {kotlin_double(d.ratio)}, {kotlin_double(d.raw_ratio)}, {str(d.blocked).lower()}, "
                      f"{kotlin_string(d.reason)}, {strings(d.blocking_flags)}")
        except ValueError:
            result = "true, null, null, null, null, listOf()"
        out(f"    HybridCombineVector({kotlin_double(tdd)}, {kotlin_double(local)}, {kotlin_double(low)}, "
            f"{kotlin_double(high)}, {strings(flags)}, {kotlin_string(error)},")
        out(f"        {result}),")
    out(")")
    out()
    out("internal val HYBRID_BLOCK_VECTORS: List<HybridBlockVector> = listOf(")
    for name, tdd, local, (low, high) in BLOCK:
        Fakes.tdd, Fakes.local = tdd, local
        settings = types.SimpleNamespace(
            autosens=types.SimpleNamespace(enabled=True, min_ratio=low, max_ratio=high),
            nightscout=types.SimpleNamespace(filter_compression=False, filter_night_start_hour=23,
                                             filter_night_end_hour=7, treatments_lookback_minutes=120))
        ratio, reason = asyncio.run(block(settings, object(), types.SimpleNamespace(username="synthetic"), False))
        failed = isinstance(tdd, Exception)
        t_ratio, d = (0.0, debug(0.0, 0.0, "")) if failed else tdd
        out(f"    HybridBlockVector(\"{name}\", {str(failed).lower()}, {kotlin_double(t_ratio)}, "
            f"{kotlin_double(d.recent_tdd)}, {kotlin_double(d.baseline_tdd)}, \"{d.basal_source}\",")
        out(f"        {kotlin_double(local[0])}, {strings(local[1])}, {kotlin_double(low)}, {kotlin_double(high)}, "
            f"{kotlin_double(ratio)}, {kotlin_string(reason)}),")
    out(")")


if __name__ == "__main__":
    main()
