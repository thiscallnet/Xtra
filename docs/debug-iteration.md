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
