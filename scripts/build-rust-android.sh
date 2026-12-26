#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CORE_DIR="${ROOT_DIR}/core"
OUT_DIR="${ROOT_DIR}/android/widget/src/main/jniLibs"

if ! command -v cargo-ndk >/dev/null 2>&1; then
  echo "Error: cargo-ndk is required. Install with: cargo install cargo-ndk" >&2
  exit 1
fi

echo "Ensuring Android Rust targets are installed..."
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android

# 16 KB page alignment required by Google Play for targetSdk 35+ (Android 15+)
export RUSTFLAGS="${RUSTFLAGS:-} -C link-arg=-Wl,-z,max-page-size=16384"

echo "Building grok_widget_core (JNI, --locked) into ${OUT_DIR}..."
mkdir -p "${OUT_DIR}"
cd "${CORE_DIR}"
cargo ndk \
  -t arm64-v8a \
  -t armeabi-v7a \
  -t x86_64 \
  -o "${OUT_DIR}" \
  build --release --locked --features android-jni

echo "Done. Generated native libraries:"
find "${OUT_DIR}" -name "libgrok_widget_core.so"
