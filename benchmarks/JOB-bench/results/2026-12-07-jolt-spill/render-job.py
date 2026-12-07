"""Render the JOB comparison from verified per-query timings."""

import csv
import json
import math
from pathlib import Path
import matplotlib
matplotlib.use('Agg')
import matplotlib.pyplot as plt
from matplotlib.patches import Patch
from matplotlib.ticker import FixedLocator, FuncFormatter, NullLocator
COLORS = {'jolt': '#ff7f0e', 'jvm': '#2ca02c', 'postgres': '#1f77b4', 'sqlite': '#76549b'}
INK, MUTED, GRID = ('#202a31', '#475762', '#d4dade')
FIELDS = {'postgres': 'postgres_ms', 'sqlite': 'sqlite_lower_bound_ms'}


def duration(ms, _):
    return f'{ms / 1000:g} s' if ms >= 1000 else f'{ms:g} ms'


def save(fig, out, stem):
    vector = out / (stem + '.svg')
    fig.savefig(vector, format='svg', facecolor='white', metadata={'Creator': 'Matplotlib', 'Date': '2026-12-07'})
    vector.write_text('\n'.join((line.rstrip() for line in vector.read_text().splitlines())) + '\n')
    fig.savefig(out / (stem + '.png'), dpi=155, format='png', facecolor='white')
    plt.close(fig)


def draw(out):
    with (out / 'per-query.csv').open(newline='') as f:
        rows = list(csv.DictReader(f))
    s = json.loads((out / 'summary.json').read_text())
    latest = s['integrated']['commit'][:8]
    jvm = s['saved_jvm'][:8]
    fields = {**FIELDS, 'jolt': latest + '_32MiB_ms', 'jvm': jvm + '_ms'}
    labels = {'jolt': f'Jolt Datalevin  {latest}', 'jvm': f'JVM Datalevin  {jvm}', 'postgres': 'PostgreSQL  18.6', 'sqlite': 'SQLite  3.51.1'}
    assert len(rows) == len(set((r['query'] for r in rows))) == 113
    families = list(range(1, 34))
    groups = [[r for r in rows if int(r['family']) == i] for i in families]
    assert all(groups)
    plt.rcParams.update({'font.family': 'DejaVu Sans', 'svg.fonttype': 'none', 'svg.hashsalt': 'datalevin-job-spill-20261207', 'axes.unicode_minus': False, 'hatch.linewidth': 0.65})

    def bounds(items):
        values = [sum((float(r[f]) for r in item)) for f in fields.values() for item in items]
        return (10 ** math.floor(math.log10(min(values)) - 0.08), 10 ** math.ceil(math.log10(max(values)) + 0.04))

    def panel(ax, items, lo, hi, with_differences):
        ax.set_yscale('log')
        ax.set_ylim(lo, hi)
        ax.yaxis.set_major_locator(FixedLocator([10.0 ** i for i in range(-3, 8) if lo <= 10.0 ** i <= hi]))
        ax.yaxis.set_major_formatter(FuncFormatter(duration))
        ax.yaxis.set_minor_locator(NullLocator())
        ax.tick_params(length=0, pad=5, colors=MUTED, labelsize=8)
        ax.set_axisbelow(True)
        ax.grid(axis='y', color=GRID, linewidth=0.7)
        for side in ('top', 'left', 'right'):
            ax.spines[side].set_visible(False)
        ax.spines['bottom'].set_color(GRID)
        width = 0.197
        for i, key in enumerate(COLORS):
            for x, item in enumerate(items):
                t = sum((float(r[fields[key]]) for r in item))
                timeout = key == 'sqlite' and any((r['sqlite_status'] == 'timeout' for r in item))
                pos = x + (i - 1.5) * width
                ax.bar(pos, t - lo, bottom=lo, color=COLORS[key], width=width * 0.9, hatch='////' if timeout else None, edgecolor='#39204e' if timeout else COLORS[key], linewidth=0.4 if timeout else 0, zorder=2)
                if key == 'sqlite' and with_differences and (item[0]['sqlite_status'] == 'different'):
                    ax.plot(pos, t, marker='o', ms=3.5, mew=0.8, mfc='white', mec='#361c50', zorder=3)
        ax.set_xlim(-0.6, len(items) - 0.4)

    def legend(fig, x, y):
        handles = [Patch(facecolor=color, edgecolor='none', label=labels[k]) for k, color in COLORS.items()]
        fig.legend(handles=handles, loc='upper left', bbox_to_anchor=(x, y), ncol=4, frameon=False, borderaxespad=0, fontsize=9.5, labelcolor=INK, handlelength=1.08, handletextpad=0.5, columnspacing=2.1)
    fig, ax = plt.subplots(figsize=(15.6, 5.3))
    fig.subplots_adjust(left=0.058, right=0.99, top=0.73, bottom=0.18)
    fig.text(0.024, 0.933, 'IMDb JOB latency by query family', color=INK, fontsize=19, weight='bold')
    fig.text(0.025, 0.873, '113 queries  ·  33 families  ·  Sum of per-query times on a logarithmic scale', color=MUTED, fontsize=10.5)
    legend(fig, 0.024, 0.827)
    panel(ax, groups, *bounds(groups), False)
    ax.set_xticks(range(33), labels=families)
    ax.set_xlabel('Query family', fontsize=10, color=INK, labelpad=8)
    fig.text(0.024, 0.042, 'Only Jolt was remeasured. Archived controls on the same M4 Pro are JVM and PostgreSQL from Dec 7 and SQLite from Dec 6, 2026.', fontsize=9, color=MUTED)
    differences = sum((r['sqlite_status'] == 'different' for r in rows))
    fig.text(0.024, 0.012, f'Hatching marks SQLite timeouts, counted at 60 s each. SQLite’s default LIKE returned different answers on {differences} completed queries.', fontsize=8.6, color=MUTED)
    save(fig, out, 'job-family-latency')
    fig, axes = plt.subplots(3, 1, figsize=(15.6, 9.65))
    fig.subplots_adjust(left=0.06, right=0.99, top=0.831, bottom=0.078, hspace=0.4)
    fig.text(0.024, 0.956, 'IMDb JOB latency for all 113 queries', color=INK, fontsize=19, weight='bold')
    fig.text(0.025, 0.919, 'Original query variants in numeric family order  ·  All three panels share a logarithmic scale', color=MUTED, fontsize=10.3)
    legend(fig, 0.024, 0.886)
    lo, hi = bounds([[r] for r in rows])
    for ax, first in zip(axes, (1, 12, 23)):
        seq = [r for r in rows if first <= int(r['family']) < first + 11]
        panel(ax, [[r] for r in seq], lo, hi, True)
        ax.set_xticks(range(len(seq)), labels=[r['query'] for r in seq], rotation=45, ha='right')
        ax.set_title(f'Families {first}–{first + 10}', loc='left', fontsize=10.6, color=INK, pad=7, weight='bold')
    fig.text(0.024, 0.017, 'Only Jolt was remeasured. Archived JVM and PostgreSQL are from Dec 7 and SQLite from Dec 6. Hatching marks 60 s cutoffs. Open circles mark differing SQLite answers.', fontsize=9, color=MUTED)
    save(fig, out, 'job-query-latency')

if __name__ == '__main__':
    draw(Path(__file__).resolve().parent)
