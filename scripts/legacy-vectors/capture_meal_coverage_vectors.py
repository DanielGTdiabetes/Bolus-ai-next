"""Capture meal coverage vectors from Legacy `meal_coverage_service` (ADR 0064).

Read-only audit tool. It loads `backend/app/services/meal_coverage_service.py` from a local, detached checkout of
`DanielGTdiabetes/bolus_ai` pinned to an exact SHA and calls only its two pure functions,
`calculate_incremental_nutrition` and `covered_after_confirmation`. The database imports they do not use (SQLAlchemy
and the `MealCoverageState` model) are replaced by inert stubs. Nothing touches Legacy settings, databases, networks or
files.

The sequences chain the two functions exactly as the Telegram bot does (`service.py`, `state_context` before the
calculation and `covered_after_confirmation` when a bolus is accepted): the incremental nutrition of the current meal
against what is covered, then the coverage after the accepted dose, which is what the next step reads.

Usage (run with `python3 -I` from outside the checkout):
    python3 -I capture_meal_coverage_vectors.py <legacy-checkout> <expected-sha> > MealCoverageLegacyVectors.kt
"""
import struct
import subprocess
import sys
import types

ZERO = (0.0, 0.0, 0.0, 0.0)

# name, current (carbs, fat, protein, fiber), covered
INCREMENTAL = [
    ("nothing_covered", (60.0, 20.0, 15.0, 5.0), ZERO),
    ("meal_grew", (80.0, 25.0, 15.0, 6.0), (60.0, 20.0, 15.0, 5.0)),
    ("meal_shrank", (40.0, 10.0, 15.0, 5.0), (60.0, 20.0, 15.0, 5.0)),
    ("meal_unchanged", (60.0, 20.0, 15.0, 5.0), (60.0, 20.0, 15.0, 5.0)),
    ("mixed_up_and_down", (70.0, 12.0, 18.0, 4.0), (60.0, 20.0, 15.0, 5.0)),
    ("quantized_half_up", (12.35, 0.05, 7.25, 3.449), (2.25, 0.0, 0.0, 0.0)),
    ("three_decimals", (45.678, 9.999, 0.001, 12.345), ZERO),
]

# name, covered before, delta, accepted (U), recommended upfront (U), positive correction after IOB (U), round step (U)
ALLOCATION = [
    ("full_dose", ZERO, (60.0, 20.0, 15.0, 5.0), 6.0, 6.0, 0.0, 0.5),
    ("full_within_tolerance", ZERO, (60.0, 20.0, 15.0, 5.0), 5.8, 6.0, 0.0, 0.5),
    ("just_outside_tolerance", ZERO, (60.0, 20.0, 15.0, 5.0), 5.7, 6.0, 0.0, 0.5),
    ("more_than_recommended", ZERO, (60.0, 20.0, 15.0, 5.0), 8.0, 6.0, 0.0, 0.5),
    ("half_dose", ZERO, (60.0, 20.0, 15.0, 5.0), 3.0, 6.0, 0.0, 0.5),
    ("partial_with_correction", ZERO, (50.0, 10.0, 10.0, 2.0), 4.0, 6.0, 1.0, 0.5),
    ("partial_only_food_part", ZERO, (50.0, 10.0, 10.0, 2.0), 5.0, 6.0, 1.0, 0.1),
    ("correction_only", ZERO, (0.0, 0.0, 0.0, 0.0), 1.0, 2.0, 2.0, 0.5),
    ("correction_larger_than_dose", ZERO, (30.0, 0.0, 0.0, 0.0), 1.0, 2.0, 3.0, 0.5),
    ("zero_accepted", ZERO, (30.0, 5.0, 5.0, 1.0), 0.0, 3.0, 0.0, 0.5),
    ("nothing_recommended", (20.0, 0.0, 0.0, 0.0), (0.0, 0.0, 0.0, 0.0), 0.0, 0.0, 0.0, 0.5),
    ("half_up_tie", ZERO, (0.3, 0.1, 0.5, 0.7), 1.0, 2.0, 0.0, 0.1),
    ("short_fraction_tie", ZERO, (1.0, 3.0, 5.0, 7.0), 0.3, 2.0, 0.0, 0.1),
    ("float_division_tie", ZERO, (0.3, 0.1, 0.5, 0.7), 0.35, 0.7, 0.0, 0.05),
    ("third", (10.0, 2.0, 0.0, 1.0), (30.0, 9.0, 4.5, 3.3), 1.0, 3.0, 0.0, 0.1),
    ("binary_recommended", ZERO, (45.0, 12.0, 9.0, 4.0), 2.0, 4.5 + 1.5000000000000002, 0.0, 0.5),
    ("tiny_round_step", ZERO, (40.0, 0.0, 0.0, 0.0), 3.999, 4.0, 0.0, 0.0),
    ("big_values", (999.9, 100.0, 50.0, 10.0), (12345.6, 789.1, 234.5, 67.8), 12.3, 98.7, 0.0, 0.1),
]

