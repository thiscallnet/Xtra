"""Save or inspect a local investigation handoff. See docs/investigation.md."""
import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import subprocess


def git(*args):
    return subprocess.check_output(["git", "--no-optional-locks", *args],
                                   encoding="utf-8", errors="replace").strip()


def timestamp(value):
    instant = datetime.fromisoformat(value)
    if instant.utcoffset() is None:
        raise ValueError("Include the time zone in the retry time.")
    return instant.astimezone(timezone.utc)


def working_changes():
    return git("status", "--porcelain=v1", "--untracked-files=all", "--ignore-submodules=none").splitlines()


def nonblank(value):
    if not isinstance(value, str) or not value.strip():
        raise ValueError("Expected a nonblank note.")
    return value


def digest(path):
    if not path.is_file() or not path.stat().st_size:
        return None
    result = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            result.update(chunk)
    return result.hexdigest()


def save(args):
    if args.file.resolve().is_relative_to(Path(git("rev-parse", "--show-toplevel")).resolve()):
        raise ValueError("Keep the checkpoint outside this checkout.")
    dirty = working_changes()
    paths = [path.resolve() for path in args.evidence]
    hashes = [digest(path) for path in paths]
    if None in hashes:
        raise ValueError("Missing or empty evidence.")
    snapshot = {
        "head": git("rev-parse", "HEAD"),
        "last_commit_files": git("show", "--format=", "--name-only", "HEAD").splitlines(),
        "uncommitted": dirty,
        "checks": args.check,
        "evidence": [str(path) for path in paths],
        "sha256": hashes,
        "open_question": args.question,
        "next_command": args.next_command,
        "retry_at": args.retry_at.isoformat() if args.retry_at else None,
    }
    with args.file.open("x", encoding="utf-8") as stream:
        json.dump(snapshot, stream, indent=2)
    return 0


def resume(path):
    snapshot = json.loads(path.read_text(encoding="utf-8"))
    print(json.dumps(snapshot, indent=2))
    if not isinstance(snapshot, dict):
        raise ValueError("Expected a checkpoint object.")
    for key in ("checks", "evidence", "sha256", "uncommitted", "last_commit_files"):
        values = snapshot[key]
        if not isinstance(values, list) or not all(isinstance(v, str) and v.strip() for v in values):
            raise ValueError(f"Invalid {key}.")
    for key in ("open_question", "next_command"):
        nonblank(snapshot[key])
    if not re.fullmatch(r"[a-f0-9]{40}(?:[a-f0-9]{24})?", snapshot["head"]):
        raise ValueError("Invalid commit ID.")
    if (len(snapshot["sha256"]) != len(snapshot["evidence"])
            or any(not re.fullmatch(r"[a-f0-9]{64}", digest_value) for digest_value in snapshot["sha256"])
            or any(not Path(p).is_absolute() for p in snapshot["evidence"])):
        raise ValueError("Invalid evidence metadata.")
    reset = snapshot["retry_at"]
    retry = None if reset is None else timestamp(reset)
    if (snapshot["head"] != git("rev-parse", "HEAD") or snapshot["uncommitted"]
            or working_changes()):
        print("Revision or working files changed or were dirty. Recheck before reuse.")
        return 1
    if (not snapshot["checks"] or not snapshot["evidence"]
            or [digest(Path(p)) for p in snapshot["evidence"]] != snapshot["sha256"]):
        print("Missing or changed evidence. Recheck before reuse.")
        return 1
    if retry is not None and retry > datetime.now(timezone.utc):
        print("Retry time has not arrived. Defer the limited request.")
        return 75
    print("Clean revision matches. Inspect the reported checks and evidence before reuse.")
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(dest="action", required=True)
    write = modes.add_parser("save")
    write.add_argument("file", type=Path)
    write.add_argument("--check", action="append", type=nonblank, default=[])
    write.add_argument("--evidence", action="append", type=Path, default=[])
    write.add_argument("--question", type=nonblank, required=True)
    write.add_argument("--next-command", type=nonblank, required=True)
    write.add_argument("--retry-at", type=timestamp, help="ISO timestamp with time zone")
    modes.add_parser("resume").add_argument("file", type=Path)
    args = parser.parse_args()
    try:
        return save(args) if args.action == "save" else resume(args.file)
    except (OSError, KeyError, TypeError, ValueError, subprocess.CalledProcessError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    raise SystemExit(main())
