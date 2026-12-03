<#
.SYNOPSIS
  Writes version.json (the self-update manifest) for a signed PaperTrail release APK.
.EXAMPLE
  .\scripts\make-version-json.ps1 -ApkPath app\build\outputs\apk\release\app-release.apk `
      -VersionCode 2 -VersionName 2.0.0 -Notes "Gallery import, bug fixes"
  Upload the APK (named PaperTrail-2.0.0-release.apk) and version.json as assets of release v2.0.0.
#>
param(
    [Parameter(Mandatory)][string]$ApkPath,
    [Parameter(Mandatory)][int]$VersionCode,
    [Parameter(Mandatory)][string]$VersionName,
    [string]$Notes = "",
    [string]$Repo = "thecheesybit/PaperTrail",
    [string]$OutDir = "."
)
$ErrorActionPreference = "Stop"
if (-not (Test-Path -LiteralPath $ApkPath)) { throw "APK not found: $ApkPath" }
if ($VersionCode -lt 1) { throw "VersionCode must be positive" }

$apk = Get-Item -LiteralPath $ApkPath
$sha = (Get-FileHash -LiteralPath $apk.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
$assetName = "PaperTrail-$VersionName-release.apk"
$manifest = [ordered]@{
    versionCode = $VersionCode
    versionName = $VersionName
    apkUrl      = "https://github.com/$Repo/releases/download/v$VersionName/$assetName"
    sha256      = $sha
    sizeBytes   = $apk.Length
    notes       = $Notes
}
$out = Join-Path $OutDir "version.json"
$json = $manifest | ConvertTo-Json
[System.IO.File]::WriteAllText((Resolve-Path -LiteralPath $OutDir).Path + "\version.json", $json, (New-Object System.Text.UTF8Encoding($false)))
Write-Host "Wrote $out"
Write-Host "Upload the APK as '$assetName' (copy/rename it) and version.json to release v$VersionName."
