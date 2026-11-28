"""Capture observed glucose forecast vectors from Legacy `ForecastEngine` (audit of LF-015, 2026-11-28).

Read-only audit tool. It loads `backend/app/services/math/curves.py`, `backend/app/services/math/basal.py` and
`backend/app/services/forecast_engine.py` from a local, detached checkout of `DanielGTdiabetes/bolus_ai` pinned to an
exact SHA. `app.models.forecast` (pydantic) is replaced by inert records, so no Legacy default, validator or fallback
of the request model takes part: every input the engine reads is written out in full in each vector. Nothing touches
Legacy settings, databases, networks or files, and nothing is written to Legacy.

Next has no forecast engine, so these vectors have no consumer yet. They record what Legacy computes for synthetic
inputs; they are observed behaviour, not clinical approval and not a rule of Next.

Usage (run with `python3 -I` from outside the checkout):
    python3 -I capture_forecast_vectors.py <legacy-checkout> <expected-sha> > legacy-forecast-vectors.json
"""
import json
import subprocess
import sys
import types

SOURCES = [
    "backend/app/services/forecast_engine.py::ForecastEngine",
    "backend/app/services/math/curves.py::InsulinCurves, CarbCurves",
    "backend/app/services/math/basal.py::BasalModels",
]


def params(**overrides):
    """Synthetic simulation parameters. Every field the engine reads is explicit; none comes from Legacy."""
    base = dict(
        isf=50.0, icr=10.0, dia_minutes=240, carb_absorption_minutes=180, insulin_peak_minutes=75,
        insulin_model="walsh", insulin_sensitivity_multiplier=1.0, basal_daily_units=0.0, basal_schedule=None,
        simulation_start_hour=None, warsaw_factor_simple=1.0, warsaw_trigger=50, use_fiber_deduction=False,
        fiber_factor=0.0, fiber_threshold=5.0, target_bg=100.0, basal_drift_handling="standard",
    )
    base.update(overrides)
    return base


def bolus(offset, units, duration=0.0):
    return dict(time_offset_min=offset, units=units, duration_minutes=duration)


def carbs(offset, grams, **overrides):
    base = dict(
        time_offset_min=offset, grams=grams, fiber_g=0.0, fat_g=0.0, protein_g=0.0, absorption_minutes=None,
        absorption_peak_min=None, absorption_tail_min=None, absorption_shape=None, icr=None, carb_profile=None,
    )
    base.update(overrides)
    return base


def basal(offset, units, kind, duration):
    return dict(time_offset_min=offset, units=units, type=kind, duration_minutes=duration)


def series(*values, spacing=5):
    """Recent glucose, newest first: minutes_ago 0, 5, 10..."""
    return [dict(minutes_ago=index * spacing, value=value) for index, value in enumerate(values)]


def case(name, start_bg, horizon=180, step=5, momentum=None, recent=None, boluses=(), meals=(), basals=(), **over):
    return dict(
        name=name, start_bg=start_bg, horizon_minutes=horizon, step_minutes=step, momentum=momentum,
        recent_bg_series=recent, params=params(**over),
        events=dict(boluses=list(boluses), carbs=list(meals), basal_injections=list(basals)),
    )


MOMENTUM_5 = dict(enabled=True, lookback_points=5)

