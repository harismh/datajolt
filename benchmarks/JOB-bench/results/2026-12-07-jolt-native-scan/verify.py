"""Verify every measured answer and calculate suite throughput from raw REPL captures."""
import argparse
import csv
import gzip
import json
from pathlib import Path
from statistics import median
import subprocess

MODES = ("cpp", "jit", "linked")
DECODE = """(require '[cheshire.core :as j] '[clojure.edn :as e] '[clojure.string :as s])
(let [[oracle forms coverage & files] *command-line-args*
      read-map #(e/read-string (slurp %))
      lines #(mapv e/read-string (s/split-lines (slurp %)))
      answers (read-map oracle)
      forms (read-map forms)
      ids (mapv (fn [[id]] (subs (name id) 2)) forms)
      check (fn [rows] (assert (= ids (mapv :query rows)))
              (doseq [[row [id _]] (map vector rows forms)]
                (assert (= (:rows row) (get answers id)) (pr-str [id row]))))]
  (assert (= 113 (count answers) (count (set ids))))
  (let [cov (lines coverage)
        timings (mapv (fn [f] (let [rows (lines f)] (check rows)
                                 (mapv :elapsed-ns rows))) files)]
    (check cov)
    (print (j/generate-string {:ids ids :counters (mapv :counters cov) :timings timings}))))"""


def write_csv(path, rows):
    with path.open("w", newline="") as dest:
        writer = csv.DictWriter(dest, fieldnames=list(rows[0]), lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("captures", type=Path)
    parser.add_argument("coverage", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    root = args.captures
    args.output.mkdir(exist_ok=True)
    meta = json.loads((root / "protocol.json").read_text())
    order = [(0, mode) for mode in MODES] + [
        (i, mode) for i, series in enumerate(meta["orders"], 1) for mode in series]
    def prefix(i, m):
        return root / (("warm" if i == 0 else f"round-{i}") + "-" + m)
    driver = root / "driver-cpp"
    data = json.loads(subprocess.check_output(
        ["bb", "-e", DECODE, driver / "replayed-jvm.edn", driver / "replayed-queries.edn", args.coverage,
         *(prefix(i, m) / "fresh.ednl" for i, m in order)]))
    ids = data["ids"]
    touched = [c[0] > 0 for c in data["counters"]]
    records = []
    per_query = {mode: [] for mode in MODES}
    all_digests = set()
    for (i, mode), ns in zip(order, data["timings"], strict=True):
        proc = prefix(i, mode)
        result = json.loads((proc / "result.json").read_text())
        expected_commit = meta["cpp_commit" if mode == "cpp" else "region_commit"]
        assert result["commit"] == expected_commit and result["kernel_sha256"] == meta["kernel_sha256"][mode]
        all_digests.add((result["query_forms_sha256"], result["oracle_sha256"]))
        seconds = [x / 1e9 for x in ns]
        total = sum(ns) / 1e9
        assert len(ns) == 113 and min(ns) > 0 and abs(total - result["query_seconds"]["fresh"]) < 1e-7
        log = (proc / "console.log").read_text()
        assert "JOB-PASS-VERIFIED 113" in log and "error:" not in log.lower()
        if mode == "jit":
            assert "[:installed-reference-scan :jit" in log
        with gzip.open(proc / "process.memory.csv.gz", "rt") as src:
            samples = list(csv.DictReader(src))
        assert len(samples) == result["samples"] and len(samples) > 5
        peaks = {}
        for field in ("physical_footprint_bytes", "resident_bytes"):
            raw_peak = max(int(row[field]) for row in samples)
            assert raw_peak == result["peak"][field]
            peaks[field] = raw_peak / 2**20
        records.append(dict(round=i, mode=mode, query_s=total, wall_s=result["wall_seconds"],
                            covered_s=sum(v for v, active in zip(seconds, touched) if active),
                            untouched_s=sum(v for v, active in zip(seconds, touched) if not active),
                            footprint_MiB=peaks["physical_footprint_bytes"], rss_MiB=peaks["resident_bytes"]))
        if i:
            per_query[mode].append(seconds)
    assert len(all_digests) == 1
    queries = []
    for pos, (query, counts) in enumerate(zip(ids, data["counters"], strict=True)):
        blocks, lanes, present, matched, singleton = counts
        assert 0 <= matched <= present <= lanes <= 64 * blocks and 0 <= singleton <= blocks
        row = dict(query=query, blocks=blocks, row_positions=lanes, tested=present,
                   passed=matched, singleton_blocks=singleton)
        for mode in MODES:
            row[mode + "_ms"] = median(run[pos] for run in per_query[mode]) * 1000
        queries.append(row)
    stats = {}
    for mode in MODES:
        runs = [r for r in records if r["round"] and r["mode"] == mode]
        assert len(runs) == 6
        stats[mode] = {key: median(r[key] for r in runs)
                       for key in ("query_s", "covered_s", "untouched_s", "footprint_MiB", "rss_MiB", "wall_s")}
        stats[mode]["range_query_s"] = [min(r["query_s"] for r in runs), max(r["query_s"] for r in runs)]
    for mode in MODES:
        stats[mode]["throughput_vs_cpp"] = stats["cpp"]["query_s"] / stats[mode]["query_s"]
        stats[mode]["covered_throughput_vs_cpp"] = stats["cpp"]["covered_s"] / stats[mode]["covered_s"]
    summary = {**meta, "checked_queries_per_process": len(ids),
               "checked_processes_including_warmups": len(records), "covered_queries": sum(touched),
               "counters": dict(zip(("blocks", "row_positions", "tested", "passed", "singleton_blocks"),
                                    map(sum, zip(*data["counters"])))), "medians": stats}
    (args.output / "summary.json").write_text(json.dumps(summary, indent=2) + "\n")
    write_csv(args.output / "per-query.csv", queries)
    write_csv(args.output / "processes.csv", records)
    print(json.dumps(stats, indent=2))


if __name__ == "__main__":
    main()
