"""Isolated prototypes of carbohydrate absorption models. Research only, informative, never used by the app.

Every model answers one question: which fraction of the carbohydrates of a meal is still to be absorbed `t` minutes
after eating (COB / carbs). The rate of appearance is minus its derivative. Nothing here knows about insulin doses, and
fat or protein never add grams: their own effect on glucose is not carbohydrate.

A `linear_remaining`        the COB in use (ADR 0037)
B `legacy_remaining`        the two-component curve behind the switch (ADR 0095), ported operation by operation
C `gamma_remaining`         Hovorka 2004 (two equal compartments) with an optional lag independent of the time to peak
D `dalla_man`               Dalla Man 2006/2007, two gastric compartments and the intestine, non-linear emptying
E `adaptive_cob`            dynamic absorption after LoopDocs, from observed minus insulin-expected glucose changes
"""
import math

import numpy as np

# --- A -------------------------------------------------------------------------------------------------------------
LINEAR_MINUTES = 240.0


def linear_remaining(t):
    return np.clip(1.0 - np.maximum(t, 0.0) / LINEAR_MINUTES, 0.0, 1.0)


# --- B: CobCurves of CandidateCob.kt, same literals and same order of operations -----------------------------------
def legacy_parameters(carbs, fibre, fat, protein):
    """Returns (fast fraction, fast peak, slow peak, duration)."""
    fraction, fast, slow = 0.7, 40.0, 90.0
    ratio = fibre / carbs if fibre >= 5.0 and carbs > 0 else 0.0
    fraction -= max(0.0, ratio * 1.0)
    units = fat + (protein * 0.5)
    if units > 10.0:
        fraction -= units / 100.0
        slow += units * 1.5
    fraction = max(0.2, min(0.9, fraction))
    slow = max(60.0, min(240.0, slow))
    return fraction, fast, slow, max(120.0, min(360.0, slow * 3.0))


def _shape(t, peak):
    return 0.0 if t <= 0 or peak <= 0 else (t / (peak * peak)) * math.exp(-t / peak)


def legacy_rate(t, parameters):
    fraction, fast, slow, _ = parameters
    return (fraction * _shape(t, fast)) + ((1 - fraction) * _shape(t, slow))


def legacy_remaining_at(parameters, elapsed):
    """Bit for bit `CobCurves.remainingFraction`; checked against the Legacy vectors of the repository."""
    elapsed = max(0.0, elapsed)
    duration = parameters[3]
    absorbed = total = t = 0.0
    while t < duration:
        nxt = min(duration, t + 5.0)
        rate = legacy_rate(t, parameters)
        dt = nxt - t
        total += rate * dt
        if elapsed > t:
            absorbed += rate * min(dt, max(0.0, elapsed - t))
        t = nxt
    if total <= 0:
        return 1.0
    return max(0.0, 1.0 - min(1.0, absorbed / total))


def legacy_remaining(t, parameters):
    return np.array([legacy_remaining_at(parameters, float(x)) for x in np.atleast_1d(t)])


def legacy_cut_share(parameters):
    """Share of the untruncated two-component curve that lies beyond the cut and is redistributed by normalising."""
    fraction, fast, slow, duration = parameters
    return float(fraction * gamma_remaining(duration, fast) + (1 - fraction) * gamma_remaining(duration, slow))


# --- C -------------------------------------------------------------------------------------------------------------
def gamma_remaining(t, tau, lag=0.0):
    """Hovorka 2004: rate = x/tau^2 exp(-x/tau) with x = t - lag. `tau` is the time to peak counted from the lag."""
    x = np.maximum(np.asarray(t, dtype=float) - lag, 0.0) / tau
    return (1.0 + x) * np.exp(-x)


def gamma_rate(t, tau, lag=0.0):
    x = np.maximum(np.asarray(t, dtype=float) - lag, 0.0)
    return x / tau ** 2 * np.exp(-x / tau)


# --- D -------------------------------------------------------------------------------------------------------------
# Parameters as listed in Table A.1 of Ritschel et al. (arXiv 2307.16444), attributed there to Dalla Man 2006/2007.
DALLA_MAN = dict(kgri=0.0465, kmax=0.0465, kmin=0.0076, kabs=0.023, b=0.69, c=0.17)


