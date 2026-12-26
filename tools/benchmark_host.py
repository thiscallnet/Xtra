"""Record host contention around one benchmark command. Requires psutil."""
import argparse
from collections import Counter
import json
from pathlib import Path
import subprocess
import time

import psutil


def sample(start):
    cpu = psutil.cpu_percent()
    memory = psutil.virtual_memory().available // 2**20
    # Process names are only hints. In particular a JVM may be an idle daemon.
    names = Counter()
    for process in psutil.process_iter(["name"]):
        name = (process.info["name"] or "").lower().removesuffix(".exe")
        if name in {"java", "javaw", "gradle", "ffmpeg", "ninja", "clang", "clang++"}:
            names[name] += 1
        elif name.startswith("qemu-system-"):
            names["emulator"] += 1
    return dict(seconds=round(time.monotonic() - start, 3), cpu_percent=cpu,
                available_mib=memory, processes=dict(names))


def measure(command, stream, wait_seconds, max_cpu, min_mib):
    def record(**fields):
        print(json.dumps(fields), file=stream, flush=True)

    def busy(phase):
        point = sample(start)
        loaded = point["cpu_percent"] > max_cpu or point["available_mib"] < min_mib
        record(phase=phase, busy=loaded, **point)
        return loaded

    record(phase="limits", max_cpu=max_cpu, min_mib=min_mib, wait_seconds=wait_seconds)
    psutil.cpu_percent()  # discard the initial interval
    start = time.monotonic()
    quiet = 0
    for _ in range(wait_seconds):
        time.sleep(1)
        quiet = 0 if busy("before") else quiet + 1
        if quiet == 3:
            break
    else:
        record(phase="result", classification="deferred")
        return 75, "deferred"

    started = time.monotonic()
    with subprocess.Popen(command) as child:
        loaded = False
        while True:
            try:
                status = child.wait(timeout=1)
            except subprocess.TimeoutExpired:
                loaded |= busy("during")
            else:
                elapsed = time.monotonic() - started
                loaded |= busy("end")
                break
    classification = "contended" if loaded else "within-limits"
    record(phase="result", classification=classification, exit_code=status,
           workload_seconds=round(elapsed, 3))
    return status, classification


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--wait", type=int, default=30, help="maximum preflight samples")
    parser.add_argument("--max-cpu", type=int, default=75)
    parser.add_argument("--min-mib", type=int, default=4096)
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    command = args.command[1:] if args.command[:1] == ["--"] else args.command
    if not command or args.wait < 3 or not 0 <= args.max_cpu <= 100 or args.min_mib < 0:
        parser.error("Provide a command, wait >= 3, CPU 0..100 and non-negative memory.")
    with args.out.open("x", encoding="utf-8") as stream:
        status, classification = measure(command, stream, args.wait, args.max_cpu, args.min_mib)
    print("Host benchmark classification:", classification)
    return status


if __name__ == "__main__":
    raise SystemExit(main())
