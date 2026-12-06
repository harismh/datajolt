"""Check every ordered URL returned by the two Datalevin search processes."""
import argparse
from collections import Counter
import hashlib
from itertools import zip_longest
import json
from pathlib import Path
import re


def sha(value):
    if not re.fullmatch(r"[0-9a-f]{40}", value):
        raise argparse.ArgumentTypeError("Use the full engine commit SHA")
    return value


def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def urls(line):
    # The public replay emits EDN vectors of quoted Wikipedia URLs.
    value = line.decode("utf-8").strip()
    if not (value.startswith("[") and value.endswith("]")):
        raise ValueError(f"Invalid result vector {value!r}")
    text = value[1:-1].strip()
    decoder = json.JSONDecoder()
    rows = []
    while text:
        url, end = decoder.raw_decode(text)
        if not isinstance(url, str):
            raise ValueError("Search returned a non-string URL")
        rows.append(url)
        text = text[end:].lstrip()
    if len(rows) > 10 or len(set(rows)) != len(rows):
        raise ValueError("Invalid top-ten result")
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jolt", type=Path, required=True)
    parser.add_argument("--jvm", type=Path, required=True)
    parser.add_argument("--jolt-sha", type=sha, required=True)
    parser.add_argument("--jvm-sha", type=sha, required=True)
    parser.add_argument("--queries", type=Path, required=True)
    parser.add_argument("--wiki", type=Path, required=True)
    args = parser.parse_args()
    counts = Counter()
    mismatches = []
    with args.queries.open("rb") as q, args.jolt.open("rb") as j, args.jvm.open("rb") as v:
        for i, (query, a, b) in enumerate(zip_longest(q, j, v), start=1):
            if query is None or a is None or b is None:
                raise ValueError(f"Different result and query file lengths at row {i}")
            rows, expected = urls(a), urls(b)
            counts["queries"] += 1
            if rows == expected:
                counts["ordered_matches"] += 1
            else:
                reason = "different_order" if set(rows) == set(expected) else "different_members"
                counts[reason] += 1
                if len(mismatches) < 10:
                    mismatches.append({
                        "row": i,
                        "query": query.decode("utf-8", errors="replace").strip(),
                        "jolt": rows,
                        "jvm": expected,
                    })
    receipt = {
        "jolt": {"commit": args.jolt_sha, "result_sha256": digest(args.jolt)},
        "jvm": {"commit": args.jvm_sha, "result_sha256": digest(args.jvm)},
        "wiki_sha256": digest(args.wiki),
        "query_sha256": digest(args.queries),
        **counts,
        "first_mismatches": mismatches,
    }
    print(json.dumps(receipt, indent=2))
    return 0 if counts["queries"] == counts["ordered_matches"] and counts["queries"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
