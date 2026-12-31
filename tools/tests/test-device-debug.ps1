# Run against a temporary fixture. No SDK, Gradle build or emulator needed.
$ErrorActionPreference = 'Stop'
$fixture = Join-Path ([IO.Path]::GetTempPath()) ("device-test-" + [guid]::NewGuid().ToString('N'))
$source = Join-Path $PSScriptRoot '..\device-debug.ps1'
$script = Join-Path $fixture 'tools\device-debug.ps1'
$artifact = Join-Path $fixture 'app\build\outputs\apk\debug\app-debug.apk'
$persistentArtifact = Join-Path $fixture 'build\persistent\app-debug.apk'
$previousThread = $env:T3CODE_THREAD_ID
$persistentDefault = 'false'
$revision = 'a' * 40

function git {
    if ($args -contains 'rev-parse') { $revision }
    if ($args -contains 'config') {
        if ($args -notcontains '--local' -or $args -notcontains 'xtra.t3PersistentDebug') {
            throw 'Unexpected config lookup.'
        }
        $persistentDefault
    }
    $global:LASTEXITCODE = 0
}
function python {
    if ($args[0] -ne '.\tools\persistent_debug.py') { throw 'Unexpected Python invocation.' }
    $case.pythonArgs = $args[1..2] -join ' '
    $global:LASTEXITCODE = $case.buildExit
}
function Get-ChildItem { [pscustomobject]@{ FullName = 'Get-TestBadging' } }
function Get-TestBadging { "package: name='com.github.andreyasadchy.xtra.debug'" }
function Invoke-TestBridge {
    if ($args[0] -ne '-s' -or $args[1] -ne 'emulator-1234') { throw 'Incorrect serial' }
    $call = $args[2..($args.Length - 1)] -join ' '
    switch -Wildcard ($call) {
        'emu avd name' { "fixture"; ""; "OK" }
        'shell getprop ro.product.cpu.abi' { $case.abi }
        'shell pm list packages *' { if ($case.present) { 'package:com.github.andreyasadchy.xtra.debug' } }
        'shell pm path *' { 'package:/data/app/fixture/base.apk' }
        'shell sha256sum *' { "$($case.hash)  /data/app/fixture/base.apk" }
        'shell df -k /data' { "device 100 0 $($case.free) 10% /data" }
        'install -r *' { $case.installs++; $case.installed = $args[4]; 'Success' }
        default { throw "Unexpected operation $call" }
    }
}

