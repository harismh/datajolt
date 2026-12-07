"""Generate independently seeded packed snapshots for the JOB experiments."""
from argparse import ArgumentParser
from array import array
from pathlib import Path
import random
import sys

parser = ArgumentParser(description=__doc__)
parser.add_argument('output', type=Path)
parser.add_argument('seed', type=int)
parser.add_argument('rows', type=int)
parser.add_argument('--wide', action='store_true')
parser.add_argument('--dense-limit', type=int, default=108)
args = parser.parse_args()
assert sys.byteorder == 'little'
out = args.output
out.mkdir()
rng = random.Random(args.seed)
entries = []
facts = 0

def write_column(name, kind, lo, values, bitmap, count):
    global facts
    slot = len(entries)
    with (out / f'{slot}.v').open('wb') as f:
        values.tofile(f)
    (out / f'{slot}.b').write_bytes(bitmap)
    facts += count
    entries.append((name, kind, values.itemsize, lo, lo + len(values) - 1, count))

def place(bitmap, index):
    bitmap[index >> 3] |= 1 << (index & 7)

def bitmap(n):
    return bytearray((n + 7) // 8)

def make(size, wide=args.wide):
    return array('Q' if wide else 'I', [0]) * size

n = args.rows
read_lo = 100_000
station_lo = 10
station_size = 1_024
depot_lo = 10_000_000 + (1 << 32 if args.wide else 0)
depot_width = n + 24_079
stations = make(station_size, True)
station_bits = bitmap(station_size)
groups = {1: [11], 2: list(range(100, 612)), 3: [42], 4: [43]}
for group, keys in groups.items():
    for key in keys:
        stations[key - station_lo] = group
        place(station_bits, key - station_lo)
stations[0] = stations[-1] = 9
place(station_bits, 0)
place(station_bits, station_size - 1)
write_column(':station/band', 'l', station_lo, stations, station_bits,
             2 + sum(map(len, groups.values())))

depots = make(depot_width, True)
depot_bits = bitmap(depot_width)
depot_keys = [i * (depot_width - 1) // 7 for i in range(8)]
for key in depot_keys:
    depots[key] = 1
    place(depot_bits, key)
write_column(':depot/enabled', 'l', depot_lo, depots, depot_bits, len(depot_keys))
del depots, depot_bits
anchors, targets, measures = make(n), make(n), make(n, True)
anchor_bits, target_bits, measure_bits = (bitmap(n) for _ in range(3))
present_anchor = present_target = present_measure = 0
minima = {}
found = {}
unique_depots = {}
for row in range(n):
    tile = row // 65_536
    variant = rng.randrange(256)
    if ((tile + args.seed) % 16 == 8 and variant < 225) or variant == 3:
        key, group = 11, 1
    elif variant < args.dense_limit:
        key, group = 100 + rng.randrange(512), 2
    elif variant == 113 and row % 193 == 1:
        key, group = 42, 3
    else:
        key, group = 9000 + variant, 9
    depot = depot_lo + depot_keys[rng.randrange(len(depot_keys))]
    weight = rng.randrange(1, 2_000_000) if group == 3 else rng.randrange(2_000_000)
    anchor_present = row % 13 != 4
    target_present = row % 19 != 8
    measure_present = row % 23 != 2
    if anchor_present:
        place(anchor_bits, row)
        anchors[row] = key
        present_anchor += 1
    if target_present:
        place(target_bits, row)
        targets[row] = depot
        present_target += 1
    if measure_present:
        place(measure_bits, row)
        measures[row] = weight
        present_measure += 1
    if anchor_present and target_present and measure_present and group in groups:
        data = (read_lo + row, weight, depot, key)
        minima[group] = tuple(map(min, zip(minima.get(group, data), data)))
        found[group] = found.get(group, 0) + 1
        unique_depots.setdefault(group, set()).add(depot)
assert minima[3]
write_column(':reading/station', 'r', read_lo, anchors, anchor_bits, present_anchor)
write_column(':reading/depot', 'r', read_lo, targets, target_bits, present_target)
write_column(':reading/weight', 'l', read_lo, measures, measure_bits, present_measure)
(out / 'strings.bin').touch()
(out / 'catalog.tsv').write_text(f'DTLV-JOLT-BULK-MIXED-LE-V2\t{facts}\n' +
    ''.join('\t'.join(map(str, entry)) + '\n' for entry in entries))
forms = []
for band, label in [(1, 'skewed'), (2, 'dense'), (3, 'sparse'), (4, 'missing')]:
    clauses = [f'[?s :station/band {band}]', '[?reading :reading/station ?s]',
               '[?reading :reading/depot ?depot]', '[?reading :reading/weight ?weight]',
               '[?depot :depot/enabled 1]']
    for order in (clauses, list(reversed(clauses))):
        form = '[:find (min ?reading) (min ?weight) (min ?depot) (min ?s) :where ' + ' '.join(order) + ']'
        expected = '[[' + ' '.join(map(str, minima[band])) + ']]' if band in minima else '[]'
        forms.append(f'["{label}-{len(forms)}" {form} {expected}]')
(out / 'oracle.edn').write_text('[' + '\n'.join(forms) + ']\n')

sparse = ("[?s :station/band 3] [?reading :reading/station ?s] "
          "[?reading :reading/depot ?depot] [?reading :reading/weight ?weight] "
          "[?depot :depot/enabled 1]")
(out / "multiplicity.edn").write_text(
    f'[[[:find (count ?depot) :with ?reading :where {sparse}] [[{found[3]}]]]\n'
    f' [[:find (count-distinct ?depot) :where {sparse}] [[{len(unique_depots[3])}]]]]\n')
