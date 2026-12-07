"""Render both IMDb JOB charts from the committed per-query results."""
import csv
import json
import math
import sys
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.lines import Line2D
from matplotlib.patches import Patch
from matplotlib.ticker import FixedLocator, FuncFormatter, NullLocator

COLORS = {"jolt": "#ff7f0e", "jvm": "#2ca02c", "postgres": "#1f77b4", "sqlite": "#76549b"}
INK, MUTED, GRID = "#202a31", "#475762", "#d4dade"
SQLITE_EDGE = "#39204e"


def duration(milliseconds, _):
    return f"{milliseconds / 1000:g} s" if milliseconds >= 1000 else f"{milliseconds:g} ms"


def limits(values):
    return (10 ** math.floor(math.log10(min(values)) - .08),
            10 ** math.ceil(math.log10(max(values)) + .04))


def panel(axis, groups, fields, low, high):
    axis.set_yscale("log")
    axis.set_ylim(low, high)
    axis.yaxis.set_major_locator(FixedLocator([10.0**i for i in range(-3, 8) if low <= 10.0**i <= high]))
    axis.yaxis.set_major_formatter(FuncFormatter(duration))
    axis.yaxis.set_minor_locator(NullLocator())
    axis.tick_params(length=0, pad=5, colors=MUTED, labelsize=8)
    axis.set_axisbelow(True)
    axis.grid(axis="y", color=GRID, linewidth=.7)
    for side in ("top", "left", "right"):
        axis.spines[side].set_visible(False)
    axis.spines["bottom"].set_color(GRID)
    width = .197
    for index, (engine, color) in enumerate(COLORS.items()):
        for position, group in enumerate(groups):
            height = sum(float(row[fields[engine]]) for row in group)
            timeout = engine == "sqlite" and any(row["sqlite_status"] == "timeout" for row in group)
            different = engine == "sqlite" and any(row["sqlite_status"] == "different" for row in group)
            x = position + (index - 1.5) * width
            axis.bar(x, height - low, bottom=low, color=color, width=width * .9,
                     hatch="////" if timeout else None, edgecolor=SQLITE_EDGE if timeout else color,
                     linewidth=.4 if timeout else 0, zorder=2)
            if different:
                axis.plot(x, height, marker="o", ms=3.6, mew=.9, mfc="white", mec=SQLITE_EDGE, zorder=3)
    axis.set_xlim(-.6, len(groups) - .4)


def legend(figure, y, labels, cutoff, statuses):
    handles = [Patch(facecolor=color, edgecolor="none", label=labels[engine])
               for engine, color in COLORS.items()]
    if "timeout" in statuses:
        handles.append(Patch(facecolor=COLORS["sqlite"], edgecolor=SQLITE_EDGE, hatch="////",
                             label=f"SQLite timeout (≥{cutoff} s)"))
    if "different" in statuses:
        handles.append(Line2D([], [], marker="o", markersize=5, markerfacecolor="white",
                              markeredgecolor=SQLITE_EDGE, ls="none", label="SQLite answer differs"))
    figure.legend(handles=handles, loc="upper left", bbox_to_anchor=(.024, y), ncol=len(handles),
                  frameon=False, borderaxespad=0, fontsize=9.2, labelcolor=INK,
                  handlelength=1.08, handletextpad=.52, columnspacing=1.75)


def save(figure, output, stem, date):
    vector = output / (stem + ".svg")
    figure.savefig(vector, format="svg", facecolor="white", metadata={"Creator": "Matplotlib", "Date": date})
    vector.write_text("\n".join(line.rstrip() for line in vector.read_text().splitlines()) + "\n")
    figure.savefig(output / (stem + ".png"), dpi=155, format="png", facecolor="white")
    plt.close(figure)


def draw(output):
    with (output / "per-query.csv").open(newline="") as src:
        rows = list(csv.DictReader(src))
    summary = json.loads((output / "summary.json").read_text())
    controls = summary["control_measurements"]
    jolt = summary["integrated"]["commit"][:8]
    jvm = controls["jvm"]["commit"][:8]
    fields = {"jolt": jolt + "_32MiB_ms", "jvm": jvm + "_ms", "postgres": "postgres_ms",
              "sqlite": "sqlite_lower_bound_ms"}
    labels = {"jolt": f"Jolt Datalevin  {jolt}", "jvm": f"JVM Datalevin  {jvm}",
              "postgres": "PostgreSQL  " + controls["postgres"]["version"],
              "sqlite": "SQLite  " + controls["sqlite"]["version"]}
    groups = [[r for r in rows if int(r["family"]) == i] for i in range(1, 34)]
    assert len(rows) == len({r["query"] for r in rows}) == 113 and all(groups)
    statuses = {r["sqlite_status"] for r in rows}
    cutoff = controls["sqlite"]["timeout_seconds"]
    date = controls["date"]
    plt.rcParams.update({"font.family": "DejaVu Sans", "svg.fonttype": "none", "svg.hashsalt": "datalevin-job-controls-20261207",
                         "axes.unicode_minus": False, "hatch.linewidth": .65})

    figure, axis = plt.subplots(figsize=(15.6, 4.95))
    figure.subplots_adjust(left=.058, right=.99, top=.73, bottom=.105)
    figure.text(.024, .932, "IMDb JOB latency by query family", color=INK, fontsize=19, weight="bold")
    figure.text(.025, .873, "113 queries  ·  33 families  ·  Sum of per-query times on a logarithmic scale",
                color=MUTED, fontsize=10.5)
    legend(figure, .826, labels, cutoff, statuses)
    panel(axis, groups, fields, *limits([sum(float(r[f]) for r in g) for g in groups for f in fields.values()]))
    axis.set_xticks(range(33), labels=range(1, 34))
    axis.set_xlabel("Query family", fontsize=10, color=INK, labelpad=8)
    save(figure, output, "job-family-latency", date)

    figure, axes = plt.subplots(3, 1, figsize=(15.6, 9.38))
    figure.subplots_adjust(left=.06, right=.99, top=.832, bottom=.056, hspace=.43)
    figure.text(.024, .955, "IMDb JOB latency for all 113 queries", color=INK, fontsize=19, weight="bold")
    figure.text(.025, .918, "Original query variants in numeric family order  ·  All three panels share a logarithmic scale",
                color=MUTED, fontsize=10.3)
    legend(figure, .886, labels, cutoff, statuses)
    bound = limits([float(row[f]) for row in rows for f in fields.values()])
    for axis, first in zip(axes, (1, 12, 23)):
        block = [r for r in rows if first <= int(r["family"]) < first + 11]
        panel(axis, [[r] for r in block], fields, *bound)
        axis.set_xticks(range(len(block)), labels=[r["query"] for r in block], rotation=45, ha="right")
        axis.set_title(f"Families {first}–{first + 10}", loc="left", fontsize=10.6, color=INK, pad=7, weight="bold")
    save(figure, output, "job-query-latency", date)


if __name__ == "__main__":
    draw(Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parent)
