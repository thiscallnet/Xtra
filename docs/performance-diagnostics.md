# Xtra performance diagnostics

These commands collect diagnostics without clearing app data or changing the logged-in account. Replace the package with the build being tested.

## Separate host contention from app timing

For comparisons, run each workload through the host sampler in isolation mode
(Python 3.9+ with `psutil`). Build, install, verify the APK, and warm the device first.
Use a fresh JSONL path for every attempt. For a local replay harness, run

```powershell
python tools/benchmark_host.py --isolate --out ../baseline-1.jsonl -- python ../replay.py
```

- The sampler takes an exclusive OS lock shared by cooperating runs in the same temporary
  directory, including other checkouts. It returns 75 immediately if another isolated
  run holds the lock. The lock releases when the handle closes. Leave the file in place.
- It waits for three consecutive one-second samples at or below 40% host CPU (or
  `--max-cpu` if lower), with at least `--min-mib` available (default 4096).
  The lower starting limit reserves room for the emulator. If `--wait` samples
  (default 30) expire, it returns 75 without launching the command.
- Isolation treats a sampled compiler or Ninja process as busy, even on a many-core
  host. Java, Gradle and FFmpeg can stay open when idle, so the sampler checks their
  combined CPU time instead. Using at least one logical core marks the interval busy.
  Run the workload directly after building. These checks also count matching processes
  started by the benchmark.
- During the workload, CPU includes the benchmark itself. A sample above
  `--max-cpu` (default 75%) or below the memory floor marks the run `contended`.
  The child finishes normally. A successful but contended run returns 75.
  A nonzero child status takes precedence. The JSON result retains the child exit code.
- Without `--isolate`, the sampler uses the running CPU limit for preflight too,
  skips the lock, and preserves the child status even on contention.

Only compare successful runs ending in `within-limits`. Keep `deferred`, `contended`
and incomplete runs separate. Review the final record before retrying, since a
contended command has already run. The sampler never retries or stops other programs.
Unrelated jobs do not honor this lock. Short-lived or inaccessible workers and
spikes between samples may be missed. Keep builds, video encoding and
installed-APK hashing outside timed windows. For startup measurements, verify the
running process and installed hash after pausing.

Alternate baseline and candidate in A/B/B/A order with identical input, device, refresh
rate, playback quality and warm-up. Record the revision and APK identity alongside each
sample. Compare medians, spread and deferred runs. Capture video evidence in a separate
pass so encoding does not compete with the timed workload.

## Collect device diagnostics

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
$pkg = "com.github.andreyasadchy.xtra"
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
```

Start logcat and reset frame statistics before reproducing the issue:

```powershell
& $adb logcat -c
& $adb shell dumpsys gfxinfo $pkg reset
& $adb logcat -v threadtime | Tee-Object "xtra-logcat-$stamp.txt"
```

In another terminal, record a system trace, then reproduce the same navigation, fling, refresh, and chat actions while it runs:

```powershell
& $adb shell perfetto `
  -o /data/misc/perfetto-traces/xtra.perfetto-trace `
  -t 40s `
  sched freq idle am wm gfx view binder_driver input dalvik res memory
```

After the trace completes:

```powershell
& $adb pull /data/misc/perfetto-traces/xtra.perfetto-trace ".\xtra-$stamp.perfetto-trace"
& $adb shell dumpsys gfxinfo $pkg framestats | Out-File "xtra-gfxinfo-$stamp.txt"
& $adb shell dumpsys meminfo $pkg | Out-File "xtra-meminfo-$stamp.txt"
& $adb shell dumpsys activity | Out-File "xtra-activity-$stamp.txt"
& $adb shell dumpsys input | Out-File "xtra-input-$stamp.txt"
```

During a live freeze, capture the process ID and Java stacks without killing the app:

```powershell
$pid = (& $adb shell pidof $pkg).Trim()
& $adb shell kill -3 $pid
Start-Sleep -Seconds 1
& $adb shell kill -3 $pid
& $adb logcat -d -v threadtime | Out-File "xtra-freeze-threads-$stamp.txt"
& $adb shell top -H -p $pid -n 1 | Out-File "xtra-top-$stamp.txt"
```

If Android reports an actual ANR, collect the bug report before restarting the app:

```powershell
& $adb bugreport ".\xtra-bugreport-$stamp.zip"
```

The perf diagnostic APK is built with `assemblePerf`, uses the application ID suffix `.perf`, enables shell profiling, StrictMode logging, main-stall thresholds, and frame metrics. It is intended for a separate diagnostic install; do not install it over the normal logged-in package.
