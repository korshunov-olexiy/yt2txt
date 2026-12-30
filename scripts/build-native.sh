#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TINYASR_DIR="$ROOT_DIR/native/tinyasr"
OUT_LIB_DIR="$ROOT_DIR/app/src/main/cpp/prebuilt/arm64-v8a"
API_LEVEL=26

find_ndk() {
    if [ -n "${ANDROID_NDK_HOME:-}" ] && [ -d "$ANDROID_NDK_HOME" ]; then
        echo "$ANDROID_NDK_HOME"
        return 0
    fi
    if [ -n "${ANDROID_NDK_ROOT:-}" ] && [ -d "$ANDROID_NDK_ROOT" ]; then
        echo "$ANDROID_NDK_ROOT"
        return 0
    fi
    local sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
    if [ -n "$sdk" ] && [ -d "$sdk/ndk/27.2.12479018" ]; then
        echo "$sdk/ndk/27.2.12479018"
        return 0
    fi
    if [ -n "$sdk" ] && [ -d "$sdk/ndk" ]; then
        local latest
        latest="$(ls -1 "$sdk/ndk" | sort -V | tail -n 1)"
        if [ -n "$latest" ]; then
            echo "$sdk/ndk/$latest"
            return 0
        fi
    fi
    return 1
}

NDK_DIR="$(find_ndk)" || {
    echo "[ERROR] Android NDK not found. Set ANDROID_NDK_HOME or install NDK 27.2.12479018." >&2
    exit 1
}

HOST_TAG=""
for cand in linux-x86_64 darwin-x86_64 darwin-arm64 linux-aarch64; do
    if [ -d "$NDK_DIR/toolchains/llvm/prebuilt/$cand/bin" ]; then
        HOST_TAG="$cand"
        break
    fi
done

if [ -z "$HOST_TAG" ]; then
    echo "[ERROR] Unable to detect NDK host prebuilt toolchain under $NDK_DIR" >&2
    exit 1
fi

TOOLCHAIN_BIN="$NDK_DIR/toolchains/llvm/prebuilt/$HOST_TAG/bin"
LINKER="$TOOLCHAIN_BIN/aarch64-linux-android${API_LEVEL}-clang"
AR_BIN="$TOOLCHAIN_BIN/llvm-ar"

if [ ! -x "$LINKER" ]; then
    echo "[ERROR] Missing NDK clang linker: $LINKER" >&2
    exit 1
fi

echo "[INFO] Building TinyASR Rust staticlib for aarch64-linux-android using NDK $NDK_DIR ($HOST_TAG)"
rustup target add aarch64-linux-android >/dev/null 2>&1 || true

pushd "$TINYASR_DIR" >/dev/null
CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$LINKER" \
CARGO_TARGET_AARCH64_LINUX_ANDROID_AR="$AR_BIN" \
RUSTFLAGS="-C target-feature=+neon" \
cargo build --release --features c-api --target aarch64-linux-android
popd >/dev/null

mkdir -p "$OUT_LIB_DIR"
cp "$TINYASR_DIR/target/aarch64-linux-android/release/libtinyasr.a" "$OUT_LIB_DIR/libtinyasr.a"
ls -lh "$OUT_LIB_DIR/libtinyasr.a"
echo "[OK] Built $OUT_LIB_DIR/libtinyasr.a"
