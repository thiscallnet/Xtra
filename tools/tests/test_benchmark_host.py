import io
import json
from functools import cache
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import benchmark_host as host


class BenchmarkHostTest(unittest.TestCase):
    def measure(self, samples, *, isolate=False, status=7, max_cpu=75):
        stream = io.StringIO()
        with patch.object(host.time, "sleep"), patch.object(host.psutil, "cpu_percent"), \
                patch.object(host, "sample", side_effect=([{}] if isolate else []) + [
                    point if isinstance(point, dict) else
                    dict(cpu_percent=point[0], available_mib=point[1], processes={}, worker_cores=0)
                    for point in samples
                ]), patch.object(host.subprocess, "Popen") as launch:
            child = launch.return_value.__enter__.return_value
            child.wait.side_effect = [host.subprocess.TimeoutExpired("test", 1), status]
            result = host.measure(["test"], stream, 5, max_cpu, 4096, isolate=isolate)
        events = [json.loads(line) for line in stream.getvalue().splitlines()]
        self.assertEqual(events[-1]["classification"], result[1])
        return result, launch.call_count, events

    def isolated(self, samples, status=0):
        with tempfile.TemporaryDirectory() as root, patch.object(host.tempfile, "gettempdir", return_value=root):
            return self.measure(samples, isolate=True, status=status)

    def test_isolation_filters_compilers_and_busy_workers_on_a_quiet_host(self):
        idle = dict(cpu_percent=20, available_mib=8192, processes={"java": 1}, worker_cores=0.1)
        for busy in [dict(idle, processes={"rustc": 1}), dict(idle, worker_cores=1.0)]:
            self.assertEqual(((75, "deferred"), 0), self.isolated([busy] * 5)[:2])
            self.assertEqual(((75, "contended"), 1), self.isolated([idle] * 4 + [busy])[:2])
        self.assertEqual(((0, "within-limits"), 1), self.isolated([idle] * 5)[:2])

    def test_worker_cpu_uses_deltas_and_ignores_recycled_pids(self):
        worker = Mock(pid=13, info={"name": "Java.EXE"})
        worker.create_time.side_effect = [1, 1, 2]
        worker.cpu_times.side_effect = [Mock(user=n, system=1) for n in (1, 4, 9)]
        previous = {}
        with patch.object(host.psutil, "process_iter", return_value=[worker]), \
                patch.object(host.time, "monotonic", side_effect=[1, 1, 3, 3, 4, 4]), \
                patch.object(host.psutil, "cpu_percent"), \
                patch.object(host.psutil, "virtual_memory", return_value=Mock(available=0)):
            self.assertEqual([0, 1.5, 0], [host.sample(0, previous)["worker_cores"] for _ in range(3)])

    def test_isolation_refreshes_cached_process_when_a_compiler_reuses_a_pid(self):
        # Model a process iterator that keeps the name and creation time until eviction.
        @cache
        def lookup(pid):
            return Mock(pid=pid, info={"name": name}, create_time=Mock(return_value=created),
                        cpu_times=Mock(return_value=Mock(user=1, system=0)))

        def processes(attrs):
            return [lookup(13)]

        processes.cache_clear = lookup.cache_clear
        previous = {}
        with patch.object(host.psutil, "process_iter", processes):
            name, created = "java.exe", 1
            host.sample(0, previous)
            self.assertIn((13, 1), previous)
            name, created = "rustc.exe", 2
            self.assertEqual({"rustc": 1}, host.sample(0, previous)["processes"])
            self.assertEqual({}, previous)

    def test_isolation_requires_headroom_only_before_launch(self):
        quiet = (40, 4096)
        result, count, events = self.isolated([quiet, (41, 4096)] + [quiet] * 3 + [(75, 4096)] * 2)
        self.assertEqual(((0, "within-limits"), 1), (result, count))
        self.assertEqual(5, sum(e["phase"] == "before" for e in events))
        self.assertEqual(((75, "deferred"), 0), self.isolated([(41, 4096)] * 5)[:2])

    def test_custom_cpu_limit_still_applies_and_normal_mode_is_independent(self):
        with tempfile.TemporaryDirectory() as root, patch.object(host.tempfile, "gettempdir", return_value=root):
            with host.benchmark_slot() as acquired:
                self.assertTrue(acquired)
                result, count, _ = self.measure([(50, 8192)] * 4 + [(85, 8192)], status=0)
                self.assertEqual(((0, "contended"), 1), (result, count))
            result, count, _ = self.measure([(31, 8192)] * 5, isolate=True, max_cpu=30)
            self.assertEqual(((75, "deferred"), 0), (result, count))

    def test_isolation_rejects_spikes_but_preserves_child_errors(self):
        quiet = (20, 8192)
        for tail in [[(76, 8192), quiet], [quiet, (20, 4095)]]:
            for status in (0, 7):
                result, count, events = self.isolated([quiet] * 3 + tail, status)
                self.assertEqual(((status or 75, "contended"), 1), (result, count))
                self.assertEqual(status, events[-1]["exit_code"])

    def test_slot_blocks_competitors_and_releases_after_exception(self):
        with tempfile.TemporaryDirectory() as root, patch.object(host.tempfile, "gettempdir", return_value=root):
            with self.assertRaises(RuntimeError):
                with host.benchmark_slot() as acquired:
                    self.assertTrue(acquired)
                    result, count, events = self.measure([], isolate=True)
                    self.assertEqual(((75, "deferred"), 0), (result, count))
                    self.assertEqual("benchmark-active", events[-1]["reason"])
                    raise RuntimeError("interrupted")
            with host.benchmark_slot() as acquired:
                self.assertTrue(acquired)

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
