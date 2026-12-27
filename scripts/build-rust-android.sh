#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUST_DIR="$ROOT_DIR/rust-core"
JNI_OUT="$ROOT_DIR/android-app/app/src/main/jniLibs"
KT_OUT="$ROOT_DIR/android-app/app/src/main/java"

# Auto-detect D:\DevTools defaults (Git Bash / MSYS2) when env vars are unset.
if [[ -z "${RUSTUP_HOME:-}" && -d "/d/DevTools/life-first-rust-20261211/rustup" ]]; then
  export RUSTUP_HOME="D:/DevTools/life-first-rust-20261211/rustup"
fi
if [[ -z "${CARGO_HOME:-}" && -d "/d/DevTools/life-first-rust-20261211/cargo" ]]; then
  export CARGO_HOME="D:/DevTools/life-first-rust-20261211/cargo"
fi
if [[ -n "${CARGO_HOME:-}" ]]; then
  if command -v cygpath >/dev/null 2>&1; then
    CARGO_BIN_POSIX="$(cygpath -u "$CARGO_HOME")/bin"
  else
    CARGO_BIN_POSIX="$CARGO_HOME/bin"
  fi
  if [[ -d "$CARGO_BIN_POSIX" ]]; then
    export PATH="$CARGO_BIN_POSIX:$PATH"
  fi
fi
if [[ -z "${ANDROID_HOME:-}" && -d "/d/DevTools/android-sdk" ]]; then
  export ANDROID_HOME="D:/DevTools/android-sdk"
fi
if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
  if [[ -n "${ANDROID_HOME:-}" && -d "$ANDROID_HOME/ndk/27.2.12479018" ]]; then
    export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.2.12479018"
  elif [[ -d "/d/DevTools/android-sdk/ndk/27.2.12479018" ]]; then
    export ANDROID_NDK_HOME="D:/DevTools/android-sdk/ndk/27.2.12479018"
  fi
fi

mkdir -p "$JNI_OUT" "$KT_OUT"

echo "[1/2] Building Rust core for arm64-v8a..."
cd "$RUST_DIR"
cargo ndk -t arm64-v8a -o "$JNI_OUT" build --release

echo "[2/2] Building unstripped host cdylib and generating UniFFI Kotlin bindings..."
cargo build --lib
if [[ -f "$RUST_DIR/target/debug/iwut_core.dll" ]]; then
  HOST_LIB="$RUST_DIR/target/debug/iwut_core.dll"
elif [[ -f "$RUST_DIR/target/debug/libiwut_core.dylib" ]]; then
  HOST_LIB="$RUST_DIR/target/debug/libiwut_core.dylib"
else
  HOST_LIB="$RUST_DIR/target/debug/libiwut_core.so"
fi
cargo run --bin uniffi-bindgen -- generate \
  --library "$HOST_LIB" \
  --language kotlin \
  --out-dir "$KT_OUT"

KT_FILE="$KT_OUT/uniffi/iwut_core/iwut_core.kt"
if [[ ! -f "$KT_FILE" ]]; then
  echo "Expected generated Kotlin binding not found: $KT_FILE" >&2
  exit 1
fi

echo "Done. Native library -> $JNI_OUT/arm64-v8a/libiwut_core.so"
echo "Done. Kotlin bindings -> $KT_FILE"
