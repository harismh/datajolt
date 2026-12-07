#!/usr/bin/env python3
"""Replay each distinct Datalevin cell in the upstream Write README on fresh databases."""
import argparse
from dataclasses import dataclass, replace
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile


HERE = Path(__file__).resolve().parent
REPO = HERE.parents[3]
JVM = "fc56446e29e0384e4ce5e373c29b6c524c263255"


@dataclass(frozen=True)
class Case:
    task: str
    batch: int = 1000
    threads: int = 1
    profile: str = ""
    kv_policy: str = ""
    mixed: bool = False

    @property
    def name(self):
        phase = "mixed" if self.mixed else "pure"
        policy = self.kv_policy or self.profile or "default"
        return f"{phase}-{self.task}-{policy}-b{self.batch}-t{self.threads}"


def published_cases():
    pure = []
    for batch in (1000, 100, 10, 1):
        for profile in ("strict", "relaxed"):
            pure.extend(Case("dl-sync-wal", batch, threads, profile) for threads in (2, 4))
        for api in ("kv", "dl"):
            for profile in ("strict", "", "relaxed"):
                for mode in ("sync", "async"):
                    task = f"{api}-{mode}" + ("-wal" if profile else "")
                    pure.append(Case(task, batch, profile=profile))
        pure.extend(Case("kv-sync", batch, kv_policy=policy)
                    for policy in ("nometasync", "nosync", "writemap-mapasync"))
    mixed = [replace(c, mixed=True) for c in pure if c.batch == 1000 and c.threads == 1
             and not c.kv_policy and (c.task.startswith("dl-") or c.profile == "strict")]
    return pure + mixed


def pin_source(root, revision):
    target = root / f"source-{revision}"
    if not target.exists():
        with tempfile.TemporaryDirectory(dir=root) as workspace:
            staging = Path(workspace)
            archive = staging / "source.tar"
            tree = staging / "tree"
            tree.mkdir()
            subprocess.run(["git", "archive", "--format=tar", "--output", str(archive), revision,
                            "src", "benchmarks/write-bench/src"], cwd=REPO, check=True)
            subprocess.run(["tar", "-xf", str(archive), "-C", str(tree)], check=True)
            tree.rename(target)
    return target


def database(directory):
    stores = list(directory.glob("*/data.mdb"))
    if len(stores) != 1:
        raise RuntimeError(f"Expected one closed store in {directory}, found {len(stores)}")
    return stores[0].parent


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--list", action="store_true")
    p.add_argument("--output", type=Path)
    p.add_argument("--jolt", type=Path)
    p.add_argument("--jolt-revision")
    p.add_argument("--jvm-root", type=Path)
    p.add_argument("--jvm-cp", type=Path)
    p.add_argument("--records", type=int, default=1_000_000)
    p.add_argument("--case", action="append", default=[], help="Run one named cell. Repeat as needed.")
    p.add_argument("--exclude", action="append", default=[], help="Omit a cell with independent evidence.")
    args = p.parse_args()
    cases = published_cases()
    if args.list:
        print("\n".join(c.name for c in cases))
        return
    if not all((args.output, args.jolt, args.jolt_revision, args.jvm_root, args.jvm_cp)):
        p.error("Provide --output, --jolt, --jolt-revision, --jvm-root and --jvm-cp")
    unknown = (set(args.case) | set(args.exclude)) - {c.name for c in cases}
    if unknown or args.records <= 0:
        p.error(f"Expected known cells and a positive record count. Unknown cells: {sorted(unknown)}")
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    revision = subprocess.check_output(["git", "rev-parse", "--verify", args.jolt_revision + "^{commit}"],
                                       cwd=REPO, text=True).strip()
    source = pin_source(output, revision)
    pins = {"jolt": revision, "jvm": JVM, "records": args.records, "seed": 42}
    manifest = output / "protocol.json"
    if manifest.exists() and json.loads(manifest.read_text()) != pins:
        p.error("Use an output directory with the same commits, record count and seed")
    manifest.write_text(json.dumps(pins, indent=2) + "\n")
    engine_dirs = {engine: f"{engine}-{pins[engine]}" for engine in ("jvm", "jolt")}
    parents = {replace(c, mixed=False) for c in cases if c.mixed}
    failures = []
    for c in cases:
        if c.name in args.exclude or (args.case and c.name not in args.case):
            continue
        result = output / c.name
        result.mkdir(exist_ok=True)
        if (result / "matched").exists():
            continue
        cmd = [sys.executable, str(HERE / "run.py"), "--jvm-root", str(args.jvm_root.resolve()),
               "--jvm-cp", str(args.jvm_cp.resolve()), "--jolt", str(args.jolt.resolve()),
               "--jolt-source", str(source), "--jolt-revision", revision, "--task", c.task,
               "--records", str(args.records), "--batch", str(c.batch), "--threads", str(c.threads)]
        if c.profile:
            cmd.extend(["--profile", c.profile])
        if c.kv_policy:
            cmd.extend(["--kv-policy", c.kv_policy])
        if c.mixed:
            cmd.extend(["--mixed", str(args.records)])
        print("RUN", c.name, flush=True)
        try:
            with tempfile.TemporaryDirectory(dir=result, prefix="attempt-") as scratch:
                active = Path(scratch)
                cmd.extend(["--output", str(active)])
                if c.mixed:
                    parent = output / replace(c, mixed=False).name
                    for engine, name in engine_dirs.items():
                        cmd.extend([f"--{engine}-image", str(parent / name / "image")])
                with (result / "comparison.log").open("w") as log:
                    for engine in (*engine_dirs, "compare"):
                        try:
                            subprocess.run([*cmd, "--engine", engine], stdout=log, stderr=subprocess.STDOUT,
                                           check=True)
                        finally:
                            if engine in engine_dirs:
                                name = engine_dirs[engine]
                                saved = result / name
                                saved.mkdir(exist_ok=True)
                                for filename in ("verified.edn", "results.edn", "process.log"):
                                    origin = active / name / filename
                                    if origin.exists():
                                        shutil.copyfile(origin, saved / filename)
                if c in parents:
                    for name in engine_dirs.values():
                        dest = result / name / "image"
                        if not dest.exists():
                            database(active / name).rename(dest)
                (result / "matched").write_text(c.name + "\n")
                print("PASS", c.name, flush=True)
        except (OSError, RuntimeError, subprocess.CalledProcessError) as exc:
            failures.append(c.name)
            print("FAIL", c.name, exc, flush=True)
    if failures:
        sys.exit("Failed cells: " + ", ".join(failures))


if __name__ == "__main__":
    main()
