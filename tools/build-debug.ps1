<#
.SYNOPSIS
    Run a local debug build or check. Defaults to an x86_64 APK without installing it.
.EXAMPLE
    .\tools\build-debug.ps1 -Stage Prime
.EXAMPLE
    .\tools\build-debug.ps1 -Persistent
.EXAMPLE
    .\tools\build-debug.ps1 -Worktree
.EXAMPLE
    .\tools\build-debug.ps1 -Stage Unit -Tests '*ChatReplayManagerTest'
.EXAMPLE
    .\tools\build-debug.ps1 -Stage Verify
.EXAMPLE
    .\tools\build-debug.ps1 -Abi arm64-v8a
.EXAMPLE
    .\tools\build-debug.ps1 -Abi universal
#>
[CmdletBinding()]
param(
    [ValidateSet('x86_64', 'x86', 'arm64-v8a', 'armeabi-v7a', 'universal', IgnoreCase = $false)]
    [string]$Abi = 'x86_64',
    [ValidateRange(1, 2)][int]$MaxWorkers = 2,
    [ValidateSet('Apk', 'Prime', 'Compile', 'Unit', 'Device', 'Verify')]
    [string]$Stage = 'Apk',
    [ValidateNotNullOrEmpty()]
    [string[]]$Tests,
    [switch]$Persistent,
    [switch]$Worktree,
    [ref]$BuiltApk
)

$ErrorActionPreference = 'Stop'
if ($Persistent -and $Worktree) { throw 'Choose either -Persistent or -Worktree.' }
if ($Persistent -and $Stage -ne 'Apk') { throw 'Persistent builds support only the Apk stage.' }
if ($PSBoundParameters.ContainsKey('BuiltApk')) {
    $BuiltApk.Value = $null
    if ($Stage -ne 'Apk') { throw 'BuiltApk requires the Apk stage.' }
}
$selection = @{ Stage = $Stage }
if ($PSBoundParameters.ContainsKey('Tests')) { $selection.Tests = $Tests }
$tasks = @(& (Join-Path $PSScriptRoot 'debug-tasks.ps1') @selection)
$previous = $env:GRADLE_OPTS
Push-Location (Join-Path $PSScriptRoot '..')
try {
    if ($Stage -eq 'Apk' -and !$Worktree -and !$PSBoundParameters.ContainsKey('Persistent') -and
        $env:T3CODE_THREAD_ID) {
        $enabled = & git config --local --bool --default=false --get xtra.t3PersistentDebug
        if ($LASTEXITCODE -ne 0) { throw 'Could not read the persistent debug setting.' }
        $Persistent = $enabled -eq 'true'
    }
    # Limit JIT work in the short-lived wrapper client. Leave Gradle and Kotlin
    # daemon options alone and respect explicit client compiler settings.
    $options = "$env:JAVA_OPTS $previous $env:JAVA_TOOL_OPTIONS $env:JDK_JAVA_OPTIONS ${env:_JAVA_OPTIONS}"
    if ($options -notmatch 'TieredStopAtLevel|TieredCompilation|-Xint|-Xcomp') {
        $env:GRADLE_OPTS = "-XX:TieredStopAtLevel=1 $previous".TrimEnd()
    }
    if ($Persistent) {
        $artifact = 'build\persistent\app-debug.apk'
        & python .\tools\persistent_debug.py $Abi $MaxWorkers
    } else {
        $artifact = 'app\build\outputs\apk\debug\app-debug.apk'
        & .\gradlew.bat @tasks "--max-workers=$MaxWorkers" "-PxtraDebugAbi=$Abi"
    }
    if ($LASTEXITCODE -ne 0) { throw 'Debug build failed.' }
    if ($PSBoundParameters.ContainsKey('BuiltApk')) {
        $BuiltApk.Value = (Get-Item -LiteralPath $artifact).FullName
    }
} finally {
    $env:GRADLE_OPTS = $previous
    Pop-Location
}
