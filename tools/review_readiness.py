"""Read-only pre-push checklist. See docs/review-readiness.md."""
import argparse
import subprocess
from pathlib import Path


def git(*args):
    return subprocess.check_output(
        ["git", "--no-optional-locks", *args], text=True, errors="replace"
    ).strip()


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tested-head", help="full commit ID recorded before verification")
    parser.add_argument("--check", action="append", default=[], metavar="NAME=STATUS",
                        help="report a focused check as pass, fail or pending")
    parser.add_argument("--evidence", action="append", default=[], type=Path,
                        help="existing log, screenshot or recording")
    parser.add_argument("--pending", action="append", default=[], metavar="FIX",
                        help="known related work still outstanding")
    options = parser.parse_args(argv)
    head = git("rev-parse", "--verify", "HEAD")
    print("Review revision", head)
    changes = git("status", "--porcelain=v1", "--untracked-files=normal")
    gaps = []
    if changes:
        print(changes)
        gaps.append("Uncommitted changes present. Check which belong to this round.")
    if options.tested_head != head:
        gaps.append("Missing or stale tested revision.")
    if not options.check:
        gaps.append("No focused check reported.")
    for item in options.check:
        name, _, result = item.rpartition("=")
        if not name.strip() or result not in ("pass", "fail", "pending"):
            parser.error("--check expects NAME=pass, NAME=fail or NAME=pending")
        print("Reported check", name, result)
        if result != "pass":
            gaps.append(item)
    if not options.evidence:
        gaps.append("No evidence provided.")
    for path in options.evidence:
        if not path.is_file() or not path.stat().st_size:
            gaps.append(f"Missing or empty evidence file: {path}")
        else:
            print("Evidence present", path)
    for gap in gaps + options.pending:
        print("Outstanding:", gap)
    if not (gaps or options.pending):
        print("Checklist complete. Inspect the diff and evidence before pushing.")
        return 0
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
