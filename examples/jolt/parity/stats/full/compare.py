#!/usr/bin/env python3
"""Verify all bindings against the pinned SQL and join the SHA-labelled captures."""
import argparse
import csv
import hashlib
import json
from pathlib import Path
import re
import statistics


HERE = Path(__file__).resolve().parent
PHASES = ('first', 'retained-1', 'retained-2')
ENGINES = ('jolt', 'jvm')


def original_counts(sql):
    data = sql.read_bytes()
    manifest = json.loads((HERE / 'sources.json').read_text())
    entry = next(f for f in manifest['files'] if f['path'].endswith('stats_CEB.sql'))
    blob = hashlib.sha1(f'blob {len(data)}\0'.encode() + data).hexdigest()
    if blob != entry['git_blob']:
        raise ValueError('SQL differs from the pinned STATS-CEB workload')
    counts = [int(line.split(b'||', 1)[0]) for line in data.splitlines()]
    if len(counts) != 146:
        raise ValueError('Expected 146 published answers')
    return counts


def read_engine(runs, name, expected):
    stages = {}
    for phase in ('load', 'query'):
        paths = list(runs.glob(f'{name}-*-{phase}/metrics.json'))
        if len(paths) != 1:
            raise ValueError(f'Expected one {name} {phase} capture, found {len(paths)}')
        path = paths[0]
        metrics = json.loads(path.read_text())
        sha = metrics['sha']
        if (metrics['engine'] != name or metrics['phase'] != phase or metrics['exit_status']
                or not re.fullmatch(r'[0-9a-f]{40}', sha)
                or path.parent.name != f'{name}-{sha[:12]}-{phase}'
                or any(value not in (-1, (1 << 63) - 1, (1 << 64) - 1)
                       for k in ('address_space_rlimit', 'rss_rlimit') for value in metrics[k])
                or not all(metrics[k] > 0 for k in ('wall_seconds', 'peak_rss_bytes', 'peak_footprint_bytes'))):
            raise ValueError(f'Invalid process measurement: {path}')
        stages[phase] = metrics

    if stages['load']['sha'] != stages['query']['sha']:
        raise ValueError(f'Different source revisions for {name} import and query')
    rows = {}
    previous_peak = 0
    source = runs / f'{name}-{sha[:12]}-query' / 'counts.csv'
    with source.open() as f:
        for row in csv.DictReader(f):
            binding = int(row['binding'])
            key = (row['pass'], binding)
            if (key in rows or binding not in range(1, 147) or row['source_sha'] != sha
                    or int(row['actual_count']) != expected[binding - 1]
                    or int(row['published_count']) != expected[binding - 1]):
                raise ValueError(f'Duplicate or incorrect observation: {source} {key}')
            observation = {k: int(row[k]) for k in ('elapsed_ns', 'rss_before_bytes',
                                                     'rss_after_bytes', 'process_peak_so_far_bytes')}
            if min(observation.values()) <= 0:
                raise ValueError(f'Missing time or memory reading: {source} {key}')
            peak = observation['process_peak_so_far_bytes']
            observed = max(previous_peak, observation['rss_before_bytes'], observation['rss_after_bytes'])
            if not observed <= peak <= stages['query']['peak_rss_bytes']:
                raise ValueError(f'Inconsistent RSS high-water mark: {source} {key}')
            previous_peak = peak
            rows[key] = observation
    if list(rows) != [(phase, n) for phase in PHASES for n in range(1, 147)]:
        raise ValueError(f'Missing or out-of-order observations: {source}')
    return stages, rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('sql', type=Path)
    parser.add_argument('runs', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    expected = original_counts(args.sql)
    args.output.mkdir(parents=True, exist_ok=True)
    summaries, captures, labels = {}, {}, {}
    for engine in ENGINES:
        info, rows = read_engine(args.runs, engine, expected)
        totals = {p: sum(rows[p, i]['elapsed_ns'] for i in range(1, 147)) for p in PHASES}
        info['suite_seconds'] = {p: ns / 1e9 for p, ns in totals.items()}
        info['mean_retained_seconds'] = sum(totals[p] for p in PHASES[1:]) / 2e9
        labels[engine] = f"{engine}_{info['query']['sha'][:12]}"
        summaries[engine], captures[engine] = info, rows

    columns = ('first_ms', 'retained_1_ms', 'retained_2_ms', 'retained_mean_ms',
               'retained_1_rss_after_bytes', 'retained_2_rss_after_bytes')
    wins = {engine: 0 for engine in ENGINES}
    headers = [f'{labels[e]}_{c}' for e in ENGINES for c in columns]
    display = [f"{e.upper() if e == 'jvm' else 'Jolt'} `{summaries[e]['query']['sha'][:12]}`"
               for e in ENGINES]
    table = ['# All 146 STATS-CEB bindings', '',
             'Time is the arithmetic mean of the two retained calls. RSS is the whole process '
             'immediately after the last call for that binding. [Individual passes and snapshots](per-binding.csv)', '',
             f'| Binding | Published count | {display[0]} ms | {display[1]} ms | '
             f'{display[0]} RSS MiB | {display[1]} RSS MiB |', '|---:|---:|---:|---:|---:|---:|']
    with (args.output / 'per-binding.csv').open('w', newline='') as f:
        writer = csv.writer(f, lineterminator='\n')
        writer.writerow(['binding', 'published_count', *headers])
        for binding, count in enumerate(expected, 1):
            result = [binding, count]
            means = {}
            for engine, rows in captures.items():
                times = [rows[p, binding]['elapsed_ns'] for p in PHASES]
                means[engine] = statistics.mean(times[1:]) / 1e6
                result.extend([*(f'{ns / 1e6:.6f}' for ns in times), f'{means[engine]:.7f}',
                               *(rows[p, binding]['rss_after_bytes'] for p in PHASES[1:])])
            writer.writerow(result)
            rss = [captures[e]['retained-2', binding]['rss_after_bytes'] / (1 << 20) for e in ENGINES]
            table.append(f"| {binding} | {count:,} | {means['jolt']:.3f} | {means['jvm']:.3f} | "
                         f"{rss[0]:,.1f} | {rss[1]:,.1f} |")
            if means['jolt'] != means['jvm']:
                wins[min(means, key=means.get)] += 1
    (args.output / 'per-binding.md').write_text('\n'.join(table) + '\n')
    summary = {'verified_observations': len(expected) * len(PHASES) * len(ENGINES),
               'faster_retained_bindings': wins, 'engines': summaries}
    (args.output / 'summary.json').write_text(json.dumps(summary, indent=2) + '\n')
    print(f"Verified {summary['verified_observations']} observations against the original SQL answers.")


if __name__ == '__main__':
    main()
