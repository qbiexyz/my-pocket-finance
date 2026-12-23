param()
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
function Download-VerifiedSource($Uri, $Destination) {
    & curl.exe --fail --location --silent --show-error --connect-timeout 20 --max-time 600 --retry 2 --output $Destination $Uri
    if ($LASTEXITCODE -ne 0) { throw "Download failed: $Uri" }
}
$workspacePath = Split-Path $PSScriptRoot -Parent
$toolPath = Join-Path $workspacePath '.tooling'
New-Item -ItemType Directory -Force -Path $toolPath | Out-Null
$jdkAssets = Invoke-RestMethod 'https://api.adoptium.net/v3/assets/latest/17/hotspot?architecture=x64&image_type=jdk&os=windows'
$jdkPackage = $jdkAssets[0].binary.package
$jdkZip = Join-Path $toolPath 'jdk.zip'
if (!(Test-Path (Join-Path $toolPath 'jdk'))) {
    Download-VerifiedSource $jdkPackage.link $jdkZip
    if ((Get-FileHash $jdkZip -Algorithm SHA256).Hash -ne $jdkPackage.checksum) { throw 'JDK checksum mismatch' }
    Expand-Archive $jdkZip (Join-Path $toolPath 'jdk')
}
$gradleZip = Join-Path $toolPath 'gradle.zip'
if (!(Test-Path (Join-Path $toolPath 'gradle-8.11.1'))) {
    Download-VerifiedSource 'https://services.gradle.org/distributions/gradle-8.11.1-bin.zip' $gradleZip
    $gradleHash = (Invoke-RestMethod 'https://services.gradle.org/distributions/gradle-8.11.1-bin.zip.sha256').Trim()
    if ((Get-FileHash $gradleZip -Algorithm SHA256).Hash -ne $gradleHash) { throw 'Gradle checksum mismatch' }
    Expand-Archive $gradleZip $toolPath
}
$sdkPath = Join-Path $toolPath 'android-sdk'
if (!(Test-Path (Join-Path $sdkPath 'cmdline-tools\latest\bin\sdkmanager.bat'))) {
    [xml]$sdkIndex = (Invoke-WebRequest -UseBasicParsing 'https://dl.google.com/android/repository/repository2-1.xml').Content
    $sdkPackage = $sdkIndex.SelectSingleNode('//*[local-name()="remotePackage" and @path="cmdline-tools;12.0"]')
    $sdkArchive = $sdkPackage.archives.archive | Where-Object { $_.'host-os' -eq 'windows' } | Select-Object -First 1
    if (!$sdkArchive) { throw 'Official command-line tools package unavailable' }
    $sdkZip = Join-Path $toolPath 'cmdline-tools.zip'
    Download-VerifiedSource ('https://dl.google.com/android/repository/' + $sdkArchive.complete.url) $sdkZip
    if ((Get-FileHash $sdkZip -Algorithm SHA1).Hash -ne [string]$sdkArchive.complete.checksum) { throw 'SDK tools checksum mismatch' }
    Expand-Archive $sdkZip (Join-Path $toolPath 'cmdline-expanded')
    New-Item -ItemType Directory -Force -Path (Join-Path $sdkPath 'cmdline-tools') | Out-Null
    $sourcePath = [IO.Path]::GetFullPath((Join-Path $toolPath 'cmdline-expanded\cmdline-tools'))
    $targetPath = [IO.Path]::GetFullPath((Join-Path $sdkPath 'cmdline-tools\latest'))
    if (!$sourcePath.StartsWith($workspacePath + '\') -or !$targetPath.StartsWith($workspacePath + '\')) { throw 'Tool path outside workspace' }
    Move-Item -LiteralPath $sourcePath -Destination $targetPath
}
$env:JAVA_HOME = (Get-ChildItem (Join-Path $toolPath 'jdk') -Directory | Select-Object -First 1).FullName
$env:ANDROID_HOME = $sdkPath
$env:GRADLE_USER_HOME = Join-Path $toolPath 'gradle-cache'
$env:ANDROID_USER_HOME = Join-Path $toolPath 'android-user'
$sdkManager = Join-Path $sdkPath 'cmdline-tools\latest\bin\sdkmanager.bat'
1..100 | ForEach-Object { 'y' } | & $sdkManager "--sdk_root=$sdkPath" --licenses | Out-Null
& $sdkManager "--sdk_root=$sdkPath" 'platform-tools' 'platforms;android-35' 'build-tools;35.0.0'
if ($LASTEXITCODE -ne 0) { throw 'Android SDK installation failed' }
('sdk.dir=' + $sdkPath.Replace('\','/')) | Set-Content (Join-Path $workspacePath 'local.properties') -Encoding utf8
& (Join-Path $toolPath 'gradle-8.11.1\bin\gradle.bat') --no-daemon wrapper --gradle-version 8.11.1
if ($LASTEXITCODE -ne 0) { throw 'Gradle wrapper generation failed' }
