"""Reproduces every number and figure of docs/research/cob-absorption-2026-12-27.md. Research only, offline.

    python run_study.py --out <folder>          (needs numpy and matplotlib; about half a minute)

All meals, settings and glucose traces are synthetic: they are not the owner's data and not clinical values. The only
external numbers are published ones, cited beside each constant.
"""
import argparse
import json
from pathlib import Path

import numpy as np

import cob_models as m

SEED = 20261227
T = np.arange(0, 1441.0)
MARKS = (120, 240, 360, 480)

# Elleri 2013 (doi 10.1007/s00125-013-2852-x), tracer, type 1 diabetes, 121 g: time (mean, SD) to 25/50/75 % appeared.
ELLERI_HIGH = ((56, 12), (100, 25), (153, 39))
ELLERI_LOW = ((88, 21), (175, 39), (270, 54))
# Laxminarayan 2015 (doi 10.1089/dia.2015.0118), type 1 diabetes, n = 7, same 97 g: 10 g and 60 g of fat.
TAU_LOW_FAT, TAU_HIGH_FAT = 71.0, 102.0
TAU_HOVORKA = 40.0  # Hovorka 2004 value as listed by Ritschel et al. (arXiv 2307.16444, Table A.1)
# Adults of simglucose (open implementation of the Dalla Man model): kabs, kmax, kmin, b, d.
VIRTUAL_ADULTS = ((0.08906, 0.046122, 0.0037927, 0.70391, 0.21057), (0.021419, 0.046859, 0.0065141, 0.62708, 0.20388),
                  (0.16971, 0.042043, 0.0056532, 0.86326, 0.20675), (0.080911441, 0.058161342, 0.00861298, 0.637997241, 0.092495502),
                  (0.039026, 0.046023, 0.0045175, 0.7092, 0.18486), (0.58151, 0.029515, 0.014852, 0.96206, 0.1446),
                  (0.58034, 0.032851, 0.013232, 0.93322, 0.10058), (0.14058, 0.024009, 0.0048009, 0.81105, 0.17117),
                  (0.21433, 0.02187, 0.0028379, 0.76528, 0.33742), (0.17966, 0.039728, 0.0091182, 0.83824, 0.13833))

# Synthetic meals, all with 60 g of carbohydrate: fibre, fat, protein. The last two are the same food on purpose.
CARBS = 60.0
MEALS = {"rápida": (0, 0, 0), "normal": (5, 10, 25), "lenta": (8, 40, 30), "retrasada": (8, 40, 30)}
CATEGORY_TAU = {"rápida": TAU_HOVORKA, "normal": TAU_LOW_FAT, "lenta": TAU_HIGH_FAT, "retrasada": TAU_HIGH_FAT}
SYNTHETIC_LAG = 150.0      # assumption: a digestion that starts two and a half hours late
FAST_FACTOR = 0.5          # assumption: twice as fast as Elleri's high-glycaemic-load meal
BETWEEN_MEALS_SD = 0.23    # log-normal; 25/100 and 39/175 of Elleri's times to 50 %

# Synthetic person and sensor. Round numbers, nobody's settings.
RATIO, SENSITIVITY = 10.0, 40.0
SETTINGS_SD = 0.15         # assumption: relative error of ratio and sensitivity on a given day
NOISE_SD, NOISE_AR = 4.0, 0.8   # assumption, mg/dL
LATE_RISE = 40.0           # mg/dL, 3 h to 5 h: size of the fat effect at 5 h quoted by Laxminarayan 2015 for 35 g of fat
DRIFT_SD = 8.0             # assumption, mg/dL per hour, constant during a meal: basal, exercise, dawn
# docs/audit/legacy-meal-response-2026-12-07-e48c4ab8.md, 3.2: at 4 h the carbs "used" 1/0.84 to 1/0.73 of their insulin.
NOT_CARBS_SHARE = 0.3
DIA, PEAK = 360.0, 75.0


def references():
    high = m.weibull_from_quartiles(*(x[0] for x in ELLERI_HIGH))
    low = m.weibull_from_quartiles(*(x[0] for x in ELLERI_LOW))
    return {"rápida": (high[0], high[1] * FAST_FACTOR, 0.0), "normal": (*high, 0.0), "lenta": (*low, 0.0),
            "retrasada": (*low, SYNTHETIC_LAG)}


def quartiles(remaining, t=T):
    return [m.time_to(remaining, t, p) for p in (0.25, 0.5, 0.75)]