try {
    New-Item -ItemType Directory -Path (Split-Path $script), (Split-Path $artifact) -Force | Out-Null
    Copy-Item -LiteralPath $source -Destination $script
    $build = Join-Path $fixture 'tools\build-debug.ps1'
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot '..\build-debug.ps1') -Destination $build
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot '..\debug-tasks.ps1') -Destination (Split-Path $build)
    Set-Content -LiteralPath $artifact -Value 'fixture'
    $wrapper = Join-Path $fixture 'gradlew.bat'
    Set-Content -LiteralPath $wrapper -Encoding Ascii -Value @('@echo %* > tasks.txt', '@set GRADLE_OPTS > client.txt')
    $tasks = Join-Path $fixture 'tasks.txt'
    $client = Join-Path $fixture 'client.txt'
    $saved = @{}
    try {
        foreach ($name in 'GRADLE_OPTS', 'JAVA_OPTS', 'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS') {
            $saved[$name] = [Environment]::GetEnvironmentVariable($name)
            [Environment]::SetEnvironmentVariable($name, $null)
        }
        $env:GRADLE_OPTS = '-Dexample=keep'
        & $build
        if ((Get-Content $tasks).Trim() -cne ':app:assembleDebug --max-workers=2 -PxtraDebugAbi=x86_64' -or
            (Get-Content $client) -cne 'GRADLE_OPTS=-XX:TieredStopAtLevel=1 -Dexample=keep' -or
            $env:GRADLE_OPTS -cne '-Dexample=keep') { throw 'Incorrect local build defaults or leaked client options.' }
        & $build -Stage Prime -MaxWorkers 1 -Abi arm64-v8a
        if ((Get-Content $tasks).Trim() -cne ':app:dexBuilderDebug --rerun :app:assembleDebug --max-workers=1 -PxtraDebugAbi=arm64-v8a') {
            throw 'Unexpected worktree preparation arguments.'
        }
        & $build -Stage Compile -MaxWorkers 1
        if ((Get-Content $tasks).Trim() -cne ':app:compileDebugKotlin --max-workers=1 -PxtraDebugAbi=x86_64') {
            throw 'Unexpected compile arguments.'
        }
        & $build -Stage Unit -Tests '*FirstTest', 'example.SecondTest.method'
        if ((Get-Content $tasks).Trim() -cne ':app:testDebugUnitTest --tests *FirstTest --tests example.SecondTest.method --max-workers=2 -PxtraDebugAbi=x86_64') {
            throw 'Unexpected test filters.'
        }
        & $build -Stage Device -Abi arm64-v8a
        if ((Get-Content $tasks).Trim() -cne ':app:assembleDebug :app:assembleDebugAndroidTest --max-workers=2 -PxtraDebugAbi=arm64-v8a') {
            throw 'Unexpected device build arguments.'
        }
        Set-Content -LiteralPath $tasks -Value 'not invoked'
        try {
            & $build -Stage Device -Persistent
            throw 'Accepted a persistent device build.'
        } catch {
            if ($_.Exception.Message -notlike 'Persistent builds support only*') { throw }
        }
        try {
            & $build -Stage Unit -Tests '--offline'
            throw 'Accepted a flag as a test filter.'
        } catch {
            if ($_.Exception.Message -notlike 'Expected a class*') { throw }
        }
        if ((Get-Content $tasks) -cne 'not invoked') { throw 'Invalid filter reached Gradle.' }
        & $build -Stage Verify -Abi universal
        if ((Get-Content $tasks).Trim() -cne ':app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest --max-workers=2 -PxtraDebugAbi=universal') {
            throw 'Expected a single verification build.'
        }
        $env:JAVA_OPTS = '-XX:TieredStopAtLevel=3'
        & $build -Abi arm64-v8a
        if ((Get-Content $client) -cne 'GRADLE_OPTS=-Dexample=keep' -or
            (Get-Content $tasks) -notmatch 'xtraDebugAbi=arm64-v8a') { throw 'Explicit options were overridden.' }
        $env:JAVA_OPTS = $null
        Add-Content -LiteralPath $wrapper -Encoding Ascii -Value '@exit /b 1'
        $before = Get-Location
        try { & $build; throw 'Failure was ignored.' } catch {
            if ($_.Exception.Message -ne 'Debug build failed.') { throw }
        }
        if ($env:GRADLE_OPTS -cne '-Dexample=keep' -or (Get-Location).Path -ne $before.Path) {
            throw 'Build failure leaked state.'
        }
    } finally {
        foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
    }
    Set-Content -LiteralPath $wrapper -Encoding Ascii -Value '@echo %* > tasks.txt'
    $global:LASTEXITCODE = 0
    Set-Content -LiteralPath (Join-Path $fixture 'tools\verify-xtra-debug-target.ps1') -Value @'
