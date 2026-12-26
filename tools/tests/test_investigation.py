import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

TOOL = Path(__file__).resolve().parents[1] / "investigation.py"


class InvestigationTest(unittest.TestCase):
    def test_resume(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            repo = root / "repo"
            subprocess.run(["git", "init", "-q", repo], check=True)

            def commit():
                subprocess.run(["git", "-c", "core.hooksPath=.", "-c", "user.name=Test",
                                "-c", "user.email=test@example.invalid", "commit", "--allow-empty",
                                "--no-gpg-sign", "-qm", "Fixture"], cwd=repo, check=True)

            def check(status, *args):
                run = subprocess.run([sys.executable, TOOL, *args], cwd=repo, capture_output=True)
                self.assertEqual(run.returncode, status, run.stderr)

            commit()
            log = root / "test.log"
            log.write_text("ok")
            note = root / "note.json"
            args = ["--check", "unit passed", "--evidence", log, "--question", "next?",
                    "--next-command", "touch unwanted"]
            check(2, "save", repo / "unsafe", *args)
            check(2, "save", note, *args, "--question", "   ")
            check(0, "save", note, *args)
            check(2, "save", note, *args)
            check(0, "resume", note)
            later = root / "later.json"
            check(0, "save", later, *args, "--retry-at", "2999-01-01T00:00:00+00:00")
            check(75, "resume", later)
            self.assertFalse((repo / "unwanted").exists())
            subprocess.run(["git", "config", "--local", "status.showUntrackedFiles", "no"],
                           cwd=repo, check=True)
            change = repo / "change"
            change.touch()
            check(1, "resume", note)
            dirty = root / "dirty.json"
            check(0, "save", dirty, *args)
            change.unlink()
            check(1, "resume", dirty)
            log.write_text("no")
            check(1, "resume", note)
            log.write_text("")
            check(1, "resume", note)
            log.write_text("ok")
            commit()
            check(1, "resume", note)
            note.write_text("{}")
            check(2, "resume", note)


if __name__ == "__main__":
    unittest.main()
