$ErrorActionPreference = 'Stop'
$tool = Join-Path $PSScriptRoot '..\local-gradle.ps1'
function Get-CimInstance {
    param($ClassName)
    if ($ClassName -ne 'Win32_OperatingSystem') { throw 'Unexpected probe' }
    [pscustomobject]@{ FreePhysicalMemory = $physical; FreeVirtualMemory = $commit }
}
function Assert-Profile([string]$Name, [string[]]$Expected) {
    $options = @{}
    if ($Name -ne 'Auto') { $options[$Name] = $true }
    $actual = @(& $tool @options -PrintArguments)
    if (($actual -join '|') -ne ($Expected -join '|')) { throw "$Name returned $actual" }
}
$physical = $commit = 10GB / 1KB
$shared = @('-Dorg.gradle.jvmargs=-Xmx4096m -Dfile.encoding=UTF-8',
            '-Pkotlin.compiler.execution.strategy=in-process')
Assert-Profile Auto $shared
Assert-Profile InProcess $shared
Assert-Profile DefaultSettings @()
$commit--
Assert-Profile Auto @()
$commit = 12GB / 1KB
$physical--
Assert-Profile Auto @()
foreach ($name in 'Separate', 'InProcess') {
    try {
        $options = @{ $name = $true }
        & $tool @options -PrintArguments
        throw 'Missing headroom error'
    } catch {
        if ($_.Exception.Message -notlike 'Insufficient available memory*') { throw }
    }
}
$physical = $commit
Assert-Profile Separate @('-Dorg.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8',
                          '-Pkotlin.compiler.execution.strategy=daemon',
                          '-Pkotlin.daemon.jvmargs=-Xmx4096m',
                          '-Pkotlin.daemon.useFallbackStrategy=false')
foreach ($option in @(
    @('-Dorg.gradle.jvmargs=-Xmx99g'),
    @('-P', 'kotlin.compiler.execution.strategy=daemon'),
    @('--system-prop', 'org.gradle.jvmargs=-Xmx99g'),
    @('--project-prop', 'kotlin.daemon.jvmargs=-Xmx99g'),
    @('--system-prop=org.gradle.project.kotlin.compiler.execution.strategy=daemon'),
    @('--project-prop=kotlin.daemon.useFallbackStrategy=true')
)) {
    try {
        & $tool :app:help --info @option
        throw 'Override accepted'
    } catch {
        if ($_.Exception.Message -notlike 'Do not mix*') { throw }
    }
}
Write-Host 'Local Gradle profile tests passed.'
