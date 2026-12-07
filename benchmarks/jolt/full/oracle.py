#!/usr/bin/env python3
"""Generate the original JOB forms and full-data JVM oracle in separate files."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

EXAMPLE = Path(__file__).resolve().parents[1]
REPO = EXAMPLE.parents[1]
JAVA_OPENS = [
    f"--add-opens=java.base/{module}=ALL-UNNAMED"
    for module in ["java.lang", "java.nio", "java.util", "sun.nio.ch"]
]


def benchmark_project(checkout: Path) -> Path:
    """Find the Jolt benchmark classpath in current or historical checkouts."""
    project = checkout / "benchmarks/jolt"
    return project if project.is_dir() else checkout / "examples/jolt"


def classpath_for(upstream: Path, repo: Path, jvm_cp: Path | None = None) -> str:
    """Build a JVM classpath with this checkout's src and upstream dependencies."""
    upstream = upstream.resolve()
    repo = repo.resolve()
    cp = (jvm_cp.read_text() if jvm_cp else subprocess.check_output(
        ["clojure", "-Spath", "-M:dev"], cwd=upstream, text=True))
    roots = [Path(entry) if Path(entry).is_absolute() else upstream / entry
             for entry in cp.strip().split(os.pathsep)]
    upstream_src = (upstream / "src").resolve()
    return os.pathsep.join(map(str, [repo / "src",
        *(entry for entry in roots if entry.resolve() != upstream_src)]))


def job_classpath(upstream: Path, repo: Path, jvm_cp: Path | None = None) -> str:
    """Resolve the JOB registry from the JVM checkout selected for this replay."""
    return os.pathsep.join([str(upstream.resolve() / "benchmarks/JOB-bench/src"),
                            classpath_for(upstream, repo, jvm_cp)])


def java_command(classpath: str, heap: str = "5g", processors: int = 4) -> list[str]:
    return ["java", f"-Xmx{heap}", f"-XX:ActiveProcessorCount={processors}",
            "--enable-native-access=ALL-UNNAMED", *JAVA_OPENS, "-cp", classpath]


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("db", type=Path)
    parser.add_argument("corpus", type=Path)
    parser.add_argument("oracle", type=Path)
    parser.add_argument("--jvm-root", type=Path, default=REPO)
    parser.add_argument("--jvm-cp", type=Path)
    args = parser.parse_args()
    upstream = args.jvm_root.resolve()
    if not (args.db / "data.mdb").is_file():
        parser.error("An existing populated JVM DLMDB database is required")
    database = args.db.resolve()
    targets = [args.corpus.resolve(), args.oracle.resolve()]
    if (targets[0] == targets[1] or any(path.exists() or database in path.parents
                                       or not path.parent.is_dir() for path in targets)):
        parser.error("Use two fresh output paths outside the database in existing directories")
    classpath = job_classpath(upstream, REPO, args.jvm_cp)
    with tempfile.TemporaryDirectory(prefix="job-jvm-oracle-") as tmp:
        sources = [Path(tmp) / name for name in ("queries.edn", "rows.edn")]
        result = subprocess.run([*java_command(classpath), "clojure.main", "full/oracle.clj",
                                 str(database), *map(str, sources)], cwd=EXAMPLE)
        if result.returncode:
            raise SystemExit(result.returncode)
        created = []
        try:
            for source, target in zip(sources, targets):
                with target.open("xb") as output:
                    created.append(target)
                    output.write(source.read_bytes())
        except BaseException:
            for path in created:
                path.unlink(missing_ok=True)
            raise



if __name__ == "__main__":
    main()
