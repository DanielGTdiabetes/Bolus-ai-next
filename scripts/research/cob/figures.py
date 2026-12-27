"""Figures of the COB absorption study. Static images, light surface; every trace is a model or synthetic."""
import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np

import cob_models as m
import run_study as s

INK, SOFT, GRID = "#191919", "#666666", "#e4e4e4"
COLOR = {"A": "#257de0", "B": "#f47230", "C": "#00b894", "D": "#f2a600", "E": "#ee7fac"}
STYLE = {"A": "-", "B": "-", "C": "-", "D": (0, (6, 2)), "E": (0, (2, 1.5))}
NAME = {"A": "A lineal 4 h", "B": "B actual, dos componentes", "C": "C Hovorka", "D": "D Dalla Man", "E": "E adaptativo (media de 2000)"}
plt.rcParams.update({"font.family": ["Segoe UI", "DejaVu Sans"], "font.weight": "normal", "font.size": 10, "text.color": INK, "axes.labelcolor": SOFT,
                     "xtick.color": SOFT, "ytick.color": SOFT, "axes.edgecolor": GRID, "axes.spines.top": False,
                     "axes.spines.right": False, "axes.grid": True, "grid.color": GRID, "grid.linewidth": 0.8, "axes.axisbelow": True,
                     "lines.linewidth": 2, "lines.solid_capstyle": "round", "figure.facecolor": "white", "legend.frameon": False})


def hours(ax, last):
    ax.set_xlim(0, last)
    ax.set_xticks(np.arange(0, last + 1, 120), [f"{int(x / 60)}" for x in np.arange(0, last + 1, 120)])
    ax.set_xlabel("Horas desde la comida")


def save(fig, out, name):
    fig.savefig(out / name, dpi=200, bbox_inches="tight", facecolor="white")
    plt.close(fig)


def title(fig, text, sub):
    """Above the axes, in inches, so that the layout engine never puts a panel title over them."""
    height = fig.get_figheight()
    fig.text(0.01, 1 + 0.42 / height, text, ha="left", va="bottom", fontsize=13, fontweight="bold")
    fig.text(0.01, 1 + 0.16 / height, sub, ha="left", va="bottom", color=SOFT, fontsize=9.5)


def published(out):
    t = s.T
    fig, axes = plt.subplots(1, 2, figsize=(10, 3.9), sharey=True, layout="constrained")
    cases = (("Carga glucémica alta", s.ELLERI_HIGH, s.MEALS["normal"], s.TAU_LOW_FAT),
             ("Carga glucémica baja", s.ELLERI_LOW, s.MEALS["lenta"], s.TAU_HIGH_FAT))
    for ax, (label, points, meal, tau) in zip(axes, cases):
        curves = {"A": m.linear_remaining(t), "B": m.legacy_remaining(t, m.legacy_parameters(s.CARBS, *meal)), "C": m.gamma_remaining(t, tau),
                  "D": m.dalla_man(s.CARBS, 1440)[1]}
        for k, r in curves.items():
            extra = f" (τ {tau:.0f} min)" if k == "C" else ""
            ax.plot(t, 100 * r, color=COLOR[k], ls=STYLE[k], label=NAME[k] + extra)
        ax.errorbar([p[0] for p in points], [75, 50, 25], xerr=[p[1] for p in points], fmt="o", color=INK, ms=7, mec="white", mew=1.5,
                    lw=1.5, capsize=3, zorder=5, label="Medido con trazador (media ± DE)")
        ax.set_title(label, loc="left", fontsize=10.5, color=INK)
        hours(ax, 600)
        ax.legend(fontsize=8.5, loc="upper right")
    axes[0].set_ylabel("% de hidratos por absorber")
    axes[0].set_ylim(0, 102)
    title(fig, "Los modelos frente a la absorción medida en diabetes tipo 1",
          "Elleri 2013, 121 g, 8 personas por comida. B usa una composición supuesta: el resumen del estudio no da grasa ni fibra.")
    save(fig, out, "fig1-modelos-frente-a-trazador.png")


