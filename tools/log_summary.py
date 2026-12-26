"""Inspect a build, search, test or device log without dumping the entire file.

python tools/log_summary.py ../build.log --run ./gradlew :app:testDebugUnitTest
python tools/log_summary.py ../build.log --lines 120 150

--run creates a new raw file. Use a user-private directory outside the checkout.
On Windows the file inherits directory permissions. Masking common credentials
is best-effort. Review the summary before sharing.
"""
import argparse
import collections
import os
from pathlib import Path
import re
import subprocess
import sys

ERROR = re.compile(r"(?i)\b(error|failure|failed|fatal|exception)\b|^e: |caused by:|<failure")
SECRET = re.compile(
    r"(?i)authorization|bearer\s|cookie|password|passwd|secret|(?:api|private)[_-]?key"
    r"|token|client[_-]?id|oauth:|gh[pousr]_|github_pat_|https?://\S*[@?]"
)
ANSI = re.compile(r"\x1b\[[0-?]*[ -/]*[@-~]")


def summarize(path, lines=None):
    with path.open("rb") as raw:
        encoding = "utf-16" if raw.read(2) in (b"\xff\xfe", b"\xfe\xff") else "utf-8-sig"
    selected = {}
    tail = collections.deque(maxlen=8)
    total = errors = causes = 0
    private = False
    with path.open(encoding=encoding, errors="replace") as stream:
        for total, line in enumerate(stream, 1):
            line = ANSI.sub("", line).rstrip()
            private |= "-----BEGIN " in line and "PRIVATE KEY-----" in line
            hidden = private or SECRET.search(line)
            if "-----END " in line and "PRIVATE KEY-----" in line:
                private = False
            text = "[redacted]" if hidden else "".join(
                c if c.isprintable() else " " for c in line[:320]
            ) + ("..." if len(line) > 320 else "")
            if lines:
                if lines[0] <= total <= lines[1]:
                    selected[total] = text
                if total >= lines[1]:
                    break
                continue
            tail.append((total, text))
            if total <= 4:
                selected[total] = text
            if ERROR.search(line):
                errors += 1
                cause = "caused by:" in line.lower()
                if errors <= 12 or (cause and causes < 4):
                    selected[total] = text
                causes += int(cause)
    if not lines:
        selected.update(tail)
        print(f"{total} lines, {errors} failure markers, {total - len(selected)} omitted."
              " Use --lines FIRST LAST for context.")
    for number, line in sorted(selected.items()):
        print(f"{number}: {line}")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("log", type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--lines", nargs=2, type=int, metavar=("FIRST", "LAST"))
    mode.add_argument("--run", nargs=argparse.REMAINDER, metavar="COMMAND")
    args = parser.parse_args()
    if args.lines and (args.lines[0] < 1 or not 0 <= args.lines[1] - args.lines[0] < 100):
        parser.error("Choose 1 to 100 lines starting at line 1 or later.")
    result = 0
    if args.run is not None:
        if not args.run:
            parser.error("--run requires a command")
        if Path(__file__).resolve().parents[1] in args.log.resolve().parents:
            parser.error("Save raw logs outside the source tree.")
        fd = os.open(args.log, os.O_CREAT | os.O_EXCL | os.O_WRONLY | getattr(os, "O_BINARY", 0), 0o600)
        with os.fdopen(fd, "wb") as stream:
            result = subprocess.run(args.run, stdout=stream, stderr=subprocess.STDOUT).returncode
        print("Command exit code:", result)
    summarize(args.log, args.lines)
    return result


if __name__ == "__main__":
    # A redirected Windows console can have a narrower encoding than the log.
    sys.stdout.reconfigure(errors="backslashreplace")
    try:
        raise SystemExit(main())
    except OSError as error:
        print(f"Cannot capture or read log: {error}", file=sys.stderr)
        raise SystemExit(1)
