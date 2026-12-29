# Shorten local Android iterations

Run the smallest useful check for the current edit, then verify the completed change.
The PowerShell helper returns a list of Gradle arguments. Run them from the repository root.

| Stage | When to use it | Work requested |
| --- | --- | --- |
| Compile | Early Kotlin feedback | Compile app Kotlin and prerequisites |
| Unit | Logic changes | Debug JVM tests, optionally by class or method |
| Device | Preparing a device run | Debug app and instrumentation APKs in one invocation |
| Verify | Final local build and JVM checks | All debug JVM tests plus both APKs |

```powershell
$tasks = .\tools\debug-tasks.ps1 -Stage Unit -Tests '*ChatAssetRepositoryTest'
.\gradlew.bat @tasks

$tasks = .\tools\debug-tasks.ps1 -Stage Verify
.\gradlew.bat @tasks
```

Only Unit accepts filters.

## Windows debug APKs

Run `.\tools\build-debug.ps1` for an x86_64 emulator. Use `-Abi arm64-v8a`
for ARM64 or `-Abi universal` to share one APK across architectures. Stick
with the same ABI between edits to reuse native and packaging outputs.
The helper only builds the APK. For an emulator install, `device-debug.ps1`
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
