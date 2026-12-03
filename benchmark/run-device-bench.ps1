<#
.SYNOPSIS
  Runs the on-device extraction benchmark (real ML Kit) on a connected Android device
  and scores it against benchmark/groundtruth.json.
.DESCRIPTION
  Installs the DEBUG build (applicationId com.resyst.qscan.debug), so the user's signed
  release install and its data are never touched.
.EXAMPLE
  .\benchmark\run-device-bench.ps1 -Label baseline
#>
param(
    [string]$Label = "run",
    [string]$Serial = ""
)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
$adbArgs = @()
if ($Serial) { $adbArgs = @("-s", $Serial) }

Push-Location $root
try {
    & .\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --console=plain -q
    if ($LASTEXITCODE -ne 0) { throw "Gradle build failed" }
    & $adb @adbArgs install -r -t app\build\outputs\apk\debug\app-debug.apk | Out-Null
    & $adb @adbArgs install -r -t app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk | Out-Null
    $out = & $adb @adbArgs shell am instrument -w -e class com.resyst.qscan.PaperTrailDiagnosticSmokeTest com.resyst.qscan.debug.test/androidx.test.runner.AndroidJUnitRunner
    $out | Select-Object -Last 5 | Write-Host
    $resultsDir = Join-Path $root "benchmark\results"
    New-Item -ItemType Directory -Force $resultsDir | Out-Null
    $json = Join-Path $resultsDir "$Label.blocks.json"
    $report = Join-Path $resultsDir "$Label.report.txt"
    & $adb @adbArgs exec-out run-as com.resyst.qscan.debug cat files/diag_out/bench_blocks.json > $json
    & $adb @adbArgs exec-out run-as com.resyst.qscan.debug cat files/diag_out/diagnostic_report.txt > $report
    python benchmark\score.py $json --label $Label --save (Join-Path $resultsDir "$Label.score.json")
} finally {
    Pop-Location
}
