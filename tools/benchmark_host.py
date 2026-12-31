"""Record host contention around one benchmark command. Requires psutil."""
import argparse
from collections import Counter
from contextlib import contextmanager, nullcontext
import errno
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time

import psutil


@contextmanager
def benchmark_slot():
    """Coordinate separate checkouts. Closing the handle releases the OS lock, even on exit."""
    path = Path(tempfile.gettempdir()) / "xtra-benchmark.lock"
    with path.open("a+b") as lock:
        lock.seek(0)
        try:
            if os.name == "nt":
                import msvcrt
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as error:
            if error.errno not in (errno.EACCES, errno.EAGAIN):
                raise
            yield False
        else:
            yield True


COMPILERS = {"ninja", "clang", "clang++", "rustc", "cl", "gcc", "g++", "cc1", "cc1plus", "javac"}
WORKERS = {"java", "javaw", "gradle", "ffmpeg"}


def sample(start, previous=None):
    cpu = psutil.cpu_percent()
    memory = psutil.virtual_memory().available // 2**20
    # A JVM may be an idle daemon and a preview may have an encoder open.
    current = {}
    worker_cores = 0.0
    names = Counter()
    # psutil 6+ caches Process objects without checking for PID reuse.
    # Refresh before reading names as well as worker creation times.
    if previous is not None and hasattr(psutil.process_iter, "cache_clear"):
        psutil.process_iter.cache_clear()
    for process in psutil.process_iter(["name"]):
        name = (process.info["name"] or "").lower().removesuffix(".exe")
        if name in COMPILERS or name in WORKERS:
            names[name] += 1
            if previous is not None and name in WORKERS:
                try:
                    key = (process.pid, process.create_time())
                    times = process.cpu_times()
                except (psutil.NoSuchProcess, psutil.AccessDenied):
                    continue
                now = time.monotonic()
                used = times.user + times.system
                current[key] = now, used
                if key in previous:
                    then, last = previous[key]
                    # Avoid amplifying timer quantization on a short final sample.
                    worker_cores += max(0, used - last) / max(0.1, now - then)
        elif name.startswith("qemu-system-"):
            names["emulator"] += 1
    point = dict(seconds=round(time.monotonic() - start, 3), cpu_percent=cpu,
                 available_mib=memory, processes=dict(names))
    if previous is not None:
        previous.clear()
        previous.update(current)
        point["worker_cores"] = round(worker_cores, 3)
    return point


def measure(command, stream, wait_seconds, max_cpu, min_mib, *, isolate=False):
    slot = benchmark_slot() if isolate else nullcontext(True)
    with slot as acquired:
        if not acquired:
            print(json.dumps(dict(phase="result", classification="deferred",
                                  reason="benchmark-active")), file=stream, flush=True)
            return 75, "deferred"
        return _measure(command, stream, wait_seconds, max_cpu, min_mib, isolate)


def _measure(command, stream, wait_seconds, max_cpu, min_mib, isolate):
    # Reserve CPU headroom for the emulator before starting the workload.
    start_cpu = min(max_cpu, 40) if isolate else max_cpu

    def record(**fields):
        print(json.dumps(fields), file=stream, flush=True)

    previous = {} if isolate else None

    def busy(phase):
        point = sample(start, previous)
        limit = start_cpu if phase == "before" else max_cpu
        loaded = point["cpu_percent"] > limit or point["available_mib"] < min_mib
        if isolate:
            loaded |= bool(COMPILERS.intersection(point["processes"])) or point["worker_cores"] >= 1
        record(phase=phase, busy=loaded, **point)
        return loaded

    record(phase="limits", max_cpu=max_cpu, min_mib=min_mib, wait_seconds=wait_seconds,
           isolate=isolate, start_cpu=start_cpu)
    start = time.monotonic()
    if isolate:
        sample(start, previous)  # prime worker CPU counters before the first interval
    else:
        psutil.cpu_percent()  # discard the initial interval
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
    return (75 if isolate and loaded and status == 0 else status), classification


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--isolate", action="store_true",
                        help="Serialize benchmarks, require a quiet start and reject contended results.")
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
        status, classification = measure(
            command, stream, args.wait, args.max_cpu, args.min_mib, isolate=args.isolate
        )
    print("Host benchmark classification:", classification)
    return status


if __name__ == "__main__":
    raise SystemExit(main())
