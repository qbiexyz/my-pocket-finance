param(
    [Parameter(Mandatory=$true)][ValidatePattern('^\d+\.\d+\.\d+$')][string]$previousVersion,
    [ValidateSet(35,37)][int]$Api = 37
)
Set-Location (Split-Path $PSScriptRoot -Parent)
$releaseMetadata = Get-Content app/build/outputs/apk/release/output-metadata.json -Raw | ConvertFrom-Json
$version = [string]$releaseMetadata.elements[0].versionName
$versionCode = [int]$releaseMetadata.elements[0].versionCode
$ErrorActionPreference = 'Stop'
$expectedCommit = (git rev-parse HEAD).Trim()
$apkPath = Join-Path (Get-Location) ("artifacts/MyPocketFinance-" + $version + ".apk")
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead($apkPath)
try {
    $entry = $zip.Entries | Where-Object { $_.FullName -like '*version-control-info*' } | Select-Object -First 1
    if (!$entry) { throw 'Missing APK revision metadata' }
    $reader = New-Object IO.StreamReader($entry.Open())
    try { $metadata = $reader.ReadToEnd() } finally { $reader.Dispose() }
    if (!$metadata.Contains($expectedCommit)) { throw 'APK was not built from the reviewed commit' }
    $privateFile = '(initial-ledger|sheet-original|\.p12$|\.mpf$|\.secrets/|\.private/|(?:^|/)(?:ledger\.json|MyPocketFinance[^/]*\.zip)$)'
    if (@($zip.Entries | Where-Object { $_.FullName -match $privateFile }).Count -ne 0) { throw 'Unexpected private artifact in APK' }
    Write-Output "APK commit and package contents verified: $expectedCommit"
} finally { $zip.Dispose() }
. (Join-Path $PSScriptRoot 'emulator-common.ps1')
$device = Get-MpfEmulator -Api $Api
Assert-MpfEmulator $device
$adbPath = $device.Adb
$serial = $device.Serial
$before = @(& $adbPath -s $serial shell dumpsys package com.qbiexyz.mypocketfinance)
$beforeInstall = $before | Select-String 'firstInstallTime=' | ForEach-Object { $_.Line.Trim() }
if (!$beforeInstall -or !($before | Where-Object { $_.Trim() -ceq "versionName=$previousVersion" })) { throw "Upgrade test requires installed v$previousVersion" }
& $adbPath -s $serial install -r $apkPath
if ($LASTEXITCODE -ne 0) { throw 'Release upgrade failed' }
$after = @(& $adbPath -s $serial shell dumpsys package com.qbiexyz.mypocketfinance)
$afterInstall = $after | Select-String 'firstInstallTime=' | ForEach-Object { $_.Line.Trim() }
if ($beforeInstall -ne $afterInstall -or !($after | Where-Object { $_.Trim() -ceq "versionName=$version" }) -or !($after | Select-String -SimpleMatch "versionCode=$versionCode ")) { throw 'Upgrade identity verification failed' }
# Warm the emulator's ART cache, as for the debug validation, before checking startup.
& $adbPath -s $serial shell cmd package compile -m speed -f com.qbiexyz.mypocketfinance
if ($LASTEXITCODE -ne 0) { throw 'Release runtime compilation failed' }
$launchOutput = @(& $adbPath -s $serial shell am start -W -n com.qbiexyz.mypocketfinance/.MainActivity)
$launchOutput | Write-Output
if ($LASTEXITCODE -ne 0 -or !($launchOutput | Select-String '^Status: ok')) { throw 'Release launch failed or timed out' }
Start-Sleep -Seconds 3
$pidLine = & $adbPath -s $serial shell pidof com.qbiexyz.mypocketfinance
if (!$pidLine) { throw 'Release did not stay running' }
$focus = @(& $adbPath -s $serial shell dumpsys window | Select-String 'mCurrentFocus=')
if (!($focus | Select-String -SimpleMatch 'com.qbiexyz.mypocketfinance/')) { throw 'Release did not receive window focus' }
Write-Output "Verified signed v$previousVersion to v$version upgrade, unchanged first install time, and successful startup."
Get-FileHash $apkPath -Algorithm SHA256 | Select-Object Algorithm,Hash
