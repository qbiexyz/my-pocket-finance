# Test and preview have separate persistent data. An open port alone never identifies our device.
function Get-MpfEmulator {
    param([ValidateSet(35,37)][int]$Api = 37, [string]$Serial, [switch]$Preview)
    $toolPath = Join-Path (Split-Path $PSScriptRoot -Parent) '.tooling'
    $port = if ($Api -eq 37) { 5584 } else { 5580 }
    $role = if ($Preview) { $port += 2; 'preview' } else { 'test' }
    if ($Serial -and $Serial -cne "emulator-$port") { throw "Expected the isolated $role device emulator-$port for API $Api." }
    $name = "mpf_${role}_api$Api"
    $sdk = Join-Path $toolPath 'android-sdk'
    $adb = if ([Environment]::OSVersion.Platform -eq [PlatformID]::Win32NT) { 'adb.exe' } else { 'adb' }
    $image = if ($Api -eq 37) { 'android-37.0' } else { 'android-35' }
    [pscustomobject]@{
        Name = $name
        Api = $Api
        Serial = "emulator-$port"
        Port = $port
        Image = $image
        Sdk = $sdk
        ToolPath = $toolPath
        AvdPath = Join-Path $toolPath "avd/$name.avd"
        Adb = Join-Path $sdk "platform-tools/$adb"
    }
}

function Invoke-MpfAdb {
    param($Device, [string[]]$Command)
    $out = & $Device.Adb -s $Device.Serial @Command
    if ($LASTEXITCODE -ne 0) { throw "ADB failed on $($Device.Serial) while running $($Command -join ' ')." }
    $out
}

function Assert-MpfEmulator {
    param($Device)
    $name = @(Invoke-MpfAdb $Device @('emu','avd','name'))[0]
    $path = @(Invoke-MpfAdb $Device @('emu','avd','path'))[0]
    if ($name -cne $Device.Name -or !$path -or [IO.Path]::GetFullPath($path) -ne $Device.AvdPath) {
        throw "Wrong AVD on $($Device.Serial). Expected $($Device.AvdPath)."
    }
    if ((Invoke-MpfAdb $Device @('shell','getprop','ro.build.version.sdk')) -ne "$($Device.Api)" -or
        (Invoke-MpfAdb $Device @('shell','getprop','sys.boot_completed')) -ne '1' -or
        (Invoke-MpfAdb $Device @('shell','am','get-current-user')) -ne '0') {
        throw "Expected a booted API $($Device.Api) emulator running as the primary user."
    }
}

function Set-MpfMotion {
    param($Device, [switch]$RealMotion)
    $scale = if ($RealMotion) { '1' } else { '0' }
    foreach ($key in @('window_animation_scale', 'transition_animation_scale', 'animator_duration_scale')) {
        Invoke-MpfAdb $Device @('shell','settings','put','global',$key,$scale)
    }
}

function Set-MpfAndroid17Profile {
    param($Device)
    # These settings are for the dedicated API 37 devices only. Do not reconfigure the older AVD.
    if ($Device.Api -ne 37) { return }
    $avdHardware = Get-Content -LiteralPath (Join-Path $Device.AvdPath 'hardware-qemu.ini')
    if (!($avdHardware -match '^hw\.cpu\.ncore\s*=\s*4$') -or !($avdHardware -match '^hw\.ramSize\s*=\s*4608$')) {
        throw 'Start the dedicated API 37 AVD with 4 cores and 4608 MB of memory.'
    }
    # Recent Emulator versions ignore -prop persist.sys.locale. Read the applied configuration.
    $config = @(Invoke-MpfAdb $Device @('shell','cmd','activity','get-config'))[0]
    if ($config -notmatch 'zh-rTW') {
        Invoke-MpfAdb $Device @('shell','settings','put','system','system_locales','zh-TW')
    }
    if ($config -notmatch '2656x1220') { Invoke-MpfAdb $Device @('shell','wm','size','1220x2656') }
    $density = @(Invoke-MpfAdb $Device @('shell','wm','density'))[-1]
    if ($density -notmatch ': 480$') { Invoke-MpfAdb $Device @('shell','wm','density','480') }
    if ((Invoke-MpfAdb $Device @('shell','settings','get','secure','navigation_mode')) -ne '2') {
        Invoke-MpfAdb $Device @('shell','cmd','overlay','enable-exclusive','--category','com.android.internal.systemui.navbar.gestural')
    }
    Invoke-MpfAdb $Device @('shell','cmd','uimode','night','yes')
    Invoke-MpfAdb $Device @('shell','input','keyevent','KEYCODE_WAKEUP')
    Invoke-MpfAdb $Device @('shell','wm','dismiss-keyguard')
    $until = [datetime]::UtcNow.AddSeconds(20)
    do {
        Start-Sleep -Milliseconds 700
        $config = @(Invoke-MpfAdb $Device @('shell','cmd','activity','get-config'))[0]
        $ready = $config -match 'zh-rTW' -and $config -match '-night-' -and $config -match '-2656x1220-'
    } until ($ready -or [datetime]::UtcNow -gt $until)
    if (!$ready -or
        @(Invoke-MpfAdb $Device @('shell','wm','density'))[-1] -notmatch ': 480$' -or
        (Invoke-MpfAdb $Device @('shell','getprop','persist.sys.timezone')) -ne 'Asia/Taipei' -or
        (Invoke-MpfAdb $Device @('shell','settings','get','secure','navigation_mode')) -ne '2') {
        throw "Unexpected device configuration. Check the locale, time zone, display and gesture mode. $config"
    }
    Write-Output "Verified: Android 17, 4 cores, 4608 MB, 1220x2656, 480 dpi, zh-TW, Asia/Taipei, dark, gestural."
}
