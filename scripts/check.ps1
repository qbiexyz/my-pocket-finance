param()
$ErrorActionPreference = 'Stop'
$workspacePath = Split-Path $PSScriptRoot -Parent
$toolPath = Join-Path $workspacePath '.tooling'
$env:JAVA_HOME = (Get-ChildItem (Join-Path $toolPath 'jdk') -Directory | Select-Object -First 1).FullName
$env:ANDROID_HOME = Join-Path $toolPath 'android-sdk'
$env:GRADLE_USER_HOME = Join-Path $toolPath 'gradle-cache'
$env:ANDROID_USER_HOME = Join-Path $toolPath 'android-user'
& (Join-Path $workspacePath 'gradlew.bat') --no-daemon :core:test :app:assembleDebug :app:lintDebug :app:assembleDebugAndroidTest
exit $LASTEXITCODE
