#!/usr/bin/env bash
set -euo pipefail

# Build 16 KiB page-aligned Android JNI libraries from the sibling forgesworn-ml-kem crate
# and install them into app/src/main/jniLibs/.
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
CRATE_DIR="${FORGESWORN_ML_KEM_DIR:-${ROOT_DIR}/../forgesworn-ml-kem}"

if [[ ! -f "${CRATE_DIR}/scripts/build-android.sh" ]]; then
  echo "error: forgesworn-ml-kem crate not found at ${CRATE_DIR}" >&2
  exit 1
fi

"${CRATE_DIR}/scripts/build-android.sh"

mkdir -p "${ROOT_DIR}/app/src/main/jniLibs/arm64-v8a" "${ROOT_DIR}/app/src/main/jniLibs/x86_64"
cp "${CRATE_DIR}/ffi/target/aarch64-linux-android/release/libforgesworn_ml_kem.so" \
  "${ROOT_DIR}/app/src/main/jniLibs/arm64-v8a/libforgesworn_ml_kem.so"
cp "${CRATE_DIR}/ffi/target/x86_64-linux-android/release/libforgesworn_ml_kem.so" \
  "${ROOT_DIR}/app/src/main/jniLibs/x86_64/libforgesworn_ml_kem.so"

echo "Installed 16 KiB-aligned libforgesworn_ml_kem.so for arm64-v8a and x86_64."
