# Build the exploit and runtime helpers for arm64 Android (Windows / PowerShell).
#   .\build.ps1 -Ndk "C:\path\to\android-ndk"
# or set $env:NDK first.
param([string]$Ndk = $env:NDK)

if (-not $Ndk) { throw "Set NDK or pass -Ndk <android-ndk>" }

$tc      = Join-Path $Ndk "toolchains\llvm\prebuilt\windows-x86_64"
$cc      = Join-Path $tc "bin\clang.exe"
$sysroot = Join-Path $tc "sysroot"
if (-not (Test-Path $cc)) { throw "missing $cc" }

New-Item -ItemType Directory -Force bin | Out-Null

$common = @("--target=aarch64-linux-android34", "--sysroot=$sysroot", "-static", "-O2", "-Wall")

& $cc @common -pthread timer_clean.c -o bin/timer
if ($LASTEXITCODE -ne 0) { throw "timer build failed" }
& $cc @common tools/submount.c -o bin/submount
if ($LASTEXITCODE -ne 0) { throw "submount build failed" }
& $cc @common tools/asuid.c -o bin/asuid
if ($LASTEXITCODE -ne 0) { throw "asuid build failed" }
& $cc @common tools/fixdir.c -o bin/fixdir
if ($LASTEXITCODE -ne 0) { throw "fixdir build failed" }
& $cc @common tools/rb_daemon.c -o bin/rb_daemon
if ($LASTEXITCODE -ne 0) { throw "rb_daemon build failed" }
& $cc @common tools/rb_su.c -o bin/rb_su
if ($LASTEXITCODE -ne 0) { throw "rb_su build failed" }

$shim = @("--target=aarch64-linux-android34", "--sysroot=$sysroot", "-shared", "-fPIC",
          "-nostdlib", "-fno-stack-protector", "-O2", "-Wall")
& $cc @shim tools/librootbeer_su.c -o bin/librootbeer_su.so
if ($LASTEXITCODE -ne 0) { throw "librootbeer_su build failed" }

Write-Host "built: bin/timer bin/submount bin/asuid bin/fixdir bin/rb_daemon bin/rb_su bin/librootbeer_su.so"