CASES = [
    case("no_events_stays_flat", 120.0, horizon=60),
    case("bolus_alone_now_walsh", 180.0, boluses=[bolus(0, 2.0)]),
    case("bolus_alone_one_hour_ago_fiasp", 160.0, boluses=[bolus(-60, 3.0)], insulin_model="fiasp", dia_minutes=300),
    case("bolus_alone_two_hours_ago_bilinear", 150.0, boluses=[bolus(-120, 3.0)], insulin_model="bilinear"),
    case("bolus_alone_novorapid_stretched_dia", 170.0, boluses=[bolus(-30, 2.5)], insulin_model="novorapid",
         dia_minutes=360, horizon=300),
    case("bolus_alone_unknown_model_name", 170.0, boluses=[bolus(0, 2.0)], insulin_model="linear"),
    case("meal_with_bolus_now", 110.0, horizon=300, boluses=[bolus(0, 4.5)], meals=[carbs(0, 45.0)]),
    case("meal_without_bolus", 110.0, meals=[carbs(0, 30.0)]),
    case("meal_twenty_minutes_ago_with_bolus", 130.0, boluses=[bolus(-20, 6.0)], meals=[carbs(-20, 60.0)]),
    case("meal_manual_fast_profile", 100.0, boluses=[bolus(0, 2.0)], meals=[carbs(0, 20.0, carb_profile="fast")]),
    case("meal_manual_slow_profile_extended_bolus", 120.0, horizon=300, boluses=[bolus(0, 2.0), bolus(0, 4.0, 60.0)],
         meals=[carbs(0, 60.0, carb_profile="slow")]),
    case("meal_high_fat_protein_warsaw", 115.0, horizon=300, boluses=[bolus(0, 5.0)],
         meals=[carbs(0, 40.0, fat_g=30.0, protein_g=35.0)], warsaw_factor_simple=0.5),
    case("meal_fat_protein_below_warsaw_trigger", 115.0, boluses=[bolus(0, 3.0)],
         meals=[carbs(0, 30.0, fat_g=3.0, protein_g=4.0)]),
    case("meal_fiber_deduction", 105.0, boluses=[bolus(0, 4.0)], meals=[carbs(0, 50.0, fiber_g=12.0)],
         use_fiber_deduction=True, fiber_factor=0.5),
    case("meal_fiber_not_above_threshold", 105.0, boluses=[bolus(0, 4.0)], meals=[carbs(0, 50.0, fiber_g=5.0)],
         use_fiber_deduction=True, fiber_factor=0.5),
    case("meal_bolus_larger_than_carbs_is_harmonized", 110.0, boluses=[bolus(0, 6.0)],
         meals=[carbs(0, 20.0, fat_g=20.0, protein_g=20.0)], warsaw_factor_simple=0.1),
    case("meal_bolus_exceeds_harmonization_cap", 110.0, boluses=[bolus(0, 8.0)],
         meals=[carbs(0, 10.0, fat_g=2.0, protein_g=2.0)]),
    case("meal_own_ratio_and_absorption_minutes", 125.0, boluses=[bolus(0, 5.0)],
         meals=[carbs(0, 40.0, icr=8.0, absorption_minutes=240)]),
    case("two_meals_and_two_boluses", 140.0, horizon=300, boluses=[bolus(-150, 4.0), bolus(-10, 3.0)],
         meals=[carbs(-150, 40.0), carbs(-10, 30.0, fat_g=12.0, protein_g=10.0)]),
    case("sensitivity_multiplier_half", 180.0, boluses=[bolus(-120, 3.0)], insulin_sensitivity_multiplier=0.5),
    case("large_bolus_hits_floor", 90.0, boluses=[bolus(-120, 15.0)]),
    case("large_meal_hits_ceiling", 380.0, horizon=120, meals=[carbs(-10, 150.0, carb_profile="fast")], icr=5.0),
    case("momentum_rising_no_events", 120.0, horizon=120, momentum=MOMENTUM_5,
         recent=series(120.0, 115.0, 110.0, 105.0, 100.0)),
    case("momentum_falling_no_events", 110.0, horizon=120, momentum=MOMENTUM_5,
         recent=series(110.0, 114.0, 118.0, 122.0, 126.0)),
    case("momentum_slope_capped", 200.0, horizon=120, momentum=MOMENTUM_5,
         recent=series(200.0, 180.0, 160.0, 140.0, 120.0)),
    case("momentum_too_few_points", 120.0, horizon=60, momentum=MOMENTUM_5, recent=series(120.0, 118.0, 116.0)),
    case("momentum_two_points_only", 120.0, horizon=60, momentum=MOMENTUM_5, recent=series(120.0, 118.0)),
    case("momentum_gap_in_readings", 120.0, horizon=60, momentum=MOMENTUM_5,
         recent=series(120.0, 116.0, 112.0, 108.0, 104.0, spacing=20)),
    case("momentum_disabled_ignores_series", 120.0, horizon=60, momentum=dict(enabled=False, lookback_points=5),
         recent=series(120.0, 115.0, 110.0, 105.0, 100.0)),
    case("momentum_rising_damped_by_recent_bolus", 150.0, horizon=120, momentum=MOMENTUM_5,
         recent=series(150.0, 144.0, 138.0, 132.0, 126.0), boluses=[bolus(-5, 2.0)]),
    case("momentum_falling_with_meal_releases_gating", 100.0, horizon=120, momentum=MOMENTUM_5,
         recent=series(100.0, 107.0, 114.0, 121.0, 128.0), boluses=[bolus(-15, 4.0)], meals=[carbs(-15, 40.0)]),
    case("basal_matches_reference", 120.0, basals=[basal(-600, 24.0, "glargine", 1440)], basal_daily_units=24.0),
    case("basal_below_reference_drifts_up", 120.0, basals=[basal(-600, 12.0, "glargine", 1440)],
         basal_daily_units=24.0),
    case("basal_expires_within_horizon", 120.0, basals=[basal(-1380, 20.0, "degludec", 1440)],
         basal_daily_units=20.0),
    case("basal_nph_peak", 130.0, horizon=300, basals=[basal(-240, 18.0, "nph", 1080)], basal_daily_units=24.0),
    case("basal_neutral_handling", 120.0, basals=[basal(-600, 12.0, "glargine", 1440)], basal_daily_units=24.0,
         basal_drift_handling="neutral"),
    case("basal_hourly_schedule", 120.0, horizon=240, basals=[basal(-300, 20.0, "glargine", 1440)],
         basal_schedule=[dict(hour=0, rate_u_per_h=0.6), dict(hour=6, rate_u_per_h=1.0),
                         dict(hour=22, rate_u_per_h=0.8)], simulation_start_hour=21),
    case("no_basal_injection_with_reference", 120.0, horizon=120, basal_daily_units=24.0),
    case("step_ten_minutes", 140.0, horizon=120, step=10, boluses=[bolus(0, 3.0)], meals=[carbs(0, 30.0)]),
]

