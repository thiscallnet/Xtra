<#
.SYNOPSIS
    Build a local debug APK without installing it. Defaults to an x86_64 emulator.
.EXAMPLE
    .\tools\build-debug.ps1 -Abi arm64-v8a
.EXAMPLE
    .\tools\build-debug.ps1 -Abi universal
#>
[CmdletBinding()]
param(
    [ValidateSet('x86_64', 'x86', 'arm64-v8a', 'armeabi-v7a', 'universal', IgnoreCase = $false)]
    [string]$Abi = 'x86_64',
    [ValidateRange(1, 2)][int]$MaxWorkers = 2
)

$ErrorActionPreference = 'Stop'
$previous = $env:GRADLE_OPTS
Push-Location (Join-Path $PSScriptRoot '..')
try {
    # Limit JIT work in the short-lived wrapper client. Leave Gradle and Kotlin
    # daemon options alone and respect explicit client compiler settings.
    $options = "$env:JAVA_OPTS $previous $env:JAVA_TOOL_OPTIONS $env:JDK_JAVA_OPTIONS ${env:_JAVA_OPTIONS}"
    if ($options -notmatch 'TieredStopAtLevel|TieredCompilation|-Xint|-Xcomp') {
        $env:GRADLE_OPTS = "-XX:TieredStopAtLevel=1 $previous".TrimEnd()
    }
    & .\gradlew.bat :app:assembleDebug "--max-workers=$MaxWorkers" "-PxtraDebugAbi=$Abi"
    if ($LASTEXITCODE -ne 0) { throw 'Debug build failed.' }
} finally {
    $env:GRADLE_OPTS = $previous
    Pop-Location
}
