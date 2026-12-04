"""Synthetic cases behind the owner review of Legacy's glucose forecast (LF-015, 2026-12-03).

Read-only audit tool, not a vector capture: it prints a report and writes nothing. It reuses the loader and the inert
stubs of `capture_forecast_vectors.py`, so only `curves.py`, `basal.py` and `forecast_engine.py` of a detached Legacy
checkout pinned to an exact SHA are executed, with synthetic inputs written out in full. No Legacy route, setting,
database or network is touched. Cases that mimic what `/api/forecast/current` would build (split note, future insulin,
Warsaw-only meal) are assembled by hand from a reading of `backend/app/api/forecast.py`; that route is never run.

The output is observed behaviour of Legacy, not clinical approval and not a rule of Next. The numbers quoted in
`docs/audit/legacy-forecast-review-2026-12-03-e48c4ab8.md` come from this script.

Usage (run with `python -I` from outside the checkout):
    python -I forecast_review_cases.py <legacy-checkout> <expected-sha>
"""
import importlib.util
import math
import pathlib
import subprocess
import sys

sys.stdout.reconfigure(encoding="utf-8", newline="\n")
checkout, expected_sha = sys.argv[1], sys.argv[2]
actual_sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
if actual_sha != expected_sha:
    raise SystemExit(f"Legacy checkout is at {actual_sha}, expected {expected_sha}")
print(f"Legacy SHA: {actual_sha}")

cap_path = pathlib.Path(__file__).with_name("capture_forecast_vectors.py")
spec = importlib.util.spec_from_file_location("cap", cap_path)
cap = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cap)
cap.install_stubs()
curves = cap.load(checkout, "backend/app/services/math/curves.py", "app.services.math.curves")
cap.load(checkout, "backend/app/services/math/basal.py", "app.services.math.basal")
engine = cap.load(checkout, "backend/app/services/forecast_engine.py", "app.services.forecast_engine")

case, bolus, carbs, basal, series = cap.case, cap.bolus, cap.carbs, cap.basal, cap.series


def run(c):
    return cap.run_case(engine, c)


def show(title, c, at=(30, 60, 90, 120, 180, 240, 300)):
    out = run(c)
    pts = dict((t, v) for t, v in out["series"])
    comp = dict((row[0], row[1:]) for row in out["components"])
    s = out["summary"]
    row = " ".join(f"{t}:{pts[t]:.0f}" for t in at if t in pts)
    print(f"\n## {title}")
    print(f"  min {s['min_bg']:.0f} @ {s['time_to_min']} | max {s['max_bg']:.0f} | end {s['ending_bg']:.0f} | quality {out['quality']}")
    print(f"  bg  {row}")
    last = max(comp)
    print(f"  components@{last}: ins {comp[last][0]} carb {comp[last][1]} basal {comp[last][2]} dev {comp[last][3]}")
    for t in (30, 60, 120):
        if t in comp:
            print(f"  components@{t}: ins {comp[t][0]} carb {comp[t][1]}")
    if out["warnings"]:
        print("  warnings:", out["warnings"])
    if out["absorption_reasons"]:
        print("  profile:", out["absorption_profile_used"], out["absorption_confidence"], out["absorption_reasons"])
    return out


print("# A. Exact bolus for a plain meal (ISF 50, ICR 10, DIA 240, walsh peak 75)")
show("A1 45 g + 4.5 U now, start 110", case("a1", 110.0, horizon=300, boluses=[bolus(0, 4.5)], meals=[carbs(0, 45.0)]))
show("A2 same, fiasp DIA 300", case("a2", 110.0, horizon=300, boluses=[bolus(0, 4.5)], meals=[carbs(0, 45.0)],
                                 insulin_model="fiasp", dia_minutes=300))
show("A3 same, fiasp DIA 330 (5.5h override)", case("a3", 110.0, horizon=300, boluses=[bolus(0, 4.5)], meals=[carbs(0, 45.0)],
                                                  insulin_model="fiasp", dia_minutes=330))
show("A4 same as A1 with absorption_minutes 240", case("a4", 110.0, horizon=300, boluses=[bolus(0, 4.5)],
                                                      meals=[carbs(0, 45.0, absorption_minutes=240)]))

