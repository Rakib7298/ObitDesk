#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUST_DIR="$ROOT_DIR/rust"
ANDROID_BRIDGE_DIR="$ROOT_DIR/android/core/rustbridge/src/main"
JNILIBS_ARM64_DIR="$ANDROID_BRIDGE_DIR/jniLibs/arm64-v8a"
KOTLIN_OUT_DIR="$ANDROID_BRIDGE_DIR/java"
PROFILE="${ORBIT_RUST_PROFILE:-release}"

mkdir -p "$JNILIBS_ARM64_DIR" "$KOTLIN_OUT_DIR"

HOST_OS="$(uname -s)"
HOST_ARCH="$(uname -m)"

cd "$RUST_DIR"

if [[ "$PROFILE" == "release" ]]; then
  CARGO_PROFILE_FLAG="--release"
  TARGET_SUBDIR="release"
else
  CARGO_PROFILE_FLAG=""
  TARGET_SUBDIR="debug"
fi

# Enforce 16KB page-size alignment for Android 15+ arm64-v8a compatibility.
export RUSTFLAGS="${RUSTFLAGS:-} -C link-arg=-Wl,-z,max-page-size=16384"

if [[ "$HOST_ARCH" == "aarch64" && -n "${TERMUX_VERSION:-}${PREFIX:-}" && -d "/data/user/0/ai.antigem" || "$HOST_ARCH" == "aarch64" && "$(uname -o 2>/dev/null || true)" == "Android" ]]; then
  echo "[orbit-rust] Building natively on Android aarch64 host ($PROFILE)..."
  cargo build -p orbit-uniffi --lib $CARGO_PROFILE_FLAG
  LIB_PATH="$RUST_DIR/target/$TARGET_SUBDIR/liborbit_uniffi.so"
else
  echo "[orbit-rust] Cross-compiling for aarch64-linux-android ($PROFILE)..."
  NDK="${NDK_HOME:-${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}}"
  if [[ -z "$NDK" && -n "${ANDROID_HOME:-}" ]]; then
    for cand in "$ANDROID_HOME"/ndk/*; do
      [[ -d "$cand" ]] && NDK="$cand"
    done
  fi
  if [[ -z "$NDK" ]]; then
    echo "[ERROR] Android NDK not found. Set NDK_HOME or ANDROID_NDK_HOME." >&2
    exit 1
  fi
  CLANG_BIN="$(find "$NDK/toolchains/llvm/prebuilt" -maxdepth 3 -name 'aarch64-linux-android24-clang' | head -n 1)"
  if [[ -z "$CLANG_BIN" ]]; then
    echo "[ERROR] Could not locate aarch64-linux-android24-clang in $NDK" >&2
    exit 1
  fi
  export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CLANG_BIN"
  export CC_aarch64_linux_android="$CLANG_BIN"
  cargo build -p orbit-uniffi --lib --target aarch64-linux-android $CARGO_PROFILE_FLAG
  LIB_PATH="$RUST_DIR/target/aarch64-linux-android/$TARGET_SUBDIR/liborbit_uniffi.so"
fi

if [[ ! -f "$LIB_PATH" ]]; then
  echo "[ERROR] Expected shared library not found at $LIB_PATH" >&2
  exit 1
fi

cp "$LIB_PATH" "$JNILIBS_ARM64_DIR/liborbit_uniffi.so"
echo "[orbit-rust] Copied $LIB_PATH -> $JNILIBS_ARM64_DIR/liborbit_uniffi.so"

echo "[orbit-rust] Generating UniFFI Kotlin bindings..."
# Build uniffi-bindgen for host without Android-specific link flags if cross-compiling.
unset RUSTFLAGS
cargo run -p orbit-uniffi --bin uniffi-bindgen -- generate \
  --library "$JNILIBS_ARM64_DIR/liborbit_uniffi.so" \
  --crate orbit_uniffi \
  --config "$RUST_DIR/crates/orbit-uniffi/uniffi.toml" \
  --language kotlin \
  --out-dir "$KOTLIN_OUT_DIR"

if [[ ! -f "$KOTLIN_OUT_DIR/uniffi/orbit_uniffi/orbit_uniffi.kt" ]]; then
  echo "[ERROR] Expected UniFFI Kotlin bindings not generated at $KOTLIN_OUT_DIR/uniffi/orbit_uniffi/orbit_uniffi.kt" >&2
  exit 1
fi

echo "[orbit-rust] Done. Bindings generated at $KOTLIN_OUT_DIR/uniffi/orbit_uniffi/orbit_uniffi.kt"
