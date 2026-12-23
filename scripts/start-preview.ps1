param([ValidateSet(35,37)][int]$Api = 37)
$ErrorActionPreference = 'Stop'
$workspacePath = Split-Path $PSScriptRoot -Parent
. (Join-Path $PSScriptRoot 'emulator-common.ps1')
$buildConfig = Get-Content (Join-Path $workspacePath 'app/build.gradle.kts') -Raw
$version = [regex]::Match($buildConfig, 'versionName = "([^\"]+)"').Groups[1].Value
if (!$version) { throw 'Current app version is missing' }
$apkPath = Join-Path $workspacePath ("artifacts/MyPocketFinance-" + $version + ".apk")
if (!(Test-Path -LiteralPath $apkPath)) { throw 'Build the release APK first.' }
# The user opens this independent, visible device to try the sample ledger.
& (Join-Path $PSScriptRoot 'setup-emulator.ps1') -Api $Api -Preview
$device = Get-MpfEmulator -Api $Api -Preview
Assert-MpfEmulator $device
$adbPath = $device.Adb
$previewSerial = $device.Serial
& $adbPath -s $previewSerial install -r $apkPath
if ($LASTEXITCODE -ne 0) { throw 'Preview APK installation failed.' }
& $adbPath -s $previewSerial push (Join-Path $workspacePath 'samples/demo-ledger.json') /sdcard/Download/demo-ledger.json
if ($LASTEXITCODE -ne 0) { throw 'Could not copy the synthetic ledger.' }
& $adbPath -s $previewSerial shell am start -W -n com.qbiexyz.mypocketfinance/.MainActivity
if ($LASTEXITCODE -ne 0) { throw 'Preview app launch failed.' }
Write-Output 'Preview ready. On first use: Settings > first import > Downloads/demo-ledger.json. Later launches preserve your trial edits. Do not configure real backup credentials in this preview device.'
