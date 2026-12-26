import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

TOOL = Path(__file__).resolve().parents[1] / "log_summary.py"


class LogSummaryTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.log = Path(tmp.name) / "build.log"

    def invoke(self, *args):
        return subprocess.run([sys.executable, TOOL, self.log, *args], capture_output=True, text=True)

    def test_bounded_summary_and_page(self):
        self.log.write_text("error\n" * 100 + "Caused by: root\n" + "x" * 50000 +
                            "\nAuthorization: private-value\n" + "tail\n" * 50, encoding="utf-16")
        result = self.invoke()
        self.assertEqual(result.returncode, 0)
        self.assertIn("101: Caused by: root", result.stdout)
        self.assertIn("153: tail", result.stdout)
        self.assertLess(len(result.stdout), 2000)
        page = self.invoke("--lines", "102", "103").stdout
        self.assertIn("...", page)
        self.assertIn("103: [redacted]", page)
        self.assertNotIn("private-value", page)
        self.assertNotEqual(self.invoke("--lines", "2", "102").returncode, 0)

    def test_private_block_across_pages(self):
        self.log.write_text("-----BEGIN PRIVATE KEY-----\nvalue\n-----END PRIVATE KEY-----\n")
        self.assertEqual(self.invoke("--lines", "2", "2").stdout.strip(), "2: [redacted]")

    def test_raw_log_and_status(self):
        result = self.invoke("--run", sys.executable, "-c", "print('token=private-value'); exit(7)")
        self.assertEqual(result.returncode, 7)
        self.assertNotIn("private-value", result.stdout)
        self.assertNotEqual(self.invoke("--run", sys.executable, "--version").returncode, 0)
        self.assertIn("private-value", self.log.read_text())

    def test_restricted_stdout_preserves_child_status(self):
        result = subprocess.run(
            [sys.executable, TOOL, self.log, "--run", sys.executable, "-c",
             "import sys; sys.stdout.buffer.write(bytes.fromhex('e29883')); sys.exit(7)"],
            env={**os.environ, "PYTHONIOENCODING": "ascii:strict"}, capture_output=True,
        )
        self.assertEqual(result.returncode, 7)
        self.assertIn(br"1: \u2603", result.stdout)
        self.assertEqual(self.log.read_bytes(), bytes.fromhex("e29883"))


if __name__ == "__main__":
    unittest.main()
