"""Capture IOB-ceiling and stacking-warning vectors from Legacy `_calculate_core` (ADR 0033).

Read-only audit tool, same loader and rules as `capture_candidate_vectors.py`. Nothing else of Legacy is imported and
nothing is written to it.

Usage (run with `python3 -I` from outside the checkout):
    python3 -I capture_iob_ceiling_vectors.py <legacy-checkout> <expected-sha> > CandidateIobCeilingLegacyVectors.kt
"""
import pathlib
import subprocess
import sys

sys.dont_write_bytecode = True  # never leave a generated file next to the scripts
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from capture_candidate_vectors import kotlin_double, load_core  # noqa: E402
from capture_exercise_vectors import load_constants, text  # noqa: E402

FIELDS = ("name", "carbs", "fat", "protein", "cr", "isf", "target", "bg", "iob", "step", "max_bolus", "max_iob",
          "minutes", "intensity", "min_interval", "last_bolus")

CASES = [
    # name, carbs, fat, protein, cr, isf, target, bg, iob, round_step, max_bolus, max_iob,
    # exercise minutes, intensity, min_bolus_interval_min, last_bolus_minutes
    ("ceiling_not_reached", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 0.0, 0.1, 15.0, 10.0, 0, "moderate", 0, None),
    ("exactly_at_the_ceiling_is_not_cut", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 0.0, 0.1, 15.0, 8.0, 0, "moderate", 0, None),
    ("cut_to_the_ceiling", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 0.0, 0.1, 15.0, 5.0, 0, "moderate", 0, None),
    ("cut_to_what_the_iob_leaves", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 1.5, 0.1, 15.0, 6.0, 0, "moderate", 0, None),
    ("iob_already_above_the_ceiling", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 3.0, 0.1, 15.0, 2.0, 0, "moderate", 0, None),
    ("iob_exactly_at_the_ceiling", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 2.0, 0.1, 15.0, 2.0, 0, "moderate", 0, None),
    ("zero_ceiling_is_no_limit", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 0.0, 0.1, 15.0, 0.0, 0, "moderate", 0, None),
    ("absent_ceiling_is_no_limit", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 0.0, 0.1, 15.0, None, 0, "moderate", 0, None),
    ("extended_part_removed_first", 40.0, 20.0, 30.0, 10.0, 40.0, 110.0, 110.0, 0.0, 0.1, 15.0, 3.0, 0, "moderate", 0, None),
    ("extended_part_cut_partially", 40.0, 20.0, 30.0, 10.0, 40.0, 110.0, 110.0, 0.0, 0.1, 15.0, 4.3, 0, "moderate", 0, None),
    ("extended_part_kept_at_the_ceiling", 40.0, 20.0, 30.0, 10.0, 40.0, 110.0, 110.0, 0.0, 0.1, 15.0, 4.6, 0, "moderate", 0, None),
    ("extended_part_cut_with_iob", 40.0, 20.0, 30.0, 10.0, 40.0, 110.0, 110.0, 0.5, 0.1, 15.0, 4.8, 0, "moderate", 0, None),
    ("ceiling_before_exercise", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 0.0, 0.1, 15.0, 5.0, 60, "moderate", 0, None),
    ("ceiling_before_exercise_with_extended", 40.0, 20.0, 30.0, 10.0, 40.0, 110.0, 110.0, 0.0, 0.1, 15.0, 4.3, 90, "high", 0, None),
    ("ceiling_then_rounding_to_half_units", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 0.0, 0.5, 15.0, 4.33, 0, "moderate", 0, None),
    ("ceiling_then_maximum_bolus", 200.0, 0.0, 0.0, 8.0, 30.0, 100.0, 220.0, 0.0, 0.5, 10.0, 12.0, 0, "moderate", 0, None),
    ("hypo_stop_still_cancels", 40.0, 0.0, 0.0, 10.0, 40.0, 110.0, 65.0, 0.0, 0.1, 15.0, 2.0, 0, "moderate", 0, None),
    ("negative_correction_then_ceiling", 30.0, 0.0, 0.0, 10.0, 40.0, 120.0, 90.0, 2.0, 0.1, 15.0, 3.0, 0, "moderate", 0, None),
    ("fractional_iob_and_ceiling", 47.0, 0.0, 0.0, 9.0, 45.0, 105.0, 163.0, 0.37, 0.05, 15.0, 5.25, 0, "moderate", 0, None),
    ("without_carbs_the_correction_is_cut", 0.0, 0.0, 0.0, 10.0, 40.0, 100.0, 220.0, 0.5, 0.1, 15.0, 2.0, 0, "moderate", 0, None),
    ("stacking_below_the_interval_only_warns", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 0.0, 0.1, 15.0, None, 0, "moderate", 120, 30),
    ("stacking_one_minute_below", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 0.0, 0.1, 15.0, None, 0, "moderate", 120, 119),
    ("stacking_exactly_at_the_interval", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 0.0, 0.1, 15.0, None, 0, "moderate", 120, 120),
    ("stacking_above_the_interval", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 0.0, 0.1, 15.0, None, 0, "moderate", 120, 200),
    ("stacking_last_bolus_just_now", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 0.0, 0.1, 15.0, None, 0, "moderate", 120, 0),
    ("stacking_interval_zero_is_off", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 0.0, 0.1, 15.0, None, 0, "moderate", 0, 5),
    ("stacking_without_last_bolus_says_nothing", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 0.0, 0.1, 15.0, None, 0, "moderate", 120, None),
    ("stacking_and_ceiling_together", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 190.0, 1.0, 0.1, 15.0, 4.0, 0, "moderate", 90, 45),
]