param($Serial, $ExpectedHead, $AdbPath, $ApkPath)
$case.verified++
$case.checked = $ApkPath
'@
    $case = @{ abi='x86_64'; present=$true; hash=(Get-FileHash $artifact).Hash; free=100; installs=0; verified=0 }
    $options = @{ Serial='emulator-1234'; ExpectedHead=$revision; AdbPath='Invoke-TestBridge' }
    & $script @options
    if ($case.installs -or $case.verified -ne 1 -or (Get-Content $tasks) -notmatch '--max-workers=1 -PxtraDebugAbi=x86_64') {
        throw 'Expected verified reuse with a single ABI.'
    }
    $priorAbi = $env:ORG_GRADLE_PROJECT_xtraDebugAbi
    try {
        $env:ORG_GRADLE_PROJECT_xtraDebugAbi = 'x86_64'
        & $script @options -Reinstall -Universal
        if ((Get-Content $tasks) -notmatch '-PxtraDebugAbi=universal' -or $case.installs -ne 1) {
            throw 'Expected an explicit override of the inherited ABI.'
        }
    } finally {
        $env:ORG_GRADLE_PROJECT_xtraDebugAbi = $priorAbi
    }
    $case.hash = 'f' * 64
    & $script @options
    $case.abi = 'unknown'
    $case.present = $false
    & $script @options
    if ((Get-Content $tasks) -notmatch '-PxtraDebugAbi=universal' -or $case.installs -ne 3 -or $case.verified -ne 4) {
        throw 'Missing or changed package was not installed and verified.'
    }
    $case.free = 0
    try { & $script @options; throw 'Missing space check' } catch {
        if ($_.Exception.Message -notlike 'Insufficient space*') { throw }
    }
    $case.present = $true
    $case.hash = 'invalid'
    try { & $script @options; throw 'Missing digest check' } catch {
        if ($_.Exception.Message -notlike 'Cannot read installed*') { throw }
    }
    if ($case.installs -ne 3) { throw 'Unexpected installation.' }

    New-Item -ItemType Directory -Path (Split-Path $persistentArtifact) -Force | Out-Null
    Set-Content -LiteralPath $persistentArtifact -Value 'persistent'
    $case.abi = 'arm64-v8a'
    $case.free = 100
    $case.buildExit = 0
    $case.hash = (Get-FileHash $persistentArtifact).Hash
    $persistentDefault = 'true'
    $env:T3CODE_THREAD_ID = 'fixture'
    & $script @options -MaxWorkers 2
    if ($case.pythonArgs -ne 'arm64-v8a 2' -or $case.checked -ne $persistentArtifact -or $case.installs -ne 3) {
        throw 'Expected the persistent APK to match and be verified.'
    }
    $case.hash = (Get-FileHash $artifact).Hash
    & $script @options -Universal
    if ($case.pythonArgs -ne 'universal 1' -or $case.installed -ne $persistentArtifact -or
        $case.checked -ne $persistentArtifact -or $case.installs -ne 4) {
        throw 'Expected installation and verification of the persistent APK.'
    }
    $case.buildExit = 1
    try { & $script @options; throw 'Ignored persistent build failure.' } catch {
        if ($_.Exception.Message -ne 'Debug build failed.') { throw }
    }
    if ($case.verified -ne 6 -or $case.installs -ne 4) { throw 'Stale APK used after failed build.' }
    & $script @options -Worktree
    if ($case.checked -ne $artifact) { throw 'Expected the worktree override.' }
    & $build -Stage Compile
    if ((Get-Content $tasks) -notmatch 'compileDebugKotlin') { throw 'Unexpected stage override.' }
    $env:T3CODE_THREAD_ID = $null
    & $script @options
    if ($case.checked -ne $artifact) { throw 'Unexpected default outside a thread.' }
    $case.buildExit = 0
    & $script @options -Persistent
    if ($case.checked -ne $persistentArtifact) { throw 'Explicit persistent mode ignored.' }
    try { & $build -Persistent -Worktree; throw 'Conflicting modes accepted.' } catch {
        if ($_.Exception.Message -notlike 'Choose either*') { throw }
    }
    Write-Host 'Device debug tests passed.'
} finally {
    $env:T3CODE_THREAD_ID = $previousThread
    if ((Resolve-Path -LiteralPath $fixture).ProviderPath -eq [IO.Path]::GetFullPath($fixture) -and
        (Split-Path $fixture -Parent) -eq [IO.Path]::GetTempPath().TrimEnd('\')) {
        Remove-Item -LiteralPath $fixture -Recurse -Force
    }
}
