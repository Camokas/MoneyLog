# Builds moneylog.apk using only the tools inside .toolchain.
#   .\build.ps1                        release APK
#   .\build.ps1 -Test                  run all tests first
#   .\build.ps1 -Test -Screenshots     also save screen images to app\build\screenshots
#   .\build.ps1 -Tasks ':app:compileDebugKotlin'   run chosen Gradle tasks instead
param([switch]$Test, [switch]$Screenshots, [string[]]$Tasks)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$tc = Join-Path $root '.toolchain'

$env:JAVA_HOME = Join-Path $tc 'jdk'
$env:ANDROID_HOME = Join-Path $tc 'sdk'
$env:ANDROID_USER_HOME = Join-Path $tc 'android-home'
$env:GRADLE_USER_HOME = Join-Path $tc 'gradle-home'
$gradle = Join-Path $tc 'gradle\bin\gradle.bat'

$release = -not $Tasks
if (-not $Tasks) {
    $Tasks = @()
    if ($Test) { $Tasks += ':app:testDebugUnitTest' }
    $Tasks += ':app:assembleRelease'
}
if ($Screenshots) { $Tasks += '-Proborazzi.test.record=true' }

& $gradle -p $root --console=plain @Tasks
if ($LASTEXITCODE -ne 0) { throw "Gradle failed with exit code $LASTEXITCODE" }

if ($release) {
    $apk = Join-Path $root 'app\build\outputs\apk\release\app-release.apk'
    Copy-Item $apk (Join-Path $root 'moneylog.apk') -Force
    Write-Host "OK -> $(Join-Path $root 'moneylog.apk')"
}
