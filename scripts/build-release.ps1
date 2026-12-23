param()
$ErrorActionPreference = 'Stop'
$workspacePath = Split-Path $PSScriptRoot -Parent
$toolPath = Join-Path $workspacePath '.tooling'
$secretPath = Join-Path $workspacePath '.secrets'
New-Item -ItemType Directory -Force -Path $secretPath | Out-Null
$env:JAVA_HOME = (Get-ChildItem (Join-Path $toolPath 'jdk') -Directory | Select-Object -First 1).FullName
$env:ANDROID_HOME = Join-Path $toolPath 'android-sdk'
$env:GRADLE_USER_HOME = Join-Path $toolPath 'gradle-cache'
$env:ANDROID_USER_HOME = Join-Path $toolPath 'android-user'
$env:MPF_KEYSTORE_PATH = Join-Path $secretPath 'mypocketfinance-release.p12'
$passwordPath = Join-Path $secretPath 'signing-password.dpapi'
if (!(Test-Path $env:MPF_KEYSTORE_PATH) -or !(Test-Path $passwordPath)) {
    throw 'Install the release signing identity first. Never regenerate it automatically.'
}
$securePassword = Get-Content -LiteralPath $passwordPath | ConvertTo-SecureString
$credential = New-Object Management.Automation.PSCredential('signing', $securePassword)
$env:MPF_KEYSTORE_PASSWORD = $credential.GetNetworkCredential().Password
try {
    $releaseTasks = @(':core:test', ':app:assembleRelease', ':app:lintRelease')
    & (Join-Path $workspacePath 'gradlew.bat') --max-workers=3 @releaseTasks
    if ($LASTEXITCODE -ne 0) { throw 'Release validation failed' }
    $artifactPath = Join-Path $workspacePath 'artifacts'
    New-Item -ItemType Directory -Force -Path $artifactPath | Out-Null
    $metadata = Get-Content (Join-Path $workspacePath 'app/build/outputs/apk/release/output-metadata.json') -Raw | ConvertFrom-Json
    $apkName = 'MyPocketFinance-{0}.apk' -f $metadata.elements[0].versionName
    Copy-Item -LiteralPath (Join-Path $workspacePath 'app\build\outputs\apk\release\app-release.apk') -Destination (Join-Path $artifactPath $apkName)
    & (Join-Path $env:ANDROID_HOME 'build-tools\35.0.0\apksigner.bat') verify --verbose --print-certs (Join-Path $artifactPath $apkName)
    if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed' }
    $digest = (Get-FileHash (Join-Path $artifactPath $apkName) -Algorithm SHA256).Hash.ToLowerInvariant()
    "$digest  $apkName" | Set-Content (Join-Path $artifactPath 'SHA256SUMS.txt') -Encoding ascii
} finally {
    Remove-Item Env:MPF_KEYSTORE_PASSWORD -ErrorAction SilentlyContinue
    $password = $null; $credential = $null; $securePassword = $null
}
