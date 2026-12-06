#!/usr/bin/env python3
"""Sample each native process while keeping the real server PID attached to the runner."""
import argparse
import os
from pathlib import Path
import secrets
import subprocess
import time


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("jolt", type=Path)
    parser.add_argument("dlmdb", type=Path)
    parser.add_argument("runner", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("revision")
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir()
    launcher = output / "server-executable"
    launcher.write_text(
        '#!/bin/sh\nprintf "%s\\n" "$$" > "$RANGE_OUTPUT/server.pid"\n'
        'exec "$RANGE_EXEC" "$@"\n'
    )
    launcher.chmod(0o700)
    env = dict(os.environ, JOLT=str(launcher), RANGE_OUTPUT=str(output),
               RANGE_EXEC=str(args.jolt.resolve()),
               DATALEVIN_DLMDB_LIBRARY=str(args.dlmdb.resolve()),
               DATALEVIN_DEFAULT_PASSWORD=secrets.token_hex(16),
               DATALEVIN_JOLT_REVISION=args.revision)
    with (output / "native.log").open("w") as log, (output / "resources.tsv").open("w", buffering=1) as samples:
        proc = subprocess.Popen(
            ["/usr/bin/time", "-l", "/bin/sh", "-c",
             'printf "%s\\n" "$$" > "$RANGE_OUTPUT/client.pid"; exec "$RANGE_EXEC" "$@"',
             "jolt-client", "-M", str(args.runner.resolve()), str(output / "native.edn"), args.revision],
            env=env, stdout=log, stderr=subprocess.STDOUT)
        samples.write("elapsed_s\tclient_pid\tserver_pid\tclient_rss_kib\tserver_rss_kib\tclient_cpu\tserver_cpu\n")
        start = time.monotonic()
        while proc.poll() is None:
            pids = [(output / f"{role}.pid").read_text().strip()
                    if (output / f"{role}.pid").exists() else "" for role in ("client", "server")]
            if all(pids):
                ps = subprocess.run(["ps", "-o", "pid=,rss=,time=", "-p", ",".join(pids)],
                                    capture_output=True, text=True)
                stats = dict((fields[0], fields[1:]) for line in ps.stdout.splitlines()
                             if (fields := line.split()))
                client, server = [stats.get(pid, ["", ""]) for pid in pids]
                samples.write("\t".join([f"{time.monotonic()-start:.3f}", *pids, client[0],
                                         server[0], client[1], server[1]]) + "\n")
            time.sleep(1)
    return proc.wait()


if __name__ == "__main__":
    raise SystemExit(main())
