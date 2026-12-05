"""Least-squares fit of the personal glucose-change models from aggregates only (LF-015, 2026-12-05).

Reads, on standard input, the output of statement 1 of `forecast_personal_model.sql`: one line per horizon and
pair of variables, `h|i|j|n|mean_i|sd_i|corr_ij` (mean and standard deviation only where i = j). Variables 1 to 9
are the features and 10 is the change of glucose at the horizon:

    1 glucose now - 120      4 insulin acting until the horizon (U)   7 carbs absorbed in the last 30 min (g)
    2 change, last 15 min    5 carbs absorbed until the horizon (g)   8 sin(hour of day)
    3 change, last 30 min    6 insulin that acted, last 30 min (U)    9 cos(hour of day)

It solves the normal equations of each nested model in standardised form and prints, for the evaluation statements
of that file, the coefficients as `('<model>',<h>,ARRAY[intercept, c1..c9])` rows.

Offline and read-only: it never opens a connection or a file. Its input holds no reading, treatment or setting,
only moments of some 25,000 points; even so, neither that input nor the coefficients belong in the repository.
Descriptive statistics of one person's history, not a clinical rule and not usable for treatment.

    python -I forecast_personal_fit.py < moments.txt
    python -I forecast_personal_fit.py --self-test
"""
import math
import sys

VARIABLES = 10
MODELS = {
    "A": [1],
    "B": [1, 2, 3],
    "C": [1, 2, 3, 8, 9],
    "D": [1, 2, 3, 4, 5],
    "E": [1, 2, 3, 4, 5, 6, 7],
    "F": [1, 2, 3, 4, 5, 6, 7, 8, 9],
}


def parse(lines):
    """Moments per horizon: {h: (mean[10], sd[10], corr[10][10])}."""
    moments = {}
    for line in lines:
        fields = line.strip().split("|")
        if len(fields) != 7:
            continue
        h, i, j = int(fields[0]), int(fields[1]) - 1, int(fields[2]) - 1
        mean, sd, corr = moments.setdefault(
            h, ([None] * VARIABLES, [None] * VARIABLES, [[None] * VARIABLES for _ in range(VARIABLES)]))
        if i == j:
            mean[i], sd[i] = float(fields[4]), float(fields[5])
        corr[i][j] = corr[j][i] = float(fields[6])
    for h, (mean, sd, corr) in moments.items():
        if any(value is None for value in mean + sd) or any(value is None for row in corr for value in row):
            raise ValueError(f"incomplete moments for the {h} min horizon")
    return moments


def solve(matrix, vector):
    """Gauss-Jordan elimination with partial pivoting."""
    size = len(vector)
    rows = [row[:] + [vector[index]] for index, row in enumerate(matrix)]
    for column in range(size):
        pivot = max(range(column, size), key=lambda row: abs(rows[row][column]))
        if abs(rows[pivot][column]) < 1e-12:
            raise ValueError("singular system: a feature does not vary or repeats another")
        rows[column], rows[pivot] = rows[pivot], rows[column]
        for row in range(size):
            if row != column:
                factor = rows[row][column] / rows[column][column]
                for k in range(column, size + 1):
                    rows[row][k] -= factor * rows[column][k]
    return [rows[index][size] / rows[index][index] for index in range(size)]


def fit(mean, sd, corr, features):
    """Intercept and raw coefficients (zero for the features left out) and the share of variance explained."""
    index = [feature - 1 for feature in features]
    target = VARIABLES - 1
    if any(sd[i] == 0 for i in index + [target]):
        raise ValueError("a variable of the model never varies in the fitted period")
    beta = solve([[corr[i][j] for j in index] for i in index], [corr[i][target] for i in index])
    explained = sum(b * corr[i][target] for b, i in zip(beta, index))
    coefficients = [0.0] * VARIABLES
    for b, i in zip(beta, index):
        coefficients[i + 1] = b * sd[target] / sd[i]
    coefficients[0] = mean[target] - sum(coefficients[i + 1] * mean[i] for i in index)
    return coefficients, explained


def report(moments):
    rows = []
    for h in sorted(moments):
        mean, sd, corr = moments[h]
        target = VARIABLES - 1
        flat = math.sqrt(sd[target] ** 2 + mean[target] ** 2)
        print(f"-- {h} min: root mean square error of 'stays as it is' in the fitted period {flat:.1f}")
        for name, features in MODELS.items():
            coefficients, explained = fit(mean, sd, corr, features)
            print(f"--   {name}: variance explained {explained:.3f}, error {sd[target] * math.sqrt(1 - explained):.1f}")
            rows.append(f"('{name}',{h},ARRAY[" + ",".join(f"{value:.5g}" for value in coefficients) + "])")
    print(",".join(rows))


def self_test():
    """A change that is exactly 2 - 0.5 * x1 + 3 * x2 must be recovered from its own moments."""
    points = [(-20.0, 1.0), (-5.0, -2.0), (0.0, 4.0), (10.0, 0.5), (25.0, -3.0), (40.0, 2.0)]
    series = [[x1, x2, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 2 - 0.5 * x1 + 3 * x2] for x1, x2 in points]
    count = len(series)
    mean = [sum(row[k] for row in series) / count for k in range(VARIABLES)]
    sd = [math.sqrt(sum((row[k] - mean[k]) ** 2 for row in series) / count) for k in range(VARIABLES)]
    used = [0, 1, VARIABLES - 1]
    corr = [[1.0 if i == j else 0.0 for j in range(VARIABLES)] for i in range(VARIABLES)]
    for i in used:
        for j in used:
            corr[i][j] = sum((row[i] - mean[i]) * (row[j] - mean[j]) for row in series) / count / (sd[i] * sd[j])
    lines = [f"30|{i + 1}|{j + 1}|{count}|{mean[i]!r}|{sd[i]!r}|{corr[i][j]!r}"
             for i in range(VARIABLES) for j in range(i, VARIABLES)]
    parsed_mean, parsed_sd, parsed_corr = parse(lines)[30]
    coefficients, explained = fit(parsed_mean, parsed_sd, parsed_corr, [1, 2])
    expected = [2.0, -0.5, 3.0] + [0.0] * 7
    if any(abs(a - b) > 1e-9 for a, b in zip(coefficients, expected)) or abs(explained - 1.0) > 1e-9:
        raise SystemExit(f"self-test failed: {coefficients} (explained {explained})")
    try:
        fit(parsed_mean, parsed_sd, parsed_corr, [1, 2, 3])
    except ValueError:
        print("self-test ok")
        return
    raise SystemExit("self-test failed: a feature that never varies must not be fitted")


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        self_test()
    else:
        report(parse(sys.stdin))
