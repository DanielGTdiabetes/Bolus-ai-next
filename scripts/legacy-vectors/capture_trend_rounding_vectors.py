"""Capture vectors of the rounding by the sensor arrow from Legacy `_smart_round` and `_calculate_core` (ADR 0090).

Read-only audit tool, same loader and rules as `capture_candidate_vectors.py`. `load_constants` loads the Legacy
`app.models.enums` module `_smart_round` imports for its `Trend` names. Nothing else of Legacy is imported and nothing
is written to it.

Two families:
- `_smart_round(value, step, trend, max_change, explain, bg)` called directly on the borders of the rule (glucose 99 and
  100, the maximum change at its edge, steps that are not exact in binary);
- `_calculate_core` with `techne_enabled=True`: rising, falling, flat, no direction, glucose below 100, a change above
  the maximum, alcohol, a dual delivery with an extended part, the maximum bolus after the rounding and the hypo stop.
  Each case also runs with `techne_enabled=False`, the ordinary rounding Next keeps with the switch off.

Usage (run with `python3 -I` from outside the checkout):
    python3 -I capture_trend_rounding_vectors.py <legacy-checkout> <expected-sha> > CandidateTrendRoundingLegacyVectors.kt
"""
import pathlib
import subprocess
import sys

sys.dont_write_bytecode = True  # never leave a generated file next to the scripts
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from capture_candidate_vectors import kotlin_double, load_core  # noqa: E402
from capture_exercise_vectors import load_constants, text  # noqa: E402

SMART_ROUND_CASES = [
    # name, value, step, trend, max_change, bg
    ("rising_ceils", 2.1, 0.5, "SingleUp", 0.5, 150.0),
    ("double_up_ceils", 2.1, 0.5, "DoubleUp", 0.5, 150.0),
    ("forty_five_up_ceils", 2.1, 0.5, "FortyFiveUp", 0.5, 150.0),
    ("falling_floors", 2.4, 0.5, "SingleDown", 0.5, 150.0),
    ("double_down_floors", 2.4, 0.5, "DoubleDown", 0.5, 150.0),
    ("forty_five_down_floors", 2.4, 0.5, "FortyFiveDown", 0.5, 150.0),
    ("flat_is_nearest", 2.4, 0.5, "Flat", 0.5, 150.0),
    ("not_computable_is_nearest", 2.4, 0.5, "NOT COMPUTABLE", 0.5, 150.0),
    ("rate_out_of_range_is_nearest", 2.1, 0.5, "RATE OUT OF RANGE", 0.5, 150.0),
    ("none_is_nearest", 2.1, 0.5, "NONE", 0.5, 150.0),
    ("rising_glucose_99_is_nearest", 2.1, 0.5, "SingleUp", 0.5, 99.0),
    ("rising_glucose_100_ceils", 2.1, 0.5, "SingleUp", 0.5, 100.0),
    ("rising_glucose_99_9_is_nearest", 2.1, 0.5, "SingleUp", 0.5, 99.9),
    ("falling_glucose_99_floors", 2.4, 0.5, "SingleDown", 0.5, 99.0),
    ("falling_glucose_60_floors", 2.4, 0.5, "SingleDown", 0.5, 60.0),
    ("change_at_the_maximum_applies", 1.4, 1.0, "SingleUp", 0.6, 150.0),
    ("change_above_the_maximum_is_nearest", 1.4, 1.0, "SingleUp", 0.5, 150.0),
    ("change_at_the_edge_of_the_tolerance", 1.4, 1.0, "SingleUp", 0.599, 150.0),
    ("change_inside_the_tolerance", 1.4999, 1.0, "SingleUp", 0.5, 150.0),
    ("falling_change_above_the_maximum", 1.6, 1.0, "SingleDown", 0.5, 150.0),
    ("falling_change_at_the_maximum", 1.6, 1.0, "SingleDown", 0.6, 150.0),
    ("on_the_step_rising", 2.5, 0.5, "SingleUp", 0.5, 150.0),
    ("on_the_step_falling", 2.5, 0.5, "SingleDown", 0.5, 150.0),
    ("nearest_already_up", 2.4, 0.5, "SingleUp", 0.5, 150.0),
    ("nearest_already_down", 2.1, 0.5, "SingleDown", 0.5, 150.0),
    ("half_even_rising", 2.25, 0.5, "SingleUp", 0.5, 150.0),
    ("half_even_falling", 2.75, 0.5, "SingleDown", 0.5, 150.0),
    ("step_0_1_rising", 3.42, 0.1, "SingleUp", 0.5, 150.0),
    ("step_0_1_falling", 3.47, 0.1, "SingleDown", 0.5, 150.0),
    ("step_0_1_falling_on_0_3", 0.3, 0.1, "SingleDown", 0.5, 150.0),
    ("step_0_1_falling_on_2_4", 2.4, 0.1, "SingleDown", 0.5, 150.0),
    ("step_0_1_rising_on_2_4", 2.4, 0.1, "SingleUp", 0.5, 150.0),
    ("step_0_1_falling_on_6", 6.0, 0.1, "SingleDown", 0.5, 150.0),
    ("step_0_05_rising", 1.12, 0.05, "SingleUp", 0.5, 150.0),
    ("step_0_05_falling_on_1_15", 1.15, 0.05, "SingleDown", 0.5, 150.0),
    ("step_1_rising", 3.2, 1.0, "SingleUp", 1.0, 150.0),
    ("step_1_falling", 3.8, 1.0, "SingleDown", 1.0, 150.0),
    ("zero_value_rising", 0.0, 0.5, "SingleUp", 0.5, 150.0),
    ("small_value_falling_to_zero", 0.2, 0.5, "SingleDown", 0.5, 150.0),
]