print("\n# B. Carb curve: fraction absorbed (analytic, 1-exp(-x)(1+x))")


def frac(t, p):
    def one(tm):
        x = t / tm
        return 1 - math.exp(-x) * (1 + x)
    return p["f"] * one(p["t_max_r"]) + (1 - p["f"]) * one(p["t_max_l"])


for prof in ("fast", "med", "slow"):
    for scale_label, dur in (("180", 180), ("240", 240), ("300", 300), ("360", 360), ("480", 480)):
        p = curves.CarbCurves.get_dynamic_carb_params(40.0, 0.0, prof)
        p = dict(f=p["f"], t_max_r=p["t_max_r"] * dur / 180.0, t_max_l=p["t_max_l"] * dur / 180.0)
        print(f"  {prof:4} abs={scale_label}: 1h {frac(60,p):.0%} 2h {frac(120,p):.0%} 3h {frac(180,p):.0%} "
              f"4h {frac(240,p):.0%} 5h {frac(300,p):.0%} | at 'absorption' time {frac(dur,p):.0%}")
print("  COB linear 4h for comparison: 1h 25% 2h 50% 3h 75% 4h 100%")

print("\n# C. Dual bolus written in notes (60 g, dose 6 U split 3 now + 3 in 120 min). Start 120, meal 30 min ago, abs 360 (note 'Dual')")
meal = [carbs(-30, 60.0, absorption_minutes=360)]
show("C0 truth while waiting: 3 U given, 3 U planned at +90", case("c0", 120.0, horizon=300, boluses=[bolus(-30, 3.0), bolus(90, 3.0)], meals=meal))
show("C1 /current while plan active: row 3 U + regex 3 U @+90 + future_insulin_u 3 U @+90 (9 U)",
     case("c1", 120.0, horizon=300, boluses=[bolus(-30, 3.0), bolus(90, 3.0), bolus(90, 3.0)], meals=meal))
show("C2 user cancelled the second part: truth 3 U only", case("c2", 120.0, horizon=300, boluses=[bolus(-30, 3.0)], meals=meal))
show("C3 same, what /current simulates (regex still adds 3 U @+90)", case("c3", 120.0, horizon=300, boluses=[bolus(-30, 3.0), bolus(90, 3.0)], meals=meal))
meal2 = [carbs(-150, 60.0, absorption_minutes=360)]
show("C4 second part given 30 min ago (meal 150 min ago): truth 3 U @-150 + 3 U @-30",
     case("c4", 140.0, horizon=300, boluses=[bolus(-150, 3.0), bolus(-30, 3.0)], meals=meal2))
show("C5 same, what /current simulates (regex adds 3 U @-30 again: 9 U)",
     case("c5", 140.0, horizon=300, boluses=[bolus(-150, 3.0), bolus(-30, 3.0), bolus(-30, 3.0)], meals=meal2))

print("\n# D. Anti-panic damping")
show("D1 correction 2 U now at 220, nothing else", case("d1", 220.0, horizon=240, boluses=[bolus(0, 2.0)]))
show("D2 same + breakfast 4.5 h ago (40 g + 4 U, DIA 240 so fully finished)",
     case("d2", 220.0, horizon=240, boluses=[bolus(0, 2.0), bolus(-270, 4.0)], meals=[carbs(-270, 40.0)]))
show("D3 big bolus 6 U 45 min ago with 60 g meal 45 min ago, start 150", case("d3", 150.0, horizon=240, boluses=[bolus(-45, 6.0)], meals=[carbs(-45, 60.0)]))
show("D4 6 U 45 min ago, meal NOT logged, start 150 (orphan)", case("d4", 150.0, horizon=240, boluses=[bolus(-45, 6.0)]))
show("D5 6 U 100 min ago, no meal logged (no damping at all)", case("d5", 150.0, horizon=240, boluses=[bolus(-100, 6.0)]))

