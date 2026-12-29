<#
.SYNOPSIS
    Select Gradle tasks for the current stage of an Android edit.
.EXAMPLE
    $tasks = .\tools\debug-tasks.ps1 -Stage Unit -Tests '*ChatAssetRepositoryTest'
    .\gradlew.bat @tasks
.EXAMPLE
    $tasks = .\tools\debug-tasks.ps1 -Stage Verify
    .\gradlew.bat @tasks
.DESCRIPTION
    Returns arguments only. Prime forces local app dexing and builds an APK.
    Use it once before editing a fresh worktree. Compile checks Kotlin without
    packaging. Unit runs JVM tests, optionally filtered. Device builds the app
    and instrumentation APKs together. Verify runs all debug JVM tests and
    builds both APKs.
    Device and Verify do not install or run anything on a connected device.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('Apk', 'Prime', 'Compile', 'Unit', 'Device', 'Verify')]
    [string]$Stage,

    [ValidateNotNullOrEmpty()]
    [string[]]$Tests
)
$ErrorActionPreference = 'Stop'
if ($Tests -and $Stage -ne 'Unit') {
    throw 'Only the Unit stage accepts test filters. Verify always runs all debug JVM tests.'
}

switch ($Stage) {
    'Apk' { ':app:assembleDebug' }
    # Keep --rerun scoped to DEX. Kotlin and other tasks can still hit the build cache.
    'Prime' { ':app:dexBuilderDebug'; '--rerun'; ':app:assembleDebug' }
    'Compile' { ':app:compileDebugKotlin' }
    'Unit' {
        foreach ($pattern in $Tests) {
            if ($pattern -notmatch '^[a-zA-Z0-9_.*$]+$') {
                throw "Expected a class or method pattern, got '$pattern'."
            }
        }
        ':app:testDebugUnitTest'
        foreach ($pattern in $Tests) {
            '--tests'
            $pattern
        }
    }
    'Device' { ':app:assembleDebug'; ':app:assembleDebugAndroidTest' }
    'Verify' { ':app:testDebugUnitTest'; ':app:assembleDebug'; ':app:assembleDebugAndroidTest' }
}
