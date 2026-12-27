#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUST_DIR="$ROOT_DIR/rust-core"
JNI_OUT="$ROOT_DIR/android-app/app/src/main/jniLibs"
KT_OUT="$ROOT_DIR/android-app/app/src/main/java"

echo "[1/2] Building Rust core for arm64-v8a..."
cd "$RUST_DIR"
cargo ndk -t arm64-v8a -o "$JNI_OUT" build --release

echo "[2/2] Generating UniFFI Kotlin bindings..."
cargo run --bin uniffi-bindgen -- generate \
  --library "$JNI_OUT/arm64-v8a/libiwut_core.so" \
  --language kotlin \
  --out-dir "$KT_OUT"

echo "Done. Native library -> $JNI_OUT/arm64-v8a/libiwut_core.so"
