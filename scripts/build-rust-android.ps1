#Requires -Version 5.1
Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$RootDir = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$RustDir = Join-Path $RootDir "rust-core"
$JniOut = Join-Path $RootDir "android-app\app\src\main\jniLibs"
$KtOut = Join-Path $RootDir "android-app\app\src\main\java"

# Auto-detect D:\DevTools defaults when environment variables are unset.
if (-not $env:RUSTUP_HOME -and (Test-Path "D:\DevTools\life-first-rust-20261211\rustup")) {
    $env:RUSTUP_HOME = "D:\DevTools\life-first-rust-20261211\rustup"
}
if (-not $env:CARGO_HOME -and (Test-Path "D:\DevTools\life-first-rust-20261211\cargo")) {
    $env:CARGO_HOME = "D:\DevTools\life-first-rust-20261211\cargo"
}
if ($env:CARGO_HOME) {
    $cargoBin = Join-Path $env:CARGO_HOME "bin"
    if ((Test-Path $cargoBin) -and -not (($env:PATH -split ';') -contains $cargoBin)) {
        $env:PATH = "$cargoBin;$env:PATH"
    }
}
if (-not $env:ANDROID_HOME -and (Test-Path "D:\DevTools\android-sdk")) {
    $env:ANDROID_HOME = "D:\DevTools\android-sdk"
}
if (-not $env:ANDROID_NDK_HOME) {
    if ($env:ANDROID_HOME -and (Test-Path (Join-Path $env:ANDROID_HOME "ndk\27.2.12479018"))) {
        $env:ANDROID_NDK_HOME = Join-Path $env:ANDROID_HOME "ndk\27.2.12479018"
    } elseif (Test-Path "D:\DevTools\android-sdk\ndk\27.2.12479018") {
        $env:ANDROID_NDK_HOME = "D:\DevTools\android-sdk\ndk\27.2.12479018"
    }
}

if (-not $env:ANDROID_NDK_HOME -or -not (Test-Path $env:ANDROID_NDK_HOME)) {
    throw "ANDROID_NDK_HOME is not set or does not exist: '$env:ANDROID_NDK_HOME'"
}

New-Item -ItemType Directory -Path $JniOut -Force | Out-Null
New-Item -ItemType Directory -Path $KtOut -Force | Out-Null

Push-Location $RustDir
try {
    Write-Host "[1/2] Building Rust core for arm64-v8a (NDK: $env:ANDROID_NDK_HOME)..."
    cargo ndk -t arm64-v8a -o $JniOut build --release
    if ($LASTEXITCODE -ne 0) {
        throw "cargo ndk build failed with exit code $LASTEXITCODE"
    }

    $SoPath = Join-Path $JniOut "arm64-v8a\libiwut_core.so"
    if (-not (Test-Path $SoPath)) {
        throw "Expected native library not found: $SoPath"
    }

    Write-Host "[2/2] Building unstripped host cdylib and generating UniFFI Kotlin bindings..."
    # Release arm64-v8a .so uses `strip = true`, which breaks uniffi-bindgen 0.28 ELF metadata discovery
    # (exits 0 with zero generated files). Generate Kotlin bindings from the unstripped host cdylib.
    cargo build --lib
    if ($LASTEXITCODE -ne 0) {
        throw "host cargo build --lib failed with exit code $LASTEXITCODE"
    }
    $HostLib = Join-Path $RustDir "target\debug\iwut_core.dll"
    if (-not (Test-Path $HostLib)) {
        throw "Expected host library not found: $HostLib"
    }
    cargo run --bin uniffi-bindgen -- generate `
        --library $HostLib `
        --language kotlin `
        --out-dir $KtOut
    if ($LASTEXITCODE -ne 0) {
        throw "uniffi-bindgen generation failed with exit code $LASTEXITCODE"
    }
    $KtFile = Join-Path $KtOut "uniffi\iwut_core\iwut_core.kt"
    if (-not (Test-Path $KtFile)) {
        throw "Expected generated Kotlin binding not found: $KtFile"
    }

    Write-Host "Done. Native library -> $SoPath"
    Write-Host "Done. Kotlin bindings -> $KtFile"
} finally {
    Pop-Location
}
