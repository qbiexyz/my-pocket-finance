param([Parameter(Mandatory=$true)][ValidatePattern('^\d+\.\d+\.\d+$')][string]$currentVersion)
Set-Location (Split-Path $PSScriptRoot -Parent)
New-Item -ItemType Directory -Force .tooling/validation | Out-Null
$downloadName = 'validation/updater-readback.apk'
$ErrorActionPreference = 'Stop'
$javaPath = (Get-ChildItem .tooling/jdk -Directory | Select-Object -First 1).FullName
$cachePath = Join-Path (Get-Location) '.tooling/gradle-cache/caches/modules-2/files-2.1'
$runtimeJars = @(
    Get-ChildItem "$cachePath/org.jetbrains.kotlin/kotlin-stdlib/2.1.20" -Recurse -Filter '*.jar'
    Get-ChildItem "$cachePath/org.jetbrains.kotlinx/kotlinx-serialization-core-jvm/1.8.1" -Recurse -Filter '*.jar'
    Get-ChildItem "$cachePath/org.jetbrains.kotlinx/kotlinx-serialization-json-jvm/1.8.1" -Recurse -Filter '*.jar'
)
$classpath = (@((Join-Path (Get-Location) 'core/build/libs/core.jar'), (Join-Path (Get-Location) '.tooling/validation')) + @($runtimeJars.FullName)) -join [IO.Path]::PathSeparator
& "$javaPath/bin/javac.exe" -encoding UTF-8 -cp $classpath -d .tooling/validation scripts/VerifyRelease.java
if ($LASTEXITCODE -ne 0) { throw 'Readback helper compilation failed' }
& "$javaPath/bin/java.exe" -cp $classpath VerifyRelease $currentVersion (Join-Path '.tooling' $downloadName)
if ($LASTEXITCODE -ne 0) { throw 'Updater live readback failed' }
$metadata = Get-Content app/build/outputs/apk/release/output-metadata.json -Raw | ConvertFrom-Json
$localApk = Join-Path artifacts ('MyPocketFinance-' + $metadata.elements[0].versionName + '.apk')
if ((Get-FileHash $localApk -Algorithm SHA256).Hash -ne (Get-FileHash (Join-Path '.tooling' $downloadName) -Algorithm SHA256).Hash) {
    throw 'Downloaded release differs from the validated local APK'
}
Write-Output 'Downloaded APK matches the validated local artifact.'
