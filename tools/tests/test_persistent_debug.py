import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import persistent_debug as debug


@unittest.skipUnless(sys.version_info >= (3, 12), "Persistent builds need Python 3.12")
class PersistentDebugTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        self.slot = root / "slot"
        self.source = root / "checkout"
        self.input = self.source / "app/src/Example.kt"
        self.input.parent.mkdir(parents=True)
        self.input.write_bytes(b"first")
        self.output = self.source / "build/persistent/app-debug.apk"

    def run_build(self, gradle, workers=1):
        with patch.object(debug.subprocess, "run", side_effect=gradle):
            debug.build(self.source, self.slot, "arm64-v8a", workers)

    def test_parallel_snapshot_matches_serial(self):
        for i in range(19):
            self.input.with_name(f"File{i}.kt").write_bytes(bytes([i]))
        (self.source / "gradle.properties").write_bytes(b"custom=true")
        expected = debug.snapshot(self.source)
        self.assertEqual(len(expected), 21)
        self.assertEqual(debug.snapshot(self.source, readers=4), expected)

    def test_only_first_multi_worker_build_overlaps_reads(self):
        def assemble(cmd, cwd, check):
            self.assemble(cmd, cwd, check, workers=2)

        with patch.object(debug, "ThreadPoolExecutor", wraps=debug.ThreadPoolExecutor) as pool:
            self.run_build(assemble, workers=2)
            self.input.write_bytes(b"later")
            self.run_build(assemble, workers=2)
            pool.assert_called_once_with(max_workers=4)
        self.assertEqual(self.output.read_bytes(), b"later")

    def test_read_failure_stops_before_sync(self):
        self.run_build(self.assemble)
        self.output.unlink()
        self.input.write_bytes(b"later")
        with patch.object(debug, "read_files", side_effect=PermissionError("read failed")):
            with self.assertRaisesRegex(PermissionError, "read failed"):
                self.run_build(self.fail, workers=2)
        self.assertEqual((self.slot / "project/app/src/Example.kt").read_bytes(), b"first")
        self.assertFalse(self.output.exists())
        self.assertFalse((self.slot / "busy").exists())

    def assemble(self, cmd, cwd, check, workers=1):
        self.assertTrue(check)
        self.assertIn("-PxtraDebugAbi=arm64-v8a", cmd)
        self.assertIn(f"--max-workers={workers}", cmd)
        self.assertEqual(cwd, self.slot / "project")
        apk = cwd / debug.APK
        apk.parent.mkdir(parents=True, exist_ok=True)
        apk.write_bytes((cwd / "app/src/Example.kt").read_bytes())

    def test_switch_inputs_and_retain_generated_state(self):
        extra = self.input.with_name("Untracked.kt")
        extra.write_bytes(b"only here")
        generated = self.source / "app/build/other"
        generated.parent.mkdir()
        generated.write_bytes(b"local")
        self.run_build(self.assemble)
        mirror = self.slot / "project"
        self.assertFalse((mirror / "app/build/other").exists())
        self.assertTrue((mirror / "app/src/Untracked.kt").exists())
        state = mirror / "app/build/state"
        state.write_bytes(b"dex state")
        self.assertEqual(self.output.read_bytes(), b"first")
        timestamp = (mirror / "app/src/Example.kt").stat().st_mtime_ns
        extra.unlink()
        self.input.write_bytes(b"later")
        os.utime(self.input, ns=(timestamp, timestamp))
        self.run_build(self.assemble)
        self.assertEqual(self.output.read_bytes(), b"later")
        self.assertFalse((mirror / "app/src/Untracked.kt").exists())
        self.assertEqual(state.read_bytes(), b"dex state")
        self.assertEqual(generated.read_bytes(), b"local")

    def test_preserve_timestamps_and_remove_checkout_properties(self):
        properties = self.source / "local.properties"
        properties.write_bytes(b"sdk.dir=example")
        self.run_build(self.assemble)
        mirror = self.slot / "project"
        copied = mirror / "app/src/Example.kt"
        os.utime(copied, (1000000000, 1000000000))
        properties.unlink()
        self.run_build(self.assemble)
        self.assertEqual(copied.stat().st_mtime, 1000000000)
        self.assertFalse((mirror / "local.properties").exists())

    def test_refuse_concurrent_use(self):
        def concurrent(*args, **kwargs):
            with self.assertRaisesRegex(RuntimeError, "busy"):
                self.run_build(self.fail)
            self.assemble(*args, **kwargs)

        self.run_build(concurrent)

    def test_room_export_blocks_publication_even_on_retry(self):
        self.run_build(self.assemble)
        self.input.write_bytes(b"edited")
        schema = "app/schemas/Example/58.json"

        def export(cmd, cwd, check):
            self.assemble(cmd, cwd, check)
            path = cwd / schema
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(b"new schema")

        def fail_before_ksp(cmd, cwd, check):
            self.assertEqual(cmd[1:3], [":database:kspDebugKotlin", "--rerun"])
            self.assertFalse((cwd / schema).exists())
            raise subprocess.CalledProcessError(1, cmd)

        def retry(cmd, cwd, check):
            self.assertEqual(cmd[1:3], [":database:kspDebugKotlin", "--rerun"])
            export(cmd, cwd, check)

        with self.assertRaisesRegex(RuntimeError, "Room schema exports changed"):
            self.run_build(export)
        with self.assertRaises(subprocess.CalledProcessError):
            self.run_build(fail_before_ksp)
        with self.assertRaisesRegex(RuntimeError, "Room schema exports changed"):
            self.run_build(retry)
        self.assertFalse((self.source / schema).exists())
        self.assertEqual(self.output.read_bytes(), b"first")

        (self.source / schema).parent.mkdir(parents=True)
        (self.source / schema).write_bytes(b"new schema")
        self.run_build(retry)
        self.assertEqual(self.output.read_bytes(), b"edited")

        def normal(cmd, cwd, check):
            self.assertNotIn("--rerun", cmd)
            self.assemble(cmd, cwd, check)

        self.run_build(normal)

    def test_failed_or_changed_build_keeps_previous_apk(self):
        self.run_build(self.assemble)
        self.input.write_bytes(b"new")
        with self.assertRaises(subprocess.CalledProcessError):
            self.run_build(subprocess.CalledProcessError(1, "gradle"))

        def changing(*args, **kwargs):
            self.assemble(*args, **kwargs)
            self.input.unlink()

        with self.assertRaisesRegex(RuntimeError, "changed"):
            self.run_build(changing)
        self.assertEqual(self.output.read_bytes(), b"first")
        self.assertFalse((self.slot / "busy").exists())

    def test_refuse_unowned_mirror(self):
        (self.slot / "project").mkdir(parents=True)
        with self.assertRaises(FileExistsError):
            self.run_build(self.fail)

    def test_interruption_leaves_lock(self):
        with self.assertRaises(KeyboardInterrupt):
            self.run_build(KeyboardInterrupt())
        self.assertTrue((self.slot / "busy").is_dir())
