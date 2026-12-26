import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from gradle_profile import Metrics


class GradleProfileTest(unittest.TestCase):
    def test_miss_and_reuse(self):
        m = Metrics()
        m.observe("Calculating task graph as no cached configuration is available for tasks: private")
        m.observe("48 actionable tasks: 1 executed, 5 from cache, 42 up-to-date")
        m.observe("Configuration cache entry stored.")
        self.assertIn("miss (no entry)", m.report())
        self.assertIn("end state: stored", m.report())
        self.assertIn("5 of 48 from cache", m.report())
        self.assertNotIn("private", m.report())

        m = Metrics()
        m.observe("Reusing configuration cache.")
        m.observe("1 actionable task: 1 executed")
        m.observe("Configuration cache entry reused.")
        self.assertIn("end state: reused", m.report())
        self.assertIn("0 of 1 from cache", m.report())

    def test_no_raw_reasons_or_malformed_counts(self):
        for reason in ("environment variable 'PRIVATE'", "file 'PRIVATE'", "PRIVATE"):
            m = Metrics()
            m.observe("Calculating task graph as configuration cache cannot be reused because " + reason)
            m.observe("2 actionable tasks: 1 from cache, PRIVATE")
            m.observe("See the profiling report at: file:///private/profile/profile-000.html")
            self.assertIn("miss", m.report())
            self.assertIn("Configuring projects: unknown", m.report())
            self.assertIn("Task outputs: unknown", m.report())
            self.assertNotIn("PRIVATE", m.report())

    def test_command_output_profile_and_status(self):
        script = Path(__file__).resolve().with_name("gradle_profile.py")
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work) / "build/reports/profile"
            folder.mkdir(parents=True)
            profile = folder / "profile-2026-01-01-00-00-00.html"
            profile.write_text('<td>Configuring Projects</td>\n<td class="numeric">0.147s</td>')
            summary = Path(work) / "summary"
            command = (
                "import sys; sys.path.insert(0,sys.argv[1]); import gradle_profile; "
                "sys.exit(gradle_profile.run(sys.argv[2:]))"
            )
            for status, target in ((7, summary), (0, folder)):
                result = subprocess.run(
                    [sys.executable, "-c", command, str(script.parent), sys.executable, "-c",
                     f"import sys; print('See the profiling report at: {profile.as_uri()}'); "
                     f"print('diagnostic', file=sys.stderr); sys.exit({status})"],
                    env={**os.environ, "GITHUB_STEP_SUMMARY": str(target), "PYTHONDONTWRITEBYTECODE": "1"},
                    cwd=work, capture_output=True, text=True,
                )
                self.assertEqual(status, result.returncode, result.stderr)
                self.assertIn("diagnostic", result.stdout)
                self.assertIn("Configuring projects: 0.147s", result.stdout)
            self.assertNotIn("diagnostic", summary.read_text())
            self.assertIn("0.147s", summary.read_text())


if __name__ == "__main__":
    unittest.main()
