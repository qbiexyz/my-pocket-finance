param([Parameter(Mandatory=$true)][ValidatePattern('^[0-9a-f]{40}$')][string]$targetCommit)
Set-Location (Split-Path $PSScriptRoot -Parent)
$metadata = Get-Content app/build/outputs/apk/release/output-metadata.json -Raw | ConvertFrom-Json
$version = [string]$metadata.elements[0].versionName
if ($version -notmatch '^\d+\.\d+\.\d+$') { throw 'Invalid release version' }
$tagName = 'v' + $version
$apkName = 'MyPocketFinance-' + $version + '.apk'
$expectedHash = (Get-FileHash (Join-Path 'artifacts' $apkName) -Algorithm SHA256).Hash.ToLowerInvariant()
if ((Get-Content artifacts/SHA256SUMS.txt -Raw).Trim() -ne "$expectedHash  $apkName") { throw 'Stale release checksum file' }
if ((git rev-parse HEAD).Trim() -ne $targetCommit -or @(git status --porcelain).Count -ne 0) { throw 'Release requires the clean reviewed commit' }
$ErrorActionPreference = 'Stop'
$repoApi = 'https://api.github.com/repos/qbiexyz/my-pocket-finance'

$credentialLines = @("protocol=https`nhost=github.com`nusername=qbiexyz`n`n" | git -c credential.interactive=false credential fill)
if ($LASTEXITCODE -ne 0) { throw 'GitHub credential unavailable' }
$tokenLine = $credentialLines | Where-Object { $_.StartsWith('password=') } | Select-Object -First 1
if (!$tokenLine) { throw 'GitHub credential unavailable' }
$headers = @{Authorization=('Bearer ' + $tokenLine.Substring(9)); Accept='application/vnd.github+json'; 'X-GitHub-Api-Version'='2022-11-28'; 'User-Agent'='MyPocketFinance-release'}
try {
    $repo = Invoke-RestMethod -Uri $repoApi -Headers $headers -MaximumRedirection 0
    if ($repo.private -ne $false -or $repo.archived -or $repo.full_name -ne 'qbiexyz/my-pocket-finance') { throw 'Unexpected repository visibility or identity' }
    $head = Invoke-RestMethod -Uri "$repoApi/git/ref/heads/main" -Headers $headers -MaximumRedirection 0
    if ($head.object.sha -ne $targetCommit) { throw 'Remote main no longer matches the reviewed commit' }
    $allReleases = Invoke-RestMethod -Uri "$repoApi/releases?per_page=100" -Headers $headers -MaximumRedirection 0
    $matching = @($allReleases | Where-Object { $_.tag_name -eq $tagName })
    if ($matching.Count -gt 1) { throw 'Multiple matching releases' }
    if ($matching.Count -eq 1) {
        $release = $matching[0]
        if (!$release.draft) { throw 'Release is already published; inspect it before any further action' }
        if ($release.target_commitish -ne $targetCommit) { throw 'Existing draft targets a different commit' }
    } else {
        $body = @{tag_name=$tagName; target_commitish=$targetCommit; name=("口袋帳本 " + $tagName); body=([IO.File]::ReadAllText((Join-Path (Get-Location) ("docs/releases/release-" + $tagName + ".md")))); draft=$true; prerelease=$false} | ConvertTo-Json
        if (($body | ConvertFrom-Json).body -isnot [string]) { throw 'Release description must be a JSON string' }
        $release = Invoke-RestMethod -Method Post -Uri "$repoApi/releases" -Headers $headers -Body ([Text.Encoding]::UTF8.GetBytes($body)) -ContentType 'application/json' -MaximumRedirection 0
    }
    foreach ($name in @($apkName,'SHA256SUMS.txt')) {
        $localFile = Get-Item (Join-Path 'artifacts' $name)
        $digest = 'sha256:' + (Get-FileHash $localFile.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
        $existing = @($release.assets | Where-Object { $_.name -eq $name })
        if ($existing.Count -gt 1) { throw 'Duplicate release assets' }
        if ($existing.Count -eq 1) {
            $asset = $existing[0]
        } else {
            $assetUri = "https://uploads.github.com/repos/qbiexyz/my-pocket-finance/releases/$($release.id)/assets?name=$name"
            $contentType = if ($name.EndsWith('.apk')) { 'application/vnd.android.package-archive' } else { 'text/plain' }
            $asset = Invoke-RestMethod -Method Post -Uri $assetUri -Headers $headers -InFile $localFile.FullName -ContentType $contentType -MaximumRedirection 0 -TimeoutSec 180
        }
        if ($asset.state -ne 'uploaded' -or $asset.size -ne $localFile.Length -or $asset.digest -ne $digest) { throw "Release asset verification failed: $name" }
        Write-Output "Uploaded and SHA-256 verified: $name"
    }
    $verified = Invoke-RestMethod -Uri "$repoApi/releases/$($release.id)" -Headers $headers -MaximumRedirection 0
    if (@($verified.assets).Count -ne 2) { throw 'Unexpected release asset count' }
    foreach ($asset in $verified.assets) {
        $localPath = Join-Path 'artifacts' $asset.name
        if (!(Test-Path -LiteralPath $localPath)) { throw 'Unknown release asset' }
        if ($asset.digest -ne ('sha256:' + (Get-FileHash $localPath -Algorithm SHA256).Hash.ToLowerInvariant())) { throw 'Read-back hash mismatch' }
    }
    $publishBody = @{tag_name=$tagName; target_commitish=$targetCommit; name=$verified.name; body=$verified.body; draft=$false; prerelease=$false; make_latest='true'} | ConvertTo-Json
    $published = Invoke-RestMethod -Method Patch -Uri "$repoApi/releases/$($release.id)" -Headers $headers -Body ([Text.Encoding]::UTF8.GetBytes($publishBody)) -ContentType 'application/json' -MaximumRedirection 0
    $final = Invoke-RestMethod -Uri "$repoApi/releases/tags/$tagName" -Headers $headers -MaximumRedirection 0
    $tag = Invoke-RestMethod -Uri "$repoApi/git/ref/tags/$tagName" -Headers $headers -MaximumRedirection 0
    if ($final.draft -or !$final.published_at -or $tag.object.sha -ne $targetCommit -or $final.name -ne $verified.name -or $final.body -ne $verified.body) { throw 'Published release or tag verification failed' }
    $finalRepo = Invoke-RestMethod -Uri $repoApi -Headers $headers -MaximumRedirection 0
    if ($finalRepo.private -ne $false) { throw 'Repository visibility unexpectedly changed' }
    $result = @{Private=$finalRepo.private; Release=$final.html_url; Tag=$final.tag_name; Commit=$tag.object.sha; PublishedAt=$final.published_at; Assets=@($final.assets | Select-Object name,browser_download_url,size,digest)}
    $result | ConvertTo-Json -Depth 5 | Set-Content (Join-Path .tooling ("release-" + $tagName + "-result.json")) -Encoding UTF8
    $result | ConvertTo-Json -Depth 5
} catch {
    if ($_.ErrorDetails.Message) {
        try {
            $failureDetails = $_.ErrorDetails.Message | ConvertFrom-Json
            $failureDetails.errors | Select-Object resource,field,code | ConvertTo-Json -Depth 3 | Write-Output
        } catch { Write-Output 'No structured API error details available.' }
    }
    if ($_.Exception.Response) { throw "GitHub release request failed with HTTP $([int]$_.Exception.Response.StatusCode); credentials were not printed." }
    throw
} finally {
    $headers=$null; $tokenLine=$null; $credentialLines=$null
}