def profiles(out):
    fig, axes = plt.subplots(2, 4, figsize=(13, 6.2), sharex=True, sharey="row", layout="constrained")
    t = np.arange(0, 601, 5.0)
    for i, (meal, reference) in enumerate(s.references().items()):
        truth = m.weibull_remaining(t, *reference) * s.CARBS
        rng = np.random.default_rng([s.SEED, 1, i])
        _, _, ice, ratio, sensitivity = s.traces(rng, reference, s.CARBS, 2000, 600, True, None)
        curves = {k: v * s.CARBS for k, v in s.static_models(meal).items() if k in COLOR}
        curves["E"] = m.adaptive_cob(ice, 5.0, s.CARBS, 4.0, ratio, sensitivity).mean(axis=0)
        top, low = axes[0, i], axes[1, i]
        middle = (t[1:] + t[:-1]) / 2
        for k, r in curves.items():
            top.plot(t, r, color=COLOR[k], ls=STYLE[k], label=NAME[k])
            low.plot(middle, -np.diff(r) * 12, color=COLOR[k], ls=STYLE[k])
        top.plot(t, truth, color=INK, lw=2.5, ls=(0, (1, 1.2)), label="Referencia sintética")
        low.plot(middle, -np.diff(truth) * 12, color=INK, lw=2.5, ls=(0, (1, 1.2)))
        fibre, fat, protein = s.MEALS[meal]
        top.set_title(f"Digestión {meal}\n60 g HC · {fat} g grasa · {protein} g prot. · {fibre} g fibra", loc="left", fontsize=9.5)
        hours(low, 600)
        top.set_xlabel("")
    axes[0, 0].set_ylabel("COB (g)")
    axes[1, 0].set_ylabel("Velocidad de aparición (g/h)")
    axes[0, 0].set_ylim(0, 62)
    axes[1, 0].set_ylim(0, None)
    fig.legend(*axes[0, 0].get_legend_handles_labels(), loc="outside lower center", ncols=6, fontsize=9)
    title(fig, "Mismos hidratos, cuatro digestiones: cantidad por absorber y velocidad",
          "Datos sintéticos. «Lenta» y «retrasada» son la misma comida: por la composición no se pueden distinguir.")
    save(fig, out, "fig2-perfiles-sinteticos.png")


def truncation(out):
    fig, (left, right) = plt.subplots(1, 2, figsize=(10, 3.8), layout="constrained")
    units = np.arange(0, 151, 1.0)
    p = [m.legacy_parameters(s.CARBS, 0, u, 0) for u in units]
    t = np.arange(0, 361.0)
    left.plot(units, [100 * m.legacy_cut_share(x) for x in p], color=COLOR["B"])
    left.set_ylabel("% de la curva más allá del corte")
    left.set_ylim(0, 50)
    left.set_title("Cola que se corta y se reparte", loc="left", fontsize=10.5)
    right.plot(units, [m.time_to(m.legacy_remaining(t, x), t, 0.5) for x in p], color=COLOR["B"])
    right.axhline(175, color=SOFT, lw=1.5, ls=(0, (6, 4)))
    right.text(150, 177, "175 min, medido con carga glucémica baja", ha="right", va="bottom", color=SOFT, fontsize=9)
    right.set_ylabel("Minutos hasta absorber la mitad")
    right.set_ylim(0, 200)
    right.set_title("La curva deja de alargarse", loc="left", fontsize=10.5)
    for ax in (left, right):
        ax.set_xlabel("Grasa + ½ proteína (g)")
        ax.set_xlim(0, 150)
    title(fig, "Curva actual (B): con mucha grasa se satura", "60 g de hidratos sin fibra. El salto está en el umbral de 10 g.")
    save(fig, out, "fig3-saturacion-curva-actual.png")


def errors(out, results):
    table = results["comparison_rmse_g_median_p10_p90"]
    rows = [k for k in table if not k.startswith("ideal")]
    keys = ("A", "B", "C", "D", "E")
    fig, ax = plt.subplots(figsize=(10, 5.2), layout="constrained")
    for i, row in enumerate(rows):
        for j, k in enumerate(keys):
            mid, lo, hi = table[row][k]
            y = -(i * 1.0 + (j - 2) * 0.15)
            ax.plot([lo, hi], [y, y], color=COLOR[k], lw=2)
            ax.plot(mid, y, "o", color=COLOR[k], ms=8, mec="white", mew=1.5, label=NAME[k].split(" (")[0] if i == 0 else None)
    names = {"realista": "", "subida tardía": " + 40 mg/dL tardíos", "30 % no hidratos": " + 30 % no hidratos"}
    ax.set_yticks([-i for i in range(len(rows))], [f"{r.split(' | ')[1].capitalize()}{names[r.split(' | ')[0]]}" for r in rows], color=INK)
    ax.grid(axis="y", visible=False)
    ax.set_xlim(0, None)
    ax.set_xlabel("Error del COB (g, raíz del error cuadrático medio en 10 h; punto = mediana, línea = 8 de cada 10)")
    ax.legend(loc="lower right", fontsize=9)
    title(fig, "Error de cada modelo con sensor ruidoso y ajustes imperfectos",
          "2000 comidas sintéticas de 60 g por fila. «+»: subida de glucosa que no viene de los hidratos. C recibe la τ de cada tipo de comida.")
    save(fig, out, "fig4-error-simulado.png")


def draw(out):
    import json
    results = json.loads((out / "results.json").read_text(encoding="utf-8"))
    published(out)
    profiles(out)
    truncation(out)
    errors(out, results)
