# Xtra performance diagnostics

These commands collect diagnostics without clearing app data or changing the logged-in account. Replace the package with the build being tested.

## Separate host contention from app timing

For emulator benchmarks, optionally run the existing workload through the host sampler
(Python 3.9+ with `psutil`). Supply a new file for each run. For example, to wrap a
local replay harness, run the following from the repository root.

```powershell
python tools/benchmark_host.py --out ../baseline-1.jsonl -- python ../replay.py
```

By default the command needs three consecutive one-second samples at or below 75% host
CPU and at least 4096 MiB available. Change the thresholds with `--max-cpu` and
`--min-mib`. After `--wait` samples (default 30), a busy host returns 75 without launching.
Once launched, the workload runs to completion and its exit code is preserved. Use only
successful runs whose final JSON line says `within-limits` for direct comparisons.
Keep `contended` samples separately. A missing result means the sample is incomplete.
Process counts include idle JVMs, and CPU includes the workload itself.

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
