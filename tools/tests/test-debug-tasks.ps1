$ErrorActionPreference = 'Stop'
$tool = Join-Path $PSScriptRoot '..\debug-tasks.ps1'
function Assert-Tasks($Stage, $Expected, $Filters = @{}) {
    $actual = @(& $tool -Stage $Stage @Filters)
    if (($actual -join ' ') -cne $Expected) { throw "$Stage returned $actual" }
}
Assert-Tasks Apk ':app:assembleDebug'
Assert-Tasks Prime ':app:dexBuilderDebug --rerun :app:assembleDebug'
Assert-Tasks Compile ':app:compileDebugKotlin'
Assert-Tasks Unit ':app:testDebugUnitTest'
Assert-Tasks Unit ':app:testDebugUnitTest --tests *One --tests example.Two.test' @{Tests = '*One', 'example.Two.test'}
Assert-Tasks Device ':app:assembleDebug :app:assembleDebugAndroidTest'
Assert-Tasks Verify ':app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest'
foreach ($stage in 'Apk','Prime','Compile','Device','Verify') {
    try {
        & $tool -Stage $stage -Tests '*One'
        throw 'Accepted a filter outside Unit'
    } catch {
        if ($_.Exception.Message -notlike 'Only the Unit*') { throw }
    }
}
foreach ($invalid in '--offline', ' ', 'a&b') {
    try {
        & $tool -Stage Unit -Tests $invalid
        throw 'Invalid filter accepted'
    } catch {
        if ($_.Exception.Message -notlike 'Expected a class*') { throw }
    }
}
Write-Host 'Debug task selection tests passed.'
