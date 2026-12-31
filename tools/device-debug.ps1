<#
.SYNOPSIS
    Build and verify the debug app on one Android emulator.
.DESCRIPTION
    Requires a clean checkout and full expected commit. Installs only when the
    selected device lacks the exact APK, unless -Reinstall is requested.
    Use -Universal for an artifact that must support more than one device.
    Pass -Persistent for a shared build mirror or -Worktree for a local build.
.EXAMPLE
    .\tools\device-debug.ps1 -Serial emulator-5554 -ExpectedHead (git rev-parse HEAD)
.NOTES
    Space checks are a lower bound. Android can require additional space for
    staging and extraction. Installation failures never trigger data cleanup.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string]$Serial,
    [Parameter(Mandatory)][ValidatePattern('^[0-9a-fA-F]{40}$')][string]$ExpectedHead,
    [string]$AdbPath = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    [ValidateRange(1, 2)][int]$MaxWorkers = 1,
    [switch]$Universal,
    [switch]$Reinstall,
    [switch]$Persistent,
    [switch]$Worktree
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$package = 'com.github.andreyasadchy.xtra.debug'

function Assert-Revision {
    $head = & git -C $root rev-parse HEAD
    if ($LASTEXITCODE -ne 0 -or $head -ne $ExpectedHead) { throw 'Unexpected source revision.' }
    $status = & git -C $root status --porcelain --untracked-files=normal
    if ($LASTEXITCODE -ne 0 -or $status) { throw 'Expected a clean checkout.' }
}

function Invoke-Target {
    $output = & $AdbPath -s $Serial @args
    if ($LASTEXITCODE -ne 0) { throw "ADB operation failed for $Serial." }
    return ($output | Out-String).Trim()
}

function Get-EmulatorName {
    $response = Invoke-Target emu avd name
    if ($response -notmatch '^([^\r\n]+)[\r\n]+OK$') { throw 'Could not identify the emulator.' }
    return $Matches[1]
}

Assert-Revision
$avd = Get-EmulatorName
$abi = Invoke-Target shell getprop ro.product.cpu.abi
if ($Universal -or $abi -cnotin @('x86_64', 'x86', 'arm64-v8a', 'armeabi-v7a')) {
    $abi = 'universal'
}
$apk = $null
$buildOptions = @{ Abi = $abi; MaxWorkers = $MaxWorkers; BuiltApk = [ref]$apk }
foreach ($option in 'Persistent', 'Worktree') {
    if ($PSBoundParameters.ContainsKey($option)) { $buildOptions[$option] = $PSBoundParameters[$option] }
}
& (Join-Path $PSScriptRoot 'build-debug.ps1') @buildOptions

Assert-Revision
if ((Get-EmulatorName) -cne $avd) { throw 'Emulator changed during the build.' }
$hash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash
$packages = (Invoke-Target shell pm list packages $package) -split '\r*\n'
$match = $false
if ($packages -ccontains "package:$package") {
    $path = Invoke-Target shell pm path $package
    if ($path -cnotmatch '^package:(/data/app/[A-Za-z0-9_~./=+-]+/base\.apk)$') {
        throw 'Expected exactly one installed base APK.'
    }
    $installed = Invoke-Target shell sha256sum $Matches[1]
    if ($installed -notmatch '^([a-fA-F0-9]{64})\s+') { throw 'Cannot read installed APK digest.' }
    $match = $Matches[1] -eq $hash
}

if (!$match -or $Reinstall) {
    $aapt = Get-ChildItem (Join-Path $env:LOCALAPPDATA 'Android\Sdk\build-tools') -Filter 'aapt.exe' -File -Recurse |
        Sort-Object FullName -Descending | Select-Object -First 1
    if (!$aapt) { throw 'Missing Android build tools.' }
    $badging = @(& $aapt.FullName dump badging $apk)
    if ($LASTEXITCODE -ne 0 -or !($badging -cmatch ("^package: name='" + [regex]::Escape($package) + "'"))) {
        throw 'Unexpected APK package.'
    }
    $space = Invoke-Target shell df -k /data
    if ($space -notmatch '(?m)^\S+\s+\d+\s+\d+\s+(\d+)\s+\d+%\s+') {
        throw 'Cannot determine available data space.'
    }
    $available = [long]$Matches[1] * 1KB
    $size = (Get-Item -LiteralPath $apk).Length
    Write-Host "APK bytes: $size. Free data bytes: $available."
    if ($available -lt $size) { throw 'Insufficient space even for the APK itself.' }
    Assert-Revision
    if ((Get-EmulatorName) -cne $avd -or (Get-FileHash -LiteralPath $apk).Hash -ne $hash) {
        throw 'Device or artifact changed before installation.'
    }
    if ((Invoke-Target install -r $apk) -notmatch '(?m)^Success\s*$') { throw 'Debug install failed.' }
} else {
    Write-Host 'The installed APK already matches. Skipping transfer.'
}
& (Join-Path $PSScriptRoot 'verify-xtra-debug-target.ps1') -Serial $Serial -ExpectedHead $ExpectedHead -AdbPath $AdbPath -ApkPath $apk