CORE_FIELDS = ("name", "carbs", "fat", "protein", "cr", "isf", "target", "bg", "iob", "step", "max_bolus", "trend",
               "max_change", "alcohol", "minutes")

CORE_CASES = [
    # name, carbs, fat, protein, cr, isf, target, bg, iob, round_step, max_bolus, trend, max_change, alcohol, minutes
    ("rising_rounds_up", 52.0, 0.0, 0.0, 10.0, 40.0, 110.0, 150.0, 0.0, 0.5, 15.0, "SingleUp", 0.5, False, 0),
    ("falling_rounds_down", 52.0, 0.0, 0.0, 10.0, 40.0, 110.0, 150.0, 0.0, 0.5, 15.0, "SingleDown", 0.5, False, 0),
    ("flat_rounds_to_nearest", 52.0, 0.0, 0.0, 10.0, 40.0, 110.0, 150.0, 0.0, 0.5, 15.0, "Flat", 0.5, False, 0),
    ("double_up", 47.0, 0.0, 0.0, 9.0, 45.0, 105.0, 163.0, 0.37, 0.1, 15.0, "DoubleUp", 0.5, False, 0),
    ("double_down", 47.0, 0.0, 0.0, 9.0, 45.0, 105.0, 163.0, 0.37, 0.1, 15.0, "DoubleDown", 0.5, False, 0),
    ("forty_five_up_step_one", 52.0, 0.0, 0.0, 10.0, 40.0, 110.0, 150.0, 0.0, 1.0, 15.0, "FortyFiveUp", 1.0, False, 0),
    ("forty_five_down_step_one", 58.0, 0.0, 0.0, 10.0, 40.0, 110.0, 150.0, 0.0, 1.0, 15.0, "FortyFiveDown", 1.0, False, 0),
    ("no_direction_rounds_to_nearest", 52.0, 0.0, 0.0, 10.0, 40.0, 110.0, 150.0, 0.0, 0.5, 15.0, "NOT COMPUTABLE", 0.5, False, 0),
    ("no_trend_rounds_to_nearest", 52.0, 0.0, 0.0, 10.0, 40.0, 110.0, 150.0, 0.0, 0.5, 15.0, None, 0.5, False, 0),
    ("rising_below_100_rounds_to_nearest", 52.0, 0.0, 0.0, 10.0, 40.0, 110.0, 99.0, 0.0, 0.5, 15.0, "SingleUp", 0.5, False, 0),
    ("rising_at_100_rounds_up", 52.0, 0.0, 0.0, 10.0, 40.0, 110.0, 100.0, 0.0, 0.5, 15.0, "SingleUp", 0.5, False, 0),
    ("falling_below_100_rounds_down", 58.0, 0.0, 0.0, 10.0, 40.0, 110.0, 95.0, 0.0, 0.5, 15.0, "SingleDown", 0.5, False, 0),
    ("change_above_max_rounds_to_nearest", 52.0, 0.0, 0.0, 10.0, 40.0, 110.0, 150.0, 0.0, 1.0, 15.0, "SingleUp", 0.5, False, 0),
    ("alcohol_rounds_to_nearest", 52.0, 0.0, 0.0, 10.0, 40.0, 110.0, 110.0, 0.0, 0.5, 15.0, "SingleUp", 0.5, True, 0),
    ("dual_extended_part_rounds_to_nearest", 40.0, 20.0, 30.0, 10.0, 40.0, 110.0, 150.0, 0.0, 0.5, 15.0, "SingleUp", 0.5, False, 0),
    ("dual_falling", 40.0, 20.0, 30.0, 10.0, 40.0, 110.0, 150.0, 0.0, 0.5, 15.0, "SingleDown", 0.5, False, 0),
    ("maximum_bolus_after_rounding_up", 56.0, 0.0, 0.0, 10.0, 40.0, 110.0, 110.0, 0.0, 0.5, 5.5, "SingleUp", 0.5, False, 0),
    ("maximum_bolus_cuts_the_rounded_up_total", 56.0, 0.0, 0.0, 10.0, 40.0, 110.0, 110.0, 0.0, 0.5, 5.0, "SingleUp", 0.5, False, 0),
    ("maximum_bolus_with_dual_rising", 40.0, 20.0, 30.0, 10.0, 40.0, 110.0, 150.0, 0.0, 0.5, 4.0, "SingleUp", 0.5, False, 0),
    ("hypo_stop_after_falling", 52.0, 0.0, 0.0, 10.0, 40.0, 110.0, 65.0, 0.0, 0.5, 15.0, "SingleDown", 0.5, False, 0),
    ("exercise_then_rising", 60.0, 0.0, 0.0, 10.0, 40.0, 110.0, 150.0, 0.0, 0.5, 15.0, "SingleUp", 0.5, False, 45),
    ("binary_step_0_1_falling_on_2_4", 24.0, 0.0, 0.0, 10.0, 40.0, 110.0, 110.0, 0.0, 0.1, 15.0, "SingleDown", 0.5, False, 0),
    ("correction_only_rising", 0.0, 0.0, 0.0, 10.0, 40.0, 100.0, 183.0, 0.0, 0.5, 15.0, "SingleUp", 0.5, False, 0),
]