def describe(remaining):
    return {"t25_50_75": [round(x) for x in quartiles(remaining)],
            "left_pct": [round(100 * float(remaining[k]), 1) for k in MARKS]}


def error(remaining, target):
    return round(float(np.mean([abs(a - b[0]) for a, b in zip(quartiles(remaining), target)])), 1)


def external():
    rows = {"A lineal 4 h": m.linear_remaining(T)}
    rows["B sin grasa, proteína ni fibra"] = m.legacy_remaining(T, m.legacy_parameters(CARBS, 0, 0, 0))
    rows["B grasa 10, proteína 25, fibra 5"] = m.legacy_remaining(T, m.legacy_parameters(CARBS, *MEALS["normal"]))
    rows["B grasa 40, proteína 30, fibra 8"] = m.legacy_remaining(T, m.legacy_parameters(CARBS, *MEALS["lenta"]))
    for tau in (TAU_HOVORKA, TAU_LOW_FAT, TAU_HIGH_FAT):
        rows[f"C tau {tau:.0f}"] = m.gamma_remaining(T, tau)
    rows["D Dalla Man, tabla"] = m.dalla_man(CARBS, 1440)[1]
    out = {k: {**describe(r), "err_high": error(r, ELLERI_HIGH), "err_low": error(r, ELLERI_LOW)} for k, r in rows.items()}
    adults = [quartiles(m.dalla_man(CARBS, 1440, kabs=a, kmax=x, kgri=x, kmin=n, b=b, c=c)[1])
              for a, x, n, b, c in VIRTUAL_ADULTS]
    out["D adultos virtuales, mín-máx"] = {"t25_50_75": [[round(min(c)), round(max(c))] for c in zip(*adults)]}
    # One-parameter fit of C to each published triple: how well can the family describe tracer data at all?
    for name, target in (("alta", ELLERI_HIGH), ("baja", ELLERI_LOW)):
        fits = [(np.mean([abs(a - b[0]) for a, b in zip(quartiles(m.gamma_remaining(T, tau)), target)]), tau)
                for tau in np.arange(30, 160.0)]
        out[f"C mejor tau, carga {name}"] = {"tau": min(fits)[1], "err": round(float(min(fits)[0]), 1)}
    return out


def legacy_limits():
    t = np.arange(0, 361.0)
    grid = [((f, 40.0, s, max(120.0, min(360.0, 3 * s))), f, s) for f in np.linspace(0.2, 0.7, 11) for s in np.linspace(90, 240, 16)]
    q = np.array([quartiles(m.legacy_remaining(t, p), t) for p, _, _ in grid])
    by_units = {}
    for u in (0, 10, 10.01, 20, 40, 60, 80, 100, 150):
        p = m.legacy_parameters(CARBS, 0, u, 0)
        by_units[str(u)] = {"parameters": [round(x, 3) for x in p], "t25_50_75": [round(x) for x in quartiles(m.legacy_remaining(t, p), t)],
                            "cut_pct": round(100 * m.legacy_cut_share(p), 1),
                            "rate_at_cut_g_per_h": round(60 * CARBS * m.legacy_rate(p[3] - 1e-9, p) / (1 - m.legacy_cut_share(p)), 1)}
    fibre = {str(g): [round(x) for x in quartiles(m.legacy_remaining(t, m.legacy_parameters(CARBS, g, 0, 0)), t)] for g in (4.9, 5, 10, 20)}
    return {"largest_t25_50_75": [round(x) for x in q.max(axis=0)], "by_units": by_units, "by_fibre": fibre}


def checks():
    """Mass, sign, monotony, continuity and tail of every model on the four meals."""
    fine = np.arange(0, 1440.01, 0.5)
    out = {}
    models = {"A": m.linear_remaining(fine)}
    models |= {f"B {k}": m.legacy_remaining(fine, m.legacy_parameters(CARBS, *v)) for k, v in list(MEALS.items())[:3]}
    models |= {f"C tau {x:.0f}": m.gamma_remaining(fine, x) for x in (40, 71, 102)}
    models["C tau 102 retardo 150"] = m.gamma_remaining(fine, 102, 150)
    models["D"] = m.dalla_man(CARBS, 1440, step=0.5)[1]
    for name, r in models.items():
        rate = -np.diff(r) / 0.5
        out[name] = {"start": float(r[0]), "mass_error": float(abs(r[0] - r[-1] - rate.sum() * 0.5)), "min": float(r.min()),
                     "max_increase": float(max(0.0, np.diff(r).max())), "largest_cob_step_g": round(float(-np.diff(r).min() * CARBS), 3),
                     "largest_rate_jump_g_per_h": round(float(np.abs(np.diff(rate)).max() * 60 * CARBS), 2),
                     "below_half_gram_min": float(fine[np.nonzero(r * CARBS < 0.5)[0][0]]),
                     "left_24h_g": float(r[-1] * CARBS)}
    _, left, absorbed, states = m.dalla_man(CARBS, 1440)
    out["D states"] = {"max_mass_error": float(np.abs(left + absorbed - 1).max()), "min_state": float(states.min())}
    return out


