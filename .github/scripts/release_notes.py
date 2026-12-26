"""Annotate GitHub's generated PR lines for Xtra without removing changelog entries."""

import json
import os
import re
import subprocess
import sys


MARKER = " <!-- xtra-internal -->"
INTERNAL_DIRS = (
    ".github/", "docs/", "tools/", "app/src/test/", "app/src/androidTest/",
    "app/src/debug/", "app/src/perf/",
)
INTERNAL_FILES = {".gitignore", ".gitattributes", "app/.gitignore", "app/lint-baseline.xml"}


def internal_path(path):
    return isinstance(path, str) and (
        path.startswith(INTERNAL_DIRS) or path in INTERNAL_FILES
        or ("/" not in path and path.endswith(".md"))
    )


def internal_only(pages):
    # GitHub caps this endpoint at 3,000 files. A capped diff may omit app code.
    if not isinstance(pages, list) or not pages or not all(isinstance(p, list) and p for p in pages):
        return False
    if sum(map(len, pages)) >= 3000:
        return False
    for page in pages:
        for change in page:
            if not isinstance(change, dict) or not internal_path(change.get("filename")):
                return False
            if change.get("status") not in {"added", "modified", "removed", "renamed"}:
                return False
            if change.get("status") == "renamed" or "previous_filename" in change:
                if not internal_path(change.get("previous_filename")):
                    return False
    return True


def pull_files(repo, number):
    return json.loads(subprocess.check_output([
        "gh", "api", "--paginate", "--slurp", f"repos/{repo}/pulls/{number}/files?per_page=100",
    ], timeout=20))


def annotate(body, repo, files=pull_files):
    # Append after the attribution so older clients strip the marker along with the URL.
    entry = re.compile(
        rf"^\* .+ by @\S+ in https://github\.com/{re.escape(repo)}/pull/([1-9][0-9]*)(?=\r?$)",
        re.MULTILINE | re.IGNORECASE,
    )

    def mark(match):
        line = match[0]
        # A packaging-only change can still ship a new feature, e.g. a smaller runtime.
        if line.lower().startswith(("* feat:", "* feature:")):
            return line
        try:
            if internal_only(files(repo, match[1])):
                return line + MARKER
        except (subprocess.SubprocessError, OSError, ValueError):
            print(f"Could not classify PR #{match[1]}, keeping it visible", file=sys.stderr)
        return line

    return entry.sub(mark, body)


if __name__ == "__main__":
    body = json.load(sys.stdin)["body"]
    if not isinstance(body, str) or not body.strip():
        sys.exit("No generated release body")
    sys.stdout.buffer.write(annotate(body, os.environ["GH_REPO"]).encode("utf-8"))
