import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

TOOL = Path(__file__).resolve().parents[1] / "review_readiness.py"


class ReviewReadinessTest(unittest.TestCase):
    def test_revision_and_outstanding_work(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp) / "repo"
            subprocess.run(["git", "init", "-q", str(repo)], check=True)

            def git(*args):
                return subprocess.check_output(["git", *args], cwd=repo, text=True).strip()

            # An isolated, empty test commit without global hooks or signing.
            git("-c", "core.hooksPath=.", "-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                "commit", "--allow-empty", "--no-gpg-sign", "-m", "Test fixture")
            head = git("rev-parse", "HEAD")
            log = Path(tmp) / "result.log"

            def status(*args):
                return subprocess.run([sys.executable, TOOL, "--tested-head", head,
                                       "--check", "unit=pass", "--evidence", log, *args],
                                      cwd=repo, capture_output=True).returncode

            self.assertEqual(status(), 1)
            log.touch()
            self.assertEqual(status(), 1)
            log.write_text("ok")
            self.assertEqual(status(), 0)
            for args in [("--pending", "follow-up"), ("--tested-head", "0" * 40),
                         ("--check", "lint=fail"), ("--check", "device=pending")]:
                self.assertEqual(status(*args), 1)
            (repo / "change").touch()
            self.assertEqual(status(), 1)
            self.assertEqual(git("status", "--porcelain"), "?? change")
            self.assertEqual(git("rev-parse", "HEAD"), head)


if __name__ == "__main__":
    unittest.main()