WARSAW_SIMPLE, WARSAW_DUAL, WARSAW_TRIGGER = 0.1, 0.2, 300


def optional(value):
    return "null" if value is None else f"\"{value}\""


def main():
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    checkout, expected_sha = sys.argv[1], sys.argv[2]
    sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
    if sha != expected_sha:
        raise SystemExit(f"Legacy checkout is at {sha}, expected {expected_sha}")
    core, calculation_input = load_core(checkout)
    load_constants(checkout)
    smart_round = core.__globals__["_smart_round"]

    def run(c, techne, dual):
        return core(calculation_input(
            carbs_g=c["carbs"], target_mgdl=c["target"], cr=c["cr"], isf=c["isf"], fiber_g=0.0, fat_g=c["fat"],
            protein_g=c["protein"], bg_mgdl=c["bg"], bg_trend=c["trend"], bg_is_stale=False, bg_age_minutes=0.0,
            iob_u=c["iob"], autosens_ratio=1.0, alcohol_mode=c["alcohol"], exercise_minutes=c["minutes"],
            exercise_intensity="moderate", use_fiber_deduction=False, max_bolus_u=c["max_bolus"],
            max_correction_u=5.0, round_step=c["step"], warsaw_enabled=True, warsaw_factor_simple=WARSAW_SIMPLE,
            warsaw_factor_dual=WARSAW_DUAL, warsaw_trigger=WARSAW_TRIGGER, dual_bolus_enabled=dual,
            techne_enabled=techne, techne_max_step=c["max_change"], strategy="auto", max_iob_u=None,
            min_bolus_interval_min=0, last_bolus_minutes=None))

    print("package org.bolusai.engine.candidate")
    print()
    print("// GENERATED by scripts/legacy-vectors/capture_trend_rounding_vectors.py. Do not edit by hand.")
    print(f"// Source: DanielGTdiabetes/bolus_ai@{sha} backend/app/services/bolus_engine.py::_smart_round and")
    print("// ::_calculate_core with techne_enabled=True. Synthetic inputs. trend is the Legacy name passed as bg_trend")
    print("// (null: bg_trend=None). Core cases: Warsaw on with factors 0.1 and 0.2 and trend 300 kcal, fibre off, maximum")
    print("// correction 5 U, no IOB ceiling, moderate exercise when minutes > 0. totalU, mealU and correctionU are with")
    print("// dual delivery off; upfrontDualU and laterDualU with it on; nearestTotalU with techne_enabled=False.")
    print("// Observed behaviour, not clinical approval.")
    print()
    print("internal class SmartRoundVector(")
    print("    val name: String, val value: Double, val roundStep: String, val trend: String, val maxChange: String,")
    print("    val glucose: String, val roundedU: Double,")
    print(")")
    print()
    print("internal class TrendRoundingCoreVector(")
    print("    val name: String, val carbs: String, val fat: String, val protein: String, val carbRatio: String,")
    print("    val sensitivity: String, val target: String, val glucose: String, val iob: String, val roundStep: String,")
    print("    val maxBolus: String, val trend: String?, val maxChange: String, val alcohol: Boolean, val exerciseMinutes: Int,")
    print("    val mealU: Double, val correctionU: Double, val totalU: Double, val upfrontDualU: Double,")
    print("    val laterDualU: Double, val nearestTotalU: Double,")
    print(")")
    print()
    print(f"internal const val TREND_ROUNDING_VECTORS_SHA: String = \"{sha}\"")
    print()
    print("internal val SMART_ROUND_VECTORS: List<SmartRoundVector> = listOf(")
    for name, value, step, trend, max_change, bg in SMART_ROUND_CASES:
        rounded = smart_round(value, step, trend, max_change, [], bg=bg)
        print(f"    SmartRoundVector(\"{name}\", {kotlin_double(value)}, \"{text(step)}\", \"{trend}\",")
        print(f"        \"{text(max_change)}\", \"{text(bg)}\", {kotlin_double(float(rounded))}),")
    print(")")
    print()
    print("internal val TREND_ROUNDING_CORE_VECTORS: List<TrendRoundingCoreVector> = listOf(")
    for case in CORE_CASES:
        c = dict(zip(CORE_FIELDS, case))
        off = run(c, True, False)
        on = run(c, True, True)
        nearest = run(c, False, False)
        # Delivery is metadata of the total: the switch of the dual delivery never changes it.
        assert off.total_u == on.total_u and off.later_u == 0.0, c["name"]
        values = ", ".join(f"\"{text(c[key])}\"" for key in CORE_FIELDS[1:11])
        print(f"    TrendRoundingCoreVector(\"{c['name']}\", {values},")
        print(f"        {optional(c['trend'])}, \"{text(c['max_change'])}\", {'true' if c['alcohol'] else 'false'}, {c['minutes']},")
        print(f"        {kotlin_double(off.meal_u)},")
        print(f"        {kotlin_double(off.corr_u)},")
        print(f"        {kotlin_double(float(off.total_u))},")
        print(f"        {kotlin_double(float(on.upfront_u))},")
        print(f"        {kotlin_double(float(on.later_u))},")
        print(f"        {kotlin_double(float(nearest.total_u))}),")
    print(")")


if __name__ == "__main__":
    main()