WARSAW_SIMPLE, WARSAW_DUAL, WARSAW_TRIGGER = 0.1, 0.2, 300


def optional(value):
    return "null" if value is None else f"\"{text(value)}\""


def main():
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    checkout, expected_sha = sys.argv[1], sys.argv[2]
    sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
    if sha != expected_sha:
        raise SystemExit(f"Legacy checkout is at {sha}, expected {expected_sha}")
    core, calculation_input = load_core(checkout)
    load_constants(checkout)

    def run(c, dual=False, max_iob="case", interval="case"):
        return core(calculation_input(
            carbs_g=c["carbs"], target_mgdl=c["target"], cr=c["cr"], isf=c["isf"], fiber_g=0.0, fat_g=c["fat"],
            protein_g=c["protein"], bg_mgdl=c["bg"], bg_trend=None, bg_is_stale=False, bg_age_minutes=0.0,
            iob_u=c["iob"], autosens_ratio=1.0, alcohol_mode=False, exercise_minutes=c["minutes"],
            exercise_intensity=c["intensity"], use_fiber_deduction=False, max_bolus_u=c["max_bolus"],
            max_correction_u=5.0, round_step=c["step"], warsaw_enabled=True, warsaw_factor_simple=WARSAW_SIMPLE,
            warsaw_factor_dual=WARSAW_DUAL, warsaw_trigger=WARSAW_TRIGGER, dual_bolus_enabled=dual,
            techne_enabled=False, strategy="auto", max_iob_u=c["max_iob"] if max_iob == "case" else max_iob,
            min_bolus_interval_min=c["min_interval"] if interval == "case" else interval,
            last_bolus_minutes=c["last_bolus"]))

    print("package org.bolusai.engine.candidate")
    print()
    print("// GENERATED by scripts/legacy-vectors/capture_iob_ceiling_vectors.py. Do not edit by hand.")
    print(f"// Source: DanielGTdiabetes/bolus_ai@{sha} backend/app/services/bolus_engine.py::_calculate_core")
    print(f"// Synthetic inputs. Warsaw on with factors {WARSAW_SIMPLE} and {WARSAW_DUAL} and trigger {WARSAW_TRIGGER} kcal,")
    print("// fibre off, dual delivery off, every other Legacy feature disabled. maxIob null is Legacy `max_iob_u=None`;")
    print("// lastBolusMinutes null is Legacy `last_bolus_minutes=None`. extendedU is the rounded extended part with dual")
    print("// delivery on. totalWithoutCeilingU and the warning flags come from the same case. Observed behaviour, not")
    print("// clinical approval.")
    print()
    print("internal class IobCeilingVector(")
    print("    val name: String, val carbs: String, val fat: String, val protein: String, val carbRatio: String,")
    print("    val sensitivity: String, val target: String, val glucose: String, val iob: String, val roundStep: String,")
    print("    val maxBolus: String, val maxIob: String?, val exerciseMinutes: Int, val exerciseIntensity: String,")
    print("    val minBolusIntervalMin: Int, val lastBolusMinutes: Int?,")
    print("    val mealU: Double, val correctionU: Double, val totalU: Double, val extendedU: Double,")
    print("    val totalWithoutCeilingU: Double, val ceilingWarned: Boolean, val stackingWarned: Boolean,")
    print(")")
    print()
    print(f"internal const val IOB_CEILING_VECTORS_SHA: String = \"{sha}\"")
    print(f"internal const val IOB_CEILING_VECTORS_WARSAW_SIMPLE: String = \"{text(WARSAW_SIMPLE)}\"")
    print(f"internal const val IOB_CEILING_VECTORS_WARSAW_DUAL: String = \"{text(WARSAW_DUAL)}\"")
    print(f"internal const val IOB_CEILING_VECTORS_WARSAW_TRIGGER: String = \"{WARSAW_TRIGGER}\"")
    print()
    print("internal val IOB_CEILING_VECTORS: List<IobCeilingVector> = listOf(")
    for case in CASES:
        c = dict(zip(FIELDS, case))
        result = run(c)
        dual = run(c, dual=True)
        without = run(c, max_iob=None)
        silent = run(c, interval=0)
        ceiling = any("techo de IOB" in w for w in result.warnings)
        stacking = any("STACKING" in w for w in result.warnings)
        assert result.later_u == 0.0 and dual.total_u == result.total_u, c["name"]
        # The stacking check never changes a dose.
        assert silent.total_u == result.total_u and silent.meal_u == result.meal_u, c["name"]
        assert not any("STACKING" in w for w in silent.warnings), c["name"]
        values = ", ".join(f"\"{text(c[key])}\"" for key in FIELDS[1:11])
        last = "null" if c["last_bolus"] is None else str(c["last_bolus"])
        print(f"    IobCeilingVector(\"{c['name']}\", {values}, {optional(c['max_iob'])}, {c['minutes']},")
        print(f"        \"{c['intensity']}\", {c['min_interval']}, {last},")
        print(f"        {kotlin_double(result.meal_u)},")
        print(f"        {kotlin_double(result.corr_u)},")
        print(f"        {kotlin_double(result.total_u)},")
        print(f"        {kotlin_double(dual.later_u)},")
        print(f"        {kotlin_double(without.total_u)},")
        print(f"        {'true' if ceiling else 'false'}, {'true' if stacking else 'false'}),")
    print(")")


if __name__ == "__main__":
    main()
