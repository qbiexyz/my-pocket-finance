param(
    [ValidateSet(35,37)][int]$Api = 37,
    [switch]$Preview,
    [switch]$RealMotion
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'emulator-common.ps1')
$device = Get-MpfEmulator -Api $Api -Preview:$Preview
$names = @('JAVA_HOME','ANDROID_HOME','ANDROID_SDK_ROOT','ANDROID_USER_HOME','ANDROID_EMULATOR_HOME','ANDROID_AVD_HOME')
$saved = @{}
foreach ($key in $names) { $saved[$key] = [Environment]::GetEnvironmentVariable($key,'Process') }
try {
    $env:JAVA_HOME = (Get-ChildItem (Join-Path $device.ToolPath 'jdk') -Directory | Select-Object -First 1).FullName
    $env:ANDROID_HOME = $device.Sdk
    $env:ANDROID_SDK_ROOT = $device.Sdk
    $env:ANDROID_USER_HOME = Join-Path $device.ToolPath 'android-user'
    $env:ANDROID_EMULATOR_HOME = Join-Path $device.ToolPath 'emulator-home'
    $env:ANDROID_AVD_HOME = Join-Path $device.ToolPath 'avd'
    New-Item -ItemType Directory -Force -Path $env:ANDROID_AVD_HOME,$env:ANDROID_EMULATOR_HOME | Out-Null
    $emulator = Join-Path $device.Sdk 'emulator/emulator.exe'
    $image = "system-images;$($device.Image);google_apis;x86_64"
    $imagePath = Join-Path $device.Sdk ($image -replace ';','/')
    $packages = @()
    if (!(Test-Path -LiteralPath $emulator)) { $packages += 'emulator' }
    if (!(Test-Path -LiteralPath "$imagePath/system.img")) { $packages += $image }
    if ($packages.Count) {
        & (Join-Path $device.Sdk 'cmdline-tools/latest/bin/sdkmanager.bat') "--sdk_root=$($device.Sdk)" @packages
        if ($LASTEXITCODE) { throw 'Emulator installation failed.' }
    }
    $devices = & $device.Adb devices
    if ($LASTEXITCODE) { throw 'ADB unavailable.' }
    $target = $devices -match "^$($device.Serial)\s+"
    if (!$target) {
        $ini = Join-Path $env:ANDROID_AVD_HOME "$($device.Name).ini"
        if (!(Test-Path -LiteralPath $ini)) {
            if (Test-Path -LiteralPath $device.AvdPath) { throw "AVD descriptor missing. Inspect $($device.AvdPath)." }
            $manager = Join-Path $device.Sdk 'cmdline-tools/latest/bin/avdmanager.bat'
            'no' | & $manager create avd --name $device.Name --package $image --device pixel_6
            if ($LASTEXITCODE) { throw 'AVD creation failed.' }
            # Older cmdline-tools generate android-0 when parsing the decimal API level.
            if ($Api -eq 37 -and (Select-String -LiteralPath $ini -Pattern '^target=android-0$' -Quiet)) {
                $lines = (Get-Content -LiteralPath $ini -Encoding UTF8) -replace '^target=android-0$', 'target=android-37.0'
                [IO.File]::WriteAllLines($ini,$lines,[Text.UTF8Encoding]::new($false))
            }
        }
        if (!((Get-Content -LiteralPath $ini -Encoding UTF8) -contains "path=$($device.AvdPath)")) {
            throw "The descriptor does not point to $($device.AvdPath). Check the local AVD path before starting."
        }
        $config = Get-Content -LiteralPath (Join-Path $device.AvdPath 'config.ini')
        $imageDir = (($config -match '^image\.sysdir\.1\s*=') -replace '^.+?=\s*','') -replace '\\','/'
        if ($imageDir -notcontains (($image -replace ';','/') + '/')) { throw 'The local AVD image does not match the requested SDK.' }
        $options = @('-avd',$device.Name,'-port',"$($device.Port)",'-no-audio','-no-boot-anim','-no-snapshot','-no-metrics')
        if ($Api -eq 37) {
            $options += @('-gpu','auto','-memory','4608','-cores','4','-timezone','Asia/Taipei')
        } else {
            $options += @('-gpu','swiftshader_indirect','-memory','2048','-cores','2')
        }
        if ($Preview) { $options += @('-scale','0.35') } else { $options += '-no-window' }
        $style = if ($Preview) { 'Normal' } else { 'Hidden' }
        $logFile = Join-Path $device.ToolPath $device.Name
        $instance = Start-Process -FilePath $emulator -ArgumentList $options -WindowStyle $style -PassThru -RedirectStandardOutput "$logFile.log" -RedirectStandardError "$logFile-error.log"
        $deadline = [datetime]::UtcNow.AddMinutes(6)
        do {
            Start-Sleep -Seconds 3
            if ($instance.HasExited -or [datetime]::UtcNow -gt $deadline) { throw "Emulator not ready. Inspect $logFile.log and $logFile-error.log." }
        } until ((& $device.Adb -s $device.Serial shell getprop sys.boot_completed 2>$null) -eq '1')
    }
    Assert-MpfEmulator $device
    Set-MpfAndroid17Profile $device
    if ($Api -eq 37) { Set-MpfMotion $device -RealMotion:($Preview -or $RealMotion) }
    Write-Output "Ready: $($device.Serial) ($($device.Name))"
} finally {
    foreach ($key in $names) { [Environment]::SetEnvironmentVariable($key,$saved[$key],'Process') }
}
