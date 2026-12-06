#!/usr/bin/env python3
"""Align two legal interleavings by worker request position."""
import collections
import itertools
import json
import sys


def request_id(line):
    return line.split(b" ", 6)[:6]


def worker_round(line):
    seed, workload, threads, phase, _, index = request_id(line)
    return seed, workload, threads, phase, int(index) // int(threads)


def canonical_order(lines):
    for _, group in itertools.groupby(lines, worker_round):
        yield from sorted(group, key=lambda line: int(request_id(line)[4]))


def compare(forward, reverse):
    changes = collections.Counter()
    first = {}
    for a, b in itertools.zip_longest(canonical_order(forward), canonical_order(reverse)):
        assert request_id(a) == request_id(b)
        if a != b:
            case = b" ".join(request_id(a)[:4]).decode()[1:]
            changes[case] += 1
            first.setdefault(case, {"forward": a.decode().strip(), "reverse": b.decode().strip()})
    return {"changed_requests": dict(sorted(changes.items())), "first_divergences": first}


with open(sys.argv[1], "rb") as forward, open(sys.argv[2], "rb") as reverse:
    result = compare(forward, reverse)
with open(sys.argv[3], "w") as receipt:
    json.dump(result, receipt, indent=2)
    receipt.write("\n")
print(result["changed_requests"])
