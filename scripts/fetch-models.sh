#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT_DIR="$ROOT_DIR/app/src/main/assets/models"
LOCAL_CACHE="${HOME}/.local/share/yt2txt-tinyasr/models"
COMMIT="c2e03f26442ab2e4b9e14c3919a85eede2f86d84"
BASE_URL="https://github.com/dkaraush/tinyasr/raw/${COMMIT}/models"

mkdir -p "$OUT_DIR"

verify_sha256() {
    local file="$1"
    local expected="$2"
    local actual
    actual="$(sha256sum "$file" | awk '{print $1}')"
    if [ "$actual" != "$expected" ]; then
        echo "[ERROR] SHA-256 mismatch for $file: expected $expected, got $actual" >&2
        return 1
    fi
    echo "[OK] Verified $(basename "$file") ($actual)"
}

fetch_model() {
    local name="$1"
    local expected_sha="$2"
    local dest="$OUT_DIR/$name"

    if [ -f "$dest" ] && [ "$(sha256sum "$dest" | awk '{print $1}')" = "$expected_sha" ]; then
        echo "[OK] Model already present and verified: $name"
        return 0
    fi

    if [ -f "$LOCAL_CACHE/$name" ] && [ "$(sha256sum "$LOCAL_CACHE/$name" | awk '{print $1}')" = "$expected_sha" ]; then
        echo "[INFO] Copying verified local model $name from $LOCAL_CACHE"
        cp "$LOCAL_CACHE/$name" "$dest.tmp"
        mv "$dest.tmp" "$dest"
        verify_sha256 "$dest" "$expected_sha"
        return 0
    fi

    echo "[INFO] Downloading ${name}.gz from TinyASR commit ${COMMIT}..."
    local gz_tmp="$dest.gz.tmp"
    curl -fsSL --retry 3 --retry-delay 2 "${BASE_URL}/${name}.gz" -o "$gz_tmp"
    gzip -dc "$gz_tmp" > "$dest.tmp"
    rm -f "$gz_tmp"
    verify_sha256 "$dest.tmp" "$expected_sha"
    mv "$dest.tmp" "$dest"
}

fetch_model "en-ru-uk.tzf" "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69"
fetch_model "silero_vad.onnx" "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"
fetch_model "tinylid.bin" "fd4535843d26625a3267b5ca269e145007c62188da718672930bb409653e64bc"

echo "[OK] All TinyASR models prepared and verified in $OUT_DIR"
