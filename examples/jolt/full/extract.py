#!/usr/bin/env python3
"""Export the 21 upstream JOB CSV tables as an atomic typed EAV snapshot."""
import argparse
import csv
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile

from oracle import REPO, classpath_for, java_command

EXAMPLE = Path(__file__).resolve().parents[1]

# One row per original table, in the upstream tables vector order. All IDs are 1;
# the actual upstream mapping functions supply each table's disjoint eid base.
TINY_ROWS = {
    "comp-cast-type": ["1", "cast"],
    "company-type": ["1", "production companies"],
    "kind-type": ["1", "movie"],
    "link-type": ["1", "sequel"],
    "role-type": ["1", "writer"],
    "info-type": ["1", "rating"],
    "movie-link": ["1", "1", "2", "1"],
    "aka-name": ["1", "1", "Alias", "idx", "CF", "NF", "SF"],
    "aka-title": ["1", "1", "Alt", "idx", "1", "1999", "PH", "2", "3", "4", "note"],
    "company-name": ["1", "Acme", "[us]", "123", "NF", "SF"],
    "complete-cast": ["1", "1", "1", "1"],
    "keyword": ["1", "actor", "ACTR"],
    "char-name": ["1", "Char", "idx", "456", "CNF", "CSF"],
    "movie-companies": ["1", "1", "1", "1", "A, note"],
    "movie-info": ["1", "1", "1", "Bio", "note"],
    "movie-info-idx": ["1", "1", "1", "9.0", "rank"],
    "movie-keyword": ["1", "1", "1"],
    "name": ["1", "Person", "idx", "789", "m", "CF", "NF", "SF"],
    "person-info": ["1", "1", "1", "Bio", "note"],
    "title": ["1", "Movie", "idx", "1", "2000", "321", "PH", "2", "3", "4", "1999-2001"],
    "cast-info": ["1", "1", "1", "1", "(writer)", "4", "1"],
}

