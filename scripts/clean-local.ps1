param([switch]$Apply, [switch]$BuildOutputs, [switch]$ValidationHistory)
$ErrorActionPreference = 'Stop'
$workspacePath = [IO.Path]::GetFullPath((Split-Path $PSScriptRoot -Parent))
$prefix = $workspacePath.TrimEnd('\') + '\'
$candidates = [Collections.Generic.List[IO.FileSystemInfo]]::new()
function Assert-LocalPath([string]$path) {
    $absolute = [IO.Path]::GetFullPath($path)
    if (!$absolute.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase)) { throw 'Cleanup target escaped workspace' }
    $relative = $absolute.Substring($prefix.Length)
    if ($relative -match '^(\.git|\.private|\.secrets|\.agents|\.codex)(\\|$)' -or $relative -match '(github[-_](support|cleanup)|support[-_]evidence)' -or
        $relative -match '^\.tooling\\(android-sdk|android-user|avd|jdk|gradle-cache|gradle-8\.11\.1|emulator-home|origin|github-cleanup[^\\]*)(\\|$)') { throw 'Protected cleanup target' }
    $ancestor = Get-Item -LiteralPath $absolute -Force
    while ($ancestor.FullName -ne $workspacePath) {
        if ($ancestor.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Cleanup does not follow links' }
        $ancestor = Get-Item -LiteralPath (Split-Path $ancestor.FullName -Parent) -Force
    }
}
$artifacts = Get-ChildItem -LiteralPath (Join-Path $workspacePath 'artifacts') -File -Filter '*.apk' |
    Where-Object { $_.Name -match '^MyPocketFinance-(\d+\.\d+\.\d+)\.apk$' } |
    Sort-Object { [version]($_.BaseName -replace '^MyPocketFinance-', '') } -Descending
@($artifacts | Select-Object -Skip 2) | ForEach-Object { $candidates.Add($_) }
Get-ChildItem -LiteralPath (Join-Path $workspacePath '.tooling') -File | Where-Object {
    $_.Name -match '^(jdk|gradle|cmdline-tools)\.zip$' -or
    $_.Name -match '^(updater.*|v\d+-baseline)\.apk$' -or
    $_.Name -match '^(publish-v\d+|verify-v\d+-apk|test-v\d+[^.]*|pull-v\d+-screens|capture-v\d+)\.ps1$' -or
    $_.Name -match '^v\d+-(emulator.*|gradle-threads|oldjava-threads)\.log$' -or
    $_.Name -match '^(mpf-v\d+.*|preview-.*|v\d+-first.*)\.xml$'
} | ForEach-Object { $candidates.Add($_) }
if ($ValidationHistory) {
    $retained = @($artifacts | Select-Object -First 2)
    if ($retained.Count -lt 2) { throw 'Keep two formal APK versions before pruning validation history' }
    $cutoff = [version]($retained[-1].BaseName -replace '^MyPocketFinance-', '')
    function Recorded-Version([string]$name, [bool]$inValidation) {
        if ($name -match '^(?:release-)?v(\d+\.\d+\.\d+)-(?:reports(?:\.zip)?|validation\.json|result\.json)$') { return [version]$Matches[1] }
        if ($inValidation -and $name -match '^v(\d+\.\d+\.\d+)-(?:[\w-]+\.log|(?:github-)?ci\.json|rerun-cases\.txt)$') {
            return [version]$Matches[1]
        }
        # Legacy compact version prefixes are exactly three digits; unknown formats stay untouched.
        if ($name -match '^(?:task-|release-)?v(\d)(\d)(\d)(?:-[\w\-]+\.(?:log|png|txt|xml)|-contract\.md|\.md|-result\.json|-github-ci\.json)$') {
            return [version]('{0}.{1}.{2}' -f $Matches[1],$Matches[2],$Matches[3])
        }
        return $null
    }
    foreach ($relative in @('.tooling', '.tooling/validation')) {
        $directory = Join-Path $workspacePath $relative
        if (Test-Path -LiteralPath $directory) {
            Get-ChildItem -LiteralPath $directory -Force | ForEach-Object {
                $version = Recorded-Version $_.Name ($relative -eq '.tooling/validation')
                if ($version -and $version -lt $cutoff -and $_.Name -notmatch '(support|github-cleanup)' -and
                    (!$_.PSIsContainer -or $_.Name -match '^v\d+\.\d+\.\d+-reports$')) { $candidates.Add($_) }
            }
        }
    }
}
# Preserve the newest screenshot for each named workflow, including older unique coverage.
Get-ChildItem -LiteralPath (Join-Path $workspacePath '.tooling') -File -Filter 'v*.png' |
    Where-Object { $_.Name -match '^v\d+-' } |
    Group-Object { $_.Name -replace '^v\d+-', '' } |
    ForEach-Object { $_.Group | Sort-Object Name -Descending | Select-Object -Skip 1 } |
    ForEach-Object { $candidates.Add($_) }
if ($BuildOutputs) {
    foreach ($relative in @('app/build', 'core/build', 'build', '.kotlin', '.tooling/cmdline-expanded', '.tooling/validation/updater-readback.apk')) {
        $path = Join-Path $workspacePath $relative
        if (Test-Path -LiteralPath $path) { $candidates.Add((Get-Item -LiteralPath $path -Force)) }
    }
}
$plan = foreach ($item in ($candidates | Sort-Object FullName -Unique)) {
    Assert-LocalPath $item.FullName
    if ($item.PSIsContainer) {
        $children = Get-ChildItem -LiteralPath $item.FullName -Recurse -Force
        if ($children | Where-Object { $_.Attributes -band [IO.FileAttributes]::ReparsePoint }) { throw 'Cleanup directory contains a link' }
        $bytes = ($children | Where-Object { !$_.PSIsContainer } | Measure-Object Length -Sum).Sum
    } else { $bytes = $item.Length }
    [pscustomobject]@{Path=$item.FullName;Bytes=[long]$bytes;Directory=$item.PSIsContainer}
}
if ($Apply) {
    $recordDirectory = Join-Path $workspacePath '.tooling/validation'
    New-Item -ItemType Directory -Force $recordDirectory | Out-Null
    $plan | ConvertTo-Json -Depth 3 | Set-Content (Join-Path $recordDirectory ('cleanup-' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmss') + '.json')) -Encoding UTF8
    foreach ($item in $plan) {
        Assert-LocalPath $item.Path
        if ($item.Directory) { Remove-Item -LiteralPath $item.Path -Recurse -Force }
        else { Remove-Item -LiteralPath $item.Path -Force }
    }
}
[pscustomobject]@{Applied=[bool]$Apply;Targets=@($plan).Count;MiB=[math]::Round(($plan|Measure-Object Bytes -Sum).Sum/1MB,1);RetainedAPKs=@($artifacts|Select-Object -First 2 -ExpandProperty Name)} | ConvertTo-Json -Compress
if (!$Apply) { $plan | Select-Object @{n='RelativePath';e={$_.Path.Substring($prefix.Length)}},Bytes }
