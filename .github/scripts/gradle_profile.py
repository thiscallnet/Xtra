"""Run one CI Gradle invocation and report only allowlisted performance data."""

import os
from pathlib import Path
import re
import subprocess
import sys


def configuration_time(filename):
    # Read just the Summary table of this invocation's Gradle --profile report.
    try:
        with (Path("build/reports/profile") / filename).open(encoding="utf-8") as report:
            summary = report.read(8192)
    except (OSError, UnicodeError):
        return "unknown"
    match = re.search(
        r'<td>Configuring Projects</td>\s*<td class="numeric">((?:\d+[hm] )*\d+(?:\.\d+)?s)</td>',
        summary,
    )
    return match[1] if match else "unknown"


class Metrics:
    def __init__(self):
        self.configuration = "unknown"
        self.outcome = "unknown"
        self.duration = "unknown"
        self.tasks = "unknown"

    def observe(self, line):
        if line.startswith("Calculating task graph as no cached configuration"):
            self.configuration = "miss (no entry)"
        elif line.startswith("Calculating task graph as configuration cache cannot be reused because "):
            reason = line.split(" because ", 1)[1]
            kind = next((name for name in (
                "file", "directory", "Gradle property", "environment variable",
                "system property", "init script", "settings file", "build file",
            ) if reason.startswith(name + " ")), "other input")
            self.configuration = f"miss ({kind} changed)"
        elif line == "Reusing configuration cache.":
            self.configuration = "reused"
        elif match := re.fullmatch(r"Configuration cache entry (stored|reused|discarded)\.?", line):
            self.outcome = match[1]
        elif match := re.fullmatch(
            r"(\d+) actionable tasks?: ((?:\d+ (?:executed|from cache|up-to-date)(?:, |$))+)", line
        ):
            hits = re.search(r"(\d+) from cache", match[2])
            self.tasks = f"{hits[1] if hits else 0} of {match[1]} from cache"
        elif match := re.fullmatch(
            r"See the profiling report at: file:.*[/\\]profile[/\\](profile-[0-9-]+\.html)", line
        ):
            self.duration = configuration_time(match[1])

    def report(self):
        return (
            f"Gradle configuration cache: {self.configuration} (end state: {self.outcome}). "
            f"Configuring projects: {self.duration}. Task outputs: {self.tasks}."
        )


def run(command):
    metrics = Metrics()
    with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT) as child:
        for raw in child.stdout:
            sys.stdout.buffer.write(raw)
            sys.stdout.buffer.flush()
            metrics.observe(raw.decode("utf-8", errors="replace").strip())
        status = child.wait()

    # Each retry gets its own summary. Missing reports or a read-only summary
    # file must not invalidate a successful build or mask a failing one.
    print(metrics.report())
    if summary := os.environ.get("GITHUB_STEP_SUMMARY"):
        try:
            with open(summary, "a", encoding="utf-8") as output:
                print(metrics.report(), end="\n\n", file=output)
        except OSError:
            print("Gradle summary unavailable.")
    return status if status >= 0 else 128 - status


if __name__ == "__main__":
    sys.exit(run(["./gradlew", "--profile", *sys.argv[1:]]))