# name, steps of (current, accepted or None, recommended upfront, positive correction after IOB, round step)
SEQUENCES = [
    ("grows_after_full_dose", [
        ((60.0, 20.0, 15.0, 5.0), 6.0, 6.0, 0.0, 0.5),
        ((80.0, 25.0, 15.0, 6.0), 2.0, 2.0, 0.0, 0.5),
        ((80.0, 25.0, 15.0, 6.0), None, 0.0, 0.0, 0.5),
    ]),
    ("shrinks_after_full_dose", [
        ((60.0, 20.0, 15.0, 5.0), 6.0, 6.0, 0.0, 0.5),
        ((40.0, 20.0, 15.0, 5.0), None, 0.0, 0.0, 0.5),
    ]),
    ("unchanged_after_full_dose", [
        ((60.0, 20.0, 15.0, 5.0), 6.0, 6.0, 0.0, 0.5),
        ((60.0, 20.0, 15.0, 5.0), None, 0.0, 0.0, 0.5),
    ]),
    ("changes_twice", [
        ((50.0, 10.0, 10.0, 3.0), 5.0, 5.0, 0.0, 0.5),
        ((65.0, 12.0, 10.0, 4.0), 1.5, 1.5, 0.0, 0.5),
        ((90.0, 20.0, 14.0, 6.0), 2.5, 2.5, 0.0, 0.5),
        ((90.0, 20.0, 14.0, 6.0), None, 0.0, 0.0, 0.5),
    ]),
    ("partial_then_rest", [
        ((60.0, 20.0, 15.0, 5.0), 3.0, 6.0, 0.0, 0.5),
        ((60.0, 20.0, 15.0, 5.0), 3.0, 3.0, 0.0, 0.5),
        ((60.0, 20.0, 15.0, 5.0), None, 0.0, 0.0, 0.5),
    ]),
    ("partial_with_correction_then_grows", [
        ((50.0, 10.0, 10.0, 2.0), 4.0, 6.0, 1.0, 0.5),
        ((70.0, 10.0, 10.0, 2.0), 4.0, 4.0, 0.0, 0.5),
        ((70.0, 10.0, 10.0, 2.0), None, 0.0, 0.0, 0.5),
    ]),
    ("shrinks_then_grows_back", [
        ((60.0, 0.0, 0.0, 0.0), 6.0, 6.0, 0.0, 0.1),
        ((45.0, 0.0, 0.0, 0.0), None, 0.0, 0.0, 0.1),
        ((75.0, 0.0, 0.0, 0.0), 1.5, 1.5, 0.0, 0.1),
        ((75.0, 0.0, 0.0, 0.0), None, 0.0, 0.0, 0.1),
    ]),
]


def load(checkout):
    for name in ("app", "app.models", "app.services", "sqlalchemy", "sqlalchemy.dialects", "sqlalchemy.ext"):
        sys.modules.setdefault(name, types.ModuleType(name))
    sqlalchemy = sys.modules["sqlalchemy"]
    sqlalchemy.select = None
    for dialect in ("postgresql", "sqlite"):
        module = types.ModuleType(f"sqlalchemy.dialects.{dialect}")
        module.insert = None
        sys.modules[f"sqlalchemy.dialects.{dialect}"] = module
    session = types.ModuleType("sqlalchemy.ext.asyncio")
    session.AsyncSession = type("AsyncSession", (), {})
    sys.modules["sqlalchemy.ext.asyncio"] = session
    model = types.ModuleType("app.models.meal_coverage")
    model.MealCoverageState = type("MealCoverageState", (), {})
    sys.modules["app.models.meal_coverage"] = model
    module = types.ModuleType("app.services.meal_coverage_service")
    # The dataclasses of the module look themselves up by module name.
    sys.modules["app.services.meal_coverage_service"] = module
    relative = "backend/app/services/meal_coverage_service.py"
    exec(compile(open(f"{checkout}/{relative}", encoding="utf-8").read(), relative, "exec"), module.__dict__)
    return module


def nutrition(values):
    return dict(zip(("carbs", "fat", "protein", "fiber"), values))


def kotlin_double(value):
    bits = int.from_bytes(struct.pack(">d", value), "big")
    return f"Double.fromBits(0x{bits:016x}uL.toLong()) /* {value!r} */"


def text(value):
    """The canonical decimal text Next stores for an input: no trailing zeros, at most three decimals."""
    rendered = repr(float(value))
    if "e" in rendered:
        raise SystemExit(f"Input {value!r} has no plain decimal form")
    rendered = rendered.rstrip("0").rstrip(".")
    return rendered or "0"


