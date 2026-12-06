# Local build helper for this machine.
#
# Why this exists instead of just calling gradlew.bat:
#  1. JAVA_HOME on this box points at a deleted EA JDK, so it is pinned here.
#  2. The sandbox cannot write C:\Users\<user>\.gradle, so GRADLE_USER_HOME is local.
#  3. gradlew.bat dies on "Couldn't open current thread, error = 5" (blocked native
#     file-watcher handle), so we invoke the already-downloaded distribution directly.
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path

$jdk = "C:\Program Files\Eclipse Adoptium\jdk-21.0.12.101-hotspot"
$sdk = "C:\Users\casut\AppData\Local\Android\Sdk"

if (-not (Test-Path "$jdk\bin\java.exe")) { throw "JDK not found: $jdk" }
if (-not (Test-Path "$sdk\platforms")) { throw "Android SDK not found: $sdk" }

$env:JAVA_HOME = $jdk
$env:ANDROID_HOME = $sdk
$env:ANDROID_SDK_ROOT = $sdk
$env:GRADLE_USER_HOME = Join-Path $root ".gradle-home"
New-Item -ItemType Directory -Force -Path $env:GRADLE_USER_HOME | Out-Null

# Prefer the unpacked distribution; fall back to the wrapper only if it is missing.
$gradleBat = Get-ChildItem -Path (Join-Path $env:GRADLE_USER_HOME "wrapper\dists") -Recurse -Filter "gradle.bat" -ErrorAction SilentlyContinue |
    Where-Object { $_.FullName -match "\\bin\\gradle\.bat$" } |
    Select-Object -First 1 -ExpandProperty FullName

if ($gradleBat) {
    $exe = $gradleBat
    $gradleArgs = @("--no-daemon", "--console=plain") + $args
} else {
    $exe = Join-Path $root "gradlew.bat"
    $gradleArgs = @("--console=plain") + $args
}

Write-Host ">> $exe $($gradleArgs -join ' ')" -ForegroundColor DarkGray
Set-Location $root
& $exe @gradleArgs
exit $LASTEXITCODE