print("\n# E. Sensitivity multiplier applied on top of slot ISF (breakfast ISF 30 vs lunch 50 -> 0.6; ICR 7.5)")
show("E1 45 g + 6 U exact, ISF 30, multiplier 1.0", case("e1", 110.0, horizon=300, boluses=[bolus(0, 6.0)], meals=[carbs(0, 45.0)], isf=30.0, icr=7.5))
show("E2 same with multiplier 0.6 (server)", case("e2", 110.0, horizon=300, boluses=[bolus(0, 6.0)], meals=[carbs(0, 45.0)], isf=30.0, icr=7.5,
                                               insulin_sensitivity_multiplier=0.6))
show("E3 correction only 2 U at 200, ISF 30, multiplier 0.6 (expected drop 60)", case("e3", 200.0, horizon=300, boluses=[bolus(0, 2.0)], isf=30.0, icr=7.5,
                                                                                    insulin_sensitivity_multiplier=0.6))

print("\n# F. Stale glucose / units: the engine has no notion of age or units")
show("F1 start_bg 6.5 (mmol/L value passed as is)", case("f1", 6.5, horizon=120))
show("F2 start 95, 3 U 2 h ago, no carbs logged", case("f2", 95.0, horizon=180, boluses=[bolus(-120, 3.0)]))

print("\n# G. 'linear' model name: forecast uses a triangle, IOB uses a straight line")
for t in (0, 60, 120, 180, 240):
    act_sum = sum(curves.InsulinCurves.get_activity(x + 0.5, 240, 75, "linear") for x in range(t, 240))
    print(f"  t={t}: IOB linear {curves.InsulinCurves.get_iob(t, 240, 75, 'linear'):.2f} | insulin the forecast still has to act {act_sum:.2f}")

print("\n# H. Warsaw double path: fat/protein only snack (0 g carbs, 20 g fat, 25 g protein = 280 kcal), factor simple 0.5 / dual 0.5")
# /current converts to grams = 28 * factor = 14 g and keeps fat/protein on the event -> engine adds eCarbs again
show("H1 as /current builds it (14 g + macros kept, warsaw 0.5)", case("h1", 110.0, horizon=300, meals=[carbs(0, 14.0, fat_g=20.0, protein_g=25.0, absorption_minutes=240)],
                                                                   warsaw_factor_simple=0.5))
show("H2 single conversion (14 g, no macros)", case("h2", 110.0, horizon=300, meals=[carbs(0, 14.0, absorption_minutes=240)], warsaw_factor_simple=0.5))

print("\n# I. Auto-harmonization: bolus larger than carbs with some fat/protein")
show("I1 20 g + 20 g fat + 20 g protein, 6 U, start 110, target 100", case("i1", 110.0, horizon=300, boluses=[bolus(0, 6.0)],
     meals=[carbs(0, 20.0, fat_g=20.0, protein_g=20.0)], warsaw_factor_simple=0.1))
show("I2 same, no fat/protein logged", case("i2", 110.0, horizon=300, boluses=[bolus(0, 6.0)], meals=[carbs(0, 20.0)], warsaw_factor_simple=0.1))

print("\n# J. Momentum")
show("J1 rising 2 mg/dL/min, no events", case("j1", 160.0, horizon=120, momentum=cap.MOMENTUM_5, recent=series(160.0, 150.0, 140.0, 130.0, 120.0)))
show("J2 falling 2 mg/dL/min at 100, no events", case("j2", 100.0, horizon=120, momentum=cap.MOMENTUM_5, recent=series(100.0, 110.0, 120.0, 130.0, 140.0)))
show("J3 falling 1 mg/dL/min at 90 with 2 U one hour ago", case("j3", 90.0, horizon=120, momentum=cap.MOMENTUM_5, recent=series(90.0, 95.0, 100.0, 105.0, 110.0),
                                                              boluses=[bolus(-60, 2.0)]))

print("\n# K. Basal reference")
show("K1 basal 20 U glargine 25 h ago (expired), reference 20 U/day: forgotten dose", case("k1", 120.0, horizon=300, basals=[basal(-1500, 20.0, "glargine", 1440)], basal_daily_units=20.0))
show("K2 /simulate frontend: injections 20 U 10 h ago, reference forced 0 -> server tdd*0.5 e.g. 16", case("k2", 120.0, horizon=300, basals=[basal(-600, 20.0, "glargine", 1440)], basal_daily_units=16.0))
