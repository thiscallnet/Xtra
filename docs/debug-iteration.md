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

Only Unit accepts filters. For a manual app-only run use `:app:assembleDebug` directly.
For resources include the localization check. For database changes run the affected migrations.
For a UI or player change, [verify the installed debug app](agent-runtime-verification.md)
and exercise the affected path. APK generation does not execute instrumentation tests.
Gradle remains responsible for task dependencies and up-to-date checks.