def grams(values):
    """A quantized result of Legacy: tenths written with one decimal, as Next writes them."""
    return "Grams(" + ", ".join(f"\"{float(values[name]):.1f}\"" for name in ("carbs", "fat", "protein", "fiber")) + ")"


def given(values):
    return "Grams(" + ", ".join(f"\"{text(value)}\"" for value in values) + ")"


def main():
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    checkout, expected_sha = sys.argv[1], sys.argv[2]
    sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
    if sha != expected_sha:
        raise SystemExit(f"Legacy checkout is at {sha}, expected {expected_sha}")
    service = load(checkout)
    incremental = service.calculate_incremental_nutrition
    covered_after = service.covered_after_confirmation
    print("package org.bolusai.engine.coverage")
    print()
    print("// GENERATED by scripts/legacy-vectors/capture_meal_coverage_vectors.py. Do not edit by hand.")
    print(f"// Source: DanielGTdiabetes/bolus_ai@{sha} backend/app/services/meal_coverage_service.py::"
          "calculate_incremental_nutrition, covered_after_confirmation.")
    print("// Synthetic meals and doses. Observed behaviour, not clinical approval.")
    print()
    print("/** Carbohydrates, fat, protein and fibre in grams, as decimal text. */")
    print("internal class Grams(val carbs: String, val fat: String, val protein: String, val fiber: String)")
    print()
    print("internal class IncrementalVector(")
    print("    val name: String, val current: Grams, val covered: Grams,")
    print("    val expectedCurrent: Grams, val expectedCovered: Grams, val delta: Grams, val reductions: Grams,")
    print(")")
    print()
    print("internal class AllocationVector(")
    print("    val name: String, val coveredBefore: Grams, val delta: Grams, val accepted: String, val recommended: Double,")
    print("    val correction: Double, val roundStep: String,")
    print("    val coveredAfter: Grams, val fraction: Double, val foodAllocated: Double, val correctionAllocated: Double,")
    print(")")
    print()
    print("/** One step of a meal: the current meal, then the dose accepted for it, or none when [accepted] is null. */")
    print("internal class SequenceStep(")
    print("    val current: Grams, val accepted: String?, val recommended: Double, val correction: Double, val roundStep: String,")
    print("    val delta: Grams, val reductions: Grams, val coveredAfter: Grams,")
    print(")")
    print()
    print("internal class SequenceVector(val name: String, val steps: List<SequenceStep>)")
    print()
    print(f"internal const val MEAL_COVERAGE_VECTORS_SHA: String = \"{sha}\"")
    print()
    print("internal val INCREMENTAL_VECTORS: List<IncrementalVector> = listOf(")
    for name, current, covered in INCREMENTAL:
        result = incremental(nutrition(current), nutrition(covered))
        print(f"    IncrementalVector(\"{name}\", {given(current)}, {given(covered)},")
        print(f"        {grams(result.current)}, {grams(result.covered)},")
        print(f"        {grams(result.delta)}, {grams(result.reductions)}),")
    print(")")
    print()
    print("internal val ALLOCATION_VECTORS: List<AllocationVector> = listOf(")
    for name, before, delta, accepted, recommended, correction, step in ALLOCATION:
        after, fraction, food, corr = covered_after(
            covered_before=nutrition(before), delta=nutrition(delta), accepted_u=accepted,
            recommended_upfront_u=recommended, positive_correction_after_iob_u=correction, round_step_u=step)
        print(f"    AllocationVector(\"{name}\", {given(before)}, {given(delta)}, \"{text(accepted)}\",")
        print(f"        {kotlin_double(recommended)}, {kotlin_double(correction)}, \"{text(step)}\",")
        print(f"        {grams(after)}, {kotlin_double(fraction)}, {kotlin_double(food)}, {kotlin_double(corr)}),")
    print(")")
    print()
    print("internal val SEQUENCE_VECTORS: List<SequenceVector> = listOf(")
    for name, steps in SEQUENCES:
        print(f"    SequenceVector(\"{name}\", listOf(")
        covered = nutrition(ZERO)
        for current, accepted, recommended, correction, step in steps:
            state = incremental(nutrition(current), covered)
            if accepted is not None:
                covered, _, _, _ = covered_after(
                    covered_before=state.covered, delta=state.delta, accepted_u=accepted,
                    recommended_upfront_u=recommended, positive_correction_after_iob_u=correction, round_step_u=step)
            shown = "null" if accepted is None else f"\"{text(accepted)}\""
            print(f"        SequenceStep({given(current)}, {shown}, {kotlin_double(recommended)},")
            print(f"            {kotlin_double(correction)}, \"{text(step)}\",")
            print(f"            {grams(state.delta)}, {grams(state.reductions)}, {grams(covered)}),")
        print("    )),")
    print(")")


if __name__ == "__main__":
    main()
