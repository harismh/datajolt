#!/usr/bin/env python3
"""Verify the eight original CSVs and SQL, then run Datalevin's pinned translator."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile


HERE = Path(__file__).resolve().parent


def verify(path, entry):
    data = path.read_bytes()
    blob = hashlib.sha1(f"blob {len(data)}\0".encode() + data).hexdigest()
    if len(data) != entry["bytes"] or blob != entry["git_blob"]:
        raise ValueError(f"Source differs from its pinned Git blob: {path}")


def describe_inputs(root):
    tables = json.loads((root / 'tables.json').read_text())
    described = {}
    for table, meta in tables.items():
        columns = meta['columns']
        counts = [0] * len(columns)
        digest = hashlib.sha256()
        rows = 0
        with (root / f'{table}.tsv').open('rb') as tsv:
            for line in tsv:
                digest.update(line)
                values = line.rstrip(b'\n').split(b'\t')[1:]
                if len(values) != len(columns):
                    raise ValueError(f'Column count differs in {table}, row {rows + 1}')
                rows += 1
                for i, value in enumerate(values):
                    if value:
                        counts[i] += 1
        if rows != meta['rows']:
            raise ValueError(f'Unexpected number of source rows in {table}')
        described[table] = dict(rows=rows, facts=sum(counts), by_column=dict(zip(columns, counts)),
                                tsv_sha256=digest.hexdigest())
    workload = (root / 'workload.json').read_bytes()
    info = dict(rows=sum(t['rows'] for t in described.values()),
                facts=sum(t['facts'] for t in described.values()), tables=described,
                workload_sha256=hashlib.sha256(workload).hexdigest(),
                tables_sha256=hashlib.sha256((root / 'tables.json').read_bytes()).hexdigest())
    (root / 'input-metadata.json').write_text(json.dumps(info, indent=2) + '\n')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('data', type=Path)
    args = parser.parse_args()
    root = args.data.resolve()
    sources = json.loads((HERE / 'sources.json').read_text())
    translator = HERE.parents[4] / 'benchmarks/stats-ceb/scripts/prepare.py'
    if hashlib.sha256(translator.read_bytes()).hexdigest() != sources['translator_sha256']:
        parser.error('Upstream translator does not match the recorded digest')
    for entry in sources['files']:
        dest = root / 'artifact' / entry['path']
        if dest.exists():
            verify(dest, entry)
            continue
        dest.parent.mkdir(parents=True, exist_ok=True)
        url = (f"https://raw.githubusercontent.com/{sources['dataset_repository']}/"
               f"{sources['dataset_commit']}/{entry['path']}")
        with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
            downloaded = Path(tmp) / dest.name
            subprocess.run(['curl', '-fLsS', '--retry', '3', '-o', str(downloaded), url], check=True)
            verify(downloaded, entry)
            downloaded.replace(dest)
    subprocess.run([sys.executable, str(translator)], check=True,
                   env={**os.environ, 'STATS_OUT': str(root)})
    describe_inputs(root)


if __name__ == '__main__':
    main()
