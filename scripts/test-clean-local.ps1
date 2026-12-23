param()
$ErrorActionPreference = 'Stop'
$workspacePath = [IO.Path]::GetFullPath((Split-Path $PSScriptRoot -Parent))
$fixturePath = Join-Path $workspacePath ('.tooling/validation/cleanup-fixture-' + [guid]::NewGuid().ToString('N'))
$protectedDirectories = @('.private', '.secrets', '.tooling/android-sdk', '.tooling/avd', '.tooling/github-cleanup-evidence')
foreach ($relative in (@('scripts', 'artifacts', '.tooling') + $protectedDirectories)) {
    New-Item -ItemType Directory -Force (Join-Path $fixturePath $relative) | Out-Null
}
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'clean-local.ps1') -Destination (Join-Path $fixturePath 'scripts/clean-local.ps1')
foreach ($relative in $protectedDirectories) { Set-Content (Join-Path $fixturePath ($relative + '/sentinel.txt')) 'preserve' }
foreach ($version in @('0.6.3','0.6.4','0.7.0')) { Set-Content (Join-Path $fixturePath ('artifacts/MyPocketFinance-' + $version + '.apk')) 'synthetic APK placeholder' }
Set-Content (Join-Path $fixturePath '.tooling/jdk.zip') 'synthetic archive'
Set-Content (Join-Path $fixturePath '.tooling/unknown-file.txt') 'preserve'
$before = (Get-ChildItem $fixturePath -Recurse -File).Count
& (Join-Path $fixturePath 'scripts/clean-local.ps1') | Out-Null
if ((Get-ChildItem $fixturePath -Recurse -File).Count -ne $before) { throw 'Dry run modified files' }
& (Join-Path $fixturePath 'scripts/clean-local.ps1') -Apply | Out-Null
if (Test-Path (Join-Path $fixturePath 'artifacts/MyPocketFinance-0.6.3.apk')) { throw 'Old APK was not cleaned' }
if (Test-Path (Join-Path $fixturePath '.tooling/jdk.zip')) { throw 'Installer archive was not cleaned' }
foreach ($version in @('0.6.4','0.7.0')) {
    if (!(Test-Path (Join-Path $fixturePath ('artifacts/MyPocketFinance-' + $version + '.apk')))) { throw 'Recent APK was removed' }
}
foreach ($relative in $protectedDirectories) {
    if ((Get-Content (Join-Path $fixturePath ($relative + '/sentinel.txt'))) -ne 'preserve') { throw 'Protected file changed' }
}
if (!(Test-Path (Join-Path $fixturePath '.tooling/unknown-file.txt'))) { throw 'Unknown file was removed' }
# History pruning must keep both retained release versions, future work and unknown financial files.
New-Item -ItemType Directory -Force (Join-Path $fixturePath '.tooling/validation') | Out-Null
foreach ($relative in @('.tooling/v063-old.png', '.tooling/task-v063.md', '.tooling/validation/v0.6.3-reports.zip', '.tooling/v064-keep.log', '.tooling/validation/v070-current.png', '.tooling/validation/v080-future.log', '.tooling/v063-ledger.json', '.tooling/v063-support-evidence.txt')) {
    Set-Content (Join-Path $fixturePath $relative) 'synthetic proof'
}
$oldLog = '.tooling/validation/v0.6.3-device.log'
$keepLogs = @('.tooling/validation/v0.6.4-device.log', '.tooling/v0.6.3-device.log',
    '.tooling/validation/v0.6.3-github-support.log', '.tooling/validation/v0.6.3-ledger.xlsx')
foreach ($relative in (@($oldLog) + $keepLogs)) {
    Set-Content -LiteralPath (Join-Path $fixturePath $relative) 'synthetic proof'
}
& (Join-Path $fixturePath 'scripts/clean-local.ps1') -ValidationHistory | Out-Null
if (!(Test-Path (Join-Path $fixturePath '.tooling/v063-old.png'))) { throw 'History preview modified files' }
& (Join-Path $fixturePath 'scripts/clean-local.ps1') -Apply -ValidationHistory | Out-Null
foreach ($relative in @('.tooling/v063-old.png', '.tooling/task-v063.md', '.tooling/validation/v0.6.3-reports.zip', $oldLog)) {
    if (Test-Path (Join-Path $fixturePath $relative)) { throw 'Obsolete validation file was retained' }
}
foreach ($relative in (@('.tooling/v064-keep.log', '.tooling/validation/v070-current.png', '.tooling/validation/v080-future.log', '.tooling/v063-ledger.json', '.tooling/v063-support-evidence.txt') + $keepLogs)) {
    if (!(Test-Path (Join-Path $fixturePath $relative))) { throw 'Protected/current/unknown proof was removed' }
}
$downloadCopy = Join-Path $fixturePath '.tooling/validation/updater-readback.apk'
Set-Content -LiteralPath $downloadCopy 'duplicate verified download'
& (Join-Path $fixturePath 'scripts/clean-local.ps1') -Apply -BuildOutputs | Out-Null
if (Test-Path -LiteralPath $downloadCopy) { throw 'Duplicate updater validation APK was retained' }
# A candidate directory containing a junction must be rejected before recursive deletion.
New-Item -ItemType Directory -Force (Join-Path $fixturePath 'app') | Out-Null
$junctionPath = Join-Path $fixturePath 'app/build'
New-Item -ItemType Junction -Path $junctionPath -Target (Join-Path $fixturePath '.private') | Out-Null
$rejected = $false
try { & (Join-Path $fixturePath 'scripts/clean-local.ps1') -Apply -BuildOutputs | Out-Null }
catch { $rejected = $_.Exception.Message -eq 'Cleanup does not follow links' }
if (!$rejected) { throw 'Cleanup did not reject the junction' }
if (!(Test-Path (Join-Path $fixturePath '.private/sentinel.txt'))) { throw 'Junction target was changed' }
# Remove only the link, then verify the fixture's absolute location before removing it.
[IO.Directory]::Delete($junctionPath)
$resolved = [IO.Path]::GetFullPath($fixturePath)
$expectedPrefix = (Join-Path $workspacePath '.tooling/validation/cleanup-fixture-')
if (!$resolved.StartsWith($expectedPrefix, [StringComparison]::OrdinalIgnoreCase)) { throw 'Unexpected fixture location' }
Remove-Item -LiteralPath $resolved -Recurse -Force
Write-Output 'Cleanup checks PASS: preview, APK/proof retention, future work, protected data, unknown financial files, junction rejection.'