# Independent expected EAV tuples from the public benchmark's field mappings.
TINY_FACTS = [
    (1, ":comp-cast-type/kind", "s", "cast"),
    (11, ":company-type/kind", "s", "production companies"),
    (21, ":kind-type/kind", "s", "movie"),
    (31, ":link-type/link", "s", "sequel"),
    (51, ":role-type/role", "s", "writer"),
    (1001, ":info-type/info", "s", "rating"),
    (100001, ":movie-link/movie", "r", 80000001),
    (100001, ":movie-link/linked-movie", "r", 80000002),
    (100001, ":movie-link/link-type", "r", 31),
    (1000001, ":aka-name/person", "r", 60000001),
    (1000001, ":aka-name/name", "s", "Alias"),
    (1000001, ":aka-name/imdb-index", "s", "idx"),
    (1000001, ":aka-name/name-pcode-cf", "s", "CF"),
    (1000001, ":aka-name/name-pcode-nf", "s", "NF"),
    (1000001, ":aka-name/surname-pcode", "s", "SF"),
    (2000001, ":aka-title/movie", "r", 80000001),
    (2000001, ":aka-title/title", "s", "Alt"),
    (2000001, ":aka-title/imdb-index", "s", "idx"),
    (2000001, ":aka-title/kind", "r", 21),
    (2000001, ":aka-title/production-year", "l", 1999),
    (2000001, ":aka-title/phonetic-code", "s", "PH"),
    (2000001, ":aka-title/episode-of", "r", 80000002),
    (2000001, ":aka-title/season-nr", "l", 3),
    (2000001, ":aka-title/episode-nr", "l", 4),
    (2000001, ":aka-title/note", "s", "note"),
    (3000001, ":company-name/name", "s", "Acme"),
    (3000001, ":company-name/country-code", "s", "[us]"),
    (3000001, ":company-name/imdb-id", "l", 123),
    (3000001, ":company-name/name-pcode-nf", "s", "NF"),
    (3000001, ":company-name/name-pcode-sf", "s", "SF"),
    (4000001, ":complete-cast/movie", "r", 80000001),
    (4000001, ":complete-cast/subject", "r", 1),
    (4000001, ":complete-cast/status", "r", 1),
    (5000001, ":keyword/keyword", "s", "actor"),
    (5000001, ":keyword/phonetic-code", "s", "ACTR"),
    (10000001, ":char-name/name", "s", "Char"),
    (10000001, ":char-name/imdb-index", "s", "idx"),
    (10000001, ":char-name/imdb-id", "l", 456),
    (10000001, ":char-name/name-pcode-nf", "s", "CNF"),
    (10000001, ":char-name/surname-pcode", "s", "CSF"),
    (20000001, ":movie-companies/movie", "r", 80000001),
    (20000001, ":movie-companies/company", "r", 3000001),
    (20000001, ":movie-companies/company-type", "r", 11),
    (20000001, ":movie-companies/note", "s", "A, note"),
    (30000001, ":movie-info/movie", "r", 80000001),
    (30000001, ":movie-info/info-type", "r", 1001),
    (30000001, ":movie-info/info", "s", "Bio"),
    (30000001, ":movie-info/note", "s", "note"),
    (45000001, ":movie-info-idx/movie", "r", 80000001),
    (45000001, ":movie-info-idx/info-type", "r", 1001),
    (45000001, ":movie-info-idx/info", "s", "9.0"),
    (45000001, ":movie-info-idx/note", "s", "rank"),
    (50000001, ":movie-keyword/movie", "r", 80000001),
    (50000001, ":movie-keyword/keyword", "r", 5000001),
    (60000001, ":name/name", "s", "Person"),
    (60000001, ":name/imdb-index", "s", "idx"),
    (60000001, ":name/imdb-id", "l", 789),
    (60000001, ":name/gender", "s", "m"),
    (60000001, ":name/name-pcode-cf", "s", "CF"),
    (60000001, ":name/name-pcode-nf", "s", "NF"),
    (60000001, ":name/surname-pcode", "s", "SF"),
    (70000001, ":person-info/person", "r", 60000001),
    (70000001, ":person-info/info-type", "r", 1001),
    (70000001, ":person-info/info", "s", "Bio"),
    (70000001, ":person-info/note", "s", "note"),
    (80000001, ":title/title", "s", "Movie"),
    (80000001, ":title/kind", "r", 21),
    (80000001, ":title/imdb-index", "s", "idx"),
    (80000001, ":title/production-year", "l", 2000),
    (80000001, ":title/imdb-id", "l", 321),
    (80000001, ":title/phonetic-code", "s", "PH"),
    (80000001, ":title/episode-of", "r", 80000002),
    (80000001, ":title/season-nr", "l", 3),
    (80000001, ":title/episode-nr", "l", 4),
    (80000001, ":title/series-years", "s", "1999-2001"),
    (100000001, ":cast-info/person", "r", 60000001),
    (100000001, ":cast-info/movie", "r", 80000001),
    (100000001, ":cast-info/role", "r", 51),
    (100000001, ":cast-info/person-role", "r", 10000001),
    (100000001, ":cast-info/note", "s", "(writer)"),
    (100000001, ":cast-info/nr-order", "l", 4),
]


def check(ok: bool, message: str) -> None:
    if not ok:
        raise RuntimeError(message)


def run_export(dataset: Path, output: Path, upstream: Path, jvm_cp: Path | None,
               repo: Path = REPO, heap: str = "1g") -> str:
    """Run upstream table mappings into a staging directory and publish atomically."""
    dataset = dataset.resolve()
    output = output.resolve()
    output.parent.mkdir(parents=True, exist_ok=True)
    check(not output.exists(), f"Refusing to replace existing output: {output}")
    stage = Path(tempfile.mkdtemp(prefix=f".{output.name}.loading-", dir=output.parent))
    classpath = classpath_for(upstream, repo, jvm_cp)
    form = (
        '(load-file "../../benchmarks/JOB-bench/src/datalevin_bench/core.clj")\n'
        '(load-file "full/extract.clj")\n'
        f'(job-extract/export! {json.dumps(str(dataset))} '
        f'{json.dumps(str(stage / "facts.bin"))} {json.dumps(str(stage / "schema.edn"))})\n'
    )
    try:
        result = subprocess.run([*java_command(classpath, heap=heap, processors=2),
                                 "clojure.main", "-e", form], cwd=EXAMPLE,
                                text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                timeout=900)
        print(result.stdout, end="")
        check(result.returncode == 0, "Upstream CSV extraction failed:\n" + result.stdout)
        check((stage / "facts.bin").is_file() and (stage / "schema.edn").is_file(),
              "Extractor did not create both staged outputs")
        os.rename(stage, output)
        return result.stdout
    except BaseException:
        shutil.rmtree(stage, ignore_errors=True)
        raise


