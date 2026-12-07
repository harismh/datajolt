"""Render suite times and per-query costs from the checked JOB measurements."""
import csv
import json
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

root = Path(__file__).resolve().parent
medians = json.loads((root / "summary.json").read_text())["medians"]
with (root / "per-query.csv").open() as source:
    queries = list(csv.DictReader(source))
colors = {"cpp": "#50575c", "jit": "#cb611c", "linked": "#247c83"}
names = {"cpp": "C++", "jit": "Jolt REPL JIT", "linked": "Jolt linked"}
fig, (suite, scan) = plt.subplots(1, 2, figsize=(10, 3.8), gridspec_kw={"width_ratios": [0.85, 1.15]},
                                layout="constrained")
for ax in (suite, scan):
    ax.spines[["top", "right"]].set_visible(False)
    ax.tick_params(labelsize=9)
    ax.set_axisbelow(True)

suite.set_title("All 113 queries", loc="left", fontweight="bold", pad=13)
suite.grid(axis="x", color="#e4e8e9", linewidth=0.7)
for pos, mode in enumerate(("cpp", "jit", "linked")):
    value = medians[mode]["query_s"]
    suite.barh(pos, value, height=0.52, color=colors[mode])
    suite.text(value+0.1, pos, f"{value:.3f} s", va="center", fontsize=10)
suite.set(yticks=[0, 1, 2], yticklabels=list(names.values()), xlim=(0, 7.8), ylim=(2.6, -0.6),
          xlabel="Median suite query time (s)")
scan.set_title("Cost by query", loc="left", fontweight="bold", pad=13)
scan.grid(axis="both", color="#e4e8e9", linewidth=0.7)
scan.axhline(0, color=colors["cpp"], linewidth=1)
xs = [int(q["tested"]) / 1e6 for q in queries]
for mode, marker in (("jit", "o"), ("linked", "^")):
    ds = [float(q[mode + "_ms"]) - float(q["cpp_ms"]) for q in queries]
    scan.scatter(xs, ds, s=25, color=colors[mode], marker=marker,
                 linewidths=0.35, edgecolors="white", alpha=0.85, label=names[mode])
scan.set(xlabel="Occupied row positions tested (millions)", ylabel="Extra query time over C++ (ms)")
scan.legend(loc="upper left", frameon=False, fontsize=9)
fig.savefig(root / "scan-throughput.png", dpi=180, facecolor="white")
