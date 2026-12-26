import io
import json
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import benchmark_host as host


class BenchmarkHostTest(unittest.TestCase):
    def measure(self, samples):
        stream = io.StringIO()
        with patch.object(host.time, "sleep"), patch.object(host.psutil, "cpu_percent"), \
                patch.object(host, "sample", side_effect=[
                    dict(cpu_percent=cpu, available_mib=memory) for cpu, memory in samples
                ]), patch.object(host.subprocess, "Popen") as launch:
            child = launch.return_value.__enter__.return_value
            child.wait.side_effect = [host.subprocess.TimeoutExpired("test", 1), 7]
            result = host.measure(["test"], stream, 5, 75, 4096)
        events = [json.loads(line) for line in stream.getvalue().splitlines()]
        self.assertEqual(events[-1]["classification"], result[1])
        return result, launch.call_count, events

    def test_defers_without_launch(self):
        for point in [(76, 8192), (25, 4095)]:
            result, count, _ = self.measure([point] * 5)
            self.assertEqual((result, count), ((75, "deferred"), 0))

    def test_quiet_streak_and_mid_run_spike(self):
        quiet = (75, 4096)
        result, count, events = self.measure([quiet, (95, 8192)] + [quiet] * 3 +
                                             [(77, 4096), quiet])
        self.assertEqual((result, count), ((7, "contended"), 1))
        self.assertEqual(sum(e["phase"] == "before" for e in events), 5)
        self.assertEqual(self.measure([quiet] * 5)[0], (7, "within-limits"))


if __name__ == "__main__":
    unittest.main()