def insulin_used(t):
    """Fraction of a dose already used: the published exponential model (Loop, oref0) with synthetic DIA and peak."""
    tau = PEAK * (1 - PEAK / DIA) / (1 - 2 * PEAK / DIA)
    a = 2 * tau / DIA
    s = 1 / (1 - a + (1 + a) * np.exp(-DIA / tau))
    x = np.minimum(t, DIA)
    return s * (1 - a) * ((x ** 2 / (tau * DIA * (1 - a)) - x / tau - 1) * np.exp(-x / tau) + 1)


def traces(rng, reference, carbs, n, minutes, noisy, extra):
    """Synthetic true COB and sensor glucose changes; insulin = carbs / true ratio at time 0."""
    t = np.arange(0, minutes + 1, 5.0)
    k, scale, lag = reference
    spread = np.exp(rng.normal(0, BETWEEN_MEALS_SD, (n, 1))) if noisy else np.ones((n, 1))
    truth = m.weibull_remaining(t[None, :], k, scale * spread, lag * spread)
    carbs_effect = SENSITIVITY / RATIO * carbs * (1 - truth)
    insulin_effect = -SENSITIVITY * carbs / RATIO * insulin_used(t)
    glucose = carbs_effect + insulin_effect
    if extra == "late":
        glucose = glucose + LATE_RISE * np.clip((t - 180) / 120, 0, 1)
    elif extra == "share":
        glucose = glucose + NOT_CARBS_SHARE * SENSITIVITY / RATIO * carbs * np.clip(t / 240, 0, 1)
    if noisy:
        glucose = glucose + rng.normal(0, DRIFT_SD, (n, 1)) * t / 60
        e = np.zeros((n, len(t)))
        e[:, 0] = rng.normal(0, NOISE_SD, n)
        for i in range(1, len(t)):
            e[:, i] = NOISE_AR * e[:, i - 1] + rng.normal(0, NOISE_SD * np.sqrt(1 - NOISE_AR ** 2), n)
        glucose = glucose + e
        ratio = RATIO * np.exp(rng.normal(0, SETTINGS_SD, (n, 1)))
        sensitivity = SENSITIVITY * np.exp(rng.normal(0, SETTINGS_SD, (n, 1)))
    else:
        ratio, sensitivity = np.full((n, 1), RATIO), np.full((n, 1), SENSITIVITY)
    # What the settings expect the insulin to do; the dose itself is what it was.
    expected = -sensitivity * carbs / RATIO * insulin_used(t)
    return t, truth, np.diff(glucose - expected, axis=1), ratio, sensitivity


def static_models(meal):
    t = np.arange(0, 601, 5.0)
    out = {"A": m.linear_remaining(t), "B": m.legacy_remaining(t, m.legacy_parameters(CARBS, *MEALS[meal])),
           "C": m.gamma_remaining(t, CATEGORY_TAU[meal]), "D": m.dalla_man(CARBS, 600)[1][::5],
           "C tau 71 para todas": m.gamma_remaining(t, TAU_LOW_FAT)}
    if meal == "retrasada":
        out["C con el retardo sabido"] = m.gamma_remaining(t, CATEGORY_TAU[meal], SYNTHETIC_LAG)
    return out