MOMENTUM_CASES = [
    ("five_points_rising", series(120.0, 115.0, 110.0, 105.0, 100.0), 5),
    ("three_points_lookback_three", series(100.0, 103.0, 106.0), 3),
    ("uses_last_lookback_points_only", series(120.0, 119.0, 118.0, 100.0, 90.0, 80.0), 3),
    ("capped_positive", series(200.0, 180.0, 160.0, 140.0, 120.0), 5),
    ("capped_negative", series(100.0, 125.0, 150.0, 175.0, 200.0), 5),
    ("fewer_than_three", series(120.0, 118.0), 3),
    ("fewer_than_lookback", series(120.0, 118.0, 116.0, 114.0), 5),
    ("gap_over_fifteen_minutes", series(120.0, 116.0, 112.0, 108.0, 104.0, spacing=16), 5),
    ("gap_of_exactly_fifteen_minutes", series(120.0, 116.0, 112.0, 108.0, 104.0, spacing=15), 5),
    ("missing_value_dropped", [dict(minutes_ago=0, value=120.0), dict(minutes_ago=5, value=None),
                               dict(minutes_ago=10, value=110.0), dict(minutes_ago=15, value=105.0)], 3),
    ("same_instant_points", [dict(minutes_ago=0, value=120.0), dict(minutes_ago=0, value=121.0),
                             dict(minutes_ago=0, value=122.0)], 3),
]

PROFILE_CASES = [
    ("carbs_only", carbs(0, 40.0)),
    ("no_carbs", carbs(0, 0.0, fat_g=30.0)),
    ("manual_profile_wins", carbs(0, 40.0, fat_g=70.0, carb_profile="fast")),
    ("fat_protein_at_twenty", carbs(0, 40.0, fat_g=10.0, protein_g=10.0)),
    ("fat_protein_above_twenty", carbs(0, 40.0, fat_g=11.0, protein_g=10.0)),
    ("fat_protein_at_sixty", carbs(0, 40.0, fat_g=30.0, protein_g=30.0)),
    ("fat_protein_above_sixty", carbs(0, 40.0, fat_g=31.0, protein_g=30.0)),
    ("fiber_above_five_alone", carbs(0, 40.0, fiber_g=6.0)),
    ("fiber_above_five_with_fat_protein", carbs(0, 40.0, fiber_g=6.0, fat_g=15.0, protein_g=10.0)),
    ("fiber_above_ten", carbs(0, 40.0, fiber_g=11.0)),
    ("fiber_not_below_carbs", carbs(0, 8.0, fiber_g=8.0)),
]

