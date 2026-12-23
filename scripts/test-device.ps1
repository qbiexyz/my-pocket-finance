param(
    [string]$classes = '',
    [string]$serial,
    [ValidateSet(35,37)][int]$Api = 37,
    [switch]$RealMotion
)
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
. (Join-Path $PSScriptRoot 'emulator-common.ps1')
if ($serial -ceq 'emulator-5580' -and !$PSBoundParameters.ContainsKey('Api')) { $Api = 35 }
$device = Get-MpfEmulator -Api $Api -Serial $serial
Assert-MpfEmulator $device
$serial = $device.Serial
$adbPath = $device.Adb
New-Item -ItemType Directory -Force .tooling/validation | Out-Null
& $adbPath -s $serial install -r app/build/outputs/apk/debug/app-debug.apk
if ($LASTEXITCODE -ne 0) { throw 'Debug installation failed' }
& $adbPath -s $serial install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
if ($LASTEXITCODE -ne 0) { throw 'Test installation failed' }
Set-MpfMotion $device -RealMotion:$RealMotion
Invoke-MpfAdb $device @('shell','settings','put','secure','show_ime_with_hard_keyboard','1')
& $adbPath -s $serial shell cmd package compile -m speed -f com.qbiexyz.mypocketfinance.debug
if ($LASTEXITCODE -ne 0) { throw 'Debug runtime compilation failed' }
& $adbPath -s $serial shell cmd package compile -m speed -f com.qbiexyz.mypocketfinance.debug.test
if ($LASTEXITCODE -ne 0) { throw 'Test runtime compilation failed' }
$testArgs = @('-s',$serial,'shell','am','instrument','-w')
if ($classes) { $testArgs += @('-e','class',$classes) }
$testArgs += 'com.qbiexyz.mypocketfinance.debug.test/androidx.test.runner.AndroidJUnitRunner'
& $adbPath @testArgs | Tee-Object -FilePath .tooling/validation/device-tests.log
if ($LASTEXITCODE -ne 0 -or !(Select-String -LiteralPath .tooling/validation/device-tests.log -Pattern '^OK \([0-9]+ tests?\)')) { throw 'Device tests did not all pass; inspect captured output' }