def dalla_man(carbs_g, minutes, step=1.0, scale=1.0, lag=0.0, **parameters):
    """Fourth-order Runge-Kutta. Returns times, fraction left in stomach and gut, fraction absorbed, and all states.

    `scale` multiplies every rate: the single personalisation knob of the simplified version (heuristic, ours).
    """
    p = {**DALLA_MAN, **parameters}
    dose = carbs_g * 1000.0
    alpha, beta = 5.0 / (2.0 * dose * (1.0 - p["b"])), 5.0 / (2.0 * dose * p["c"])

    def derivative(y):
        solid, liquid, gut, _ = y
        q = solid + liquid
        empty = p["kmin"] + (p["kmax"] - p["kmin"]) / 2.0 * (
            math.tanh(alpha * (q - p["b"] * dose)) - math.tanh(beta * (q - p["c"] * dose)) + 2.0)
        grind, out, uptake = p["kgri"] * solid, empty * liquid, p["kabs"] * gut
        return scale * np.array([-grind, grind - out, out - uptake, uptake])

    times = np.arange(0.0, minutes + step / 2, step)
    states = np.zeros((len(times), 4))
    states[:, 0] = dose
    y = states[0].copy()
    for i in range(1, len(times)):
        if times[i - 1] >= lag:
            k1 = derivative(y)
            k2 = derivative(y + step / 2 * k1)
            k3 = derivative(y + step / 2 * k2)
            k4 = derivative(y + step * k3)
            y = y + step / 6 * (k1 + 2 * k2 + 2 * k3 + k4)
        states[i] = y
    states /= dose
    return times, states[:, :3].sum(axis=1), states[:, 3], states


# --- E -------------------------------------------------------------------------------------------------------------
def adaptive_cob(ice, step, carbs_g, entered_hours, carb_ratio, sensitivity, floor=True, delay=10.0):
    """COB from insulin counteraction effects, after LoopDocs («Glucose Prediction»), linear explanation.

    `ice` is (..., n): observed minus insulin-expected change of glucose in each step, mg/dL. Absorbed grams of a step
    are ice * ratio / sensitivity; the total is never below the minimum rate carbs / (1.5 * entered hours) after the
    10-minute delay, nor above the grams entered. Not Loop's code: no overlap between meals and no non-linear curve.
    """
    n = ice.shape[-1]
    t = np.arange(1, n + 1) * step
    observed = np.cumsum(ice, axis=-1) * carb_ratio / sensitivity
    minimum = carbs_g / (1.5 * entered_hours * 60.0) * np.maximum(t - delay, 0.0) if floor else np.zeros(n)
    absorbed = np.clip(np.maximum(observed, minimum), 0.0, carbs_g)
    full = np.concatenate([np.zeros(ice.shape[:-1] + (1,)), absorbed], axis=-1)
    return carbs_g - full


# --- Synthetic references ------------------------------------------------------------------------------------------
def weibull_remaining(t, k, scale, lag=0.0):
    """Reference shape for synthetic meals. Deliberately none of the candidate families."""
    return np.exp(-(np.maximum(np.asarray(t, dtype=float) - lag, 0.0) / scale) ** k)


def weibull_from_quartiles(q25, q50, q75):
    """Least squares on the linearised Weibull through the three published times."""
    x = np.log(np.array([q25, q50, q75], dtype=float))
    y = np.log(-np.log(np.array([0.75, 0.5, 0.25])))
    k, intercept = np.polyfit(x, y, 1)
    return float(k), float(math.exp(-intercept / k))


def time_to(remaining, t, absorbed):
    """First time at which the fraction `absorbed` has been absorbed, by linear interpolation; nan if never."""
    done = 1.0 - np.asarray(remaining)
    hit = np.nonzero(done >= absorbed)[0]
    if len(hit) == 0:
        return float("nan")
    i = hit[0]
    if i == 0:
        return float(t[0])
    return float(t[i - 1] + (absorbed - done[i - 1]) * (t[i] - t[i - 1]) / (done[i] - done[i - 1]))