# t_min, is_linked_meal, is_orphan_bolus, deviation_slope, predicted_bg, carb_profile
ANTI_PANIC_CASES = [
    (5, False, False, 0.0, 120.0, "med"),
    (0, True, False, 0.0, 120.0, "med"),
    (15, True, False, 0.0, 120.0, "med"),
    (30, True, False, 0.0, 120.0, "med"),
    (60, True, False, 0.0, 120.0, "med"),
    (90, True, False, 0.0, 120.0, "med"),
    (115, True, False, 0.0, 120.0, "med"),
    (120, True, False, 0.0, 120.0, "med"),
    (10, True, False, 0.0, 120.0, "fast"),
    (30, True, False, 0.0, 120.0, "fast"),
    (45, True, False, 0.0, 120.0, "fast"),
    (30, True, False, 0.0, 120.0, "slow"),
    (90, True, False, 0.0, 120.0, "slow"),
    (30, True, False, 0.0, 120.0, "none"),
    (30, True, False, -1.0, 120.0, "med"),
    (30, True, False, -1.75, 120.0, "med"),
    (30, True, False, -2.5, 120.0, "med"),
    (30, True, False, 0.0, 90.0, "med"),
    (30, True, False, 0.0, 85.0, "med"),
    (30, True, False, 0.0, 80.0, "med"),
    (30, True, False, -1.75, 82.0, "med"),
    (30, True, True, 0.0, 120.0, "med"),
    (0, False, True, 0.0, 120.0, "med"),
    (30, False, True, 0.0, 120.0, "med"),
    (60, False, True, 0.0, 120.0, "med"),
    (89, False, True, 0.0, 120.0, "med"),
    (90, False, True, 0.0, 120.0, "med"),
    (30, False, True, -0.5, 120.0, "med"),
    (30, False, True, -1.25, 120.0, "med"),
    (30, False, True, -2.0, 120.0, "med"),
    (30, False, True, 0.0, 84.0, "med"),
]

# grams, fat_g, profile
CARB_CURVE_CASES = [
    (40.0, 0.0, "fast"), (40.0, 0.0, "med"), (40.0, 0.0, "slow"), (40.0, 0.0, "none"),
    (40.0, 20.0, "med"), (40.0, 50.0, "med"), (40.0, 80.0, "med"), (40.0, 80.0, "fast"), (40.0, 80.0, "slow"),
]


class Record:
    def __init__(self, **kwargs):
        self.__dict__.update(kwargs)


def install_stubs():
    for name in ("app", "app.models", "app.services", "app.services.math"):
        sys.modules.setdefault(name, types.ModuleType(name))
    forecast_models = types.ModuleType("app.models.forecast")
    for name in ("ForecastSimulateRequest", "ForecastResponse", "ForecastPoint", "ComponentImpact",
                 "ForecastSummary", "BasalScheduleEntry"):
        setattr(forecast_models, name, Record)
    sys.modules["app.models.forecast"] = forecast_models


def load(checkout, relative, module_name):
    module = types.ModuleType(module_name)
    module.__dict__["__name__"] = module_name
    sys.modules[module_name] = module
    path = f"{checkout}/{relative}"
    exec(compile(open(path, encoding="utf-8").read(), relative, "exec"), module.__dict__)
    return module


def namespace(value):
    if isinstance(value, dict):
        return types.SimpleNamespace(**{key: namespace(item) for key, item in value.items()})
    if isinstance(value, list):
        return [namespace(item) for item in value]
    return value


def request(vector):
    req = namespace({key: vector[key] for key in ("start_bg", "horizon_minutes", "step_minutes", "params", "events")})
    req.momentum = namespace(vector["momentum"]) if vector["momentum"] else None
    # The engine reads the recent series as plain dicts (`p.get(...)`), not as attributes.
    req.recent_bg_series = vector["recent_bg_series"]
    return req