def comparison(n):
    out = {}
    scenarios = (("ideal", False, None), ("realista", True, None), ("subida tardía", True, "late"), ("30 % no hidratos", True, "share"))
    for s, (scenario, noisy, extra) in enumerate(scenarios):
        for i, (meal, reference) in enumerate(references().items()):
            if (extra == "late" and meal in ("rápida", "normal")) or (extra == "share" and meal in ("rápida", "retrasada")):
                continue
            rng = np.random.default_rng([SEED, s, i])
            _, truth, ice, ratio, sensitivity = traces(rng, reference, CARBS, n if noisy else 1, 600, noisy, extra)
            estimates = {k: v[None, :] * CARBS for k, v in static_models(meal).items()}
            estimates["E"] = m.adaptive_cob(ice, 5.0, CARBS, 4.0, ratio, sensitivity)
            estimates["E sin mínimo"] = m.adaptive_cob(ice, 5.0, CARBS, 4.0, ratio, sensitivity, floor=False)
            row = {}
            for name, value in estimates.items():
                rmse = np.sqrt(np.mean((value - truth * CARBS) ** 2, axis=1))
                row[name] = [round(float(x), 1) for x in np.percentile(rmse, (50, 10, 90))]
            out[f"{scenario} | {meal}"] = row
    return out


def identifiability(n):
    """Can C (tau, lag) be recovered from one meal of glucose data? Least squares on a grid, settings taken as true."""
    taus, lags = np.arange(20, 201, 5.0), np.arange(0, 241, 10.0)
    minutes = 360
    t = np.arange(0, minutes + 1, 5.0)
    grid = [(tau, lag) for tau in taus for lag in lags]
    basis = np.array([1 - m.gamma_remaining(t, tau, lag) for tau, lag in grid])
    half = np.array([lag + 1.67835 * tau for tau, lag in grid])
    out = {}
    for c, carbs in enumerate((60.0, 30.0)):
        for i, (label, tau, lag, late) in enumerate((("tau 71", 71.0, 0.0, False), ("tau 102", 102.0, 0.0, False),
                                                     ("tau 102 + 40 mg/dL tardíos", 102.0, 0.0, True), ("tau 71, retardo 120", 71.0, 120.0, False))):
            rng = np.random.default_rng([SEED, 9, c, i])
            truth = m.gamma_remaining(t, tau, lag)
            expected = -SENSITIVITY * carbs / RATIO * insulin_used(t)
            e = np.zeros((n, len(t)))
            e[:, 0] = rng.normal(0, NOISE_SD, n)
            for j in range(1, len(t)):
                e[:, j] = NOISE_AR * e[:, j - 1] + rng.normal(0, NOISE_SD * np.sqrt(1 - NOISE_AR ** 2), n)
            glucose = SENSITIVITY / RATIO * carbs * (1 - truth) + expected + e + rng.normal(0, DRIFT_SD, (n, 1)) * t / 60 + (LATE_RISE * np.clip((t - 180) / 120, 0, 1) if late else 0)
            ratio = RATIO * np.exp(rng.normal(0, SETTINGS_SD, (n, 1)))
            sensitivity = SENSITIVITY * np.exp(rng.normal(0, SETTINGS_SD, (n, 1)))
            grams = (glucose + sensitivity * carbs / RATIO * insulin_used(t)) * ratio / sensitivity / carbs
            # ||g - b||^2 = ||g||^2 - 2 g.b + ||b||^2
            best = np.argmin(-2 * grams @ basis.T + (basis ** 2).sum(axis=1), axis=1)
            found = np.array([(*grid[b], half[b]) for b in best])
            five = np.median(found[: n // 5 * 5].reshape(-1, 5, 3), axis=1)
            out[f"{carbs:.0f} g, {label}"] = {"true": [tau, lag, round(lag + 1.67835 * tau)],
                                               "one": [[round(float(x)) for x in np.percentile(found[:, j], (50, 10, 90))] for j in range(3)],
                                               "five": [[round(float(x)) for x in np.percentile(five[:, j], (50, 10, 90))] for j in range(3)]}
    return out


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--replicates", type=int, default=2000)
    parser.add_argument("--no-figures", action="store_true")
    a = parser.parse_args()
    a.out.mkdir(parents=True, exist_ok=True)
    results = {"seed": SEED, "replicates": a.replicates, "references": references(), "external": external(), "legacy_limits": legacy_limits(),
               "checks": checks(), "comparison_rmse_g_median_p10_p90": comparison(a.replicates), "identifiability_median_p10_p90": identifiability(a.replicates)}
    (a.out / "results.json").write_text(json.dumps(results, indent=1, ensure_ascii=False) + "\n", encoding="utf-8", newline="\n")
    if not a.no_figures:
        import figures
        figures.draw(a.out)
    print("ok")
