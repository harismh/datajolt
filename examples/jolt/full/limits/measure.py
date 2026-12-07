#!/usr/bin/env python3
"""Measure a command, its descendants and their file cache in a fresh Linux cgroup."""
import argparse
import json
import os
from pathlib import Path
import pwd
import subprocess
import time


def counters(path):
    return {k: int(v) for k, v in (line.split() for line in path.read_text().splitlines())}


def io_counters(group):
    devices = {}
    for line in (group / "io.stat").read_text().splitlines():
        device, *values = line.split()
        devices[device] = {k: int(v) for k, v in (item.split("=") for item in values)}
    return devices


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gib", type=int, required=True)
    parser.add_argument("--directory", type=Path, required=True, help="new directory for metrics and the REPL log")
    parser.add_argument("--stdin", type=Path, required=True, help="forms to send to the REPL")
    parser.add_argument("--drop-guest-caches", action="store_true", help="sync and drop caches inside a dedicated guest")
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    command = args.command[1:] if args.command[:1] == ["--"] else args.command
    if not command or args.gib <= 0:
        parser.error("supply a positive memory limit and a command")
    parent = Path("/sys/fs/cgroup")
    if not {"memory", "io"}.issubset((parent / "cgroup.subtree_control").read_text().split()):
        parser.error("the guest must delegate cgroup v2 memory and io controllers at the root")
    args.directory.mkdir(parents=True, exist_ok=False)
    principal = pwd.getpwuid(int(os.environ.get("SUDO_UID", os.getuid())))
    os.chown(args.directory, principal.pw_uid, principal.pw_gid)
    group = parent / f"dtlv-job-{os.getpid()}"
    group.mkdir()
    limit = args.gib << 30
    try:
        (group / "memory.max").write_text(str(limit))
        (group / "memory.swap.max").write_text("0")
        (group / "memory.oom.group").write_text("1")
        actual = int((group / "memory.max").read_text())
        swap = int((group / "memory.swap.max").read_text())
        if (actual, swap) != (limit, 0):
            raise RuntimeError(f"unexpected memory/swap limits: {actual}, {swap}")
        if args.drop_guest_caches:
            os.sync()
            Path("/proc/sys/vm/drop_caches").write_text("3")

        def enter_group():
            # Join before exec or any query file access so page faults are charged here.
            (group / "cgroup.procs").write_text(str(os.getpid()))
            if os.geteuid() == 0 and principal.pw_uid != 0:
                os.initgroups(principal.pw_name, principal.pw_gid)
                os.setgid(principal.pw_gid)
                os.setuid(principal.pw_uid)

        maxima = {"anon": 0, "file": 0, "kernel": 0}
        start = time.monotonic()
        with args.stdin.open("rb") as forms, (args.directory / "repl.log").open("xb") as log:
            with subprocess.Popen(command, stdin=forms, stdout=log, stderr=log, preexec_fn=enter_group) as child:
                membership = Path(f"/proc/{child.pid}/cgroup").read_text().strip()
                if membership != f"0::/{group.name}":
                    child.kill()
                    raise RuntimeError(f"unexpected benchmark cgroup: {membership}")
                while child.poll() is None:
                    current = counters(group / "memory.stat")
                    for field in maxima:
                        maxima[field] = max(maxima[field], current[field])
                    time.sleep(0.20)
                status = child.returncode
        elapsed = time.monotonic() - start
        events = counters(group / "memory.events")
        report = {
            "limit_bytes": actual, "swap_max_bytes": swap,
            "guest_caches_dropped": args.drop_guest_caches, "cgroup": membership,
            "command": command, "wall_seconds": elapsed, "exit_status": status,
            "peak_bytes": int((group / "memory.peak").read_text()),
            "swap_peak_bytes": int((group / "memory.swap.peak").read_text()),
            "sampled_max_bytes": maxima, "events": events,
            "memory_stat": counters(group / "memory.stat"), "io_by_device": io_counters(group),
        }
        (args.directory / "metrics.json").write_text(json.dumps(report, indent=2) + "\n")
        print(json.dumps({k: report[k] for k in ("limit_bytes", "peak_bytes", "events", "wall_seconds", "exit_status")}))
        if status or events.get("oom_kill"):
            raise SystemExit(status if status > 0 else 1)
    finally:
        group.rmdir()


if __name__ == "__main__":
    main()