def run_case(engine, vector):
    response = engine.ForecastEngine.calculate_forecast(request(vector))
    summary = response.summary.__dict__
    return dict(
        series=[[point.t_min, point.bg] for point in response.series],
        # The first component carries only the deviation slope; Legacy's model fills the others with 0.0.
        components=[[c.t_min, getattr(c, "insulin_impact", None), getattr(c, "carb_impact", None),
                     getattr(c, "basal_impact", None), c.momentum_impact] for c in response.components],
        summary={key: summary[key] for key in ("bg_now", "bg_30m", "bg_2h", "bg_4h", "min_bg", "max_bg",
                                                 "time_to_min", "ending_bg")},
        quality=response.quality,
        warnings=response.warnings,
        absorption_profile_used=response.absorption_profile_used,
        absorption_confidence=response.absorption_confidence,
        absorption_reasons=response.absorption_reasons,
        slow_absorption_active=response.slow_absorption_active,
        meta=response.meta,
    )


def line(value):
    return json.dumps(value, ensure_ascii=False, allow_nan=False)


def block(name, items, last=False):
    print(f"  {line(name)}: [")
    for index, item in enumerate(items):
        print(f"    {line(item)}{',' if index < len(items) - 1 else ''}")
    print(f"  ]{'' if last else ','}")


def main():
    # Legacy sources are UTF-8 and the generated file is UTF-8 with LF, whatever the platform locale (Windows CI).
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    checkout, expected_sha = sys.argv[1], sys.argv[2]
    sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
    if sha != expected_sha:
        raise SystemExit(f"Legacy checkout is at {sha}, expected {expected_sha}")
    install_stubs()
    curves = load(checkout, "backend/app/services/math/curves.py", "app.services.math.curves")
    load(checkout, "backend/app/services/math/basal.py", "app.services.math.basal")
    engine = load(checkout, "backend/app/services/forecast_engine.py", "app.services.forecast_engine")
    forecast = engine.ForecastEngine

    print("{")
    print(f"  \"generated_by\": \"scripts/legacy-vectors/capture_forecast_vectors.py. Do not edit by hand.\",")
    print(f"  \"legacy_sha\": \"{sha}\",")
    print(f"  \"sources\": {line(SOURCES)},")
    print("  \"status\": \"Observed behaviour of Legacy for synthetic inputs. Not clinical approval, not a rule of "
          "Next, not usable for treatment.\",")
    print("  \"units\": \"glucose mg/dL; time minutes relative to the simulation start (negative = past); insulin U; "
          "carbs, fat, protein and fiber g; isf mg/dL per U; icr g per U\",")
    print("  \"notes\": \"Inputs are built without Legacy's pydantic models, so no model default or validator "
          "applies. series is [t_min, bg]; components is [t_min, insulin_impact, carb_impact, basal_impact, "
          "momentum_impact] and null marks a field Legacy's model would default.\",")
    block("forecast", [dict(input=vector, output=run_case(engine, vector)) for vector in CASES])
    momentum = []
    for name, recent, lookback in MOMENTUM_CASES:
        slope, warnings = forecast._calculate_momentum(recent, lookback)
        momentum.append(dict(name=name, recent_bg_series=recent, lookback_points=lookback, slope=slope,
                             warnings=warnings))
    block("momentum", momentum)
    block("absorption_profile", [dict(name=name, input=meal, output=forecast._decide_absorption_profile(namespace(meal)))
                                 for name, meal in PROFILE_CASES])
    anti_panic = []
    for t_min, linked, orphan, slope, predicted, profile in ANTI_PANIC_CASES:
        scale, debug = forecast._compute_anti_panic_scale(
            t_min=t_min, is_linked_meal=linked, deviation_slope=slope, predicted_bg=predicted,
            is_orphan_bolus=orphan, carb_profile=profile)
        anti_panic.append(dict(t_min=t_min, is_linked_meal=linked, is_orphan_bolus=orphan, deviation_slope=slope,
                               predicted_bg=predicted, carb_profile=profile, scale=scale, debug=debug))
    block("anti_panic_scale", anti_panic)
    block("carb_curve_params", [dict(grams=grams, fat_g=fat, profile=profile,
                                     output=curves.CarbCurves.get_dynamic_carb_params(grams, fat, profile))
                                for grams, fat, profile in CARB_CURVE_CASES], last=True)
    print("}")


if __name__ == "__main__":
    main()