def expected_wire(schema_lines: list[str]) -> bytes:
    fields = [line.split("\t") for line in schema_lines]
    ids = {name: index for index, (name, _) in enumerate(fields)}
    types = {name: tag for name, tag in fields}
    output = bytearray()
    for entity, attribute, expected_type, value in TINY_FACTS:
        check(types.get(attribute) == expected_type,
              f"Schema mismatch for {attribute}: {types.get(attribute)!r}")
        output.extend(struct.pack(">QB", entity, ids[attribute]))
        if expected_type == "s":
            encoded = value.encode("utf-8")
            output.extend(struct.pack(">I", len(encoded)))
            output.extend(encoded)
        else:
            output.extend(struct.pack(">q", value))
    return bytes(output)


def tiny_test(args) -> None:
    with tempfile.TemporaryDirectory(prefix="dtlv-job-extract-test-") as temp:
        root = Path(temp)
        dataset = root / "csv"
        dataset.mkdir()
        for table, row in TINY_ROWS.items():
            with (dataset / (table.replace("-", "_") + ".csv")).open(
                    "w", newline="", encoding="utf-8") as stream:
                csv.writer(stream, lineterminator="\n").writerow(row)
        output = root / "export"
        stdout = run_export(dataset, output, args.jvm_root, args.jvm_cp, heap="1g")
        reported_count = int(next(line.split()[1] for line in stdout.splitlines()
                                  if line.startswith("ATTRIBUTES ")))
        schema_tsv = root / "schema.tsv"
        form = (
            "(binding [*command-line-args* "
            f"[{json.dumps(str(output / 'schema.edn'))} {json.dumps(str(schema_tsv))}]] "
            '(load-file "full/schema.clj"))\n'
        )
        converted = subprocess.run([args.jolt, "repl"], input=form, cwd=EXAMPLE, text=True,
                                   stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=60)
        print(converted.stdout, end="")
        check(converted.returncode == 0 and schema_tsv.is_file(),
              "Jolt full/schema.clj did not accept the manifest")
        schema_lines = schema_tsv.read_text(encoding="utf-8").splitlines()
        attrs = [line.split("\t", 1)[0] for line in schema_lines]
        check(len(schema_lines) == reported_count and len(attrs) == len(set(attrs)),
              "Schema conversion lost or duplicated JOB attributes")
        check(attrs == sorted(attrs, key=lambda attr: tuple(attr[1:].split("/", 1))),
              "Manifest attributes are not in stable keyword order")
        check((output / "facts.bin").read_bytes() == expected_wire(schema_lines),
              "Canonical EAV bytes differ from independently encoded tiny rows")

        # Exercise the actual upstream table-ID range validator and publication guard.
        invalid = root / "invalid"
        shutil.copytree(dataset, invalid)
        row = TINY_ROWS["title"].copy()
        row[0] = "20000001"  # title IDs end at the cast-info base (100,000,000).
        with (invalid / "title.csv").open("w", newline="", encoding="utf-8") as stream:
            csv.writer(stream, lineterminator="\n").writerow(row)
        rejected_output = root / "rejected"
        try:
            run_export(invalid, rejected_output, args.jvm_root, args.jvm_cp, heap="1g")
        except RuntimeError as error:
            check("Primary key outside JOB entity ID range for title" in str(error),
                  "Out-of-range ID was rejected for the wrong reason")
        else:
            raise RuntimeError("Upstream JOB ID-range validator accepted an out-of-range title ID")
        check(not rejected_output.exists() and not list(root.glob(".rejected.loading-*")),
              "Rejected extraction published output or left a stage directory")
        print("TINY-EXTRACT-PASSED", len(TINY_ROWS), "tables", len(TINY_FACTS),
              "facts", reported_count, "schema attributes")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("dataset", type=Path, nargs="?")
    parser.add_argument("output", type=Path, nargs="?")
    parser.add_argument("--jvm-root", type=Path, default=REPO,
                        help="fresh upstream checkout containing JOB benchmark and dependencies")
    parser.add_argument("--jvm-cp", type=Path, help="saved output from clojure -Spath -M:dev")
    parser.add_argument("--jolt", default=os.environ.get("JOLT", "jolt"))
    parser.add_argument("--self-test", action="store_true",
                        help="exercise 21 one-row CSVs and Jolt schema conversion")
    args = parser.parse_args()
    if args.self_test:
        tiny_test(args)
        return
    if args.dataset is None or args.output is None:
        parser.error("dataset and output are required unless --self-test is set")
    stdout = run_export(args.dataset, args.output, args.jvm_root, args.jvm_cp)
    print("EXTRACTION-PUBLISHED", args.output.resolve())
    print(stdout, end="")


if __name__ == "__main__":
    main()
