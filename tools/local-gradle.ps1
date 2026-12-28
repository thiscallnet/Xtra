<#
.SYNOPSIS
    Select a shared or separate Kotlin heap for a local Windows build.
.EXAMPLE
    .\tools\local-gradle.ps1 :app:compileDebugKotlin --max-workers=2
.EXAMPLE
    $flags = .\tools\local-gradle.ps1 -Separate -PrintArguments
    .\gradlew.bat @flags :app:assembleDebug
.NOTES
    PrintArguments returns a snapshot. Later changes in memory availability or
    extra flags appended by the caller cannot be checked in that mode.
#>
param(
    [switch]$InProcess,
    [switch]$Separate,
    [switch]$DefaultSettings,
    [switch]$PrintArguments
)

$ErrorActionPreference = 'Stop'
# Use a simple parameter block. Advanced functions can consume Gradle flags
# such as --info as abbreviations for PowerShell common parameters.
$GradleArgs = $args
if ([int]$InProcess.IsPresent + [int]$Separate.IsPresent + [int]$DefaultSettings.IsPresent -gt 1) {
    throw 'Select only one memory profile.'
}
$ProfileName = if ($InProcess) { 'InProcess' } elseif ($Separate) { 'Separate' } elseif ($DefaultSettings) { 'Default' } else { 'Auto' }
$flags = @()
if ($ProfileName -ne 'Default') {
    $os = Get-CimInstance -ClassName Win32_OperatingSystem
    # Both counters are KiB. Existing processes, including other JVMs, reduce
    # this headroom. It is a point-in-time estimate, not a reservation.
    $available = [Math]::Min([long]$os.FreePhysicalMemory, [long]$os.FreeVirtualMemory) * 1KB
    $reserve = 6GB  # native memory, test processes, emulator and desktop
    $budget = if ($ProfileName -eq 'Separate') { 6GB } else { 3584MB }
    if ($available -lt ($reserve + $budget)) {
        if ($ProfileName -ne 'Auto') {
            throw "Insufficient available memory for $ProfileName. Try later or explicitly select -DefaultSettings."
        }
        $ProfileName = 'Default'
    } elseif ($ProfileName -eq 'Auto') {
        $ProfileName = 'InProcess'
    }
}

switch ($ProfileName) {
    'InProcess' {
        $flags = @('-Dorg.gradle.jvmargs=-Xmx3584m -XX:G1PeriodicGCInterval=30000 -XX:MinHeapFreeRatio=20 -XX:MaxHeapFreeRatio=40 -XX:CICompilerCount=4 -Dfile.encoding=UTF-8',
                   '-Pkotlin.compiler.execution.strategy=in-process')
        Write-Host 'Local Gradle profile: Kotlin in process, shared 3.5 GiB heap requested.'
    }
    'Separate' {
        $flags = @('-Dorg.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8',
                   '-Pkotlin.compiler.execution.strategy=daemon',
                   '-Pkotlin.daemon.jvmargs=-Xmx4096m',
                   '-Pkotlin.daemon.useFallbackStrategy=false')
        Write-Host 'Local Gradle profile: 2 GiB Gradle and separate 4 GiB Kotlin heaps requested.'
    }
    'Default' { Write-Host 'Local Gradle profile: using existing settings.' }
}

if ($PrintArguments) {
    if ($GradleArgs.Count) { throw 'PrintArguments accepts no Gradle tasks or flags.' }
    return $flags
}
if (!$GradleArgs.Count) { throw 'Provide a Gradle task or use -PrintArguments.' }
if ($flags.Count) {
    # Inspect the property name for attached and separate -D / -P arguments
    # and their long forms. Include Gradle's system-to-project bridge.
    foreach ($arg in $GradleArgs) {
        $property = $arg -replace '^(?:-[DP]|--(?:system|project)-prop)=?', ''
        if ($property -match '^(?:org\.gradle\.project\.)?(?:org\.gradle\.jvmargs|kotlin\.(?:compiler\.execution\.strategy|daemon\.(?:jvmargs|useFallbackStrategy)))(?:=|$)') {
            throw 'Do not mix profile settings with manual overrides. Use -DefaultSettings for custom arguments.'
        }
    }
}
Push-Location (Join-Path $PSScriptRoot '..')
try {
    & .\gradlew.bat @flags @GradleArgs
    $result = $LASTEXITCODE
} finally {
    Pop-Location
}
exit $result
