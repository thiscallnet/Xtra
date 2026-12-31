# Shorten local Android iterations

Run the smallest useful check for the current edit, then verify the completed change.
On Windows, run the following commands from the repository root.

| Stage | When to use it | Work requested |
| --- | --- | --- |
| Apk (default) | Running the app | Debug app APK |
| Prime | Before editing a fresh worktree when you have time for setup | Debug app APK with locally generated app DEX |
| Compile | Early Kotlin feedback | Compile app Kotlin and prerequisites |
| Unit | Logic changes | Debug JVM tests, optionally by class or method |
| Device | Preparing a device run | Debug app and instrumentation APKs in one invocation |
| Verify | Final local build and JVM checks | All debug JVM tests plus both APKs |

```powershell
.\tools\build-debug.ps1 -Stage Compile
.\tools\build-debug.ps1 -Stage Unit -Tests '*ChatAssetRepositoryTest'
.\tools\build-debug.ps1 -Stage Device -Abi arm64-v8a
.\tools\build-debug.ps1 -Stage Verify
```

Only Unit accepts filters. To get just the task arguments for a custom Gradle
invocation, use `tools\debug-tasks.ps1` with the same stage and filters.

## Reuse across edits and worktrees

Leave daemon reuse enabled for routine builds. A compatible idle Gradle JVM
can serve another worktree. It exits after two idle minutes. Passing
`--no-daemon` can start a single-use JVM even with a configuration cache hit.

Keep the same Gradle user home to reuse downloaded dependencies and cached
task outputs. Each worktree needs its own project `.gradle` and build
directories. Avoid `clean` between edits and avoid sharing writable build
directories between checkouts.

If another checkout has already built the same revision and you plan to
edit Kotlin, try `-Stage Compile` on the unchanged worktree first. Look for
`:app:compileDebugKotlin FROM-CACHE` in the output. This can restore a
baseline for the next incremental compile. It still leaves DEX generation
and packaging for the first APK build. Skip this step if the base revision
is unlikely to be cached or you only need one build.

If you want the first edited APK quickly and can build while reading the
code, run `.\tools\build-debug.ps1 -Stage Prime` **once before editing** in
the fresh worktree. Then use the default build for each edit. Use the same
ABI throughout. Prime replaces the optional Compile step above.

Restoring DEX files from Gradle's cache leaves out local state used for
incremental dexing. Prime forces just `:app:dexBuilderDebug` to run locally
while allowing Kotlin and other tasks to use the cache. This moves the full
DEX pass into setup. Total build time can be similar or longer. Skip Prime
if you need the unchanged APK quickly or have already built local DEX.
Repeating Prime forces another full pass.

## Keep incremental DEX across Windows worktrees

For repeated APK builds across trusted, linked Git worktrees, run this from
each checkout with Python 3.12+ on PATH.

```powershell
.\tools\build-debug.ps1 -Persistent
```

The first build pays for a full local DEX pass. Subsequent builds reuse one
private project under `%LOCALAPPDATA%\XtraBuild`, even after the JVM exits.
`:app:dexBuilderDebug` and `:database:kspDebugKotlin` skip Gradle's build
cache to retain incremental DEX state and generate Room exports locally.
Both can stay up-to-date between edits. Keep the same ABI for best results.
For a single build or repeated edits in just one checkout the normal helper
avoids copying files and may be faster.

The helper mirrors the current five modules (including untracked sources),
Gradle wrapper, build scripts, properties including `local.properties`, and
its init script. It compares file contents and retains the mirror's own
generated outputs. Use a normal build for linked inputs, new modules,
custom relative dependencies or changes to the build layout. The mirror
is a local copy of those inputs, so use it only on a trusted machine.

Until a worktree has a persistent APK, its initial scan overlaps up to four
file reads before Gradle starts. Subsequent builds, the mirror scan and the
final source check read files serially. Every scan still compares file
contents. Use `-MaxWorkers 1` to keep all reads serial.

Only the Apk stage supports this option. After a successful build and input
recheck, use `build\persistent\app-debug.apk` in the calling worktree.
A failed build leaves any previous APK in place. For a clean checkout and
an emulator, use the same mode for building, installation and verification.

```powershell
$expectedHead = (git rev-parse HEAD).Trim()
.\tools\device-debug.ps1 -Persistent -Serial emulator-5554 -ExpectedHead $expectedHead -MaxWorkers 2
```

Replace the example serial with your emulator's serial. This builds the app
APK for that emulator, skips transfer when the installed hash matches, and
passes the exact APK path to the verifier. The device helper defaults to
one worker. For standalone checks of a persistent build, also pass
`-ApkPath build\persistent\app-debug.apk` to `verify-xtra-debug-target.ps1`.

To default both helpers to persistent APKs in T3 Code threads for this
repository and its linked worktrees, run `git config --local xtra.t3PersistentDebug true`.
The default applies only when `T3CODE_THREAD_ID` is set. Use `-Worktree` for
an ordinary build or `git config --local --unset xtra.t3PersistentDebug` to
remove the default. Other stages, including Device for instrumentation,
are unchanged.

Use the ordinary build for Room schema changes. If Room writes a different
schema in the mirror, publication stops. Run `.\tools\build-debug.ps1 -Worktree`
to generate and review the exports in your worktree.

Only one caller can use the mirror at a time. If busy, retry later or build
normally. After an interruption, confirm the build has stopped before
removing the `busy` directory in the printed build directory. To reclaim
space, delete that repository's printed directory when idle.

## Windows debug APKs

Run `.\tools\build-debug.ps1` for an x86_64 emulator. Use `-Abi arm64-v8a`
for ARM64 or `-Abi universal` to share one APK across architectures. Stick
with the same ABI between edits to reuse native and packaging outputs.
The helper never installs an APK. For an emulator install, `device-debug.ps1`
selects the emulator ABI automatically and accepts `-Universal`.

If PowerShell disables local scripts by default, run
`powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\tools\build-debug.ps1`
to use RemoteSigned for just that process.

The build helper defaults to two workers and accepts `-MaxWorkers 1`.
It limits the short-lived Gradle client to C1 compilation unless you already
set a compiler mode. It restores the caller's environment on exit. The
daemon, Kotlin compiler and direct Gradle commands keep their usual settings.

## Verification

For resources include the localization check. For database changes run the affected migrations.
For a UI or player change, [verify the installed debug app](agent-runtime-verification.md)
and exercise the affected path. APK generation does not execute instrumentation tests.
Gradle remains responsible for task dependencies and up-to-date checks.
